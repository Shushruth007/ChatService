# Worker Thread Tuning

Experiments varying `PUBLISHER_THREADS` (SNS publish workers) and `LISTENER_THREADS` (SQS broadcast consume workers) on each ChatServer-v3 instance.

## What the threads do

| Thread pool | Env var | Default | Role |
|------------|---------|---------|------|
| `publisherExecutor` | `PUBLISHER_THREADS` | 10 | Drains the in-process SNS queue — each thread calls `sns.publish()` in a loop. More threads = higher SNS throughput, but SNS itself throttles at ~3,000 msg/s per topic by default. |
| `listenerExecutor` | `LISTENER_THREADS` | 10 | Each thread is an independent `SqsListener` long-polling the broadcast SQS queue. More threads = faster fan-out to other servers' clients. |
| `room-N-drain` (per room) | — | 1 per room (20 total) | Single thread per room that serialises writes to all WebSocket sessions in that room. Not configurable without code change. |

The `t3.small` instance has 2 vCPUs. Both thread pools are I/O-bound (network calls to AWS), so useful counts far exceed vCPU count. The practical ceiling is API call latency and AWS throttle limits, not CPU.

## How configuration is applied

Env vars are injected via a systemd drop-in on each EC2 instance:

```
/etc/systemd/system/tomcat.service.d/workers.conf
[Service]
Environment="PUBLISHER_THREADS=<n>"
Environment="LISTENER_THREADS=<n>"
```

`test_worker_configs.sh` writes this file, reloads systemd, and restarts Tomcat automatically between runs.

## Test methodology

- **Load**: 15,000 sessions, 1,000 warmup sessions, 20 rooms, 5 sessions/room, 20 messenger threads
- **Infrastructure**: 2× t3.small ChatServer-v3, 1× t3.small Consumer-v2, 1× db.t3.micro RDS, FIFO SNS+SQS
- **Tool**: `test_worker_configs.sh` — cycles through the matrix below, restarts servers between configs, saves per-config CSV + summary

```bash
chmod +x test_worker_configs.sh
./test_worker_configs.sh
# results written to worker_results/
```

## Test matrix

| Label | PUBLISHER_THREADS | LISTENER_THREADS | Hypothesis |
|-------|:-----------------:|:----------------:|------------|
| `pub5_lst5` | 5 | 5 | Under-provisioned baseline — should show higher latency |
| `pub10_lst10` | 10 | 10 | Current default — reference point |
| `pub20_lst10` | 20 | 10 | More SNS workers; helps if SNS is the publish bottleneck |
| `pub10_lst20` | 10 | 20 | More SQS listeners; helps if cross-server fan-out is lagging |
| `pub20_lst20` | 20 | 20 | Fully scaled up; diminishing returns expected on t3.small |

## Results

<!-- Populated by test_worker_configs.sh → worker_results/summary.txt -->

| Label | Throughput (msg/s) | p50 (ms) | p95 (ms) | p99 (ms) | Retries |
|-------|--------------------|----------|----------|----------|---------|
| pub5_lst5   | **4,615** | **25** | **31** | **35** | 0 |
| pub10_lst10 | 4,280     | 27     | 35     | 41     | 0 |
| pub10_lst20 | 4,434     | 26     | 32     | 51     | 0 |
| pub20_lst10 | 4,142     | 27     | 36     | 65     | 0 |
| pub20_lst20 | 4,054     | 27     | 42     | 77     | 0 |

_Tested 2026-04-22, 15,000 sessions, 2× t3.small ChatServer-v3_

## Findings

Fewer threads won on `t3.small`. pub5/lst5 delivered the highest throughput (+14% over pub20/lst20) and best tail latency (p99 35ms vs 77ms).

**Why more threads hurt:**
- `t3.small` has 2 vCPUs. At pub20/lst20 there are 40 I/O threads competing with Tomcat's WebSocket threads, causing context-switch overhead that shows up as p99 degradation.
- AWS SDK keeps persistent HTTP/2 connections open per thread. More threads = more concurrent connections to SNS/SQS = higher per-instance resource pressure.
- These are I/O-bound threads but the per-call latency to SNS/SQS (~5–15ms) means a small pool saturates quickly anyway; piling on more threads doesn't reduce that latency.

**Recommendation:** keep 5/5 for the current t3.small setup. If moving to a larger instance (t3.medium+, 4+ vCPUs), re-test — the crossover point will shift up.

## What to watch in future tests

- **Throughput plateau**: if pub20 == pub10, SNS isn't the bottleneck — check SQS depth or RDS Write IOPS.
- **p99 spike with high thread count**: context-switch overhead on a 2-vCPU instance can hurt tail latency even if median improves.
- **SQS broadcast queue depth**: visible in the web monitor. A persistent backlog means `LISTENER_THREADS` is too low for the fan-out load.
- **SNS errors**: shown in `/server-stats`. If non-zero at low thread counts, SNS is being rate-limited.
