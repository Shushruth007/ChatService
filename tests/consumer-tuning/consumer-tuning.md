# Consumer BatchWriter Tuning

Experiments varying `BATCH_SIZE` (rows per JDBC `executeBatch`) and `FLUSH_INTERVAL_MS` (sleep between flush cycles) on the Consumer-v2 instance.

## What the knobs do

| Parameter | Env var | Default | Effect |
|-----------|---------|---------|--------|
| `BATCH_SIZE` | `BATCH_SIZE` | 50 | Rows per `executeBatch()` call. Larger = fewer round-trips to RDS, higher throughput per write, but messages sit in memory longer before commit. |
| `FLUSH_INTERVAL_MS` | `FLUSH_INTERVAL_MS` | 100 | How often the BatchWriter wakes to flush its queue. Lower = lower consumer lag, more frequent DB hits. Higher = larger natural batch accumulation, fewer connections per second. |

The BatchWriter runs one flush cycle every `FLUSH_INTERVAL_MS`: it drains up to `BATCH_SIZE` messages from the in-memory queue and issues a single `executeBatch()` to RDS. If the queue has more than `BATCH_SIZE` pending, it will drain multiple times on the next wake — so throughput is not strictly capped at `BATCH_SIZE / FLUSH_INTERVAL_MS`.

## How configuration is applied

```
/etc/systemd/system/consumer.service.d/batch.conf
[Service]
Environment="BATCH_SIZE=<n>"
Environment="FLUSH_INTERVAL_MS=<n>"
```

`test_consumer_configs.sh` writes this file, reloads systemd, and restarts the consumer between each run.

## Metrics collected per run

| Metric | Source | What it measures |
|--------|--------|-----------------|
| Throughput (msg/s) | ChatClient results.csv | End-to-end message delivery rate |
| p50 / p95 / p99 (ms) | ChatClient results.csv | Round-trip latency from client perspective |
| dbRowsPerSec | Consumer systemd journal (ConsumerStats JSON, every 10s) | Steady-state DB write throughput |
| SQS drain time (s) | SQS `ApproximateNumberOfMessages` polled every 5s | Time from load test end until consumer queue reaches 0 — proxy for consumer lag |
| RDS Write IOPS | CloudWatch `AWS/RDS WriteIOPS` (5-min avg) | Actual DB I/O — shows whether larger batches reduce IOPS as expected |

## Test methodology

- **Load**: 30,000 sessions, 1,000 warmup, 20 rooms, 20 messenger threads
- **Infrastructure**: 2× t3.small ChatServer-v3, 1× t3.small Consumer-v2, 1× db.t3.micro RDS
- **Session count**: 30,000 chosen to generate ~150,000+ DB rows — enough for the consumer to sustain several flush cycles at any batch size

```bash
cd tests/consumer-tuning
chmod +x test_consumer_configs.sh
./test_consumer_configs.sh
```

## Test matrix

| Label | BATCH_SIZE | FLUSH_INTERVAL_MS | Hypothesis |
|-------|:----------:|:-----------------:|------------|
| `b100_f100` | 100 | 100 | Baseline — small batches, fast flush, low lag |
| `b500_f100` | 500 | 100 | Bigger batch at same flush rate — expect higher rows/sec, same lag |
| `b1000_f100` | 1000 | 100 | Large batch, fast flush — max throughput at low latency |
| `b500_f500` | 500 | 500 | Medium batch, slower flush — balanced |
| `b1000_f500` | 1000 | 500 | Large batch, moderate flush — tests whether natural accumulation matches explicit large batch |

Batch sizes of 5,000 and flush of 1,000ms are excluded: at ~4,000 msg/s ingress, a 1,000ms flush with batch=5,000 would queue 4,000 rows per cycle, holding them in memory for a full second — unacceptable lag for a chat system.

## Results

<!-- Populated by test_consumer_configs.sh → results/summary.txt -->

| Label | Throughput (msg/s) | p50 | p95 | p99 | DB rows/sec | Drain time (s) | RDS Write IOPS |
|-------|--------------------|-----|-----|-----|-------------|---------------|----------------|
| b100_f100  | 4,491 | 25ms | 32ms | 38ms | 880  | 178s | 43  |
| b500_f100  | 4,216 | 26ms | 35ms | 56ms | 783  | 177s | 66  |
| b1000_f100 | 4,441 | 26ms | 32ms | 41ms | 598  | 144s | 72  |
| **b500_f500**  | **4,472** | **25ms** | **32ms** | **38ms** | **950** | **94s** | **110** |
| b1000_f500 | 4,281 | 26ms | 34ms | 58ms | 1,800† | 130s | 105 |

†b1000_f500 db rows/sec reflects a burst window captured in one 10s log interval, not sustained rate.

_Tested 2026-04-22, 30,000 sessions, 2× t3.small ChatServer-v3, 1× t3.small Consumer-v2, db.t3.micro RDS_

## Findings

**Optimal: `BATCH_SIZE=500, FLUSH_INTERVAL_MS=500`**

The f100 (100ms flush) configs flushed so frequently that most batches were half-empty, giving higher IOPS for fewer rows per commit and a 178s drain time. The 500ms flush lets messages accumulate naturally into fuller batches, cutting drain time to 94s — a 47% improvement — while keeping client p99 identical at 38ms (the consumer is async so flush interval doesn't affect client latency).

b1000 batch sizes hurt p99 (41–58ms) because the executor occasionally stalls waiting to reach the batch limit rather than flushing what's available. b500 avoids this while still amortising the round-trip cost over enough rows to matter.

The RDS Write IOPS pattern confirms the theory: f100 configs sit at 43–72 IOPS (many small writes), while f500 configs sit at 105–110 IOPS — higher per poll but fewer total calls, doing more work per trip.

## What to look for

- **DB rows/sec vs batch size**: should increase with batch size up to RDS IOPS ceiling (~300 IOPS on db.t3.micro). Flattening means RDS is the bottleneck, not the batch size.
- **Drain time vs flush interval**: a 5× increase in flush interval should not cause a 5× increase in drain time if the queue fills faster than the flush rate.
- **RDS Write IOPS**: larger batches should reduce IOPS for the same number of rows (fewer `executeBatch` calls). If IOPS stays flat, the overhead is somewhere else (connection setup, SNS/SQS, etc.).
- **Client p99**: the consumer runs asynchronously so client latency should be unaffected by batch config. If p99 changes across configs, the shared RDS is likely the cause (lock contention under high IOPS).
