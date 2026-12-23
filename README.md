# Tomato Live — Java Full Stack

Implementation of the Tomato Live backend engineering brief: paid food orders, asynchronous nearest-rider dispatch, 30-second offers, rider capacity protection, live location and ETA tracking, grounded support, and the exact automated evaluation hooks.

**All backend code is Java 21 + Spring Boot.** The optional black-box HTTP demo, mock payment sender, and load simulator are Python scripts; they are not part of the running Java backend. The downloadable project archive includes a packaged JAR; the public GitHub repository contains Maven source and excludes compiled artifacts and local database files. The bundled responsive HTML/CSS/JavaScript dashboard uses the same backend and is available at **http://localhost:8080/app**.

**Quick demo:** Stop the old server, extract this ZIP, double-click `start-demo.cmd` and open `http://localhost:8080/app`. Click Start demo. See the Browser dashboard section below for the full customer-to-rider workflow.

## 1. Run on Windows — simplest way

1. Install a Java **21** JDK (for example Eclipse Temurin or Microsoft Build of OpenJDK).
2. Extract the ZIP and open the **Tomato_Live_Fullstack** folder in VS Code. The current terminal directory should contain `pom.xml`, `mvnw.cmd`, `src`, and `dist`.
3. Open PowerShell and check Java:

```powershell
java -version
```

4. Set evaluation environment variables in the terminal:

```powershell
$env:JWT_SECRET = [guid]::NewGuid().ToString() + [guid]::NewGuid().ToString()
$env:WEBHOOK_SECRET = "whsec_aiopen_r2_test"
$env:ENABLE_EVAL = "true"
```

5. Start the ready-built Java application:

```powershell
java -jar dist/tomato-live-1.0.0.jar
```

Keep this terminal open. The backend defaults to port **8080** and creates a local H2 database in `data/tomato.mv.db`; no separate database setup is required. Retain the same JWT secret if you want previously issued tokens to remain valid across restarts.

Open:

- http://localhost:8080/docs — interactive Swagger / OpenAPI
- http://localhost:8080/health — health check
- http://localhost:8080/v3/api-docs — OpenAPI JSON

If port 8080 is occupied, set `$env:PORT="8081"` before launching. The demo scripts have a `--base-url` option.

### Build from source (Windows)

The Maven Wrapper downloads its pinned Maven version automatically; the first build needs an internet connection. Java 21 JDK must be installed.

```powershell
.\mvnw.cmd clean verify
.\mvnw.cmd spring-boot:run
```

Or run the newly built JAR:

```powershell
java -jar target/tomato-live-1.0.0.jar
```

In macOS/Linux, use `./mvnw clean verify`, and set variables using `export` rather than PowerShell syntax.

### PostgreSQL via Docker (optional for local development)

Docker Compose starts a PostgreSQL 17 database and the Spring Boot service, using a persistent named volume. Copy the example env file and replace its placeholder secret and demo DB password before running:

```powershell
Copy-Item .env.example .env
docker compose up --build
```

For an existing PostgreSQL database, set:

```powershell
$env:JDBC_URL = "jdbc:postgresql://localhost:5432/tomato"
$env:DB_USER = "tomato"
$env:DB_PASSWORD = "YOUR_DATABASE_PASSWORD"
```

The application initializes tables and indexes through `src/main/resources/schema.sql`, using compatible SQL for H2 and PostgreSQL. The DB user needs schema creation rights on first startup.

## 2. End-to-end demo and simulator

The optional client scripts need Python 3 and httpx:

```powershell
py -m pip install -r scripts/requirements.txt
```

With Java running in the first terminal, open another terminal and execute:

```powershell
py scripts/demo.py
```

It creates evaluator actors, places and pays an order, accepts/readies it, starts an authenticated SSE subscription, accepts a rider offer, marks pickup, moves GPS, checks grounded support, and delivers. It asserts that the live assignment, status, location events and decreasing ETA arrive.

