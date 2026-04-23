#!/usr/bin/env python3
"""
monitor_server.py – Live AWS dashboard for cs6650 load tests.

Usage:
  pip install flask boto3
  python3 monitor_server.py [--port 5050] [--interval 15] [--history 80]
  Open: http://localhost:5050
"""

import argparse
import threading
import time
from collections import deque
from datetime import datetime, timezone, timedelta

import json
import urllib.request

try:
    import boto3
    from flask import Flask, jsonify, render_template_string
except ImportError:
    import sys; sys.exit("Missing deps — run: pip install flask boto3")

# ── config ────────────────────────────────────────────────────────────────────

REGION    = "us-west-2"
MANAGED   = "Terraform"
CW_LAG    = 5          # CloudWatch look-back window in minutes

app = Flask(__name__)

# Shared state (written by poller thread, read by Flask)
_lock    = threading.Lock()
_history = {}          # metric_key -> deque of floats
_labels  = deque()     # ISO timestamps
_latest  = {}          # snapshot dict for the status bar
_cfg     = {}          # interval, max_points

PALETTE = [
    "#4e79a7","#f28e2b","#e15759","#76b7b2",
    "#59a14f","#edc948","#b07aa1","#ff9da7","#9c755f",
]

# ── CloudWatch helper ─────────────────────────────────────────────────────────

def _cw_stat(cw, namespace, metric, dims, stat="Average", minutes=CW_LAG):
    end   = datetime.now(timezone.utc)
    start = end - timedelta(minutes=minutes)
    resp  = cw.get_metric_statistics(
        Namespace=namespace, MetricName=metric,
        Dimensions=dims, StartTime=start, EndTime=end,
        Period=minutes * 60, Statistics=[stat],
    )
    pts = sorted(resp["Datapoints"], key=lambda p: p["Timestamp"])
    return round(pts[-1][stat], 2) if pts else None

# ── server stats helper ───────────────────────────────────────────────────────

def _fetch_server_stats(instances):
    results = []
    for inst in instances:
        name = next((t["Value"] for t in inst.get("Tags", []) if t["Key"] == "Name"),
                    inst["InstanceId"])
        ip = inst.get("PublicIpAddress")
        if not ip:
            continue
        url = f"http://{ip}:8080/ChatServer-v3/server-stats"
        try:
            with urllib.request.urlopen(url, timeout=2) as r:
                data = json.loads(r.read().decode())
            results.append({"name": name, "data": data})
        except Exception:
            pass
    return results

# ── polling ───────────────────────────────────────────────────────────────────

