# Game backend

A game backend in Java 21 / Spring Boot with three endpoints (`getPlayer`, `startBattle`,
`completeBattle`) on top of four external services (Leaderboard, PlayerProfile, News, Config),
which are mocked. Focus: **reliability and performance at thousands of requests per second**.

- **No lost or corrupted data:** daily limits and battle completion are enforced atomically in
  Postgres; every score reaches the Leaderboard eventually, exactly once in effect (or, if the
  Leaderboard rejects it for 2 days, is given up on with an error log and a metric).
- **Keeps working when dependencies fail:** timeouts, bulkheads and circuit breakers on every call
  to the four services; `getPlayer` returns partial data instead of an error; the last known values are
  served during outages.
- **Fast and horizontally scalable:** stateless instances, short transactions, parallel calls on
  virtual threads, small in-memory caches for global data.

**How it's built.** The service is written in plain, readable blocking style and made concurrent
with **asynchronous composition on virtual threads** (Java 21):
- Every request runs on its own virtual thread, so waiting on Postgres or another service costs
  almost nothing: thousands of requests can be in flight without tuning thread pools and without
  reactive code.
- `getPlayer` fans out with `CompletableFuture`: config, news, the top 10, the player's own
  position and display names are fetched **in parallel**, each on its own virtual thread, under one
  500 ms deadline; a slow or failing part is left out instead of delaying the whole response.
- Slow work is kept off the request path: caches reload in the background, and scores reach the
  Leaderboard asynchronously through a transactional outbox and a relay.

