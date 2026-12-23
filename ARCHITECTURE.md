# Tomato Live — architecture

## System overview

One Java 21 / Spring Boot service exposes JSON REST APIs, an OpenAPI UI and a same-origin HTML/CSS/JavaScript dashboard. PostgreSQL is the deployed database; H2 is the local development fallback. Dispatch runs asynchronously in a scheduled worker, not in the order-status HTTP request.

```mermaid
flowchart LR
    C[Customer / restaurant / rider / admin] -->|JWT REST| API[Spring Boot controllers]
    C -->|JWT SSE| T[Tracking gateway]
    API --> A[Auth and validation]
    API --> O[Order service]
    API --> R[Rider location service]
    API --> S[Grounded support service]
    P[Mock payment provider] -->|Signed raw webhook| PAY[Payment service]
    O -->|READY: enqueue in transaction| DB[(PostgreSQL)]
    R --> DB
    PAY --> DB
    A --> DB
    W[Scheduled dispatch worker] -->|Claim due jobs and assign offers| DB
    API -->|Rider accepts offer| D[Dispatch service]
    D --> DB
    T -->|Read snapshots and event log| DB
    S -->|Authorized order context and delay classification| DB
    S -.->|Optional tool selection only| L[External language model]
```

## Module boundaries

- `api`: controllers, request DTOs, consistent error format, OpenAPI contract.
- `auth`: signed JWT authentication, role and ownership enforcement, evaluation actor factory.
- `orders`: state machine, idempotent creation, transactionally enqueued dispatch jobs.
- `dispatch`: scheduled worker, location/capacity filtering, offer expiry, atomic acceptance and batching hints.
- `riders`: latest GPS position, geographic-cell indexes, presence and route suggestions.
- `payments`: HMAC-SHA256 raw-body verification, bounded timestamp window, amount matching and replay checks.
- `tracking`: status/location event persistence, authorized SSE, snapshot and estimated arrival.
- `support`: read-only tools `get_order_context` and `classify_delay`; optional language model routes intent, deterministic output uses verified order data.
- `db`: parameterized SQL via JDBC and relational transaction boundary.

## Relational data model

```mermaid
erDiagram
  ACTORS ||--o{ ORDERS : customer_or_restaurant
  ACTORS o|--o{ ORDERS : assigned_rider
  ACTORS ||--o| RIDER_LOCATIONS : latest_position
  ORDERS ||--o{ OFFERS : offered
  ACTORS ||--o{ OFFERS : receives
  ORDERS ||--o| DISPATCH_JOBS : queued
  ORDERS ||--o| PAYMENT_EVENTS : paid_by
  ORDERS ||--o{ ORDER_EVENTS : emits
```

| Table | Purpose and important constraints |
|---|---|
| actors | UUID, role, unique nullable username, password hash, capacity and base coordinates. |
| rider_locations | Primary key is rider_id, foreign key to actors. One latest GPS row; indexed (lat_cell, lng_cell, updated_at). |
| orders | UUID, customer/restaurant/rider references, state, payment state, total in integer minor currency units, pickup/dropoff, timestamps. Unique (customer_id, idempotency_key), stored request hash. |
| offers | Order/rider references, status, expiration; unique (order_id, active_slot) for active status; old offers retained and excluded as appropriate. |
| dispatch_jobs | One durable job per order, next due timestamp and attempts; due-time index. |
| dispatch_guard | Single row locked with SELECT FOR UPDATE for assignment/capacity-changing transactions. |
| payment_events | Unique external event ID and unique paid order, signed event amount. |
| order_events | Monotonic ID, order ID, event type and JSON payload; indexed by order and event ID, bounded retention. |

The complete schema is in `src/main/resources/schema.sql`.

## Important flows

### Order and paid state
1. Customer authenticates and posts an order with Idempotency-Key.
2. The database enforces one order per customer/key; a different request body with the same key is rejected.
3. A payment event must pass raw HMAC verification, time-window validation, event uniqueness and amount matching before PAID is committed.
4. The owning restaurant can move paid PLACED to ACCEPTED, then READY. READY and a dispatch job commit together.

