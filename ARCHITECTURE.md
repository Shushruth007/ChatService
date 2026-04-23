# CS6650 Distributed Chat System — Architecture

## Overview

A horizontally scalable WebSocket chat system deployed on AWS. Clients connect to one of 1–4 chat servers via an Application Load Balancer. Each server handles messages locally for co-located clients and fans out to remote clients via SNS/SQS. A separate consumer service asynchronously persists all messages to PostgreSQL.

**Stack:** Java 21, Tomcat 9, javax.websocket, AWS ALB + SNS FIFO + SQS FIFO + RDS PostgreSQL, Terraform.

**Repository:** https://github.com/Shushruth007/ChatService

---

## System Components

### ChatServer-v3

Each server instance runs inside Tomcat 9 on an EC2 `t3.small`. On a message:

1. **Local broadcast** — the message is placed on a per-room in-memory queue and drained by a dedicated drain thread (one per room, 20 total). Clients co-located on the same server receive the message in ~1ms.
2. **Async SNS publish** — concurrently, an `SnsPublisher` pulls from a bounded in-process queue (capacity 500k) and publishes to the SNS FIFO topic. A pool of publisher threads handles this (`PUBLISHER_THREADS`, default 5 after tuning). `messageGroupId = room-{roomId}` ensures per-room ordering.
3. **SQS fan-out** — each server runs `LISTENER_THREADS` (default 5 after tuning) threads long-polling its own dedicated SQS broadcast queue. On receiving a message, the server checks `serverId` — if it matches its own ID, it skips (already broadcast directly). Otherwise it broadcasts to its local sessions for that room.

**Deduplication** is handled at two layers: SNS content-based deduplication (UUID per message) and the `ON CONFLICT DO NOTHING` constraint on the `messages` table.

**Endpoints:**
- `WS /ChatServer-v3/chat/{roomId}` — WebSocket upgrade
- `GET /ChatServer-v3/health` — ALB health check, returns `{"status":"HEALTHY"}`
- `GET /ChatServer-v3/metrics` — server-side analytics queried from RDS (room messages, active users, most active users, messages per minute)
- `GET /ChatServer-v3/server-stats` — live per-server stats (connections, recv/s, bcast/s, error counts)

### Consumer-v2

A standalone Java process on a separate EC2 `t3.small`. Polls the shared `ConsumerQueue-v3.fifo` SQS queue and writes all messages to RDS.

- **SqsListener** — 25 polling threads, `waitTimeSeconds=20`, `visibilityTimeout=120s`, `Semaphore(MAX_IN_FLIGHT=100)`, 100-thread processor pool. Unwraps the SNS envelope (SNS wraps the JSON body in a notification object). Deletes from SQS only after the DB write is confirmed.
- **BatchWriter** — a single background thread flushes the in-memory queue every `FLUSH_INTERVAL_MS` (optimal: 500ms), committing up to `BATCH_SIZE` rows (optimal: 500) per `executeBatch()` call. Separate queues for `TEXT` messages (`messages` table) and `JOIN`/`LEAVE` events (`user_sessions` table). Wraps all DB writes in a **Resilience4j circuit breaker** (sliding window 6, 50% failure threshold, 30s open duration): when open, batches are routed to an in-memory overflow queue and drained back on recovery.

### ChatClient-v3 (Load Test)

A multithreaded load generator that simulates realistic chat behaviour across three sequential phases:

![ChatClient-v3 Architecture](chat-client-v3.png)

---

## AWS Architecture

![Chat Architecture](chat-architecture.png)

---

## Message Flow

![Queue Topology](queue-topology.png)

A single chat message takes the following path from send to delivery:

