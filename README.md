# Game backend

A game backend in Java 21 / Spring Boot with three endpoints (`getPlayer`, `startBattle`,
`completeBattle`) on top of four external services (Leaderboard, PlayerProfile, News, Config),
which are mocked. Focus: **reliability and performance at thousands of requests per second**.

- **No lost or corrupted data:** daily limits and battle completion are enforced atomically in
  Postgres; every score reaches the Leaderboard eventually, exactly once in effect.
- **Keeps working when dependencies fail:** timeouts, bulkheads and circuit breakers on every
  external call; `getPlayer` returns partial data instead of an error; the last known values are
  served during outages.
- **Fast and horizontally scalable:** stateless instances, short transactions, parallel calls on
  virtual threads, small in-memory caches for global data.

---

## Quick start

Requirements: Docker (and Java 21 only to run the tests outside Docker).

```bash
docker compose up --build            # postgres, mock-services, 2× game-backend, nginx on :8080
```

```bash
curl -s -X POST localhost:8080/startBattle/alice/levelId/3
# {"battleId":"2260c1a5-…","levelId":3,"day":"2026-11-30","startedToday":1,"maxAttemptsPerDay":3}

curl -s -X POST localhost:8080/completeBattle/alice/battleId/<battleId>/score/1800
# {"battleId":"2260c1a5-…","day":"2026-11-30","dailyScore":1800,"position":1,"leaderboardUpdate":"DONE"}

curl -s localhost:8080/getPlayer/alice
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

### `getPlayer` response

```json
{
  "playerId": "alice",
  "displayName": "Brave Otter 40",
  "lastActive": "2026-11-30T12:46:56Z",
  "levels": [ { "levelId": 3, "name": "Storm Peak", "startedToday": 1, "maxAttemptsPerDay": 3 } ],
  "leaderboard": {
    "day": "2026-11-30",
    "player": { "playerId": "alice", "position": 4, "score": 1800, "name": "Brave Otter 40" },
    "around": [ "… up to two entries above and below, including the player …" ],
    "top":    [ "… top 10 …" ]
  },
  "news": [ { "timestamp": "2026-11-30T10:00:00Z", "type": "EVENT", "message": "Winter event" } ],
  "degraded": []
}
```

`degraded` lists the parts that couldn't be loaded within the 500 ms budget (e.g. `["news"]`);
those parts are `null`, everything else is returned normally.

### Errors

RFC 9457 problem details with a stable `code`, never stack traces:

| Status | `code` | When |
|---|---|---|
| 400 | `INVALID_PLAYER_ID`, `INVALID_IDEMPOTENCY_KEY`, `UNKNOWN_LEVEL`, `SCORE_OUT_OF_RANGE`, `INVALID_ARGUMENT` | Bad input (score must be `0..maxScore` of the level) |
| 404 | `BATTLE_NOT_FOUND` | Unknown battle, or a battle of another player |
| 409 | `BATTLE_ALREADY_COMPLETED` | Completed before with a different score |
| 409 | `IDEMPOTENCY_KEY_REUSED` | The `Idempotency-Key` was already used to start a battle on another level |
| 410 | `BATTLE_EXPIRED` | Completed later than the maximum battle duration (default 1 h) |
| 429 | `DAILY_LIMIT_REACHED` | The level's daily start limit is reached |
| 503 | `CONFIG_UNAVAILABLE`, `DATABASE_UNAVAILABLE` | A required dependency is down; the request is refused rather than guessed |

---

## Architecture

```text
client ──► nginx :8080 ──┬──► game-backend-1 ─┐        (stateless; any request, any instance)
                         └──► game-backend-2 ─┤
                                              ├──► Postgres            our data: source of truth
                                              │
                                              └──► mock-services :8081  Leaderboard, Profile,
                                                   (called with timeouts, bulkheads,   News, Config
                                                    circuit breakers; global data cached in memory)
