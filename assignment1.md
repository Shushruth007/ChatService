# Assignment 1 — Design Document
## ChatServer, ChatClient1

---

## 1. Overview

This document describes the architecture for the first iteration of the distributed chat system. The primary goals are:

1. **WebSocket server** — validate and echo chat messages back to the sender over a persistent WebSocket connection
2. **Multi-threaded client** — simulate realistic load with concurrent message sending and per-message retry tracking
3. **Self-deployed** — no infrastructure-as-code; server deployed manually on EC2, client runs locally

No external message broker or database is used. All state is in-memory on the server.

---

## 2. End-to-End Architecture

```
ChatClient1                          ChatServer
─────────────────────────────────    ─────────────────────────────
MessageGeneratorThread               ChatRoomEndpoint (WS /chat/{roomId})
  └─ MessageQueue (cap 100)            └─ ChatRoomService
       └─ 32 x MessengerThread              └─ ChatRoom (21 rooms, 0–20)
            └─ SessionManager                    └─ CopyOnWriteArraySet<Session>
                 └─ ChatClientEndpoint                └─ ConcurrentHashMap<String, ChatUser>
                      └─ SentMessageSink
                           └─ RetryManager (ScheduledExecutorService)
StatAggregator → results.csv
```

### Message Round-Trip (v1)

```
Client sendText()
  → Server onMessage()
      → validate (userId, username, body)
      → echo back to sender only (no broadcast)
  → ChatClientEndpoint onMessage()
      → SentMessageSink.messageReceived(chatId) → PENDING → SUCCESS
```

---

## 3. ChatServer

### 3.1 Overview

A pure WebSocket server running on Tomcat. On receiving a message the server validates it and echoes it back to the same session. There is no broadcast to other clients and no persistence.

### 3.2 WebSocket Endpoint

`ChatRoomEndpoint` — registered at `/chat/{roomId}`.

- `onOpen(session, roomId)` — adds session to the room's `CopyOnWriteArraySet<Session>`, increments `activeUsers`
- `onMessage(message, session, roomId)` — delegates to `ChatRoomService.handleMessage()`
- `onClose(session, roomId)` — removes session from set, decrements `activeUsers`
- `onError` — logs error

### 3.3 `ChatRoomService`

Singleton. Initialises 21 rooms (IDs 0–20) at startup.

**Validation (applied to every message):**

| Field | Rule |
|---|---|
| `userId` | Numeric, 1–10,000 |
| `username` | 4–20 alphanumeric characters |
| `message` body | Non-empty, < 500 characters |

On validation failure the message is logged and silently dropped.

On success:
1. Route by `messageType`:
   - `JOIN` — add user to room's `ConcurrentHashMap<String, ChatUser>`
   - `LEAVE` — remove user from map
   - `TEXT` — no state change
2. Echo the original JSON back to the sender via `session.getBasicRemote().sendText(json)`

### 3.4 `ChatRoom`

Per-room state:

| Field | Type | Purpose |
|---|---|---|
| `sessions` | `CopyOnWriteArraySet<Session>` | Connected WebSocket sessions |
| `users` | `ConcurrentHashMap<String, ChatUser>` | Active users (userId → ChatUser) |
| `activeUsers` | `AtomicInteger` | Count for metrics |

### 3.5 Thread Model

Tomcat manages one thread per WebSocket connection. No explicit thread pools are created by the application. All message handling is synchronous on the Tomcat I/O thread.

### 3.6 Deployment

Manually deployed — no Terraform. Steps:
1. Launch EC2 instance, install Java 21 and Tomcat 9
2. Build WAR: `mvn clean package`
3. Copy WAR to `/opt/tomcat/webapps/`
4. Start Tomcat

No environment variables required. No external dependencies.

---

## 4. ChatClient1

### 4.1 Overview

A multi-threaded load generator. One thread produces messages; 32 threads consume and send them. A separate scheduled thread retries unacknowledged messages using exponential backoff. A `SessionManager` detects stale WebSocket connections and reconnects.

### 4.2 Phases

| Phase | Messages | Behaviour |
|---|---|---|
| **Initial** | 32,000 | Warm-up — send and track |
| **Final** | 500,000 | Load test — send, track, retry, export CSV |

Main thread waits for all messages in the final phase to reach SUCCESS or FAILED before exiting.

---