**Load-tested and monitored.** k6 load tests at ~1,300 requests/s against two instances (all on
one laptop) ran with 0 errors and p99 under 30 ms once warm (see [Load test](#load-test)), and were
watched live in **Grafana** (Prometheus metrics: latency per endpoint, errors, database pool,
circuit breakers, outbox relay; see [Monitoring](#monitoring-optional)).

**Try it in the browser.** For convenience the API is described in OpenAPI and can be called from
Swagger UI at `http://localhost:8080/swagger-ui.html` (see [API](#api)).

The design decisions, API changes, assumptions and other details are in **[DESIGN.md](DESIGN.md)**.

---

## Quick start

Requirements: Docker (and Java 21 only to run the tests outside Docker).

```bash
docker compose up --build            # postgres, mock-services, 2× game-backend, nginx on :8080
```

Every call needs an access token for its player. The mock token issuer hands one out:

```bash
TOKEN=$(curl -s -X POST localhost:8081/auth/token/alice | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
AUTH="Authorization: Bearer $TOKEN"

curl -s -X POST -H "$AUTH" localhost:8080/startBattle/alice/levelId/3
# {"battleId":"2260c1a5-…","levelId":3,"day":"2026-11-30","startedToday":1,"maxAttemptsPerDay":3}

curl -s -X POST -H "$AUTH" localhost:8080/completeBattle/alice/battleId/<battleId>/score/1800
# {"battleId":"2260c1a5-…","day":"2026-11-30","dailyScore":1800,"position":1,"leaderboardUpdate":"DONE"}

curl -s -H "$AUTH" localhost:8080/getPlayer/alice
```

Tests (unit tests, plus integration tests against a real Postgres via Testcontainers and WireMock
for the external services; Docker must be running):

```bash
./mvnw verify
```

---

## API

| Endpoint | Description |
|---|---|
| `GET /getPlayer/{playerId}` | Returns (or creates) the aggregated player state |
| `POST /startBattle/{playerId}/levelId/{levelId}` | Starts a battle, enforces the daily limit, returns `battleId`. Optional header `Idempotency-Key` |
| `POST /completeBattle/{playerId}/battleId/{battleId}/score/{score}` | Completes a battle, adds the score to the day's total, returns the new position |

All three need `Authorization: Bearer <token>`, and the token's subject must be the `playerId` in
the URL (see [Security](#security)).

**Swagger UI** at `http://localhost:8080/swagger-ui.html` shows the hand-written
[`openapi.yaml`](game-backend/src/main/resources/static/openapi.yaml); paste a token from
`POST http://localhost:8081/auth/token/{playerId}` under **Authorize**.

`getPlayer` returns the player's levels with today's starts, the daily leaderboard (own entry, the
entries around it, top 10), the latest news, and `degraded`: the parts that failed or missed the
500 ms budget, which are left out instead of failing the request. Errors are RFC 9457 problem
details with a stable `code`. Full example and all codes: [DESIGN.md](DESIGN.md#api-details).

---

## Architecture

```text
client ──► nginx :8080 ──┬──► game-backend-1 ─┐   stateless: any request, any instance;
                         └──► game-backend-2 ─┤   JWT checked locally; each instance has its own caches
                                              │
                                              ├──► Postgres                       our data, source of truth (not cached)
                                              │
                                              │    in-memory cache (per instance)   service (mock-services :8081)
                                              ├──► [ 10 s, last value kept* ] ───► Config
                                              ├──► [  2 s ]                   ───► News
                                              ├──► [ 60 s, kept 24 h ]        ───► Profile (display names)
                                              ├──► [  1 s, top 10 only ]      ───► Leaderboard (own position and
                                              │                                    score updates: never cached)
                                              └──► [ 5 min, kept 24 h ]       ───► token issuer (JWKS public keys)

[ n s ]  reloaded in the background after n s; if that fails, the last value is served (up to 10 min,
         or as stated)
*        config: kept until a newer one loads; after a restart without Config, the Postgres snapshot
Calls to Config, News, Profile, Leaderboard: timeouts, bulkhead, circuit breaker, retry.
```

Packages are organised by feature (`battle`, `player`, `leaderboard`, `config`, `cache`,
`external`, `security`, …): one package holds an endpoint from its controller to its SQL. Packages
and tables: [DESIGN.md](DESIGN.md#code-and-data).

## Key design decisions

1. **Postgres is the source of truth:** every race-prone write is one atomic SQL statement.
2. **Reliable score delivery:** transactional outbox plus a relay with backoff.
3. **A battle belongs to the day it started**, even across midnight; it expires after 1 h.
4. **Caches with explicit freshness rules**; the player's own position is never cached.
5. **Resilience on every external call**, and partial `getPlayer` responses instead of errors.
6. **Safe client retries:** `Idempotency-Key`; a repeated completion counts once.
7. **Stateless instances:** all state is in Postgres.

Each is explained, with the SQL, in [DESIGN.md](DESIGN.md#design-decisions).

**Changes to the given APIs:** the Leaderboard update takes the game `day` and a `version` (safe
to retry and reorder) and returns the new position; battle endpoints use `POST`. Details, the
assumed config format and all assumptions: [DESIGN.md](DESIGN.md#changes-to-the-given-apis).

---

## Testing

`./mvnw verify` runs unit tests and integration tests against a real Postgres (Testcontainers) and
WireMock: parallel starts against the daily limit, parallel completions counted once, idempotency,
midnight and expiry, Leaderboard/News/Config outages, every authentication case, and a check that
`openapi.yaml` matches the real endpoints. [Full list](DESIGN.md#testing).

## Load test

```bash
docker run --rm -i --network snowprint_default -e BASE_URL=http://nginx:8080 \
  -e AUTH_URL=http://mock-services:8081 -e RATE=1000 -e DURATION=60s grafana/k6 run - < load-test/k6.js
```

70% `getPlayer`, 30% full battles, every request with a JWT; one laptop running everything
([setup](DESIGN.md#load-test-setup)):

| | First run (cold JVMs) | Second run (warm) |
|---|---|---|
| Throughput | ~1,370 requests/s for 60 s (82,476 requests) | ~1,260 requests/s for 60 s (75,843 requests) |
| Failed requests | 6 (0.007%), all in the first seconds | 0 |
| Latency median / p95 (all endpoints) | 11.7 ms / 249 ms | 12.7 ms / 19 ms |
| `getPlayer` p95 / p99 | 261 ms / 656 ms | 20 ms / 26 ms |
| `startBattle` p95 | 159 ms | 2.5 ms |
| `completeBattle` p95 | 168 ms | 10 ms |

`429` daily-limit answers are expected and not counted as failures. After both runs: 73,833
completed battles, 0 daily-limit violations, 0 leaderboard updates left pending or abandoned.

The cold run's tail comes from its first seconds (JVMs not yet optimized, all tokens fetched at
once); once warm, p99 stays under 30 ms.

## Try the failure handling

```bash
# Statelessness: see which instance answered
curl -s -D - -o /dev/null -H "$AUTH" localhost:8080/getPlayer/alice | grep X-Served-By

# One instance down: the API keeps answering through the other
docker compose stop game-backend-1

# Slow or failing services (latency in ms, failure rate 0..1)
curl -X PUT 'localhost:8081/admin/faults/news?latencyMs=2000'
curl -X PUT 'localhost:8081/admin/faults/leaderboard?failureRate=1'
curl -X PUT 'localhost:8081/admin/faults/leaderboard?failureRate=0'   # the relay catches up
```

## Monitoring (optional)

```bash
docker compose --profile monitoring up --build     # adds Prometheus (:9090) and Grafana (:3000)
```

Open `http://localhost:3000` (no login, local only). Prometheus scrapes both backends every 5 s;
the provisioned "Game backend" dashboard shows requests, p95 latency and status codes per
endpoint, WARN/ERROR logs, database connections, the outbox relay, circuit breakers, bulkheads and
JVM heap. Run the load test while it's open. Without the profile nothing changes; single metrics
are also at `GET /actuator/metrics/<name>`.

---

## Security

- **JWT on every request.** The backend is an OAuth2 resource server: it checks each token's
  signature (RS256), issuer, expiry and audience (`snowprint-game-api`), and **the token's subject
  must equal the `playerId` in the URL**, so players can only act as themselves (`401` / `403
  PLAYER_MISMATCH`). Tokens come from the mock issuer (`POST /auth/token/{playerId}`).
- **Allowlist:** only the game routes, health/metrics and the API docs are reachable; anything else
  is `403`, so a new endpoint stays closed until it gets a rule.
- **No identity-provider call per request:** the public keys are cached (5 min, refreshed in the
  background, refetched for an unknown key after rotation). If the provider is down, the last keys
  stay in use for 24 h; only if none were ever loaded is the answer `503 AUTH_UNAVAILABLE`.
- Stateless (no sessions, so no CSRF); input validated; parameterized SQL only; errors without
  internals; containers run as non-root; mocks and Postgres published on `127.0.0.1` only.
- `SECURITY_ENABLED=false` switches authentication off (e.g. a load test without tokens).
- Production: rate limiting at the gateway, `/actuator` on an internal port, real anti-cheat
  (scores are only range-checked against the level's maximum).

## Next steps for production

- Service-to-service authentication: the backend calls the other services with its own access token
  instead of none, e.g. a service account (a Kubernetes service-account token or a cloud managed
  identity) or OAuth 2.0 client credentials, scoped to what it needs (e.g. update leaderboard scores),
  sent as `Authorization: Bearer …` by one interceptor on all outgoing clients. Forwarding the player's
  token would not fit: the relay has no player request, and that token is meant for this API only.
- A real identity provider instead of the mock token issuer, and per-client rate limiting at the
  gateway.
- Postgres with a replica and automatic failover.
- Data retention for the tables that grow every day: batch deletes, later daily partitions; how
  long to keep data is a product decision ([plan](DESIGN.md#data-retention)).
- Change events from Config/Profile/News to invalidate caches immediately instead of TTLs.
- API improvements: a batch display-name call (one call instead of ~15 per `getPlayer`) and a
  "players around me" leaderboard query.
- Production monitoring: alerts (e.g. abandoned updates, open circuit breakers, connection waits,
  p99 latency), and `/actuator` on a separate management port that the public load balancer
  doesn't route (today nginx forwards it, which is fine only locally).
- Load tests on production-like hardware, with the backend and Postgres scaled independently.

## Project layout

```text
game-backend/     the service (Spring Boot), Flyway schema, unit + integration tests, Dockerfile
mock-services/    Leaderboard, Profile, News, Config mocks with injectable latency/failures,
                  and a mock token issuer (JWTs + JWKS)
nginx/            load balancer config for the two backend instances
load-test/        k6 script
monitoring/       optional Prometheus + Grafana config and dashboard (compose profile `monitoring`)
docker-compose.yml
DESIGN.md         design decisions, API changes, assumptions and other details
```
