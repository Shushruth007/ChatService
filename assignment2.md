# Assignment 2 — Design Document
## ChatServer-v2, ChatClient2, Consumer, Terraform

---

## 1. Overview

This document describes the architecture for the second iteration of the distributed chat system. The primary goals are:

1. **Broadcast to all room members** — move beyond echo-only; every message is delivered to all connected clients in the room
2. **Horizontal scaling** — two chat servers behind an ALB, fan-out coordinated through AWS SNS/SQS
3. **Async persistence** — a dedicated Consumer service persists all messages to PostgreSQL via a batch writer
4. **Infrastructure as code** — all AWS resources managed by Terraform

The key architectural constraint is that broadcast goes through the Consumer: the server publishes to SQS, the Consumer reads, publishes to SNS, and SNS fans out to per-server broadcast queues. This makes the Consumer a mandatory intermediary on the critical broadcast path.

---

## 2. End-to-End Architecture

```
ChatClient2                      ChatServer-v2                    Consumer
─────────────────────────────    ─────────────────────────────    ─────────────────────────
MessageGenerator                 ChatRoomEndpoint (/chat/{id})    SqsListener (25 threads)
  └─ 20 × MessageQueue             └─ ChatRoomService               └─ processorPool (100)
       (cap 100, per room)              └─ ChatRoom                       ├─ SnsPublisher
            └─ 20 × Messenger                └─ SqsPublisher                   └─ ChatMessageTopic.fifo
                 └─ SessionManager                 └─ ChatMessageQueue.fifo          ├─► ChatBroadcastQueue.fifo
SentMessageSink                                                                      └─► ChatBroadcastQueue2.fifo
  └─ RetryManager                                                        └─ BatchWriter
       (20min decaying backoff)                                                └─► PostgreSQL
StatAggregator → results.csv
```

### Message Round-Trip (v2)

```
Client sendText()
  → Server onMessage()
      → validate (userId, username, body)
      → ChatRoom.handleMessage() (JOIN/LEAVE bookkeeping)
      → SqsPublisher.sendMessage() → in-process queue → ChatMessageQueue.fifo (batches of 10)
  → Consumer SqsListener
      → SnsPublisher.publish() → ChatMessageTopic.fifo
          → ChatBroadcastQueue.fifo  → Server1 SqsListener → broadcast() local sessions
          → ChatBroadcastQueue2.fifo → Server2 SqsListener → broadcast() local sessions
      → BatchWriter.enqueue() → PostgreSQL (every 100ms, up to 50 rows)
      → deleteMessage()
  → ChatClientEndpoint onMessage()
      → SentMessageSink.messageReceived() → PENDING → SUCCESS
```

---

## 3. ChatServer-v2

### 3.1 Overview

Two Tomcat instances behind an ALB. Each server receives messages from clients, validates them, and enqueues to SQS. Broadcast back to clients comes from the Consumer via SNS→SQS, not directly from the server.

### 3.2 WebSocket Endpoint

`ChatRoomEndpoint` — registered at `/chat/{roomId}`.

- `onOpen(session, roomId)` — registers session globally and to room's session set
- `onMessage(message, session, roomId)` — delegates to `ChatRoomService.handleMessage()`
- `onClose(session, roomId)` — removes session from global set and room
- `onError` — logs error

Health check endpoint: `GET /health` — returns `{"status":"HEALTHY"}`.

### 3.3 `ChatRoomService`

Singleton. Manages 20 rooms (IDs 1–20). Initialised at webapp deploy via `AppLifecycleListener`.

**Thread pools:**

| Pool | Size | Purpose |
|---|---|---|
| `publisherExecutor` | 10 | Runs `SqsPublisher` runnable threads |
| `listenerExecutor` | 10 | Runs `SqsListener` runnable threads |
| `broadcastExecutor` | 100 | Async WebSocket sends via CompletableFuture |

**Validation (identical to v1):**

| Field | Rule |
|---|---|
| `userId` | Numeric, 1–10,000 |
| `username` | 4–20 alphanumeric characters |
| `message` body | Non-empty, < 500 characters |

On validation failure the message is silently dropped. On success: `ChatRoom.handleMessage()` is called, which updates JOIN/LEAVE state and calls `SqsPublisher.sendMessage()`.