```

Packages are organised by feature: open one package and the whole endpoint is there, from its
controller through its service to its SQL.

| Package (`game-backend`) | Responsibility |
|---|---|
| `battle` | `startBattle`, `completeBattle`: controller, service, transactions (`BattleTransactions`), atomic SQL |
| `player` | `getPlayer`: controller, aggregation of our data and the other services, player SQL |
| `leaderboard` | Leaderboard client; delivery of daily totals: `LeaderboardScorePublisher` (right after commit), `LeaderboardOutboxRepository` and `LeaderboardOutboxRelay` (background retries) |
| `config` | Config client, in-memory config with its Postgres snapshot |
| `cache` | `RefreshingCache` (freshness rules) and the caches for news, top list and names |
| `external` | News and Profile clients, `ResilientCaller` (timeouts, bulkhead, circuit breaker, retry), the shared HTTP client |
| `api` | Uniform error responses |
| `common` | Settings, game day, ids, `ApiException` |

### Data (Postgres, Flyway `V1__schema.sql`)

| Table | Holds |
|---|---|
| `player` | Created on first contact; `last_active` |
| `daily_level_starts` | Starts per player, level and UTC day (the daily limit) |
| `battle` | `STARTED` / `COMPLETED`, score, the day it belongs to, the level's max score, optional idempotency key |
| `daily_score` | Total per player and day, plus a `version` that increases with every change |
| `leaderboard_sync` | Outbox-style "still to deliver" row per player and day |
| `config_snapshot` | Last good config, used if the Config service is down after a restart |

---

## Design decisions

### 1. Postgres is the source of truth; every race-prone write is one atomic statement

The classic bug is "read, check, write": two parallel `startBattle` calls both read 2 < 3 and
both start a battle. Here the check and the write happen together in one statement, under
Postgres's row lock:

```sql
-- daily limit: no row comes back when the limit is reached → 429
INSERT INTO daily_level_starts (player_id, level_id, day, count)
SELECT :p, :l, :d, 1 WHERE :max > 0
ON CONFLICT (player_id, level_id, day)
DO UPDATE SET count = daily_level_starts.count + 1 WHERE daily_level_starts.count < :max
RETURNING count;