Integration tests use Java/JUnit and real HTTP requests to an embedded Spring Boot server (no running server or Python required):

```powershell
.\mvnw.cmd test
```

Run the simulator against a **fresh evaluation database** so unrelated recently-online riders cannot receive offers. To use a fresh local file, stop the server, set the variable below in its terminal, and restart:

```powershell
$env:JDBC_URL = "jdbc:h2:file:./data/load;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=15000"
java -jar dist/tomato-live-1.0.0.jar
```

From another terminal:

```powershell
py scripts/simulator.py
py scripts/simulator.py --orders 300 --riders 100 --ramp-seconds 0 --timeout 120
```

Default script: 200 orders, 100 moving riders, capacity 2, 5-second pings, 20-second order ramp. The 300-order variant stresses concurrency. Each run requires a fresh database (use a different file name, e.g. load2). Delivery times are accelerated solely to test correctness and throughput; these are not actual food delivery durations.

Change any script to a deployment URL using `--base-url https://YOUR_PUBLIC_DOMAIN`.

## 3. Architecture and source structure

```text
Customer / Restaurant / Rider / Admin
                 |
           Spring Boot REST + JWT
                 |
    +------------+------------+-------------+
    |            |            |             |
 Orders       Locations    Payments      Support tools
    |            |            |             |
    +------------+------------+-------------+
                 |
       Spring JDBC + HikariCP pool
        PostgreSQL / H2 (local)
  orders | offers | geo cells | queue | events
                 |
   READY + dispatch_jobs in one SQL transaction
                 |
     @Scheduled dispatcher (independent worker)
                 |
       indexed nearest-eligible-rider search
                 |
       atomic offer acceptance and assignment
                 |
       SSE gateway -> rider location, status, ETA
```

```text
src/main/java/com/tomato/live/
  api/          REST endpoints, DTO validation, error handling
  auth/         JWT, Spring Security, actors, passwords
  config/       application and OpenAPI config
  db/           prepared SQL and transaction helpers
  dispatch/     durable worker, offer expiry/acceptance
  orders/       order creation, state machine, idempotency
  riders/       location index and shared-route planning
  payments/     signed webhook verification and replay protection
  tracking/     ETA, event storage and SSE gateway
  support/      read-only tool calls and delay classification
src/main/resources/schema.sql
src/main/resources/application.yml
src/test/java/.../BackendIntegrationTest.java
scripts/       evaluator-compatible mock provider and load harness
Dockerfile, compose.yaml, railway.toml, .github/workflows/test.yml
```

Design decision: a durable SQL queue and indexed geospatial grid are used instead of requiring RabbitMQ and Redis as separate services. PostgreSQL supplies the production transaction and persistence semantics; H2 is the self-contained local demo. This meets the brief's allowance for a single deployable with clear modules.

## 4. Authentication and API

Protected endpoints use `Authorization: Bearer <JWT>`. Click **Authorize** in Swagger and paste the token; switch between actors to test different roles. JWTs are HS256-signed with issuer/audience checks and 24-hour expiry. Admin-provisioned passwords are BCrypt-hashed. Eval actors return tokens directly and are only available with `ENABLE_EVAL=true`.

Roles:

| Operation | Customer | Restaurant | Rider | Admin |
|---|---|---|---|---|
| Create order | Own | No | No | No |
| Read order | Own | Own restaurant | Assigned | All |
| ACCEPTED / READY | No | Own restaurant | No | All |
| PICKED_UP / DELIVERED | No | No | Assigned | All, after assignment |
| Cancel before pickup | Own | Own restaurant | No | All |
| Location, offers, route | No | No | Self | No |
| SSE track | Own | No | No | All |
| Support | Own | No | No | All |
| Ops delays / account provisioning | No | No | No | All |

Error format (same shape across application, validation and security failures):

```json
{"error":{"code":"PAYMENT_REQUIRED","message":"Payment must succeed before acceptance"}}
```

