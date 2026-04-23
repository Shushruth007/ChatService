# Assignment 3 — Design Document
## ChatClient-v3, ChatServer-v3, Consumer-v2

---

## 1. Overview

This document describes the architecture for the third iteration of the distributed chat system. The primary goals are:

1. **Realistic client simulation** — replace bulk message generation with user-session-based behavior (JOIN → messages → LEAVE)
2. **Reduced broadcast latency** — server echoes directly to local sessions, eliminating SQS/SNS from the critical round-trip path
3. **Cleaner fan-out** — server owns SNS publish; Consumer only handles persistence
4. **Per-session reliability** — retry logic scoped to individual user sessions rather than a global manager

---

## 2. End-to-End Architecture

```
ChatClient-v3                    ChatServer-v3                    Consumer-v2
─────────────────                ─────────────────────            ─────────────
ChatListener (20 sessions)       WebSocket endpoint               SqsListener (25 threads)
  └─ ListenerHandler               │                                └─ BatchWriter
                                   ├─► broadcast() local sessions       └─► PostgreSQL
SessionPool (N sessions/room)      │   (direct, ~1ms)
  └─ SessionHandler                │
       └─ activeRetryManager       ├─► SNS publish (ChatMessageTopic.fifo)
                                   │     ├─► per-server BroadcastQueue (SQS)
UserPool (10,000 users)            │     └─► ConsumerMessageQueue (SQS)
UserSessionGenerator               │
UserSessionPool                  SqsListener (10 threads)
Messenger threads                  └─ reads BroadcastQueue
  └─ per-UserSession RetryManager       └─ skip if serverId == local
                                        └─ broadcast() to sessions
WarmupSink
LoadTestSink
```

### Message Round-Trip (v3)

```
Client sendText()
  → Server onMessage()
      → broadcast() local sessions immediately       (direct, ~1ms)
      → SNS publish async
          → BroadcastQueue → Server SqsListener → broadcast() remote sessions
          → ConsumerMessageQueue → Consumer → DB
  → ChatListener onMessage()
      → SessionHandler onMessage() → activeRetryManager.onAck()
```

---

## 3. ChatClient-v3

### 3.1 Phases

Three sequential stages:

| Stage | Description | Sink |
|---|---|---|
| **Setup** | ChatListener establishes 20 listening sessions, sends JOIN per room, waits for all 20 echoes | `SetupSink` (lightweight, 20 messages) |
| **Warm-up** | Smaller UserSession batch, full pipeline, wait for all messages acknowledged before proceeding | `WarmupSink` |
| **Load test** | Full UserSession load | `LoadTestSink` |

Main thread blocks on each phase completing before starting the next.

---

### 3.2 `MessageHandler` Interface

```java
public interface MessageHandler {
    void onMessage(String json);
}
```

Two implementations:

**`ListenerHandler`**
- Used by ChatListener's dedicated sessions
- Routes received JSON to `ChatMessageListener` per room
- Feeds `WarmupSink` / `LoadTestSink` with acknowledged message IDs

**`SessionHandler`**
- Used by SessionPool's sending sessions
- Holds a volatile reference to the current UserSession's `RetryManager`
- On `onMessage()`: forwards to `activeRetryManager.onAck(json)` if set
- Exposes `setActiveRetryManager(RetryManager)` — called by Messenger when a new UserSession begins

---

### 3.3 `ChatClientEndpoint`

Generic WebSocket endpoint that accepts a `MessageHandler` at construction time.

```java
public class ChatClientEndpoint {
    private final MessageHandler handler;

    public ChatClientEndpoint(MessageHandler handler) {
        this.handler = handler;
    }

    @OnMessage
    public void onMessage(String json, Session session) {
        handler.onMessage(json);
    }
    // onOpen, onClose, onError unchanged
}
```

---

### 3.4 `ChatListener`

Responsibilities:
- Creates one dedicated WebSocket session per room (20 total) using `ListenerHandler`
- On startup: sends a JOIN per room, blocks until all 20 echoes arrive in `SetupSink`
- After setup: passively receives all room broadcasts, routing them to `ChatMessageListener`
- `ChatMessageListener` feeds the active sink (`WarmupSink` or `LoadTestSink`)

The ChatListener sessions are never returned to a pool — they persist for the lifetime of the client.

---

### 3.5 `UserPool`

A thread-safe pool of 10,000 reusable `User` objects.

```
User { userId: String, username: String }
```

- Backed by a `LinkedBlockingQueue<User>`
- `acquire()` — blocking take
- `release(User)` — offer back

Users are pre-generated at startup with unique IDs (1–10,000) and alphanumeric usernames.

---

### 3.6 `SessionPool`

A pool of reusable WebSocket sessions, organised per room.

- `Map<Integer, LinkedBlockingQueue<Session>>` — one queue per room
- `N` sessions pre-established per room during startup (configurable, e.g. 5)
- Each session uses a `SessionHandler`
- `acquire(roomId)` — blocking take from the room's queue
- `release(roomId, session)` — offer back after 50ms fixed delay post-LEAVE