### 3.4 `SqsPublisher`

Shared across all rooms. Runs as 10 parallel threads.

| Setting | Value |
|---|---|
| Queue | `ChatMessageQueue.fifo` (us-east-1) |
| `messageGroupId` | `chatRoom{roomId}MessageGroup.fifo` |
| `messageDeduplicationId` | UUID per message |
| In-process buffer | `LinkedBlockingQueue` cap 500,000 |
| Batch size | 10 (SQS `sendMessageBatch`) |

The in-process queue decouples Tomcat I/O threads from the SQS round-trip. Each publisher thread blocks on `take()`, then drains up to 9 more messages, then issues a single `sendMessageBatch`. On `SqsException` the batch is **dropped** — no retry in v2 (known limitation, fixed in v3 via a different publish path).

### 3.5 Server `SqsListener` (BroadcastQueue)

Each server polls its own dedicated SQS broadcast queue. Queue URL injected via `BROADCAST_QUEUE_URL` env var.

| Setting | Value |
|---|---|
| Long-poll wait | 20s |
| Max messages per poll | 10 |
| Visibility timeout | 120s |

For each polled batch:
1. Deserialize `QueueMessage` JSON
2. Route to the correct `ChatRoom` by `roomId`
3. `room.broadcast(json)` — sends to all open sessions in the room via `broadcastExecutor`
4. Batch delete processed messages from SQS

There is **no `serverId` check** in v2 — both servers receive every message from SNS and broadcast to their local sessions. Since broadcast goes through SNS, the originating server gets the message back too and re-broadcasts it to its sessions, resulting in duplicate delivery to clients on the sending server. This double-delivery issue is fixed in v3.

### 3.6 `ChatRoom`

Per-room state:

| Field | Type | Purpose |
|---|---|---|
| `sessions` | `CopyOnWriteArraySet<Session>` | Connected WebSocket sessions |
| `users` | `ConcurrentHashMap<String, ChatUser>` | Active users by userId |
| `activeUsers` | `AtomicInteger` | Count for metrics |

### 3.7 Deployment

Managed by Terraform in `cs6650assignment2Infra/`. Deployed via `deploy.sh`:
1. `mvn clean package` builds WARs
2. Upload to S3 (`cs6650-war-files`)
3. SSH to each EC2 instance, pull WAR, restart Tomcat

---

## 4. ChatClient2

### 4.1 Overview

A multi-threaded load generator with one thread per room. Unlike ChatClient1's single shared queue, ChatClient2 uses **per-room queues** to ensure messages are sent in room-order. Broadcast is received via the server's SNS fan-out path, so acknowledgements arrive asynchronously on the WebSocket connection.

### 4.2 Phases

| Phase | Messages | Behaviour |
|---|---|---|
| **Initial** | 32,000 | Warm-up — send and track |
| **Final** | 500,000 | Load test — send, track, retry, export CSV |

### 4.3 `MessageGenerator`

Single thread. Generates `ChatMessageMetadata` objects and distributes them across 20 per-room queues.

- Generates a mix: 90% TEXT, 5% JOIN, 5% LEAVE
- Random `roomId` (1–20), `userId` (1–10,000), `username = "user{id}"`
- Unique `chatId` per message (incrementing counter)
- Blocks on `put()` per room queue if that queue is full (backpressure per room)

### 4.4 Per-Room `MessageQueue` (×20)

`ArrayBlockingQueue<ChatMessageMetadata>` with capacity 100. One queue per room. Each `MessengerThread` consumes only its assigned room's queue, preserving per-room ordering and isolating rooms from each other.

`inQueue` boolean on each `ChatMessageMetadata` prevents the same message from being queued twice (set to `true` on enqueue, cleared on dequeue). Used by `RetryManager` to guard concurrent re-queuing.

### 4.5 `Messenger` (×20, one per room)

Each thread loops:
1. `take()` from its room's `MessageQueue` (blocking)
2. Check for poison pill — if received, exit
3. Get WebSocket session for `roomId` from `SessionManager`
4. Send via `session.getBasicRemote().sendText(json)`
5. Register in `SentMessageSink.messageSent(metadata)`
6. On `IOException`: call `sentMessageSink.retryNow(metadata)` to immediately requeue

### 4.6 `SessionManager`