409 indicates business conflict (invalid transition, expired offer, idempotency mismatch, replay). 401/403 indicates invalid authentication/authorization; 422 input validation; 429 rate limit; 503 temporary DB/configuration problem.

### Exact endpoints

| Method | Path | Auth |
|---|---|---|
| POST | /api/eval/actors | Eval flag only |
| POST | /api/orders | Customer |
| POST | /api/orders/{id}/status | Appropriate role |
| GET | /api/orders/{id} | Owner/assigned/administrator |
| GET | /api/orders/{id}/track | Customer owner/admin (SSE) |
| POST | /api/riders/{id}/location | Rider self |
| GET | /api/riders/{id}/offers | Rider self |
| POST | /api/riders/{id}/offers/{offerId}/accept | Rider self |
| POST | /api/payments/webhook | HMAC signature |
| POST | /api/support/ask | Customer owner/admin |
| GET | /api/riders/{id}/route | Rider self |
| POST | /api/auth/login | Username/password |
| POST | /api/admin/actors | Admin |
| GET | /api/admin/delays | Admin |

### A. Create actors (exact evaluation hook)

POST /api/eval/actors

```json
{"riders":2,"restaurants":1,"customers":1,"near":{"lat":17.44,"lng":78.39},"rider_capacity":2}
```

Returns:

```json
{"riders":[{"id":"RIDER_ID","token":"RIDER_JWT","capacity":2}],"restaurants":[{"id":"RESTAURANT_ID","token":"RESTAURANT_JWT"}],"customers":[{"id":"CUSTOMER_ID","token":"CUSTOMER_JWT"}]}
```

Evaluation riders are seeded near the provided coordinates, then must ping every 5 seconds to stay online. Never share real tokens publicly.

### B. Place order

POST /api/orders, customer JWT and required header `Idempotency-Key: order-demo-001`.

```json
{
  "restaurant_id":"RESTAURANT_ID",
  "items":[{"name":"Pizza","quantity":2,"price":125}],
  "total":250,
  "pickup":{"lat":17.44,"lng":78.39},
  "dropoff":{"lat":17.47,"lng":78.42}
}
```

Restaurant ID plus total (or priced items) is required. Pickup/dropoff default to the actor's stored coordinates. `delivery_location`, `delivery_lat`/`delivery_lng` and common coordinate aliases are also accepted. Total and priced items must agree when both are present. Money is stored as integer minor units; no floating point comparison for payment. The mock does not include trusted catalog pricing or real payment processing.

Response has `id`, `status: "PLACED"`, `total`, `payment_status: "PENDING"` and other fields. Fresh request returns 201; same key and normalized payload for the same customer returns 200 with the original order ID. Same key with a changed request returns 409.

### C. Complete payment (exact evaluation hook)

POST /api/payments/webhook

Body (raw JSON):

```json
{"id":"payment-event-001","type":"payment.succeeded","data":{"order_id":"ORDER_ID","amount":250}}
```

Header:

```text
X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
```

Set deployment secret to the exact value `whsec_aiopen_r2_test` during evaluation. Generate and send a valid mock event via:

```powershell
py scripts/mock_payment.py ORDER_ID 250
```

The server computes HMAC over the exact bytes, checks timestamp within ±300 seconds, compares signatures in constant time, requires matching amount, and inserts the unique payment event and PAID update atomically. Forged/stale signatures return 401; replay returns 409 without a second mutation; a different event for the same paid order also returns 409.

### D. Advance the order state

POST /api/orders/{id}/status

```json
{"status":"ACCEPTED"}
```

State machine:

```text
PLACED -- paid + restaurant --> ACCEPTED -- restaurant --> READY
READY -- assigned rider --> PICKED_UP -- assigned rider --> DELIVERED

PLACED / ACCEPTED / READY -- customer, restaurant or admin --> CANCELLED
```

