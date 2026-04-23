#!/usr/bin/env python3
"""
monitor.py  –  Live AWS resource snapshot for cs6650 load tests.

Usage:
  python3 monitor.py              # single snapshot
  python3 monitor.py --watch 15   # refresh every 15 seconds (Ctrl-C to stop)

Requires: boto3  (pip install boto3)
"""

import argparse
import os
import sys
import time
from datetime import datetime, timezone, timedelta

try:
    import boto3
except ImportError:
    sys.exit("boto3 not found — run: pip install boto3")

import json
import urllib.request
import urllib.error

REGION  = "us-west-2"
MANAGED = "Terraform"          # ManagedBy tag value
CW_LAG  = 5                    # CloudWatch metric window (minutes)

# ── helpers ──────────────────────────────────────────────────────────────────

def cw_stat(cw, namespace, metric, dims, stat="Average", minutes=CW_LAG):
    end   = datetime.now(timezone.utc)
    start = end - timedelta(minutes=minutes)
    resp  = cw.get_metric_statistics(
        Namespace=namespace, MetricName=metric,
        Dimensions=dims, StartTime=start, EndTime=end,
        Period=minutes * 60, Statistics=[stat],
    )
    pts = sorted(resp["Datapoints"], key=lambda p: p["Timestamp"])
    return round(pts[-1][stat], 1) if pts else None

def bar(val, max_val=100, width=20, fill="█", empty="░"):
    if val is None:
        return "?" * width
    filled = int(width * min(val, max_val) / max_val)
    return fill * filled + empty * (width - filled)

def fmt_bytes(n):
    if n is None: return "  ?"
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024: return f"{n:.0f} {unit}"
        n /= 1024
    return f"{n:.1f} TB"

def color(text, code):
    return f"\033[{code}m{text}\033[0m"

def green(t):  return color(t, "32")
def yellow(t): return color(t, "33")
def red(t):    return color(t, "31")
def bold(t):   return color(t, "1")
def dim(t):    return color(t, "2")

def threshold(val, warn, crit, fmt="{:.1f}"):
    s = fmt.format(val) if val is not None else "?"
    if val is None:      return dim(s)
    if val >= crit:      return red(s)
    if val >= warn:      return yellow(s)
    return green(s)

# ── data fetchers ─────────────────────────────────────────────────────────────

def fetch_ec2(ec2, cw):
    rows = []
    resp = ec2.describe_instances(
        Filters=[
            {"Name": "tag:ManagedBy", "Values": [MANAGED]},
            {"Name": "instance-state-name", "Values": ["running"]},
        ]
    )
    for r in resp["Reservations"]:
        for inst in r["Instances"]:
            name = next(
                (t["Value"] for t in inst.get("Tags", []) if t["Key"] == "Name"), inst["InstanceId"]
            )
            iid  = inst["InstanceId"]
            itype = inst["InstanceType"]
            cpu  = cw_stat(cw, "AWS/EC2", "CPUUtilization",
                           [{"Name": "InstanceId", "Value": iid}])
            net_in  = cw_stat(cw, "AWS/EC2", "NetworkIn",
                              [{"Name": "InstanceId", "Value": iid}], stat="Sum")
            net_out = cw_stat(cw, "AWS/EC2", "NetworkOut",
                              [{"Name": "InstanceId", "Value": iid}], stat="Sum")
            rows.append({
                "name": name, "id": iid, "type": itype,
                "cpu": cpu, "net_in": net_in, "net_out": net_out,
            })
    rows.sort(key=lambda r: r["name"])
    return rows


def fetch_sqs(sqs_client):
    rows = []
    for prefix in ("Chat", "Consumer"):
        resp = sqs_client.list_queues(QueueNamePrefix=prefix)
        for url in resp.get("QueueUrls", []):
            name = url.rsplit("/", 1)[-1]
            attrs = sqs_client.get_queue_attributes(
                QueueUrl=url,
                AttributeNames=[
                    "ApproximateNumberOfMessages",
                    "ApproximateNumberOfMessagesNotVisible",
                    "ApproximateNumberOfMessagesDelayed",
                ],
            )["Attributes"]
            rows.append({
                "name": name,
                "url":  url,
                "visible":   int(attrs.get("ApproximateNumberOfMessages",            0)),
                "in_flight": int(attrs.get("ApproximateNumberOfMessagesNotVisible",   0)),
                "delayed":   int(attrs.get("ApproximateNumberOfMessagesDelayed",      0)),
            })
    rows.sort(key=lambda r: r["name"])
    return rows