Manages one WebSocket session per room (rooms 1–20). Handles reconnection on `onClose`/`onError` and maintains a `ChatMessageListener` per room to receive and route incoming messages.

### 4.7 `SentMessageSink`

Central state store for all in-flight messages across all rooms.

```
messages:           ConcurrentHashMap<Long, ChatMessageMetadata>
pendingMessages:    ConcurrentSet (derived from messages)
successCount:       AtomicInteger
failedCount:        AtomicInteger
completionSignaled: AtomicBoolean
roomQueues:         Map<Integer, MessageQueue>  (for re-queuing retries)
```

- `messageSent(metadata)` — adds to messages map, marks PENDING
- `messageReceived(json)` — parses `chatId`, moves PENDING → SUCCESS, increments `successCount`
- `retryNow(metadata)` — calls `retryManager.retryNow(metadata)` for immediate re-queue

### 4.8 `RetryManager`

`ScheduledExecutorService` with 1 thread. Runs every **60 seconds**. Implements **decaying backoff** — rather than exponential growth, delays shrink with each attempt so late retries are more aggressive.

**Decaying backoff:**

| Attempt | Delay |
|---|---|
| 1 | 1,200,000ms (20 min) |
| 2 | 600,000ms (10 min) |
| 3 | 300,000ms (5 min) |

Formula: `delay = initialRetryDelayMs / 2^(attempt-1)` where `initialRetryDelayMs = 1,200,000`

On each tick:
- Scan `pendingMessages`
- For each message where `now - lastSendTime >= delay(attempt)`:
  - If `attempt < maxAttempts (3)` and `!inQueue`: re-queue to room's `MessageQueue`, increment attempt counter
  - If `attempt >= maxAttempts`: move to FAILED, increment `failedCount`
- Check completion: if `successCount + failedCount >= totalMessages`, send poison pill to all room queues

`inQueue` prevents the same message from being queued concurrently from both `retryNow()` and the scheduled tick.

### 4.9 `ChatClientEndpoint`

WebSocket `@ClientEndpoint`. One instance per session.

- `onMessage(json, session)` — calls `sentMessageSink.messageReceived(json)` → `retryManager.checkCompletion()`
- `onClose` / `onError` — logs, signals `SessionManager` to reconnect

### 4.10 `StatAggregator`

After load test completion:
- Iterates `successfulMessages`
- Computes p50, p95, p99 latency from `sentTime` to `receivedTime`
- Writes `results.csv`

---

## 5. Consumer v1

### 5.1 Overview

A standalone Java process on its own EC2 instance. Reads from `ChatMessageQueue.fifo`, publishes to SNS for broadcast fan-out, and persists to PostgreSQL via a batch writer.

### 5.2 Architecture

```
ChatMessageQueue.fifo
    └─ SqsListener (25 threads)
          └─ processorPool (100 threads)
                ├─ SnsPublisher → ChatMessageTopic.fifo (fan-out to BroadcastQueues)
                ├─ BatchWriter.enqueue()  (TEXT → messageQueue, JOIN/LEAVE → sessionQueue)
                └─ deleteMessage()        ← called after enqueue, not after DB commit ⚠
```

### 5.3 `SqsListener`

25 polling threads sharing one `SqsClient`. A `Semaphore(MAX_IN_FLIGHT=100)` limits concurrent in-flight messages to prevent processorPool saturation.

| Setting | Value |
|---|---|
| Queue | `ChatMessageQueue.fifo` (us-east-1) |
| Long-poll wait | 20s |
| Max messages per poll | 10 |
| Visibility timeout | 120s |
| `MAX_IN_FLIGHT` | 100 |

Per polled message the semaphore is acquired before `processorPool.submit()`, then released in the `finally` block.

### 5.4 `SnsPublisher`

Synchronous publish per message (no batching).

| Setting | Value |
|---|---|
| Topic | `ChatMessageTopic.fifo` (us-east-1) |
| `messageGroupId` | `roomId` from `QueueMessage` |
| `messageDeduplicationId` | UUID per message |

Published to the same thread that received the SQS message (inside `processorPool`).

### 5.5 `BatchWriter`

Single background thread. Maintains two separate queues:

| Queue | Source | Destination |
|---|---|---|
| `messageQueue` | TEXT messages | `messages` table |
| `sessionQueue` | JOIN/LEAVE events | `user_sessions` table |