Repeat a permitted target for idempotent behavior. Backwards/skipped transitions are forbidden. Placed orders cannot be restaurant-accepted until paid. Only the assigned rider picks up/delivers (admin can override legal transitions; still needs assignment). Cancellation after pickup is prohibited. Before pickup cancellation clears pending reservation and releases active capacity; mock refunds are not part of this brief.

READY writes a durable queue row in the *same transaction*; no dispatch happens inside the HTTP request.

### E. Rider location and dispatch

POST /api/riders/{id}/location

```json
{"lat":17.445,"lng":78.395}
```

Pings should arrive every five seconds; location becomes offline at age ≥60 seconds. Last-seen in DB is the receipt timestamp, not a rider-provided clock. Offline riders cannot get/accept offers.

GET /api/riders/{id}/offers

```json
{"offers":[{"offer_id":"OFFER_ID","order_id":"ORDER_ID"}]}
```

POST /api/riders/{id}/offers/{offerId}/accept (no body).

Returns the assigned order, including `rider_id`, `status: "READY"` and `total`. Accept within 30 seconds. The worker expires and rotates the offer to the next available rider; late accept returns 409 even if expiration cleanup hasn't executed. Safe repeat of an already accepted offer returns the same order and does not increment capacity.

### F. Live tracking

GET /api/orders/{id} returns current order, payment status, assigned rider, ETA and location when relevant.

Subscribe with SSE:

```powershell
curl.exe -N -H "Authorization: Bearer CUSTOMER_JWT" http://localhost:8080/api/orders/ORDER_ID/track
```

Events named snapshot, payment, status, assigned, location, rider_presence. Each JSON data object contains order_id, status, payment_status, rider_id, rider_location, location, rider_online, eta_seconds, eta_minutes, eta, timestamp.

A new connection gets a consistent current snapshot and then committed events (typically within 0.5 seconds). Heartbeats occur every 10 seconds; after terminal state the stream ends and rider location is no longer disclosed. Reconnect starts with current snapshot rather than old history.

ETA uses Haversine distance × 1.25 approximate road factor / 22 km/h, plus 120 seconds pickup buffer before pickup. After pickup it uses distance to dropoff. Null without fresh assigned rider; zero on delivery. This is not live traffic or route navigation.

### G. AI support tool calls

POST /api/support/ask

```json
{"order_id":"ORDER_ID","question":"Why is my order late?"}
```

The answer is constructed from two actual backend read-only tools: `get_order_context` (authorized order, status, location, ETA) and `classify_delay` (observable current blocker). The response includes status, payment status, delay reason, ETA, tool call names and answer. The customer can omit order_id to use their latest order.

Optional LLM tool-intent routing: set OPENAI_API_KEY and OPENAI_MODEL. The Java HTTP client calls the Responses API to choose a whitelisted read-only tool; only the user's question is sent, not DB data or JWTs. Tool facts and final text remain backend-rendered. If no key is configured or the provider is unavailable, deterministic local tool routing works. This prevents the model from inventing order status.

Admin GET /api/admin/delays aggregates actual active-order conditions: payment pending, waiting restaurant, preparing food, awaiting dispatch/offer acceptance, rider location stale, en route to pickup, in transit. They are observable operational categories, not independently confirmed causes of lateness.

### H. Bonus route batching and rate limiting

GET /api/riders/{id}/route computes one shared pickup/dropoff route for active orders, preserving pickup-before-dropoff. For two orders, all feasible stop permutations are compared using distance; larger routes use a precedence-aware greedy heuristic. This is a route suggestion, not real road navigation. Core dispatch still prioritizes nearest eligible rider.

In-process token buckets cap bearer identities at 1200 API requests/minute, with lower limits for login/eval and IP limits for the webhook. Returns 429. This is demo-level protection, not a distributed security perimeter.

### I. Admin accounts

Set strong ADMIN_PASSWORD before the first startup to provision user admin. POST /api/auth/login with username and password; use result token to POST /api/admin/actors with:

