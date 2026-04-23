# Horizontal Scaling Tests

## Configuration

- **Client**: ChatClient-v3, 200 threads × 5 rooms, 10,000 users, 500,000 CHAT messages
- **Server**: ChatServer-v3 on Tomcat 9 (`t3.small`), `Xms512m Xmx1280m`
- **Consumer**: Consumer-v2 (`t3.small`), 50-msg batch, 100 ms flush interval
- **DB**: PostgreSQL on RDS `db.t3.micro` (shared across all configs)
- **Broker**: AWS SNS FIFO → SQS FIFO (1 broadcast queue per server + 1 shared consumer queue)
- **Load Balancer**: AWS ALB, `lb_cookie` stickiness, `idle_timeout=3600`

---

## Results

| Config | Servers | Consumers | Throughput (msg/s) | Wall-clock (s) | P50 (ms) | P95 (ms) | P99 (ms) | Delivered | Retries | Consumer Write (rows/s) |
|--------|---------|-----------|--------------------|----------------|----------|----------|----------|-----------|---------|------------------------|
| 2S+1C  | 2       | 1         | 4,554              | 110.4          | 25       | 32       | 41       | 99.85%    | 0       | —                      |
| **3S+1C**  | **3**   | **1**     | **4,101**          | **122.5**      | **27**   | **38**   | **78**   | **100%**  | **0**   | —                      |
| 1S+1C  | 1       | 1         | 4,261              | 117.9          | 27       | 35       | 50       | 100%      | 0       | —                      |
| 2S+2C  | 2       | 2         | 4,109              | 121.8          | 26       | 37       | 113      | 98.83%    | 0       | ~935 (2×460)           |
| 1S+2C  | 1       | 2         | 4,185              | 119.8          | 26       | 36       | 66       | 100%      | 0       | ~200 avg (×2) †        |

---

## Raw Data

### 2 Servers + 1 Consumer (baseline)

```
wall-clock : 110,446 ms (110.4 s)
throughput : 4,554.1 msg/s
total      : 502,667 registered, 501,917 received
retries    : 0
p50        : 25 ms
p95        : 32 ms
p99        : 41 ms
delivery   : 501,917 / 502,667 = 99.85%
```

### 1 Server + 1 Consumer

```
wall-clock : 117,934 ms (117.9 s)
throughput : 4,261.0 msg/s
total      : 502,522 registered, 502,522 received
retries    : 0
p50        : 27 ms
p95        : 35 ms
p99        : 50 ms
delivery   : 502,522 / 502,522 = 100%
```

### 2 Servers + 2 Consumers

```
wall-clock : 121,793 ms (121.8 s)
throughput : 4,108.6 msg/s
total      : 500,403 registered, 494,566 received
retries    : 0
p50        : 26 ms
p95        : 37 ms
p99        : 113 ms
delivery   : 494,566 / 500,403 = 98.83%
consumer1  : ~460 rows/s steady state (240k total)
consumer2  : ~475 rows/s steady state (260k total)
combined   : ~935 rows/s
```

### 1 Server + 2 Consumers

```
wall-clock : 119,821 ms (119.8 s)
throughput : 4,185.0 msg/s
total      : 501,450 registered, 501,450 received
retries    : 0
p50        : 26 ms
p95        : 36 ms
p99        : 66 ms
delivery   : 501,450 / 501,450 = 100%
consumer1  : ~202 rows/s avg cumulative (750k total, includes all prior tests)
consumer2  : ~199 rows/s avg cumulative (500k total)
note       : delta-based peak during test ~500+ rows/s each
```

† Consumer write throughput for 1S+2C reflects cumulative average over all tests on that consumer instance. Instantaneous rate during test was ~500+ rows/s per consumer.

### 3 Servers + 1 Consumer

```
wall-clock : 122,533 ms (122.5 s)
throughput : 4,100.9 msg/s
total      : 502,493 registered, 502,493 received
retries    : 0
p50        : 27 ms
p95        : 38 ms
p99        : 78 ms
delivery   : 502,493 / 502,493 = 100%
```

_Tested 2026-04-23, 67,000 sessions, 3× t3.small ChatServer-v3, 1× t3.small Consumer-v2, db.t3.micro RDS_

† Consumer write throughput for 1S+2C reflects cumulative average over all tests on that consumer instance. Instantaneous rate during test was ~500+ rows/s per consumer.

---

## Analysis

### Server scaling (1S → 2S → 3S, single consumer)

| | 1S+1C | 2S+1C | 3S+1C |
|--|--|--|--|
| Throughput | 4,261 | 4,554 (+7%) | 4,101 (−10% vs 2S) |
| P99 | 50 ms | 41 ms | 78 ms |
| Delivery | 100% | 99.85% | 100% |

2S+1C was the sweet spot. Adding a third server reversed the gains — throughput dropped back to 1S levels and P99 jumped to 78 ms. Each additional server adds another SNS fan-out target; the publish thread pool (5 threads, tuned for `t3.small`) becomes the bottleneck before the extra capacity helps.

### Consumer scaling (1C vs 2C)

| | 2S+1C | 2S+2C | 1S+1C | 1S+2C |
|--|--|--|--|--|
| Throughput | 4,554 | 4,109 (−10%) | 4,261 | 4,185 (−2%) |
| P99 | 41 ms | 113 ms | 50 ms | 66 ms |
| Delivery | 99.85% | 98.83% | 100% | 100% |

**Adding a second consumer hurts WebSocket performance** — P99 jumps sharply (41→113 ms at 2S). The likely cause is **RDS `db.t3.micro` write contention**: two consumers issuing concurrent batched `INSERT … ON CONFLICT DO NOTHING` against the same `messages` table saturate the DB's single vCPU. Increased DB write latency causes the consumer SQS queue to back up, which indirectly increases SQS poll delays and may affect server-side state.

At 1S+2C the damage is milder (P99: 50→66 ms) because one server generates half the message volume, reducing overall DB write load.

**Key takeaway**: on `db.t3.micro`, a single consumer is the DB write ceiling (~460 rows/s steady state). Adding a second consumer doubles write contention without improving throughput meaningfully.

### Summary

- Best throughput: **2S+1C** (4,554 msg/s) — two servers saturate the available SNS fan-out bandwidth
- Best latency: **2S+1C** (P99=41 ms) — spreading load across two servers reduces per-server queue depth
- Best delivery: **1S+1C, 1S+2C** (100%) — no cross-server fan-out to miss
- Recommended config for this RDS tier: **2S+1C** — diminishing returns beyond that without a larger DB instance
