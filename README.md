# CS6650 Distributed Chat System

Horizontally scalable WebSocket chat system built across three assignments. Java 21, Tomcat 9, AWS (ALB, SNS FIFO, SQS FIFO, RDS PostgreSQL), Terraform.

---

## Table of Contents

### Documentation
- [ARCHITECTURE.md](ARCHITECTURE.md) — full system design: components, message flow, DB schema, infrastructure, performance results
- [architecture.txt](architecture.txt) — Mermaid diagrams (system overview, queue topology, deployment & monitoring)
- [assignment1.md](assignment1.md) — Assignment 1 design doc
- [assignment2.md](assignment2.md) — Assignment 2 design doc
- [assignment3.md](assignment3.md) — Assignment 3 design doc

### Server
| Version | Description |
|---------|-------------|
| [ChatServer](ChatServer/) | Assignment 1 — basic WebSocket server, no AWS |
| [ChatServer-v2](ChatServer-v2/) | Assignment 2 — SQS publish/subscribe fan-out |
| [ChatServer-v3](ChatServer-v3/) | Assignment 3 — SNS FIFO fan-out, metrics endpoint, per-server stats |

### Client (Load Generator)
| Version | Description |
|---------|-------------|
| [ChatClient](ChatClient/) | Assignment 1 — basic load generator |
| [ChatClient-v2](ChatClient-v2/) | Assignment 2 — per-room queues, decaying backoff retry |
| [ChatClient-v3](ChatClient-v3/) | Assignment 3 — three-phase load test (setup, warmup, load) |

### Consumer (Message Persistence)
| Version | Description |
|---------|-------------|
| [Consumer](Consumer/) | Assignment 2 — SQS → SNS → SQS fan-out, batch DB writer |
| [Consumer-v2](Consumer-v2/) | Assignment 3 — optimized batch writer, Resilience4j circuit breaker |

### Shared
- [chat-common](chat-common/) — shared model classes (`QueueMessage`, `ChatMessage`, `MessageType`)
- [db](db/) — PostgreSQL schema and database design notes

### Infrastructure
- [cs6650assignment2Infra](cs6650assignment2Infra/) — Terraform for Assignment 2 (EC2, ALB, SQS, RDS, S3)
- [cs6650assignment3Infra](cs6650assignment3Infra/) — Terraform for Assignment 3 (EC2, ALB, SNS, SQS, RDS, S3) + `deploy.sh`

### Monitoring
- [monitoring/monitor.py](monitoring/monitor.py) — CLI snapshot / `--watch` mode (EC2, SQS, RDS, ALB, server stats)
- [monitoring/monitor_server.py](monitoring/monitor_server.py) — Flask web dashboard on `:5050` with six live Chart.js time-series

### Test Results
- [tests/progressive-load](tests/progressive-load/) — throughput & latency across 15k–1.73M sessions
- [tests/horizontal-scaling](tests/horizontal-scaling/) — 1S vs 2S vs 3S comparison
- [tests/worker-tuning](tests/worker-tuning/) — `PUBLISHER_THREADS` × `LISTENER_THREADS` sweep
- [tests/consumer-tuning](tests/consumer-tuning/) — `BATCH_SIZE` × `FLUSH_INTERVAL_MS` sweep

### Load Test Reports (PDF)
- [loadtest.pdf](loadtest.pdf)
- [Endurance.pdf](Endurance.pdf)
- [Stress Test (3 Servers).pdf](<Stress Test (3 Servers).pdf>)