```json
{"role":"rider","username":"rider01","password":"strong-password","location":{"lat":17.44,"lng":78.39},"capacity":2}
```

For admin-provisioned riders the first location ping brings them online.

## 5. Public GitHub repository (submission requirement)

Create a **new public** repository after the brief unlocked, using your own GitHub account. Open PowerShell in the extracted source folder, ensure Git and GitHub CLI are installed, then:

```powershell
git init -b main
git add .
git status
git commit -m "Build Tomato Live Java backend"
gh auth login
gh repo create tomato-live-java --public --source=. --remote=origin --push
gh repo view --web
```

Alternative: create an empty public repo at https://github.com/new and push via the provided remote URL. If Git requests your identity, configure your own username/email then retry. Git ignores dist (ready-built JAR), target, local DB, .env and caches; the repository contains source. Do not commit JWTs, API keys, credentials or DB files.

## 6. Public deployment with Railway

Requires your own Railway account; hosting/database charges may apply. Review costs before provisioning.

1. Sign into https://railway.com and create a project deploying your new public GitHub repo.
2. Add a PostgreSQL database service in the same Railway project. The provided Dockerfile builds Java; no standalone H2 volume is required when using PostgreSQL.
3. In **backend service Variables** add the following. Use the actual PostgreSQL service name if it differs from Postgres; reference/autocomplete its existing variables.

```text
JDBC_URL=jdbc:postgresql://${{Postgres.PGHOST}}:${{Postgres.PGPORT}}/${{Postgres.PGDATABASE}}
DB_USER=${{Postgres.PGUSER}}
DB_PASSWORD=${{Postgres.PGPASSWORD}}
JWT_SECRET=YOUR_LONG_GENERATED_SECRET
ENABLE_EVAL=true
WEBHOOK_SECRET=whsec_aiopen_r2_test
ENABLE_RATE_LIMIT=true
DISPATCH_RADIUS_KM=8
```

Optional: ADMIN_PASSWORD and OPENAI_API_KEY / OPENAI_MODEL. Keep default offer seconds 30 and offline seconds 60 for evaluation. The container reads the PORT supplied by Railway.

4. Deploy or redeploy, check logs and health. Keep one backend replica for the demo. The SQL dispatch guard coordinates capacity across transactions sharing the database.
5. In service Settings / Networking / Public Networking, generate a domain.
6. Test /health and /docs on the public HTTPS domain. Run the client demo against the domain before submitting.
7. Submit the new public GitHub repository and live API base URL. Disable the eval hook and rotate the public test webhook secret after evaluation; they are intentionally non-production credentials.