-- completion: of many parallel completions exactly one gets a row back
UPDATE battle SET status = 'COMPLETED', score = :score, completed_at = :now
WHERE id = :id AND player_id = :p AND status = 'STARTED' AND started_at > :startedAfter
RETURNING day, level_id;
```

**Data access is plain SQL through Spring's `JdbcClient`, without an ORM.** Almost every write
here must be an atomic insert-or-update (`ON CONFLICT`) or a conditional update, which an ORM
can't express without native SQL anyway; the usual ORM "load, check, save" would race. With plain
SQL every statement is visible in its repository, rows map directly onto Java records, and
`RETURNING` saves a round trip. The relay claims rows with `FOR UPDATE SKIP LOCKED`, so several
instances never take the same rows.

Transactions are short and contain no HTTP calls (the config is read before, the Leaderboard is
called after commit), so a slow service never holds a database connection.

Contention: these locks are per player (and level/day), so load from many players spreads over
many rows and runs in parallel. Only one player hammering their own row would queue, and they
gain nothing from it. Hikari's connection timeout (1 s) and `statement_timeout` (2 s) keep any
queue from holding connections.

### 2. Getting scores to the Leaderboard reliably

`completeBattle` commits the battle, the new daily total and a `leaderboard_sync` row in **one
transaction**, then calls the Leaderboard, which answers with the player's new position (one call,
so the position always includes the score just sent). If that call fails, the response says
`"leaderboardUpdate": "PENDING"` and a relay (every second, on every instance,
`FOR UPDATE SKIP LOCKED`) retries with exponential backoff until it succeeds. A score can't be
lost between our database and the Leaderboard. Updates for days older than 2 days are abandoned
with an error log and a metric.

### 3. A battle belongs to the day it started

The start counts toward that day's limit, and the score toward that day's total and board, even
if the battle completes after midnight. Otherwise a player could start battles at 23:59 on
yesterday's allowance and score them today. A battle expires after a configurable maximum duration
(default 1 h, `410`), so old days can't keep changing.

The level's maximum score is stored with the battle when it starts. Completing a battle therefore
doesn't need the Config service at all, and a level changed or removed mid-battle can't change the
rules of a battle already running.

### 4. Caching other services' data, with explicit freshness rules

The external services are the source of truth. Data that is the same for every player or rarely
changes is copied in memory per instance (Caffeine):

| Data | Max age while the service is healthy | Why it's safe |
|---|---|---|
| Config (levels, limits) | 10 s | Changes rarely; the limit itself is enforced exactly in Postgres |
| Top 10, news | 1 s, 2 s | Same for every player |
| Display names | 60 s | Rarely change |
| The player's own position | **never cached** | Must be fresh right after a battle |

Rules (`RefreshingCache`): a value older than its TTL is refreshed and the caller waits up to
150 ms for the new one, so data is never older than the TTL while the service is healthy. If the
refresh fails or is slow, the **last known value** is served (for up to 10 minutes), so an outage
degrades freshness, not availability. Concurrent misses share one load (no stampede). Every TTL
is configurable; `0` means "always call the service".

Instances can disagree for at most one TTL. With change events from the services, caches could
be invalidated immediately instead (see next steps).

### 5. Resilience on every external call

- **Timeouts:** connect 200 ms, read 300 ms.
- **Bulkhead:** at most 200 concurrent calls per service; more fail immediately. Virtual threads
  would otherwise pile unlimited calls onto a slow service.
- **Circuit breaker:** after repeated failures, stop calling the service for 5 s and fail fast.
- **Retry:** one quick retry, only for safe calls (reads and versioned updates).
- **Partial responses:** `getPlayer` waits at most 500 ms in total; each part that misses the
  deadline is listed in `degraded`. Display names are looked up as soon as their list arrives,
  so one slow service only degrades its own part.
- **Virtual threads:** requests and the parallel external calls run on virtual threads
  (`spring.threads.virtual.enabled: true`), using Spring Boot's shared executor. The design relies
  on this setting: without it, that executor is a small thread pool and parallel calls would queue.

### 6. Client retries are safe

- `startBattle` accepts an optional `Idempotency-Key`: the same key returns the same battle (its
  stored level and day) and counts once, even if the retries arrive in parallel. Reusing a key for
  another level is refused (`409`).
- Completing a battle again **with the same score** returns the original result (the first
  response may have been lost); a different score is a `409`.

### 7. Stateless instances

All state is in Postgres, so instances can be added, restarted or lost freely. Graceful shutdown
finishes in-flight requests. `lastActive` is written at most every 30 s per player (a conditional
upsert), so most requests don't write it at all.

---

## Changes to the given APIs

**Leaderboard: `updateLeaderboardScore` takes `day` and `version` and returns the player's new
position; the reads take `day`.**

The score we send is the player's total for one day, so the leaderboard is a daily one. The
original call has no day: an update arriving after midnight (a battle started at 23:59, a retry
after an outage, or a small clock difference) would land on the wrong day's board. With `day`,
every score goes to the day its battle started.

We send the absolute daily total rather than "+score", so retries can't count a score twice. But
with absolute totals the order matters: if "total 300" is delayed and arrives after "total 450",
the board would go back to 300. `version` increases with every change of a player's daily total
(in the same database transaction as the total), and the Leaderboard ignores any update whose
version isn't newer than the one it has. Together: every update is safe to retry and safe to
reorder.

Without these parameters we would have to reject battles that cross midnight, drop late updates
and serialize sends per player, and a delayed request could still overwrite a newer score.

Returning the new position from the update saves a second call, and that second call could be
answered from a ranking that doesn't yet include the score just sent (rankings are often computed
asynchronously).

**Battle endpoints use `POST`**, because they change state.

All other APIs are used unchanged. Improvements that would help further are listed under next
steps.

---

## Assumptions

| Assumption | Where it matters |
|---|---|
| The game day is the UTC calendar day | Daily limits, daily totals, daily leaderboard |
| A few seconds of staleness is acceptable for config, top 10, news and names (exact values in the table above) | Caches; set a TTL to `0` to disable |
| `maxScore` per level comes from the config | Score validation |
| Authentication happens elsewhere for now (see Security) | `playerId` is taken from the URL |
| Ties on the leaderboard are ordered by player id (mock) | Ranking |

---

## Testing

`./mvnw verify` runs 32 tests:

- **Concurrency:** 20 parallel `startBattle` with a limit of 3 → exactly 3 succeed; 10 parallel
  completions of one battle → the score is counted once; 8 parallel starts with one
  `Idempotency-Key` → one battle.
- **Time:** a battle across midnight counts for its start day; the limit resets on the next UTC
  day; an expired battle → `410` (fixed, movable clock).
- **Failures:** Leaderboard down → `PENDING`, then the relay delivers once it recovers; slow News →
  `getPlayer` stays fast and reports `degraded`; Config down after a restart → the snapshot is
  used.
- **Units:** cache freshness rules, leaderboard slicing, versioned updates in the mock.

Integration tests run against a real Postgres (Testcontainers), not H2: correctness depends on
Postgres's `INSERT … ON CONFLICT … RETURNING` and its row locking, which H2 doesn't reproduce.

## Load test

```bash
docker run --rm -i --network snowprint_default -e BASE_URL=http://nginx:8080 \
  -e RATE=1000 -e DURATION=60s grafana/k6 run - < load-test/k6.js