```mermaid
stateDiagram-v2
    [*] --> PLACED
    PLACED --> ACCEPTED: payment is PAID
    ACCEPTED --> READY: enqueue dispatch
    READY --> PICKED_UP: assigned rider
    PICKED_UP --> DELIVERED: assigned rider
    PLACED --> CANCELLED
    ACCEPTED --> CANCELLED
    READY --> CANCELLED
```

Cancellation is checked against role, ownership and state in OrderService; no cancellation after pickup.

### Dispatch and expiry
1. Scheduled worker reads due jobs and searches fresh location cells inside the dispatch radius, calculating exact Haversine distance and remaining capacity.
2. A database guard row serializes short capacity-changing transactions across worker/API threads. Pending, unexpired offers count as reservations, alongside currently assigned READY/PICKED_UP orders.
3. A pending offer expires after 30 seconds. The worker marks it expired and tries the next eligible rider, with retries when none are available.
4. Acceptance independently checks expiry, ownership, freshness, capacity and state while holding the guard. It updates an order only if rider_id is still null and status READY; acceptance, assignment, events and job removal commit together.
5. Late acceptance is rejected with HTTP 409; a repeated successful accept is idempotent. Capacity is released on completion or eligible cancellation.

### Locations, ETA and support
Rider pings update a single latest-location row and its geographic cells. Silence for 60 seconds makes the rider offline. SSE emits an initial snapshot and persisted status/location updates for the authorized order. ETA is a distance/speed estimate and is null when a reliable rider estimate cannot be obtained. The coordinate plot is not a street map. Support reads the same authorized context and reports observable delay categories rather than inventing traffic or status.

## Deployment diagram

```mermaid
flowchart TB
    U[HTTPS client / evaluator] --> EDGE[Railway public domain]
    EDGE --> J[Docker container: Java 21 / Spring Boot]
    J -->|Private JDBC network| PG[(Railway Postgres + volume)]
    G[Public GitHub source] -->|Build and deploy| J
```

Railway injects database references, JWT secret, webhook secret and the evaluation flag. The required evaluator test secret is a public test fixture, not a production payment credential. For real use disable evaluation hooks, rotate secrets and use a trusted payment provider. A shared persistent JWT secret should be configured via service variables, never committed.

## Design trade-offs and limits

| Decision | Benefit | Limitation / next iteration |
|---|---|---|
| Single deployable with durable SQL queue | Easy deployment, order and job creation atomic, recovery after restart. | Worker polls; a broker/outbox can improve throughput and isolation. |
| Single transaction guard | Simple proof of capacity/order correctness even when concurrent requests arrive. | Global contention at higher volume; partition by city/zone, use ordered row locks, preserve transactional reservations. |
| Indexed geographic cells and Haversine | Fast bounded queries with no separate geo service; exact distance filter. | No road network/traffic awareness. Redis GEO or PostGIS and route/traffic data for multi-city scale. |
| Persisted tracking events + SSE | Simple authenticated real-time client, replayable event history. | High fanout needs pub/sub, backpressure and observability. |
| Mock checkout and deterministic support fallback | Repeatable evaluator workflow, grounded status even without model credentials. | No actual funds transfer; external model router requires OPENAI_API_KEY and separate verification. |
| Database-backed current state | Durable PostgreSQL deployment; H2 local convenience. | A hosted plan must support uptime and storage; production needs backup/recovery and trusted pricing. |
| Route batching hints and rate limits | Compatible multi-order route suggestions, token/IP request protection. | No surge-aware assignment; local token buckets are not distributed. |

## Verification

Local Maven integration suite: 10 passing tests. Earlier local PostgreSQL simulator: 300 orders and 100 riders, all delivered, zero duplicate assignments or capacity violations (accelerated simulator). Railways deployed Java/Postgres and the public browser smoke test completed paid order FF3E5A74 through delivery, verified live ETA/SSE and grounded support. No full load test was run against the deployed trial, and the optional external language model was not invoked using a real provider key. See TEST_RESULTS.md.