Official docs: [Railway PostgreSQL](https://docs.railway.com/databases/postgresql), [reference variables](https://docs.railway.com/variables/reference), [Dockerfiles](https://docs.railway.com/builds/dockerfiles), [public networking](https://docs.railway.com/networking/public-networking), [Maven Wrapper](https://maven.apache.org/tools/wrapper/maven-wrapper-plugin/usage.html).

## 7. Walkthrough explanation

**How do you prevent double assignment?**

Orders, offers and dispatch jobs are relational tables. A dedicated database row is selected FOR UPDATE within every assignment/capacity-changing transaction, serializing short critical sections across worker/API threads. The worker computes active assigned READY/PICKED_UP orders plus not-yet-expired pending reservations before offering. A unique (order_id, active_slot) constraint prevents duplicate pending/accepted offers. On accept we recheck expiry, online presence, actual active capacity and order eligibility, then conditionally UPDATE orders only where rider_id IS NULL and status=READY. Confirmation, assignment, event, and queue removal commit together. Repeated successful accept returns the existing order. No in-memory-only lock or queue is relied on.

**What happens if an offer times out?**

Each durable queue job has a due timestamp. The accept endpoint independently checks the offer's persisted expiry under the database lock, returns 409 after 30 seconds, and never assigns the order. At the deadline the worker marks the offer EXPIRED/clears its reservation and tries the nearest untried rider inside the radius. When every candidate is tried, cooldown/retry allows recovery. A crash does not lose committed READY or pending-offer queue entries.

**How do location writes scale?**

Each rider has exactly one current row, updated under a per-rider lock, with indexed discrete latitude/longitude cells. The worker queries only the bounding cells and recent timestamps, then uses exact Haversine distance and capacity filtering. Updates don't store an unlimited GPS history. Location events are generated only for active assigned orders (bounded by capacity); index(order_id,id) serves live streams and one-hour event retention prevents endless growth. JDBC connection pooling and Java 21 virtual threads permit concurrent pings and streams.

## 8. Requirements mapping and production limits

| Brief | Implementation |
|---|---|
| M1 | Spring Security/JWT, role and ownership enforcement, Bean Validation/OpenAPI |
| M2 | State machine, unique customer/idempotency key, normalized request fingerprint |
| M3 | Latest GPS UPSERT behavior, indexed geographic cells, exact distance, offline detection |
| M4 | Persistent queue, async scheduled worker, 30-second expiry, SQL atomic assignment/capacity |
| M5 | SSE, status and location events, ETA |
| M6 | Raw HMAC, timestamp check, unique event/replay protection, payment gating |
| M7 | Authorized order lookup and delay tools, optional LLM tool router |
| G1 | JUnit real-HTTP concurrency and race tests |
| G2 | Configurable moving-rider simulator |
| Bonus | Batched route suggestion, rate limiting |

Surge-aware assignment is not implemented; a same-origin dashboard is provided for demonstration. The single guard row is a deliberately simple correctness-first choice suitable for this evaluation. For higher sustained multi-city volume, partition dispatch locks/queues by geography and implement deterministic per-order/per-rider locks, Redis GEO or PostGIS, broker/outbox and pub/sub SSE fanout, distributed rate limits, trusted menu pricing/refunds, and road/traffic ETA. The local demo load test cannot prove production capacity on a particular cloud plan.

See TEST_RESULTS.md for actual local validation. The Railway deployment was later verified using a public browser smoke test with PostgreSQL; the optional external AI key and full cloud load test remain unverified.

## Browser dashboard (full-stack edition)

Open **http://localhost:8080/app** on the same Java server. The dashboard is bundled in the runnable Spring Boot JAR, so you do not need Node.js or a separate web server. The original Swagger UI is still at /docs and the evaluator API endpoints have not changed.

### Windows PowerShell demo

Stop any previous server with Ctrl+C. Extract the full-stack ZIP into a new folder and open that folder in PowerShell. Java 21+ is required. For a local demo, run **.\start-demo.cmd** or double-click it. The command below is the manual equivalent (with optional admin login).

```powershell
$env:ENABLE_EVAL="true"
$env:WEBHOOK_SECRET="whsec_aiopen_r2_test"
$env:JWT_SECRET=[guid]::NewGuid().ToString()+[guid]::NewGuid().ToString()
# Optional: set ADMIN_PASSWORD to a unique 10+ character password before the first start.
java -jar dist/tomato-live-1.0.0.jar
```

1. Open /app and click **Start demo**. This creates two riders, a restaurant and a customer through the evaluation API. Tokens stay in the browser session storage; no need to copy tokens from Swagger.
2. Add a sample dish to the cart. Choose the restaurant and delivery coordinates, then click **Place order**.
3. In **My orders**, click **Pay (mock)**. This invokes an evaluation-only customer-owned endpoint that generates a correctly signed mock payment event and passes it to the same webhook handler. No real money changes hands.
4. Switch to **Restaurant**. Accept the paid order and mark it ready. The dispatch worker makes an offer.
5. Switch to **Rider**. Select the rider with the pending offer and accept within 30 seconds. Confirm pickup.
6. Switch back to **Customer > My orders**. The dashboard subscribes to the SSE tracking API with the customer's JWT. Demo GPS sends locations every five seconds and moves the picked-up rider gradually toward the drop-off. The coordinate plot and ETA come from the backend.
7. Use **Order support** to ask where the order is or why it is late. Switch back to Rider and mark delivered; the order timeline updates.
8. Optional: set ADMIN_PASSWORD before the first start, then sign in as admin using that password. Operations shows latest orders and delay reasons, and Create account provisions users.

The sample menu is illustrative rather than a restaurant-managed inventory. Coordinate tracking is not street-level routing; ETA is distance-based. Actual GPS is provided via the rider location API, while the browser demo simulates pings. The evaluation-only mock checkout and evaluator account factory must be disabled for non-demo deployments. The required evaluator deployment uses ENABLE_EVAL=true and the test webhook secret. All other secrets belong in environment variables.

### Added dashboard endpoints

- GET /api/ui/config — public evaluation-enabled flag.
- GET /api/ui/me — authenticated actor's role and location context.
- GET /api/ui/restaurants — customer/admin restaurant directory.
- GET /api/orders — authenticated, role-scoped latest 100 orders.
- POST /api/ui/mock-payments/{id} — evaluation-only mock payment for the authenticated owner; uses the existing signed payment handler.

All original required routes remain intact. Static assets are in src/main/resources/static/app. Photo sources and licenses are in the dashboard's Photo credits page.


## Submission quick reference

- Live backend base URL: https://tomato-live-production-0d318f1c.up.railway.app
- Live dashboard: https://tomato-live-production-0d318f1c.up.railway.app/app
- OpenAPI docs: https://tomato-live-production-0d318f1c.up.railway.app/docs
- Architecture, data model, trade-offs: [ARCHITECTURE.md](ARCHITECTURE.md)
- Exact API test and simulator outcomes: [TEST_RESULTS.md](TEST_RESULTS.md)
- Environment template: [.env.example](.env.example)

### Test identities and access

No fixed public login credentials are required. On the live dashboard click Start demo to provision isolated customer, restaurant, and two rider accounts. Switch roles with their session JWTs; do not copy someone else's tokens. Automated evaluators obtain the same test identities from POST /api/eval/actors. Mock payment is evaluation-only and does not charge real money. To test admin locally, set your own strong ADMIN_PASSWORD environment variable before server startup and sign in with username admin and that chosen password. Do not publish or share the deployed administrator password. The public evaluator can provision its test identities securely without admin access.

The deployed service currently enables evaluation mode and uses the required public test webhook fixture. For non-evaluation use disable evaluation mode and rotate secrets. Set a stable random JWT_SECRET in Railway Variables to maintain sessions across restarts. Cloud uptime through the evaluation window depends on the hosting plan and available credits.

### Feature status

- M1–M6: implemented with role-based API validation, idempotency/state checks, indexed GPS, asynchronous transactional dispatch, SSE tracking, and verified signed mock payment.
- M7: grounded order/delay tools and an optional model-assisted router; deterministic fallback verified live. Real external model requests require a privately configured API key and have not been tested on Railway.
- G1/G2: integration race tests and configurable simulator provided; local validation documented.
- Bonus: route batching suggestions and rate limiting implemented; surge-aware assignment not implemented.

### AI usage log (transparent development record)

The project was developed with substantial ChatGPT assistance. The assistant generated the initial Java implementation and tests, improved the local runnable package, implemented the frontend and demo integration, and proposed deployment instructions and architecture documentation. It also ran automated tests and verified the deployed demo workflow. The participant selected Java, provided and reviewed the requirements, ran the packaged project on Windows, demonstrated order placement/payment and completed delivery locally, created/pushed the repository and configured the Railway backend, database, public domain and evaluation settings with guidance. The participant should independently review and understand the code, test results, and design decisions before attesting to authorship or code understanding. No claim is made that the participant personally wrote every line. No private AI provider key was exposed or committed.
