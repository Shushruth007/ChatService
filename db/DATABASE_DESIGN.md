# Database Design Document
## CS6650 Assignment 3 — Distributed Chat System

---

## 1. Database Choice Justification

**PostgreSQL 16 on Amazon RDS (db.t3.micro)**

PostgreSQL was chosen over alternatives for the following reasons:

| Concern | Why PostgreSQL |
|---|---|
| Relational structure | Messages and sessions have clear relational shape — fixed columns, known query patterns, foreign-key-style joins between tables |
| ACID guarantees | Consumer deletes from SQS only after a confirmed DB write; PostgreSQL's write durability makes this safe |
| Idempotent writes | `ON CONFLICT DO NOTHING` and `UNIQUE` constraints provide at-least-once delivery protection without application-level dedup logic |
| Analytical queries | `DATE_TRUNC`, window aggregates, and `COUNT(DISTINCT ...)` are native and performant — no separate analytics store needed at this scale |
| Operational simplicity | RDS manages patching, backups, and failover; no operational overhead for a course project |

DynamoDB was considered but rejected: the access patterns (time-range scans per room, multi-column aggregates) are a poor fit for a key-value model and would require expensive full-table scans or complex GSI design. A document store adds no benefit over a well-indexed relational schema here.

---

## 2. Schema Design

### `messages`

Stores every chat message (JOIN, TEXT, LEAVE) delivered through the system.

```sql
CREATE TABLE messages (
    chat_id      BIGINT       PRIMARY KEY,   -- client-assigned, monotonic counter
    room_id      INT          NOT NULL,
    user_id      VARCHAR(64)  NOT NULL,
    username     VARCHAR(64)  NOT NULL,
    message      TEXT         NOT NULL,
    message_type VARCHAR(16)  NOT NULL,      -- JOIN | TEXT | LEAVE
    server_id    VARCHAR(64)  NOT NULL,      -- which server handled the message
    client_ip    VARCHAR(45)  NOT NULL,      -- supports IPv6
    timestamp    TIMESTAMP    NOT NULL
);
```

**Key design decisions:**
- `chat_id` is a `BIGINT` assigned by the client (monotonic `AtomicLong`). Using a client-generated key avoids a round-trip to the DB for ID generation and keeps inserts append-friendly.
- `ON CONFLICT (chat_id) DO NOTHING` on insert makes Consumer re-processing idempotent — SQS at-least-once delivery cannot cause duplicate rows.
- `message_type` uses `VARCHAR(16)` rather than a PostgreSQL `ENUM` to avoid DDL changes if a new type is added.

### `user_sessions`

Tracks each user's join/leave lifecycle per room.

```sql
CREATE TABLE user_sessions (
    id             BIGSERIAL    PRIMARY KEY,
    user_id        VARCHAR(64)  NOT NULL,
    username       VARCHAR(64)  NOT NULL,
    room_id        INT          NOT NULL,
    server_id      VARCHAR(64)  NOT NULL,
    client_ip      VARCHAR(45)  NOT NULL,
    joined_at      TIMESTAMP    NOT NULL,
    left_at        TIMESTAMP,               -- NULL while session is active
    duration_secs  INT,                     -- computed on LEAVE

    UNIQUE (user_id, room_id, joined_at)
);
```

**Key design decisions:**
- The `UNIQUE (user_id, room_id, joined_at)` constraint is the idempotency guard for JOIN events. SQS can redeliver a JOIN message; the constraint ensures only one row is ever created for that join event.
- `left_at` is nullable — a `NULL` value means the session is currently active, enabling a simple partial-index for active-user queries.
- `duration_secs` is denormalised (derivable from `left_at - joined_at`) but stored explicitly to avoid a computation on every read.
- LEAVE handling uses `UPDATE ... WHERE user_id = ? AND room_id = ? AND left_at IS NULL`, which is idempotent — a redelivered LEAVE finds no open session and updates zero rows.

---

## 3. Indexing Strategy

| Index | Table | Columns | Condition | Purpose |
|---|---|---|---|---|
| `idx_messages_room_ts` | messages | `(room_id, timestamp)` | — | Room message history, time-range queries |
| `idx_messages_user_ts` | messages | `(user_id, timestamp)` | — | Per-user message history |
| `idx_messages_ts` | messages | `(timestamp)` | — | Global time-window analytics (messages/min, active users) |
| `idx_sessions_room_active` | user_sessions | `(room_id)` | `WHERE left_at IS NULL` | Count/list active users in a room — partial index keeps it small |

**Rationale:** All four `MetricsRepository` query patterns are covered by a leading column in one of these indexes. The partial index on `user_sessions` is a meaningful optimisation: once a session closes, it is never included in active-user lookups, so the partial index contains only the small live subset at any moment.

The `UNIQUE (user_id, room_id, joined_at)` constraint on `user_sessions` implicitly creates a B-tree index on those three columns, which also supports the LEAVE `UPDATE` lookup.

---

## 4. Scaling Considerations

**Write path — Consumer is the sole writer.** All inserts flow through a single Consumer process (or two, if `consumer_count=2`) via `BatchWriter`, which accumulates rows for 100ms then executes a JDBC `executeBatch()` of up to 50 rows. This batching amortises per-statement overhead and keeps connection count low. With 25 SQS polling threads and a 100-thread processor pool, peak throughput is bounded by the `BatchWriter` flush rate, not connection count.

**Connection model — ThreadLocal per consumer thread.** `DbConnection` opens one JDBC connection per thread and reuses it for the lifetime of that thread. This avoids connection pool overhead for a fixed thread count, but means each Consumer instance holds up to 25 open connections. A second Consumer instance doubles that. `db.t3.micro` supports ~80 max connections comfortably.

**Read path — MetricsEndpoint is read-only and infrequent.** `MetricsDb` uses a single shared connection (lazy-initialised, synchronized). This is sufficient because metrics queries are run once post-load-test, not under concurrent load.

**Vertical scaling limit:** `db.t3.micro` (1 vCPU, 1GB RAM) is the Academy lab constraint. If write throughput saturates the instance, the first lever is increasing `BatchWriter` batch size and flush interval. Beyond that, upgrading to `db.t3.small` or `db.t3.medium` doubles CPU and memory without any schema changes.

**Horizontal scaling is not applicable** for the write path at this scale — a single RDS instance with batched writes handles the load comfortably. Read replicas could offload `MetricsEndpoint` queries if they grew expensive, but are unnecessary here.

---

## 5. Backup and Recovery

**Automated backups via RDS:** RDS is configured with default automated backups (7-day retention). Point-in-time recovery (PITR) is available within that window, with ~5-minute granularity.

**No final snapshot on destroy:** `skip_final_snapshot = true` is set in Terraform — this is appropriate for a course environment where destroying and recreating the stack is routine. In production this would be `false`.

**At-least-once delivery guarantee:** The Consumer's SQS delete ordering (`deleteMessage()` called only after `executeBatch()` succeeds) ensures that if the Consumer crashes mid-batch, the SQS messages remain visible after the `visibility_timeout` expires and will be reprocessed. Combined with `ON CONFLICT DO NOTHING` on `messages` and the `UNIQUE` constraint on `user_sessions`, reprocessing is safe and produces no duplicate rows.

**Schema recovery:** `schema.sql` is version-controlled and idempotent (`CREATE TABLE IF NOT EXISTS`, `CREATE INDEX IF NOT EXISTS`). Recreating the schema from scratch after a restore is a single `psql` command. No migration framework is used given the schema is stable.
