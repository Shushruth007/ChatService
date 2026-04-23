# Monitoring

Live AWS resource dashboard and CLI snapshot tool for cs6650 load tests.

## Quick start

```bash
pip install flask boto3

# single CLI snapshot
python3 monitor.py

# continuous CLI (refresh every 15s)
python3 monitor.py --watch 15

# live web dashboard
python3 monitor_server.py --interval 15
# open http://localhost:5050
```

## What is monitored

| Source | Metrics |
|--------|---------|
| **ChatServer `/server-stats`** | msgs received/sec, msgs broadcast/sec, active connections, SNS/SQS/broadcast errors |
| **SQS** (`get_queue_attributes`) | visible messages, in-flight messages — real-time, no CloudWatch lag |
| **EC2** (CloudWatch) | CPU utilization — 5-min lag (basic monitoring cadence) |
| **RDS** (CloudWatch) | CPU %, connections, read/write IOPS, free storage — 5-min lag |
| **ALB** (CloudWatch) | target response time (ms), request count, 5xx count — 5-min lag |

### `/server-stats` endpoint

Each ChatServer-v3 instance exposes `GET /ChatServer-v3/server-stats` (port 8080).  
The monitor polls this directly over the EC2 public IP with a 2-second timeout.

```json
{
  "activeConnections": 142,
  "messagesReceivedPerSec": 318.4,
  "messagesBroadcastPerSec": 312.1,
  "messagesReceivedTotal": 48201,
  "messagesBroadcastTotal": 47890,
  "snsPublishedTotal": 48201,
  "snsErrors": 0,
  "sqsErrors": 0,
  "broadcastErrors": 3
}
```

`*PerSec` values are a 1-second sliding window computed by a background thread inside the server.

## Architecture

```
AWS / ChatServer                 monitor_server.py              Browser
────────────────────             ──────────────────────         ──────────────────
EC2 /server-stats   ──┐
EC2 CloudWatch      ──┤
SQS GetAttributes   ──┼──► background poller thread  ──► /api/data (JSON)  ──► Chart.js
RDS CloudWatch      ──┤         every 15s                  GET every 15s         6 charts
ALB CloudWatch      ──┘         appends to deques
```

## Three moving parts

**1. Background poller thread** (`_poller` → `_collect`)  
Runs as a daemon thread, wakes every `--interval` seconds:
- **`/server-stats`**: direct HTTP to each EC2 public IP — real-time, 2s timeout per host
- **SQS**: `get_queue_attributes` — real-time queue depths
- **EC2/RDS/ALB**: `cloudwatch.get_metric_statistics` — last-5-minute window; ~5-min lag

Results are stored in `deque` objects per metric key, capped at `--history` points (~20 min of history at 15s intervals).

**2. Flask web server**  
- `GET /` — inline HTML+JS dashboard
- `GET /api/data` — full deque history as JSON; browser polls this every `--interval` seconds

**3. Browser / Chart.js**  
Replaces chart datasets on each poll and calls `chart.update("none")`. Six charts:

| Chart | Data | Notes |
|-------|------|-------|
| EC2 CPU % | CloudWatch | One line per instance; 5-min lag |
| SQS Queue Depth | SQS attrs | Visible messages per queue; real-time |
| RDS CPU + Write IOPS | CloudWatch | Dual Y-axis |
| ALB Response Time | CloudWatch | ms per poll window |
| Server Throughput | `/server-stats` | recv/s and bcast/s per server; live |
| Server Connections | `/server-stats` | Active WebSocket connections per server + cumulative error counts |

## What to watch during a test

| Metric | Chart | What it tells you |
|--------|-------|-------------------|
| `messagesReceivedPerSec` | Server Throughput | Incoming message rate per server |
| `messagesBroadcastPerSec` | Server Throughput | Outgoing fan-out rate; gap vs recv/s means drain lag |
| `activeConnections` | Server Connections | WebSocket clients connected to each server |
| SQS broadcast queue depth | SQS | Should stay near zero; rising means servers can't keep up with fan-out |
| SQS consumer queue depth | SQS | Consumer lag proxy — backlog of messages waiting to be persisted |
| RDS Write IOPS | RDS | Climbs with consumer batch-insert rate; plateau = DB bottleneck |
| EC2 CPU (servers) | EC2 | ~85%+ means servers are saturated |
| ALB response time | ALB | End-to-end latency seen by load balancer; spikes = server backpressure |
| SNS/SQS/broadcast errors | Server Connections | Non-zero = dropped messages; check server logs |

## CLI monitor sections

`monitor.py` prints the same data as a terminal snapshot:

```
▸ EC2 Instances      CPU + network (CloudWatch, 5-min lag)
▸ SQS Queues         Visible / in-flight / delayed counts
▸ RDS                CPU, connections, IOPS, free storage
▸ Server Stats       Live per-server: recv/s, bcast/s, connections, errors
▸ ALB                Healthy targets, response time, request count, 5xx count
```

## CLI flags

**`monitor.py`**

| Flag | Default | Description |
|------|---------|-------------|
| `--watch N` | one-shot | Refresh every N seconds (Ctrl-C to stop) |

**`monitor_server.py`**

| Flag | Default | Description |
|------|---------|-------------|
| `--interval` | 15 | Seconds between polls |
| `--history` | 80 | Data points per metric (~20 min at 15s) |
| `--port` | 5050 | HTTP port for the dashboard |

## Dependencies

```bash
pip install flask boto3
```

AWS credentials must be configured (`aws configure` or environment variables) with read access to EC2, SQS, RDS, ELBv2, and CloudWatch.
