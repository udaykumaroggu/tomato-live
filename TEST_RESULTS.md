# Java backend validation

Test platform: Java 21 (Zulu 21.0.6), Apache Maven 3.9.11, Spring Boot 3.5.7, H2 and PostgreSQL 17.7. Validation was local rather than on a public cloud deployment.

## Clean Maven build

```text
mvn clean verify
Tests run: 9, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

JUnit runs a real Spring Boot HTTP server. Covered:
1. JWT authentication, roles/ownership, coordinate validation, admin login, and OpenAPI.
2. 24 concurrent identical order POSTs; one unique order and conflict on changed payload.
3. Forged signature, stale timestamp, wrong amount, eight concurrent webhook replays, illegal state transitions, and valid delivery.
4. Nearest-rider expiration and next-rider rotation; late accept rejected. Test configuration uses three-second offers rather than production 30 seconds.
5. Multiple concurrent dispatch calls, capacity two, duplicate acceptance attempts, shared-route planning and capacity release.
6. Offline rider exclusion and radius filtering.
7. Cancellation invalidates pending offer and releases reservation.
8. Support uses live order state and enforces ownership.
9. Disabled evaluation hook returns 404.

## Real HTTP live tracking

Executed scripts/demo.py on real packaged Java HTTP servers using H2 and PostgreSQL separately. Both runs passed.
 
```text
SSE [snapshot] status=READY rider=None ETA=Nones
SSE [assigned] status=READY ETA=1063s
SSE [status] status=PICKED_UP ETA=943s
SSE [location] status=PICKED_UP ETA=786s
SSE [location] status=PICKED_UP ETA=314s
SSE [location] status=PICKED_UP ETA=0s
Support: Your order is picked up.
SSE [status] status=DELIVERED ETA=0s
SSE and ETA checks: PASS
```

## Concurrent load test (PostgreSQL)

300 orders, 100 moving riders, capacity 2, all producers launched in a burst (rather than spread over two minutes). Delivery simulation is accelerated. Real HTTP calls are sent to the packaged Spring Boot server, and the final database is also queried for counts and duplicate accepted offers.

Earlier complete run: 300 delivered, zero duplicate assignments, zero capacity violations in 14.79 seconds, with 1.98s median and 4.10s p95 READY-to-accept latency.

Final packaged JAR repeat:

```text
Starting 300 orders, 100 riders, ramp 0.0s
Created: 300 | Assigned: 300 | Delivered: 300
Duplicate assignments: 0 | Capacity violations: 0 | Peak rider load: 2 | Batching instances: 149
Ready-to-accept median: 4.29s | p95: 7.23s
Elapsed: 18.01s | PASS
DB verified order count: DELIVERED=300
Duplicate accepted offers: 0
```

Verified that /docs serves the Swagger UI and /health returns OK from the final JAR.

Not verified here: public cloud deployment, Docker daemon image build, or external OpenAI model requests with a real private key. GitHub publication and public API hosting remain the user-owned steps.

## Full-stack dashboard validation

The updated build passed `mvn clean verify`: **10 tests, zero failures, zero errors, zero skipped**. Added an integration test covering dashboard access, authenticated role-scoped order listing, static page serving, evaluation-only mock checkout, ownership, repeat payment rejection and subsequent legal order acceptance.

A Chromium/Playwright browser smoke test then ran against the final packaged JAR (H2 isolated in-memory database, evaluator mode):
- Created demo accounts directly in the UI.
- Added a sample item to cart, placed an order and completed signed mock payment.
- Accepted and prepared the order in the restaurant dashboard.
- Accepted a dispatched offer and confirmed pickup in the rider dashboard.
- Observed SSE live tracking, a real change to GPS coordinates, and an estimated arrival.
- Received the grounded support answer and marked the order delivered.
- Logged in as admin, viewed operations and provisioned an account.
- Checked responsive rendering at 390px viewport width; no horizontal overflow.
- Zero uncaught browser JavaScript errors.

Run `scripts/dashboard-smoke.cjs` optionally with Playwright against a fresh evaluation server (see script header). Screenshots from this run are located in docs/screenshots. Windows launcher and public/cloud deployment were not exercised on this Linux test environment. Earlier PostgreSQL load and SSE validation above were performed with the backend-only build; the full-stack release re-ran the Java integration suite and browser workflow locally.

## Public Railway browser smoke (23 December 2026)

After the participant deployed the project and configured Railway PostgreSQL references, both services showed online. The assistant opened the public dashboard, created isolated evaluation actors, placed order FF3E5A74, completed signed mock checkout, accepted the order in the kitchen, marked READY, accepted the dispatched offer, confirmed pickup, opened live tracking and observed rider location and ETA, asked grounded order support, and completed delivery. Public Swagger generated an HTTPS server URL after configuring forwarded headers. These are functional browser checks, not a production load test; no 300-order hosted benchmark, admin login on Railway, optional external AI key test, hosting uptime guarantee or restart-persistence test was performed.