def fetch_rds(rds_client, cw):
    rows = []
    resp = rds_client.describe_db_instances()
    for db in resp["DBInstances"]:
        if db.get("TagList"):
            tags = {t["Key"]: t["Value"] for t in db["TagList"]}
            if tags.get("ManagedBy") != MANAGED:
                continue
        ident = db["DBInstanceIdentifier"]
        dims  = [{"Name": "DBInstanceIdentifier", "Value": ident}]
        cpu   = cw_stat(cw, "AWS/RDS", "CPUUtilization",          dims)
        conns = cw_stat(cw, "AWS/RDS", "DatabaseConnections",     dims)
        read  = cw_stat(cw, "AWS/RDS", "ReadIOPS",                dims)
        write = cw_stat(cw, "AWS/RDS", "WriteIOPS",               dims)
        free  = cw_stat(cw, "AWS/RDS", "FreeStorageSpace",        dims, stat="Minimum")
        rows.append({
            "id": ident, "cls": db["DBInstanceClass"],
            "cpu": cpu, "conns": conns,
            "read_iops": read, "write_iops": write,
            "free_storage": free,
        })
    return rows


def fetch_server_stats(ec2_client):
    """Poll /server-stats on each running chat server EC2 instance."""
    rows = []
    resp = ec2_client.describe_instances(
        Filters=[
            {"Name": "tag:ManagedBy", "Values": [MANAGED]},
            {"Name": "instance-state-name", "Values": ["running"]},
        ]
    )
    for r in resp["Reservations"]:
        for inst in r["Instances"]:
            name = next(
                (t["Value"] for t in inst.get("Tags", []) if t["Key"] == "Name"),
                inst["InstanceId"],
            )
            ip = inst.get("PublicIpAddress")
            if not ip:
                continue
            url = f"http://{ip}:8080/ChatServer-v3/server-stats"
            try:
                with urllib.request.urlopen(url, timeout=2) as resp_http:
                    data = json.loads(resp_http.read().decode())
                rows.append({"name": name, "ip": ip, "data": data, "error": None})
            except Exception as e:
                rows.append({"name": name, "ip": ip, "data": None, "error": str(e)})
    rows.sort(key=lambda r: r["name"])
    return rows


def fetch_alb(elbv2, cw):
    rows = []
    resp = elbv2.describe_load_balancers(Names=["cs6650-chat-alb-v3"])
    for alb in resp["LoadBalancers"]:
        arn_suffix = alb["LoadBalancerArn"].split("loadbalancer/")[-1]
        dims = [{"Name": "LoadBalancer", "Value": arn_suffix}]
        req   = cw_stat(cw, "AWS/ApplicationELB", "RequestCount",       dims, stat="Sum")
        resp_time = cw_stat(cw, "AWS/ApplicationELB", "TargetResponseTime", dims)
        e5xx  = cw_stat(cw, "AWS/ApplicationELB", "HTTPCode_Target_5XX_Count", dims, stat="Sum")

        tg_resp = elbv2.describe_target_groups(LoadBalancerArn=alb["LoadBalancerArn"])
        healthy = unhealthy = 0
        for tg in tg_resp["TargetGroups"]:
            health = elbv2.describe_target_health(TargetGroupArn=tg["TargetGroupArn"])
            for t in health["TargetHealthDescriptions"]:
                if t["TargetHealth"]["State"] == "healthy":
                    healthy += 1
                else:
                    unhealthy += 1

        rows.append({
            "name": alb["DNSName"],
            "healthy": healthy, "unhealthy": unhealthy,
            "requests": req, "resp_time_ms": round(resp_time * 1000, 1) if resp_time else None,
            "5xx": e5xx,
        })
    return rows

# ── display ───────────────────────────────────────────────────────────────────