Sessions are pre-connected during the Setup phase, concurrently with ChatListener setup.

---

### 3.7 `UserSession`

Represents one complete simulated user interaction. Immutable after construction.

```
UserSession {
    User user
    int roomId
    Session session                         // borrowed from SessionPool
    List<ChatMessageMetadata> messages      // JOIN + N texts + LEAVE, in order
    RetryManager retryManager
}
```

- Messages are assigned unique `chatId`s at generation time
- All messages pre-registered into the active MessageSink before Messenger sends anything
- `RetryManager` is scoped to this UserSession only

---

### 3.8 `UserSessionGenerator`

Produces `UserSession` objects and puts them into `UserSessionPool`.

Per generated session:
1. `acquire()` a `User` from `UserPool`
2. Pick a `roomId` (random 1–20)
3. `acquire()` a `Session` from `SessionPool` for that room
4. Generate messages: 1 JOIN + random N TEXT (configurable range) + 1 LEAVE
5. Assign unique `chatId` to each message
6. Pre-register all messages into the active `MessageSink` (so it knows what to expect)
7. Construct `UserSession` with its own `RetryManager`
8. Put into `UserSessionPool`

Generation is intentionally ahead of sending — the pool acts as a buffer between generation and dispatch.

---

### 3.9 `UserSessionPool`

A bounded `LinkedBlockingQueue<UserSession>`.

- `Messenger` threads block on `take()` when empty
- `UserSessionGenerator` blocks on `put()` when full (backpressure)

---

### 3.10 `Messenger`

One thread per room (20 total). Each thread:

1. `take()` a `UserSession` from `UserSessionPool`
2. Call `sessionHandler.setActiveRetryManager(userSession.retryManager)` on the session's handler
3. Send messages in strict order: JOIN → TEXT × N → LEAVE
   - `session.getBasicRemote().sendText(gson.toJson(message))`
4. Block until `userSession.retryManager.awaitCompletion()` — all messages acked or retries exhausted
5. Sleep 50ms (drain window for LEAVE processing)
6. Release `session` back to `SessionPool` for that room
7. Release `user` back to `UserPool`
8. Repeat

The Messenger thread is fully occupied for the lifetime of one UserSession before moving to the next.

---

### 3.11 Per-UserSession `RetryManager`

Scoped to a single `UserSession`. Tracks ack state for that session's messages only.

**Configuration:**
- Retry delay: 5 seconds
- Max attempts: 3

**Lifecycle:**
- `onAck(String json)` — called by `SessionHandler` when an echo arrives; matches on `chatId`; marks message SUCCESS
- `awaitCompletion()` — blocks the Messenger thread until all messages are SUCCESS or all retries exhausted
- On timeout (5s elapsed since last send with pending messages): re-sends pending messages, increments attempt counter
- After 3 failed attempts on a message: marks FAILED, counts toward completion

**Completion condition:** `successCount + failedCount == totalMessages` for this UserSession

---

### 3.12 `WarmupSink` / `LoadTestSink`

Both implement a `MessageSink` interface:

```java
public interface MessageSink {
    void register(ChatMessageMetadata message);   // called by UserSessionGenerator
    void onReceived(long chatId);                 // called by ListenerHandler
    void awaitCompletion();                       // blocks until all registered messages resolved
}
```

- `WarmupSink`: Main thread calls `awaitCompletion()` after warm-up generation is done; blocks load test start until all warm-up messages acknowledged
- `LoadTestSink`: Collects stats for CSV export after load test completes

`SetupSink` is a lightweight variant tracking only the 20 ChatListener JOIN echoes during setup.

---

### 3.13 Class Diagram (ChatClient-v3)

```
Main
 ├─ ChatListener ──────────────── ListenerHandler ─── ChatMessageListener
 │    └─ SetupSink                                          └─ WarmupSink / LoadTestSink
 ├─ UserPool
 ├─ SessionPool ───────────────── SessionHandler
 │                                    └─ activeRetryManager (mutable ref)
 ├─ UserSessionGenerator
 │    └─ UserSessionPool
 │         └─ UserSession
 │               ├─ User
 │               ├─ Session
 │               ├─ List<ChatMessageMetadata>
 │               └─ RetryManager
 └─ Messenger threads (×20)
      └─ polls UserSessionPool
```

---

## 4. ChatServer-v3

### 4.1 Changes from v2

| Area | v2 | v3 |
|---|---|---|
| Broadcast path | SQS → Consumer → SNS → BroadcastQueue → Server | Direct local broadcast + async SNS |
| SNS publish | Consumer | Server |
| Consumer role | Persist + SNS publish | Persist only |
| Double delivery guard | None | Skip broadcast if `serverId` matches message's `serverId` |

---

### 4.2 Message Handling Flow