1. **Client → ALB → Server** — WebSocket frame arrives at the server the client is sticky-pinned to (ALB `lb_cookie` stickiness, 1hr).
2. **Local broadcast** — the server's per-room drain thread immediately writes the message to all WebSocket sessions in that room that are connected to the same server. Latency ~1ms.
3. **SNS publish (async)** — concurrently, the message is enqueued into the `SnsPublisher` in-process queue and published to `ChatMessageTopic-v3.fifo`. `messageGroupId = room-{roomId}` preserves per-room ordering. A UUID `messageDeduplicationId` prevents SNS from delivering duplicates within its 5-minute dedup window.
4. **SQS fan-out** — SNS delivers to three subscribers: one broadcast queue per server plus the consumer queue.
5. **Remote broadcast** — each server's SQS listener threads poll their queue. If `serverId` in the message matches the server's own ID the message is dropped (already delivered in step 2). Otherwise it is broadcast to the remote clients in that room.
6. **Persistence** — the consumer's `SqsListener` dequeues from `ConsumerQueue-v3.fifo`, unwraps the SNS envelope, and hands the message to `BatchWriter`. The batch writer flushes to RDS PostgreSQL every 500ms in batches of 500 rows using `executeBatch()`. The SQS message is deleted only after the DB write succeeds, guaranteeing at-least-once persistence.

---

## Database Design

Two tables in PostgreSQL 16 on RDS `db.t3.micro`:

**`messages`** — stores all chat messages.

| Column | Type | Notes |
|--------|------|-------|
| `chat_id` | BIGINT PK | Client-assigned unique ID; deduplication anchor |
| `room_id` | INT | Foreign key to rooms |
| `user_id` | VARCHAR | |
| `username` | VARCHAR | |
| `message` | TEXT | |
| `message_type` | VARCHAR | TEXT / JOIN / LEAVE |
| `server_id` | VARCHAR | Which server received the message |
| `client_ip` | VARCHAR | |
| `timestamp` | TIMESTAMP | |

`ON CONFLICT (chat_id) DO NOTHING` — idempotent writes; duplicates from retries or SQS at-least-once delivery are silently discarded.

**`user_sessions`** — tracks join/leave events.

| Column | Type | Notes |
|--------|------|-------|
| `id` | BIGSERIAL PK | |
| `user_id` | VARCHAR | |
| `username` | VARCHAR | |
| `room_id` | INT | |
| `server_id` | VARCHAR | |
| `client_ip` | VARCHAR | |
| `joined_at` | TIMESTAMP | |
| `left_at` | TIMESTAMP | Null while session active |
| `duration_secs` | INT | Computed on LEAVE |

`UNIQUE(user_id, room_id, joined_at)` — prevents duplicate session rows.

**Indexes:** `(room_id, timestamp)`, `(user_id, timestamp)`, `(timestamp)`, partial index on `user_sessions WHERE left_at IS NULL` for active session lookups.

---

## Infrastructure

All AWS resources are managed by Terraform in `cs6650assignment3Infra/`.

| Resource | Config |
|----------|--------|
| EC2 Chat Servers | 1–4× `t3.small`, Tomcat 9, Java 21, `Xmx1280m` |
| EC2 Consumer | 1–2× `t3.small`, Java 21 |
| ALB | HTTP :80 → :8080, `lb_cookie` stickiness 1hr, `idle_timeout=3600s` |
| SNS | FIFO, `fifo_throughput_scope=MessageGroup` |
| SQS Broadcast | 1 FIFO queue per server, `visibility=30s`, `dedup_scope=messageGroup`, `throughput=perMessageGroupId` |
| SQS Consumer | 1 FIFO queue shared, `visibility=120s` |
| RDS | PostgreSQL 16, `db.t3.micro`, SSL, Terraform-managed password |
| S3 | `cs6650-war-files` — WAR and JAR artifacts |

Deployment uses `deploy.sh`: Maven builds the WAR/JAR, uploads to S3, then SSHs to each instance to pull the artifact and restart the service.

![Deployment and Monitoring](chat-deployment-monitoring.png)

---

## Monitoring

Two monitoring tools run locally and poll AWS:

**`monitoring/monitor.py`** — CLI snapshot or `--watch N` continuous mode. Displays EC2 CPU (CloudWatch, 5-min lag), SQS queue depths (real-time), RDS metrics, per-server live stats from `/server-stats`, and ALB response time.

**`monitoring/monitor_server.py`** — Flask web dashboard on `:5050`. A background thread polls every 15s and stores results in deques. Chart.js renders six live time-series charts:

| Chart | Source | Lag |
|-------|--------|-----|
| EC2 CPU % | CloudWatch | ~5 min |
| SQS Queue Depth | SQS attributes | Real-time |
| RDS CPU + Write IOPS | CloudWatch | ~5 min |
| ALB Response Time | CloudWatch | ~5 min |
| Server Throughput (recv/s, bcast/s) | `/server-stats` | Real-time |
| Server Connections + Errors | `/server-stats` | Real-time |

---

## Performance Results

All tests run on 2× `t3.small` ChatServer-v3, 1× `t3.small` Consumer-v2, `db.t3.micro` RDS, us-west-2.

### Full load test (67,000 sessions)

| Metric | Value |
|--------|-------|
| Throughput | 4,305 msg/s |
| Wall-clock | 116.7s |
| p50 | 26ms |
| p95 | 34ms |
| p99 | 51ms |
| Delivery | 100% (0 retries) |

### Horizontal scaling (500,000 sessions)

| Config | Throughput | p50 | p95 | p99 | Delivery |
|--------|-----------|-----|-----|-----|----------|
| 1S + 1C | 4,261 msg/s | 27ms | 35ms | 50ms | 100% |
| 2S + 1C | 4,554 msg/s | 25ms | 32ms | 41ms | 99.85% |
| 2S + 2C | 4,109 msg/s | 26ms | 37ms | 113ms | 98.83% |

### Server worker thread tuning (15,000 sessions per config)

Tested `PUBLISHER_THREADS` × `LISTENER_THREADS` on `t3.small` (2 vCPUs). Fewer threads won — context-switch overhead on 2 vCPUs outweighs any parallelism gain for I/O-bound SNS/SQS calls.

| Config | Throughput | p50 | p99 |
|--------|-----------|-----|-----|
| **5 / 5 (optimal)** | **4,615 msg/s** | **25ms** | **35ms** |
| 10 / 10 (default) | 4,280 msg/s | 27ms | 41ms |
| 20 / 20 | 4,054 msg/s | 27ms | 77ms |

### Progressive load (15,000 – 1,734,000 sessions)

Server config: `PUBLISHER_THREADS=5, LISTENER_THREADS=5`. Consumer config: `BATCH_SIZE=500, FLUSH_INTERVAL_MS=500`.

| Sessions | ~Messages | Config | Throughput | Wall-clock | p50 | p95 | p99 | Delivery |
|----------|-----------|--------|-----------|------------|-----|-----|-----|----------|
| 15,000 | ~112k | 2S+1C | 4,615 msg/s | ~24s | 25ms | — | 35ms | 100% |
| 30,000 | ~225k | 2S+1C | 4,472 msg/s | ~50s | 25ms | 32ms | 38ms | 100% |
| 67,000 | ~503k | 2S+1C | 4,554 msg/s | 110.4s | 25ms | 32ms | 41ms | 99.85% |
| 134,000 | ~1M | 3S+1C | 4,334 msg/s | 232.0s | 26ms | 34ms | 41ms | 100% |
| 1,734,000 | ~13M | 2S+1C | 4,079 msg/s | 3,186.7s (53.1 min) | 26ms | 40ms | 68ms | 98.95% |

Throughput is stable across all load levels (4,079–4,615 msg/s) — the bottleneck is the SNS publish pipeline, not connection count. Latency holds through 1M messages; p99 rises to 68ms at 13M as the ALB periodically drops idle ChatListener connections during the 53-minute run.

### Consumer BatchWriter tuning (30,000 sessions per config)

Tested `BATCH_SIZE` × `FLUSH_INTERVAL_MS`. A 500ms flush lets messages accumulate into fuller batches, cutting SQS drain time by 47% vs the 100ms baseline with no impact on client latency (consumer is async).

| Config | Throughput | p99 | DB rows/sec | Drain time | RDS Write IOPS |
|--------|-----------|-----|-------------|------------|----------------|
| 100 rows / 100ms | 4,491 msg/s | 38ms | 880 | 178s | 43 |
| **500 rows / 500ms (optimal)** | **4,472 msg/s** | **38ms** | **950** | **94s** | **110** |
| 1000 rows / 100ms | 4,441 msg/s | 41ms | 598 | 144s | 72 |
| 1000 rows / 500ms | 4,281 msg/s | 58ms | 1,800† | 130s | 105 |