def _collect():
    ec2_c  = boto3.client("ec2",        region_name=REGION)
    sqs_c  = boto3.client("sqs",        region_name=REGION)
    rds_c  = boto3.client("rds",        region_name=REGION)
    elbv2  = boto3.client("elbv2",      region_name=REGION)
    cw     = boto3.client("cloudwatch", region_name=REGION)

    snap   = {"ec2": [], "sqs": [], "rds": {}, "alb": {}, "servers": []}
    new_kv = {}
    ts     = datetime.now().strftime("%H:%M:%S")

    # ── EC2 CPU ──────────────────────────────────────────────────────────────
    resp = ec2_c.describe_instances(Filters=[
        {"Name": "tag:ManagedBy",           "Values": [MANAGED]},
        {"Name": "instance-state-name",     "Values": ["running"]},
    ])
    all_instances = []
    for r in resp["Reservations"]:
        for inst in r["Instances"]:
            all_instances.append(inst)
            name = next((t["Value"] for t in inst.get("Tags", [])
                         if t["Key"] == "Name"), inst["InstanceId"])
            cpu  = _cw_stat(cw, "AWS/EC2", "CPUUtilization",
                            [{"Name": "InstanceId", "Value": inst["InstanceId"]}])
            snap["ec2"].append({"name": name, "cpu": cpu})
            new_kv[f"ec2_cpu:{name}"] = cpu

    snap["ec2"].sort(key=lambda x: x["name"])

    # ── SQS queue depths ─────────────────────────────────────────────────────
    for prefix in ("Chat", "Consumer"):
        r2 = sqs_c.list_queues(QueueNamePrefix=prefix)
        for url in r2.get("QueueUrls", []):
            qname = url.rsplit("/", 1)[-1]
            attrs = sqs_c.get_queue_attributes(
                QueueUrl=url,
                AttributeNames=[
                    "ApproximateNumberOfMessages",
                    "ApproximateNumberOfMessagesNotVisible",
                ],
            )["Attributes"]
            vis  = int(attrs.get("ApproximateNumberOfMessages",          0))
            inflt= int(attrs.get("ApproximateNumberOfMessagesNotVisible", 0))
            snap["sqs"].append({"name": qname, "visible": vis, "in_flight": inflt})
            new_kv[f"sqs_vis:{qname}"]   = vis
            new_kv[f"sqs_inflt:{qname}"] = inflt

    snap["sqs"].sort(key=lambda x: x["name"])

    # ── RDS ──────────────────────────────────────────────────────────────────
    dbs = rds_c.describe_db_instances()["DBInstances"]
    for db in dbs:
        ident = db["DBInstanceIdentifier"]
        dims  = [{"Name": "DBInstanceIdentifier", "Value": ident}]
        cpu   = _cw_stat(cw, "AWS/RDS", "CPUUtilization",      dims)
        conns = _cw_stat(cw, "AWS/RDS", "DatabaseConnections", dims)
        wiops = _cw_stat(cw, "AWS/RDS", "WriteIOPS",           dims)
        snap["rds"][ident] = {"cpu": cpu, "connections": conns, "write_iops": wiops}
        new_kv[f"rds_cpu:{ident}"]   = cpu
        new_kv[f"rds_wiops:{ident}"] = wiops
        new_kv[f"rds_conns:{ident}"] = conns

    # ── ALB ──────────────────────────────────────────────────────────────────
    try:
        albs = elbv2.describe_load_balancers(Names=["cs6650-chat-alb-v3"])["LoadBalancers"]
        for alb in albs:
            sfx  = alb["LoadBalancerArn"].split("loadbalancer/")[-1]
            dims = [{"Name": "LoadBalancer", "Value": sfx}]
            rt   = _cw_stat(cw, "AWS/ApplicationELB", "TargetResponseTime", dims)
            reqs = _cw_stat(cw, "AWS/ApplicationELB", "RequestCount",       dims, stat="Sum")
            tgs  = elbv2.describe_target_groups(LoadBalancerArn=alb["LoadBalancerArn"])
            healthy = unhealthy = 0
            for tg in tgs["TargetGroups"]:
                for th in elbv2.describe_target_health(
                        TargetGroupArn=tg["TargetGroupArn"])["TargetHealthDescriptions"]:
                    if th["TargetHealth"]["State"] == "healthy":
                        healthy += 1
                    else:
                        unhealthy += 1
            rt_ms = round(rt * 1000, 1) if rt else None
            snap["alb"] = {"healthy": healthy, "unhealthy": unhealthy,
                           "resp_ms": rt_ms, "requests": reqs}
            new_kv["alb_resp_ms"] = rt_ms
    except Exception:
        pass

    # ── Server Stats ─────────────────────────────────────────────────────────
    for s in _fetch_server_stats(all_instances):
        snap["servers"].append(s)
        d    = s["data"]
        name = s["name"]
        new_kv[f"srv_recv_s:{name}"]  = d.get("messagesReceivedPerSec",  0)
        new_kv[f"srv_bcast_s:{name}"] = d.get("messagesBroadcastPerSec", 0)
        new_kv[f"srv_conns:{name}"]   = d.get("activeConnections",       0)
        new_kv[f"srv_errs:{name}"]    = (
            (d.get("snsErrors",      0) or 0) +
            (d.get("sqsErrors",      0) or 0) +
            (d.get("broadcastErrors",0) or 0)
        )

    # ── commit to shared state ────────────────────────────────────────────────
    max_pts = _cfg["max_points"]
    with _lock:
        _labels.append(ts)
        for k, v in new_kv.items():
            if k not in _history:
                _history[k] = deque(maxlen=max_pts)
            _history[k].append(v)
        _latest.clear()
        _latest.update(snap)


def _poller():
    while True:
        try:
            _collect()
        except Exception as e:
            print(f"[poller error] {e}")
        time.sleep(_cfg["interval"])

# ── API ───────────────────────────────────────────────────────────────────────

@app.route("/api/data")
def api_data():
    with _lock:
        labels = list(_labels)
        hist   = {k: list(v) for k, v in _history.items()}
        latest = dict(_latest)
    return jsonify({"labels": labels, "history": hist, "latest": latest,
                    "interval": _cfg["interval"]})

# ── HTML dashboard ────────────────────────────────────────────────────────────