def print_snapshot():
    ec2_client  = boto3.client("ec2",          region_name=REGION)
    sqs_client  = boto3.client("sqs",          region_name=REGION)
    rds_client  = boto3.client("rds",          region_name=REGION)
    elbv2       = boto3.client("elbv2",        region_name=REGION)
    cw          = boto3.client("cloudwatch",   region_name=REGION)

    now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    print(bold(f"\n{'─'*70}"))
    print(bold(f"  CS6650 Monitor  ·  {now}  ·  CW window: last {CW_LAG} min"))
    print(bold(f"{'─'*70}"))

    # ── EC2 ──────────────────────────────────────────────────────────────────
    print(bold("\n▸ EC2 Instances"))
    print(f"  {'Name':<25} {'Type':<12} {'CPU %':>6}  {'Bar':<22} {'Net In':>10} {'Net Out':>10}")
    print(f"  {'─'*25} {'─'*12} {'─'*6}  {'─'*22} {'─'*10} {'─'*10}")
    instances = fetch_ec2(ec2_client, cw)
    if not instances:
        print(dim("  (no running instances tagged ManagedBy=Terraform)"))
    for i in instances:
        cpu_str = threshold(i["cpu"], warn=60, crit=85)
        b       = bar(i["cpu"])
        ni      = fmt_bytes(i["net_in"])
        no      = fmt_bytes(i["net_out"])
        print(f"  {i['name']:<25} {i['type']:<12} {cpu_str:>6}  {b}  {ni:>10} {no:>10}")
    print(dim(f"  (CPU/network from CloudWatch — up to {CW_LAG} min delay)"))

    # ── SQS ──────────────────────────────────────────────────────────────────
    print(bold("\n▸ SQS Queues"))
    print(f"  {'Queue':<42} {'Visible':>8} {'In-flight':>10} {'Delayed':>8}")
    print(f"  {'─'*42} {'─'*8} {'─'*10} {'─'*8}")
    queues = fetch_sqs(sqs_client)
    if not queues:
        print(dim("  (no queues found)"))
    for q in queues:
        vis = q["visible"]
        vis_str = red(f"{vis:>8,}") if vis > 10000 else yellow(f"{vis:>8,}") if vis > 1000 else green(f"{vis:>8,}")
        print(f"  {q['name']:<42} {vis_str} {q['in_flight']:>10,} {q['delayed']:>8,}")
    print(dim("  (queue depths are real-time)"))

    # ── RDS ──────────────────────────────────────────────────────────────────
    print(bold("\n▸ RDS"))
    dbs = fetch_rds(rds_client, cw)
    if not dbs:
        print(dim("  (no RDS instances found)"))
    for db in dbs:
        cpu_str  = threshold(db["cpu"],   warn=60, crit=85)
        free_str = fmt_bytes(db["free_storage"]) if db["free_storage"] else "?"
        print(f"  {db['id']}  [{db['cls']}]")
        print(f"    CPU: {cpu_str}%  Connections: {db['conns'] or '?'}  "
              f"WriteIOPS: {db['write_iops'] or '?'}  ReadIOPS: {db['read_iops'] or '?'}  "
              f"FreeStorage: {free_str}")

    # ── Server Stats ─────────────────────────────────────────────────────────
    print(bold("\n▸ Server Stats  (/server-stats)"))
    print(f"  {'Server':<25} {'Conns':>6}  {'Recv/s':>7} {'Bcast/s':>7}  {'SNS err':>7} {'SQS err':>7} {'Bcast err':>9}")
    print(f"  {'─'*25} {'─'*6}  {'─'*7} {'─'*7}  {'─'*7} {'─'*7} {'─'*9}")
    server_stats = fetch_server_stats(ec2_client)
    if not server_stats:
        print(dim("  (no running server instances found)"))
    for s in server_stats:
        if s["error"]:
            print(f"  {s['name']:<25} {dim('unreachable: ' + s['error'])}")
            continue
        d = s["data"]
        conns      = d.get("activeConnections", "?")
        recv_s     = d.get("messagesReceivedPerSec",  0)
        bcast_s    = d.get("messagesBroadcastPerSec", 0)
        sns_err    = d.get("snsErrors",        0)
        sqs_err    = d.get("sqsErrors",        0)
        bcast_err  = d.get("broadcastErrors",  0)
        conns_str  = str(conns)
        recv_str   = threshold(recv_s,  warn=500, crit=1000, fmt="{:.0f}")
        bcast_str  = threshold(bcast_s, warn=500, crit=1000, fmt="{:.0f}")
        sns_str    = red(str(int(sns_err)))   if sns_err   and sns_err   > 0 else green("0")
        sqs_str    = red(str(int(sqs_err)))   if sqs_err   and sqs_err   > 0 else green("0")
        berr_str   = red(str(int(bcast_err))) if bcast_err and bcast_err > 0 else green("0")
        print(f"  {s['name']:<25} {conns_str:>6}  {recv_str:>7} {bcast_str:>7}  {sns_str:>7} {sqs_str:>7} {berr_str:>9}")
    print(dim("  (polled live from each server; 2s timeout)"))

    # ── ALB ──────────────────────────────────────────────────────────────────
    print(bold("\n▸ ALB"))
    try:
        albs = fetch_alb(elbv2, cw)
        for a in albs:
            healthy_str = green(str(a["healthy"])) if a["unhealthy"] == 0 else red(str(a["healthy"]))
            rt_str = threshold(a["resp_time_ms"], warn=100, crit=500, fmt="{:.0f} ms")
            req_str = f"{a['requests']:,.0f}" if a["requests"] is not None else "?"
            e5xx_str = red(str(int(a["5xx"]))) if a["5xx"] and a["5xx"] > 0 else green("0")
            print(f"  Healthy targets: {healthy_str}/{a['healthy']+a['unhealthy']}  "
                  f"Resp time: {rt_str}  Requests: {req_str}  5xx: {e5xx_str}")
    except Exception as e:
        print(dim(f"  (ALB not found or error: {e})"))

    print(bold(f"\n{'─'*70}\n"))


# ── entry point ───────────────────────────────────────────────────────────────

def main():
    ap = argparse.ArgumentParser(description="CS6650 AWS monitor")
    ap.add_argument("--watch", type=int, metavar="SECONDS",
                    help="Poll interval in seconds (default: one-shot)")
    args = ap.parse_args()

    if args.watch:
        print(f"Polling every {args.watch}s — Ctrl-C to stop")
        try:
            while True:
                os.system("clear")
                print_snapshot()
                time.sleep(args.watch)
        except KeyboardInterrupt:
            print("\nStopped.")
    else:
        print_snapshot()


if __name__ == "__main__":
    main()