On `ChatRoomEndpoint.onMessage()`:

```
1. Validate message (userId, username, body)
2. chatRoom.handleMessage(chatMessage, session)
      a. broadcast() to all local sessions immediately   ← direct, synchronous
      b. publishToSns(chatMessage)                       ← async, fire-and-forget
```

Two operations are independent. Broadcast happens regardless of SNS success.

---

### 4.3 Direct Local Broadcast

`ChatRoom.broadcast()` sends to all sessions currently in `sessions` (CopyOnWriteArraySet) using the existing CompletableFuture pattern. No changes to broadcast logic.

---

### 4.4 SNS Publisher

Server now owns a single `SnsPublisher`:

- Publishes to `ChatMessageTopic.fifo`
- `messageGroupId = "room-{roomId}"`
- `messageDeduplicationId = UUID`
- Message body includes `serverId` field

SNS has two subscriptions:
1. **Per-server BroadcastQueue** (one SQS FIFO queue per server instance) — for cross-server fan-out
2. **ConsumerMessageQueue** (one SQS FIFO queue) — for Consumer persistence

Server does **one SNS write** per message. SNS handles fan-out.

---

### 4.5 Server `SqsListener` (BroadcastQueue)

Reads from this server instance's own BroadcastQueue. For each message:

```java
QueueMessage msg = deserialize(sqsMessage.body());
if (msg.getServerId().equals(SERVER_ID)) {
    // originated here — already broadcast directly, skip
    deleteBatch();
    return;
}
ChatRoom room = rooms.get(msg.getRoomId());
room.broadcast(gson.toJson(msg.toChatMessage()));
```

This prevents double delivery to local sessions. Remote-originated messages are broadcast normally.

---

### 4.6 Thread Pools (unchanged from v2)

| Pool | Threads | Purpose |
|---|---|---|
| `snsPublisherExecutor` | 10 | async SNS publishes |
| `listenerExecutor` | 10 | BroadcastQueue polling |
| `broadcastExecutor` | 100 | WebSocket sends |

---

## 5. Consumer-v2

### 5.1 Changes from v1

| Area | v1 | v2 |
|---|---|---|
| Input queue | `ChatMessageQueue.fifo` (direct) | `ConsumerMessageQueue` (SNS subscription) |
| SNS publish | Yes (Consumer → SNS) | Removed |
| SQS delete timing | Before DB write (data loss risk) | After DB write confirmed |

---

### 5.2 Architecture

Identical to Consumer-v1 minus the `SnsPublisher`. 

```
ConsumerMessageQueue (SQS, subscribed to ChatMessageTopic.fifo)
    └─ SqsListener (25 threads)
          └─ processorPool (100 threads)
                ├─ BatchWriter.enqueue()
                ├─ DB executeBatch()        ← wait for this
                └─ deleteMessage()          ← only after DB confirms
```

**Critical fix from v1:** `deleteMessage()` is called only after `executeBatch()` succeeds, not after enqueue. This closes the crash window where messages were deleted from SQS before being written to DB.

---

### 5.3 SNS → SQS Message Wrapping

SQS messages from an SNS subscription have a wrapper envelope:

```json
{
  "Type": "Notification",
  "Message": "{...actual QueueMessage json...}",
  "MessageId": "...",
  ...
}
```

Consumer's `SqsListener` must unwrap the SNS envelope before deserializing to `QueueMessage`. Add an `unwrapSnsEnvelope(String body)` helper.

---

## 6. Key Improvements Over v2

| Issue in v2 | Fix in v3 |
|---|---|
| 20-minute retry delay on send failure | Per-session RetryManager, 5s delay |
| Broadcast latency: SQS + Consumer + SNS + SQS in round-trip | Direct local broadcast, ~1ms |
| SqsPublisher batch drop on SqsException (no retry) | Still present — to be addressed in future |
| Consumer deletes from SQS before DB write | Fixed in Consumer-v2 |
| Unrealistic load (random messages, no user lifecycle) | Full JOIN → TEXT × N → LEAVE per user |
| Single global RetryManager bottleneck | Per-UserSession RetryManager |
| No warm-up phase | Explicit warm-up with blocking barrier |

---

## 7. Open Configuration Parameters

| Parameter | Suggested Value | Notes |
|---|---|---|
| Total users in UserPool | 10,000 | |
| Sessions per room in SessionPool | 5 | Tune based on concurrency target |
| Messenger threads | 20 | One per room |
| Texts per UserSession (range) | 1–10 | Random |
| Warm-up UserSession count | TBD | |
| Load test UserSession count | TBD | |
| Retry delay (per-session) | 5s | |
| Max retry attempts | 3 | |
| LEAVE drain delay | 50ms | |
| SNS publisher threads (server) | 10 | |
| Consumer SqsListener threads | 25 | |
| Consumer processor threads | 100 | |
| BatchWriter flush interval | 100ms | |
| BatchWriter batch size | 50 | |