HTML = r"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>CS6650 Live Monitor</title>
<script src="https://cdn.jsdelivr.net/npm/chart.js@4.4.2/dist/chart.umd.min.js"></script>
<style>
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body { background: #0f1117; color: #e0e0e0; font-family: 'Segoe UI', system-ui, sans-serif; }
  header { padding: 16px 24px; background: #1a1d27; border-bottom: 1px solid #2a2d3a;
           display: flex; align-items: center; gap: 16px; }
  header h1 { font-size: 1.1rem; font-weight: 600; }
  #status-bar { display: flex; gap: 24px; font-size: 0.8rem; color: #aaa; flex-wrap: wrap; }
  #last-update { margin-left: auto; font-size: 0.75rem; color: #666; }
  .pulse { display: inline-block; width: 8px; height: 8px; border-radius: 50%;
           background: #4caf50; animation: pulse 2s infinite; }
  @keyframes pulse { 0%,100%{opacity:1} 50%{opacity:.3} }
  main { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; padding: 16px; }
  @media(max-width:900px){ main { grid-template-columns: 1fr; } }
  .card { background: #1a1d27; border: 1px solid #2a2d3a; border-radius: 8px;
          padding: 16px; }
  .card h2 { font-size: 0.85rem; font-weight: 600; text-transform: uppercase;
             letter-spacing: .08em; color: #888; margin-bottom: 12px; }
  .chart-wrap { position: relative; height: 220px; }
  .no-data { color: #555; font-size: 0.8rem; text-align: center;
             padding-top: 80px; }
  .stat-row { display: flex; flex-wrap: wrap; gap: 16px; margin-top: 10px; }
  .stat { background: #12141e; border-radius: 6px; padding: 8px 14px;
          flex: 1; min-width: 90px; }
  .stat .label { font-size: 0.7rem; color: #666; margin-bottom: 2px; }
  .stat .value { font-size: 1.1rem; font-weight: 700; }
  .green { color: #4caf50; } .yellow { color: #ffc107; } .red { color: #f44336; }
</style>
</head>
<body>

<header>
  <span class="pulse"></span>
  <h1>CS6650 Live Monitor</h1>
  <div id="status-bar"></div>
  <span id="last-update">–</span>
</header>

<main>
  <div class="card">
    <h2>EC2 CPU Utilization % <span style="font-weight:400;color:#555">(CloudWatch, 5 min lag)</span></h2>
    <div class="chart-wrap"><canvas id="chartEC2"></canvas></div>
  </div>

  <div class="card">
    <h2>SQS Queue Depth — Visible Messages <span style="font-weight:400;color:#555">(real-time)</span></h2>
    <div class="chart-wrap"><canvas id="chartSQS"></canvas></div>
  </div>

  <div class="card">
    <h2>RDS CPU % &amp; Write IOPS</h2>
    <div class="chart-wrap"><canvas id="chartRDS"></canvas></div>
    <div class="stat-row" id="rds-stats"></div>
  </div>

  <div class="card">
    <h2>ALB Target Response Time (ms)</h2>
    <div class="chart-wrap"><canvas id="chartALB"></canvas></div>
    <div class="stat-row" id="alb-stats"></div>
  </div>

  <div class="card">
    <h2>Server Throughput (msgs/sec) <span style="font-weight:400;color:#555">(live poll)</span></h2>
    <div class="chart-wrap"><canvas id="chartSrvMps"></canvas></div>
  </div>

  <div class="card">
    <h2>Server Connections <span style="font-weight:400;color:#555">(live poll)</span></h2>
    <div class="chart-wrap"><canvas id="chartSrvConns"></canvas></div>
    <div class="stat-row" id="srv-stats"></div>
  </div>
</main>

<script>
const PALETTE = [
  "#4e79a7","#f28e2b","#e15759","#76b7b2",
  "#59a14f","#edc948","#b07aa1","#ff9da7",
];

const baseOpts = {
  animation: false,
  responsive: true,
  maintainAspectRatio: false,
  plugins: { legend: { labels: { color: "#bbb", boxWidth: 12, font: { size: 11 } } } },
  scales: {
    x: { ticks: { color:"#555", maxTicksLimit:12, font:{size:10} },
         grid: { color:"#1f2230" } },
    y: { ticks: { color:"#555", font:{size:10} },
         grid: { color:"#1f2230" } },
  },
};

function makeChart(id, yLabel, yMax) {
  const ctx = document.getElementById(id).getContext("2d");
  const opts = JSON.parse(JSON.stringify(baseOpts));
  opts.scales.y.title = { display: true, text: yLabel, color: "#555", font:{size:10} };
  if (yMax) opts.scales.y.max = yMax;
  return new Chart(ctx, { type: "line", data: { labels: [], datasets: [] }, options: opts });
}

function makeDualChart(id) {
  const ctx = document.getElementById(id).getContext("2d");
  const opts = JSON.parse(JSON.stringify(baseOpts));
  opts.scales.y  = { type:"linear", position:"left",
                      title:{display:true,text:"CPU %",color:"#555",font:{size:10}},
                      ticks:{color:"#555",font:{size:10}}, grid:{color:"#1f2230"} };
  opts.scales.y1 = { type:"linear", position:"right",
                      title:{display:true,text:"Write IOPS",color:"#555",font:{size:10}},
                      ticks:{color:"#555",font:{size:10}},
                      grid:{drawOnChartArea:false} };
  return new Chart(ctx, { type:"line", data:{labels:[],datasets:[]}, options: opts });
}

const charts = {
  ec2:      makeChart("chartEC2",      "CPU %", 100),
  sqs:      makeChart("chartSQS",      "Messages"),
  rds:      makeDualChart("chartRDS"),
  alb:      makeChart("chartALB",      "ms"),
  srvMps:   makeChart("chartSrvMps",   "msgs/sec"),
  srvConns: makeChart("chartSrvConns", "connections"),
};

function upsertDataset(chart, label, data, color, yAxisID) {
  let ds = chart.data.datasets.find(d => d.label === label);
  if (!ds) {
    ds = {
      label, data: [], borderColor: color, backgroundColor: color + "22",
      borderWidth: 2, pointRadius: 2, tension: 0.3, fill: false,
    };
    if (yAxisID) ds.yAxisID = yAxisID;
    chart.data.datasets.push(ds);
  }
  ds.data = data;
}

function colorFor(val, warn, crit) {
  if (val == null) return "#888";
  if (val >= crit) return "#f44336";
  if (val >= warn) return "#ffc107";
  return "#4caf50";
}

function statBlock(label, value, cls) {
  return `<div class="stat"><div class="label">${label}</div>`+
         `<div class="value ${cls}">${value ?? "–"}</div></div>`;
}

let interval = 15000;

async function refresh() {
  let d;
  try { d = await fetch("/api/data").then(r => r.json()); }
  catch(e) { return; }

  interval = (d.interval || 15) * 1000;
  const labels = d.labels;
  const hist   = d.history;
  const lat    = d.latest;

  // ── EC2 CPU ──────────────────────────────────────────────────────────────
  charts.ec2.data.labels = labels;
  const ec2Keys = Object.keys(hist).filter(k => k.startsWith("ec2_cpu:")).sort();
  ec2Keys.forEach((k, i) => {
    const name = k.replace("ec2_cpu:", "");
    upsertDataset(charts.ec2, name, hist[k], PALETTE[i % PALETTE.length]);
  });
  charts.ec2.update("none");

  // ── SQS visible ──────────────────────────────────────────────────────────
  charts.sqs.data.labels = labels;
  const sqsKeys = Object.keys(hist).filter(k => k.startsWith("sqs_vis:")).sort();
  sqsKeys.forEach((k, i) => {
    const name = k.replace("sqs_vis:", "");
    upsertDataset(charts.sqs, name, hist[k], PALETTE[i % PALETTE.length]);
  });
  charts.sqs.update("none");

  // ── RDS ──────────────────────────────────────────────────────────────────
  charts.rds.data.labels = labels;
  let ri = 0;
  Object.keys(hist).filter(k => k.startsWith("rds_cpu:")).forEach(k => {
    const name = k.replace("rds_cpu:", "");
    upsertDataset(charts.rds, `${name} CPU%`, hist[k], PALETTE[ri++ % PALETTE.length], "y");
  });
  Object.keys(hist).filter(k => k.startsWith("rds_wiops:")).forEach(k => {
    const name = k.replace("rds_wiops:", "");
    upsertDataset(charts.rds, `${name} W-IOPS`, hist[k], PALETTE[ri++ % PALETTE.length], "y1");
  });
  charts.rds.update("none");

  // RDS stats
  const rdsDiv = document.getElementById("rds-stats");
  rdsDiv.innerHTML = "";
  for (const [id, m] of Object.entries(lat.rds || {})) {
    const cc = colorFor(m.cpu, 60, 85);
    rdsDiv.innerHTML +=
      statBlock("CPU %",       `${m.cpu ?? "–"}`, cc === "#4caf50" ? "green" : cc === "#ffc107" ? "yellow" : "red") +
      statBlock("Connections", m.connections ?? "–", "") +
      statBlock("Write IOPS",  m.write_iops ?? "–", "");
  }

  // ── ALB response time ─────────────────────────────────────────────────────
  charts.alb.data.labels = labels;
  if (hist["alb_resp_ms"]) {
    upsertDataset(charts.alb, "Response Time (ms)", hist["alb_resp_ms"], PALETTE[0]);
  }
  charts.alb.update("none");

  // ALB stats
  const albDiv = document.getElementById("alb-stats");
  const alb = lat.alb || {};
  const hc  = alb.healthy ?? 0;
  const uc  = alb.unhealthy ?? 0;
  albDiv.innerHTML =
    statBlock("Healthy Targets", hc,                  hc > 0 && uc === 0 ? "green" : "yellow") +
    statBlock("Response (ms)",   alb.resp_ms ?? "–",  "") +
    statBlock("Requests/window", alb.requests != null ? Math.round(alb.requests) : "–", "");

  // ── Server Throughput ────────────────────────────────────────────────────
  charts.srvMps.data.labels = labels;
  const srvRecvKeys = Object.keys(hist).filter(k => k.startsWith("srv_recv_s:")).sort();
  srvRecvKeys.forEach((k, i) => {
    const name = k.replace("srv_recv_s:", "");
    upsertDataset(charts.srvMps, name + " recv/s",  hist[k],
                  PALETTE[(i * 2)     % PALETTE.length]);
    const bk = "srv_bcast_s:" + name;
    if (hist[bk]) upsertDataset(charts.srvMps, name + " bcast/s", hist[bk],
                                PALETTE[(i * 2 + 1) % PALETTE.length]);
  });
  charts.srvMps.update("none");

  // ── Server Connections ────────────────────────────────────────────────────
  charts.srvConns.data.labels = labels;
  const srvConnKeys = Object.keys(hist).filter(k => k.startsWith("srv_conns:")).sort();
  srvConnKeys.forEach((k, i) => {
    const name = k.replace("srv_conns:", "");
    upsertDataset(charts.srvConns, name, hist[k], PALETTE[i % PALETTE.length]);
  });
  charts.srvConns.update("none");

  const srvDiv = document.getElementById("srv-stats");
  srvDiv.innerHTML = "";
  Object.keys(hist).filter(k => k.startsWith("srv_errs:")).sort().forEach(k => {
    const name = k.replace("srv_errs:", "").replace("cs6650-","").replace("-v3","");
    const errs = hist[k] ? (hist[k][hist[k].length - 1] ?? 0) : 0;
    srvDiv.innerHTML += statBlock(name + " errors", errs, errs > 0 ? "red" : "green");
  });

  // ── Status bar ────────────────────────────────────────────────────────────
  const sbParts = [];
  (lat.ec2 || []).forEach(e => {
    const cc = colorFor(e.cpu, 60, 85);
    const cls = cc === "#4caf50" ? "green" : cc === "#ffc107" ? "yellow" : "red";
    sbParts.push(`<span class="${cls}">${e.name.replace("cs6650-","").replace("-v3","")}: ${e.cpu ?? "?"}%</span>`);
  });
  document.getElementById("status-bar").innerHTML = sbParts.join(" &nbsp;·&nbsp; ");
  document.getElementById("last-update").textContent = "Updated " + new Date().toLocaleTimeString();
}

refresh();
setInterval(refresh, interval);
</script>
</body>
</html>
"""

@app.route("/")
def index():
    return render_template_string(HTML)

# ── main ──────────────────────────────────────────────────────────────────────

def main():
    ap = argparse.ArgumentParser(description="CS6650 live AWS monitor")
    ap.add_argument("--port",     type=int, default=5050)
    ap.add_argument("--interval", type=int, default=15,
                    help="Seconds between AWS polls (default 15)")
    ap.add_argument("--history",  type=int, default=240,
                    help="Data points to keep per metric (default 80)")
    args = ap.parse_args()

    _cfg["interval"]   = args.interval
    _cfg["max_points"] = args.history

    print(f"Starting poller — polling every {args.interval}s …")
    t = threading.Thread(target=_poller, daemon=True)
    t.start()

    print(f"Dashboard → http://localhost:{args.port}")
    app.run(host="0.0.0.0", port=args.port, debug=False, use_reloader=False)


if __name__ == "__main__":
    main()