```

Mix: 70% `getPlayer`, 30% a full battle (`startBattle` + `completeBattle`), across 20,000 players.
Result on one laptop (MacBook M1 Pro; nginx, 2 backends, Postgres, the mocks and k6 all in Docker
Desktop with 10 CPUs):

| | Result |
|---|---|
| Throughput | ~1,280 requests/s for 60 s (76,817 requests) |
| Errors | 0% (`429` daily-limit answers are expected and excluded) |
| Latency median / p95 | 12.7 ms / 181 ms (all endpoints) |
| `getPlayer` p95 / p99 | 199 ms / 528 ms |
| `startBattle` p95 | 107 ms |
| `completeBattle` p95 | 253 ms |
| After the run | 42,659 completed battles; 0 limit violations; 0 leaderboard updates left pending or abandoned |

What happened during the run: the mock Leaderboard (on the same laptop) briefly couldn't keep up,
the circuit breaker opened, and about 800 completions answered `PENDING` instead of waiting. The
relay delivered all of them afterwards. This is the reliability design working under pressure:
callers got fast answers and no score was lost.

The numbers measure one laptop running everything; the tail latency mostly comes from the shared
CPU and the mock. Throughput scales by adding backend instances (they are stateless) and
Postgres capacity.

## Try the failure handling

```bash
# Statelessness: see which instance answered
curl -s -D - -o /dev/null localhost:8080/getPlayer/alice | grep X-Served-By

# One instance down: the API keeps answering through the other
docker compose stop game-backend-1

# Slow or failing services (latency in ms, failure rate 0..1)
curl -X PUT 'localhost:8081/admin/faults/news?latencyMs=2000'
curl -X PUT 'localhost:8081/admin/faults/leaderboard?failureRate=1'
curl -X PUT 'localhost:8081/admin/faults/leaderboard?failureRate=0'   # the relay catches up
```

Metrics (incl. circuit-breaker states and relay counters): `GET /actuator/metrics`.

---

## Security

- **Not included yet: authentication.** The assignment doesn't specify it. Because `playerId` is
  part of every URL, the intended next step is JWT: Spring Security as a resource server checks the
  token's signature, and `@PreAuthorize("#playerId == authentication.name")` ensures a token is
  only used for its own player. A mock token endpoint would provide test tokens.
- Rate limiting per client belongs at the API gateway in production (it would also throttle a
  load test from one IP).
- Input validation on all ids, numbers and headers; only parameterized SQL; uniform error
  responses without internals.
- Containers run as a non-root user; credentials come from environment variables (the values in
  `docker-compose.yml` are local-demo only).
- Score plausibility: range-checked against the level's maximum. Real anti-cheat (server-side
  scoring, minimum battle durations) is a next step.

## Next steps for production

- JWT authentication (see Security) and per-client rate limiting at the gateway.
- Postgres with a replica and automatic failover; partition `battle` and the daily tables by day,
  with retention.
- Change events from Config/Profile/News to invalidate caches immediately instead of TTLs.
- API improvements: a batch display-name call (one call instead of ~15 per `getPlayer`) and a
  "players around me" leaderboard query.
- Dashboards and alerts: latency per endpoint, circuit-breaker state, relay backlog and abandoned
  updates.
- Load tests on production-like hardware, with the backend and Postgres scaled independently.

## Project layout

```text
game-backend/     the service (Spring Boot), Flyway schema, unit + integration tests, Dockerfile
mock-services/    Leaderboard, Profile, News, Config mocks with injectable latency/failures
nginx/            load balancer config for the two backend instances
load-test/        k6 script
docker-compose.yml
```