| Setting | Value |
|---|---|
| `BATCH_SIZE` | 50 rows per `executeBatch()` |
| `FLUSH_INTERVAL_MS` | 100ms |

Flushes both queues on every tick. A final flush runs on shutdown.

### 5.6 Known Bug: SQS Delete Timing

In Consumer v1, `deleteMessage()` is called after `batchWriter.enqueue()`, which is a non-blocking offer to an in-memory `LinkedBlockingQueue`. The actual DB write happens up to 100ms later (next BatchWriter tick). 

**Crash window:** if the Consumer process dies after `deleteMessage()` but before `BatchWriter.flush()`, those messages are permanently lost — they are gone from SQS but never reached the database. Fixed in Consumer-v2 by deleting from SQS only after `executeBatch()` confirms the write.

---

## 6. AWS Infrastructure (Terraform)

All resources in `cs6650assignment2Infra/`. Region: **us-east-1**.

| Resource | Config |
|---|---|
| EC2 Chat Servers | 2× fixed `t3.small`, Tomcat 9, Java 21 |
| EC2 Consumer | 1× `t3.small`, Java 21 |
| ALB | HTTP :80 → :8080, target group with both servers |
| SQS `ChatMessageQueue.fifo` | Server → Consumer ingress, `visibility=30s` |
| SQS `ChatBroadcastQueue.fifo` | SNS → Server1 broadcast |
| SQS `ChatBroadcastQueue2.fifo` | SNS → Server2 broadcast |
| SNS `ChatMessageTopic.fifo` | Subscriptions to both broadcast queues, `raw_message_delivery=true` |
| RDS | PostgreSQL, `db.t3.micro` |
| S3 | `cs6650-war-files` — WAR and JAR artifacts |

### Queue topology

```
Server1 ──► ChatMessageQueue.fifo ──► Consumer ──► ChatMessageTopic.fifo
Server2 ─┘                                               ├──► ChatBroadcastQueue.fifo  ──► Server1
                                                         └──► ChatBroadcastQueue2.fifo ──► Server2
```

Each server's `BROADCAST_QUEUE_URL` env var points to its own queue. `raw_message_delivery=true` on both SNS subscriptions means the SQS message body is the raw `QueueMessage` JSON, not wrapped in an SNS envelope (no unwrapping needed in v2's `SqsListener`).

---

## 7. Key Improvements Over v1 / Limitations

| Issue | Status in v2 |
|---|---|
| Echo-only, no broadcast | **Fixed** — full room broadcast via SNS fan-out |
| No persistence | **Fixed** — Consumer writes to PostgreSQL |
| No infrastructure as code | **Fixed** — Terraform manages all AWS resources |
| Double delivery to sending server | **Not fixed** — server receives its own messages back from BroadcastQueue |
| SQS delete before DB write | **Not fixed** — deleteMessage() called after enqueue, not after DB commit (fixed in Consumer-v2) |
| SqsPublisher batch drop on error | **Present** — SqsException drops the batch, no retry |
| Broadcast latency | **High** — round-trip goes through SQS → Consumer → SNS → SQS → Server → Client |
| Unrealistic load (random messages) | **Present** — no user lifecycle, same as v1 |
| 20-minute retry delay | **Present** — decaying from 20min is too long for a chat system |

---

## 8. Configuration

| Parameter | Value | Notes |
|---|---|---|
| Rooms | 20 (1–20) | |
| Messenger threads | 20 | One per room |
| Message queue capacity | 100 per room | Per-room backpressure |
| Initial phase messages | 32,000 | |
| Final phase messages | 500,000 | |
| Publisher threads (server) | 10 | |
| Listener threads (server) | 10 | |
| Broadcast threads (server) | 100 | |
| SQS publisher batch size | 10 | |
| SQS in-process buffer cap | 500,000 | |
| Consumer poll threads | 25 | |
| Consumer processor threads | 100 | |
| Consumer `MAX_IN_FLIGHT` | 100 | Semaphore |
| BatchWriter flush interval | 100ms | |
| BatchWriter batch size | 50 | |
| Retry initial delay | 20 min | |
| Retry max attempts | 3 | |
| Retry check interval | 60s | |