### 4.3 `MessageGeneratorThread`

Generates `ChatMessageMetadata` objects and puts them into the shared `MessageQueue`.

- Generates a mix of message types: 90% TEXT, 5% JOIN, 5% LEAVE
- Random `roomId` (1–20), `userId` (1–10,000), `username = "user{id}"`
- Unique `chatId` per message (incrementing counter)
- Blocks on `put()` if the queue is full (backpressure)

---

### 4.4 `MessageQueue`

`ArrayBlockingQueue<ChatMessageMetadata>` with capacity 100. Shared across all 32 `MessengerThread`s.

---

### 4.5 `MessengerThread` (×32)

Each thread loops:
1. `take()` from `MessageQueue` (blocking)
2. Get WebSocket session for `roomId` from `SessionManager`
3. Send via `session.getAsyncRemote().sendText(json, callback)`
4. Call `sentMessageSink.messageSent(metadata)` to register in the pending map
5. On `IOException`: call `sentMessageSink.retryNow()` to requeue immediately

32 threads share one queue, creating contention that naturally limits burst rate.

---

### 4.6 `SessionManager`

Maintains one WebSocket session per room (rooms 1–20).

- `getSession(roomId)` — returns existing open session or creates a new one
- **Heartbeat scheduler** (every 30s): sends a WebSocket ping to all open sessions and records the pong timestamp
- **Stale checker** (every 60s): if no pong received for > 90s, closes and reconnects that session

Reconnection is transparent to the `MessengerThread`.

---

### 4.7 `SentMessageSink`

Central state store for all in-flight messages.

```
pendingMessages:    ConcurrentHashMap<Long, ChatMessageMetadata>
successfulMessages: ConcurrentHashMap<Long, ChatMessageMetadata>
failedMessages:     ConcurrentHashMap<Long, ChatMessageMetadata>
```

- `messageSent(metadata)` — moves to `pendingMessages`
- `messageReceived(json)` — parses `chatId`, moves from pending → successful
- `retryNow(metadata)` — requeues immediately to `MessageQueue`

---

### 4.8 `RetryManager`

`ScheduledExecutorService` with 1 thread. Runs every 500ms.

**Exponential backoff:**

| Attempt | Delay |
|---|---|
| 1 | 500ms |
| 2 | 1,000ms |
| 3 | 2,000ms |
| 4 | 4,000ms |
| 5 (max) | 5,000ms (capped) |

Formula: `delay = min(500 × 2^(attempt-1), 5000)`

On each tick:
- Scan `pendingMessages`
- For each message where `now - lastSendTime >= delay(attempt)`:
  - If `attempt < maxAttempts`: requeue to `MessageQueue`, increment attempt counter
  - If `attempt >= maxAttempts (5)`: move to `failedMessages`
- If `successful + failed >= total`: send poison pill to all `MessengerThread`s, signal completion

---

### 4.9 `ChatClientEndpoint`

WebSocket `@ClientEndpoint`. One instance per session.

- `onMessage(json, session)` — calls `sentMessageSink.messageReceived(json)`
- `onClose` / `onError` — logs, signals `SessionManager`

---

### 4.10 `StatAggregator`

After load test completion:
- Iterates `successfulMessages`
- Computes p50, p95, p99 latency from `sentTime` to `receivedTime`
- Writes `results.csv`

---

## 5. Configuration

| Parameter | Value | Notes |
|---|---|---|
| Rooms | 21 (0–20 server, 1–20 client) | |
| Messenger threads | 32 | Shared queue contention point |
| Message queue capacity | 100 | Backpressure on generator |
| Initial phase messages | 32,000 | |
| Final phase messages | 500,000 | |
| Retry initial delay | 500ms | |
| Retry max delay | 5,000ms | |
| Max retry attempts | 5 | |
| Retry check interval | 500ms | |
| Heartbeat interval | 30s | |
| Stale session threshold | 90s | |

---

## 6. Limitations

| Issue | Impact |
|---|---|
| Echo-only server | No broadcast to room members — not a real chat system |
| Shared `MessageQueue` | All 32 threads contend on one queue; head-of-line blocking |
| No external broker | No durability; message loss on server restart |
| No user lifecycle | Client sends random TEXT/JOIN/LEAVE without session structure |
| Manual deployment | No repeatable infrastructure; brittle |
