# Progressive Load Tests

Tests at increasing message volumes to observe how throughput and latency hold under sustained load. Each test uses ChatClient-v3 against ChatServer-v3 on `t3.small` instances behind an ALB, Consumer-v2 on `t3.small`, `db.t3.micro` RDS, us-west-2.

Consumer config: `BATCH_SIZE=500, FLUSH_INTERVAL_MS=500` (optimal from consumer tuning).  
Server config: `PUBLISHER_THREADS=5, LISTENER_THREADS=5` (optimal from worker tuning).

---

## Results

| Sessions | ~Messages | Config | Throughput (msg/s) | Wall-clock | p50 | p95 | p99 | Delivery |
|----------|-----------|--------|--------------------|------------|-----|-----|-----|----------|
| 15,000   | ~112k     | 2S+1C  | 4,615              | ~24s       | 25ms | —  | 35ms | 100%   |
| 30,000   | ~225k     | 2S+1C  | 4,472              | ~50s       | 25ms | 32ms | 38ms | 100% |
| 67,000   | ~503k     | 2S+1C  | 4,554              | 110.4s     | 25ms | 32ms | 41ms | 99.85% |
| 134,000  | ~1,006k   | 3S+1C  | 4,334              | 232.0s     | 26ms | 34ms | 41ms | 100%   |
| 1,734,000 | ~13M     | 2S+1C  | 4,079              | 3,186.7s (53.1 min) | 26ms | 40ms | 68ms | 98.95% |

---

## Raw Data

### 15,000 sessions — ~112k messages (2S+1C)

From worker tuning `pub5_lst5` run.

```
throughput : 4,615 msg/s
p50        : 25 ms
p99        : 35 ms
delivery   : 100%
```

### 30,000 sessions — ~225k messages (2S+1C)

From consumer tuning `b500_f500` run.

```
throughput : 4,472 msg/s
p50        : 25 ms
p95        : 32 ms
p99        : 38 ms
delivery   : 100%
```

### 67,000 sessions — ~503k messages (2S+1C)

```
wall-clock : 110,446 ms (110.4 s)
throughput : 4,554 msg/s
total      : 502,667 registered, 501,917 received
retries    : 0
p50        : 25 ms
p95        : 32 ms
p99        : 41 ms
delivery   : 99.85%
```

### 134,000 sessions — ~1,006k messages (3S+1C)

```
wall-clock : 232,015 ms (232.0 s)
throughput : 4,334 msg/s
total      : 1,005,503 registered, 1,005,503 received
retries    : 0
p50        : 26 ms
p95        : 34 ms
p99        : 41 ms
delivery   : 100%
```

_Results in `results_1m_3s1c.csv`_

### 1,734,000 sessions — ~13M messages (2S+1C) — endurance test

```
wall-clock : 3,186,716 ms (3,186.7 s / 53.1 min)
throughput : 4,079 msg/s
total      : 12,999,574 registered, 12,862,454 received
retries    : 0
p50        : 26 ms
p95        : 40 ms
p99        : 68 ms
delivery   : 98.95%
```

_Results in `results_endurance_2s1c.csv`_

---

## Observations

Throughput is remarkably stable across all load levels (4,334–4,615 msg/s) — the system is hitting the SNS publish pipeline ceiling, not a server CPU ceiling. Adding more sessions doesn't increase throughput because the bottleneck is the publisher thread pool, not connection count.

Latency is stable up to 1M messages: p50 holds at 25–27ms and p99 stays at 35–41ms. At 13M messages over 53 minutes, p99 rises to 68ms — the ALB periodically drops idle ChatListener connections and the reconnect windows cause some acks to be missed, pushing both p99 and delivery rate (98.95%) slightly lower than shorter runs.
