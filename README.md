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
the URL (see Security).

**Interactive docs:** the API is described by hand in one OpenAPI file,
[`openapi.yaml`](game-backend/src/main/resources/static/openapi.yaml), served at
`http://localhost:8080/openapi.yaml`; Swagger UI shows it at `http://localhost:8080/swagger-ui.html`.
To try a call, get a token from the mock issuer (`POST http://localhost:8081/auth/token/{playerId}`),
paste it under **Authorize** (Swagger UI doesn't check it; a bad token shows up as `401`), and use the
same `playerId` in the request. Both are open without a token; `API_DOCS_ENABLED=false` closes them.
`ApiDocsIT` fails if the file and the real endpoints differ, so a new endpoint can't be left out.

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

`degraded` lists the parts that failed or weren't loaded within the 500 ms budget; everything
else is returned normally:

| Key | Effect on the response |
|---|---|
| `config` | `levels` lists only levels started today, with `name` and `maxAttemptsPerDay` `null` |
| `news` | `news` is `null` |
| `leaderboard.top` | `leaderboard.top` is `null` |
| `leaderboard.player` | `leaderboard.player` and `leaderboard.around` are `null` |
| `names` | some `name` / `displayName` values are `null` |

`leaderboard.player` is also `null` when the player has no score today; only `degraded` tells the
two apart.

### Errors

RFC 9457 problem details with a stable `code`, never stack traces:

| Status | `code` | When |
|---|---|---|
| 401 | `UNAUTHENTICATED` | Missing, invalid or expired access token |
| 403 | `PLAYER_MISMATCH` | The token belongs to another player than the `playerId` in the URL |
| 403 | `ACCESS_DENIED` | A route that isn't part of the API (with a valid token; without one it's `401`) |
| 400 | `INVALID_PLAYER_ID`, `INVALID_IDEMPOTENCY_KEY`, `UNKNOWN_LEVEL`, `SCORE_OUT_OF_RANGE`, `INVALID_ARGUMENT` | Bad input (score must be `0..maxScore` of the level) |
| 404 | `BATTLE_NOT_FOUND` | Unknown battle, or a battle of another player |
| 409 | `BATTLE_ALREADY_COMPLETED` | Completed before with a different score |
| 409 | `IDEMPOTENCY_KEY_REUSED` | The `Idempotency-Key` was already used to start a battle on another level |
| 410 | `BATTLE_EXPIRED` | Completed later than the maximum battle duration (default 1 h) |
| 429 | `DAILY_LIMIT_REACHED` | The level's daily start limit is reached |
| 503 | `CONFIG_UNAVAILABLE`, `DATABASE_UNAVAILABLE` | A required dependency is down; the request is refused rather than guessed |
| 503 | `AUTH_UNAVAILABLE` | The identity provider's public keys could never be loaded, so no token can be checked |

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

Packages are organised by feature: open one package and the whole endpoint is there, from its
controller through its service to its SQL.

| Package (`game-backend`) | Responsibility |
|---|---|
| `battle` | `startBattle`, `completeBattle`: controller, service, transactions (`BattleTransactions`), atomic SQL |
| `player` | `getPlayer`: controller, aggregation of our data and the other services, player SQL |
| `leaderboard` | Leaderboard client; delivery of daily totals: `LeaderboardScorePublisher` (right after commit), `LeaderboardOutboxRepository` and `LeaderboardOutboxRelay` (background retries) |
| `config` | Config client, in-memory config with its Postgres snapshot |
| `cache` | `RefreshingCacheFactory` (Caffeine caches with the freshness rules) and the caches for news, top list and names |
| `external` | News and Profile clients, `ResilientCaller` (timeouts, bulkhead, circuit breaker, retry), the shared HTTP client |
| `security` | JWT authentication: token checks, "a player can only act as themselves" |
| `api` | Uniform error responses |
| `common` | Settings, game day, ids, `ApiException` |

### Data (Postgres, Flyway `V1__schema.sql`)

| Table | Holds |
|---|---|
| `player` | Created on first contact; `last_active` |
| `daily_level_starts` | Starts per player, level and UTC day (the daily limit) |
| `battle` | `STARTED` / `COMPLETED`, score, the day it belongs to, the level's max score, optional idempotency key |
| `daily_score` | Total per player and day, plus a `version` that increases with every change |
| `leaderboard_sync` | Outbox: per player and day, the latest total not yet delivered; deleted once delivered or abandoned |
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
  AND :score <= max_score
RETURNING day;

-- player: created on first contact, last_active moved forward at most every 30 s
INSERT INTO player (id, created_at, last_active) VALUES (:id, :now, :now)
ON CONFLICT (id) DO UPDATE SET last_active = EXCLUDED.last_active
WHERE player.last_active < :threshold;            -- threshold = now − 30 s
```

The player upsert runs at the start of every endpoint. As one statement, two first requests for a
new player can't both insert it (the second waits for the row lock and takes the update branch);
`EXCLUDED` is the row from `VALUES` that conflicted, so its `last_active` is `:now`. The `WHERE`
compares with `now − 30 s` (`game.player.last-active-throttle`), not `now`: a player refreshing
often causes at most one row update every 30 s instead of one per request, and `lastActive` is at
most 30 s behind.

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
lost between our database and the Leaderboard. Updates still undelivered 2 days after their day
ended are abandoned with an error log and a metric.

A row exists only while its total is undelivered. Once the Leaderboard accepts a version (from
the request or the relay), the row is deleted, but only if it still holds that version or an
older one: a newer total written meanwhile stays and is delivered next. An abandoned row is
deleted too; the error log names the player, day, total and version, so nothing is lost silently.
The table therefore holds only pending rows and needs no separate cleanup job.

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

Rules (`RefreshingCacheFactory`, plain Caffeine): a value older than its TTL is still served at
once, and that read starts a reload in the background, so the next request gets the new one (there
is no timer: without reads nothing is reloaded). Under steady traffic the
reload starts within milliseconds of the TTL; after a quiet period one request can see an older
value. If the reload fails, the **last known value** stays in use (for up to 10 minutes; display
names for 24 hours, since an old name is better than none; the config until a newer one loads,
since old limits are better than refusing every battle), so an outage degrades freshness, not
availability. A failed load is logged once a minute per cache. Concurrent misses share one load
(no stampede). Every TTL is configurable; `0` means "always call the service".

While the services are healthy, instances can disagree for about one TTL. With change events from
the services, caches could
be invalidated immediately instead (see next steps).

### 5. Resilience on every external call

- **Timeouts:** connect 200 ms, read 300 ms.
- **Bulkhead:** at most 200 concurrent calls per service; more fail immediately. Virtual threads
  would otherwise pile unlimited calls onto a slow service.
- **Circuit breaker:** after repeated failures, stop calling the service for 5 s and fail fast.
- **Retry:** one quick retry, only for safe calls (reads and versioned updates).
- **Partial responses:** after its database step, `getPlayer` waits at most 500 ms for the
  external parts; each part that fails or misses the deadline is listed in `degraded`. Display names are looked up as soon as their list arrives,
  so one slow service only degrades its own part.
- **Virtual threads:** requests and the parallel external calls run on virtual threads
  (`spring.threads.virtual.enabled: true`), using Spring Boot's shared executor. The design relies
  on this setting: without it, that executor is a small thread pool and parallel calls would queue.

### 6. Client retries are safe

- `startBattle` accepts an optional `Idempotency-Key`: the same key returns the same battle (its
  stored level and day) and counts once, even if the retries arrive in parallel. Reusing a key for
  another level is refused (`409`).
- Completing a battle again **with the same score** doesn't count it twice (the first response
  may have been lost). It returns the player's *current* total for that day, so it includes any
  battles completed since; a different score is a `409`.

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

**Contract of the extended Leaderboard API** (implemented by the mock in `mock-services`):

```
POST /updateLeaderboardScore/{playerId}/score/{score}?day=2026-11-30&version=3
GET  /getLeaderboardPosition/{playerId}?day=2026-11-30
GET  /getLeaderboard/{startPosition}/{endPosition}?day=2026-11-30
```

- **`day`** (ISO date, UTC game day): selects that day's board. Optional; without it, today (UTC).
- **`score`** is the player's total for that day (absolute, not an increment).
- **`version`** is per player and per day: it starts at 1 for each new day and increases by one
  with every change of that day's total.
- **Rule:** an update is applied only if its `version` is greater than the stored one. An equal
  version is a duplicate and an older one is a late arrival; both are ignored.
- **An ignored update is not an error:** it still answers `200` with the stored state and the
  current position, so senders can retry freely.
- **Without `version`** the update is always applied, as in the original API, so existing callers
  keep working.

Response of the update:

```json
{ "applied": true, "score": 450, "version": 3, "position": 7 }
```

`applied` says whether this update changed the board; `score` and `version` are what the board
now stores; `position` is the player's rank including that score.

Response of `getLeaderboardPosition` (the original returns only the position):

```json
{ "playerId": "alice", "position": 4, "score": 1800 }
```

- It also returns the player's **score**, which `getPlayer` shows in the player's own entry; without
  it, the score would have to come from a second call.
- A player with **no score on that day** gets `404`. The backend reads this as "not on the board"
  (`leaderboard.player` is `null`, nothing is `degraded`); any other error counts as a failure.

`getLeaderboard` returns `[{ "playerId": "alice", "score": 1800 }, …]` in rank order, as in the
original, and fewer entries (or none) when the board is shorter than the range.

The reads take `day` so that one `getPlayer` response describes one day: the start counts, the
player's position and the top 10 all use the day `getPlayer` determined from our clock, even if the
Leaderboard's clock has already passed midnight (or hasn't yet).

**Battle endpoints use `POST`**, because they change state.

**Config: the format of `getConfig`.** The task only says it "returns one json containing levels, max
attempts per day, etc". We assume one entry per level; `maxAttemptsPerDay` is per level, because
`startBattle` enforces "a daily maximum number of battles allowed per level". `maxScore` is our
addition (the "etc"), so `completeBattle` can reject impossible scores:

```json
{ "levels": [ { "id": 1, "name": "Frozen Outpost", "maxAttemptsPerDay": 5, "maxScore": 1000 } ] }
```

A config without levels, with duplicate level ids, a level without a name or with a negative limit is
refused, and the last good config stays in use.

**getPlayer: `levels[].maxAttemptsPerDay` is added.** The task asks for the level id, name and
today's starts; the daily limit is returned too, so a client can show "1 of 3". `maxScore` is not
returned (it is stored with each battle when it starts).

All other APIs are used unchanged. Improvements that would help further are listed under next
steps.

---

## Assumptions

| Assumption | Where it matters |
|---|---|
| The game day is the UTC calendar day | Daily limits, daily totals, daily leaderboard |
| A few seconds of staleness is acceptable for config, top 10, news and names (exact values in the table above) | Caches; set a TTL to `0` to disable |
| `maxScore` per level comes from the config | Score validation |
| A battle must be completed within 1 hour of its start (not stated in the task). Configurable with `game.battle.max-duration`; keep it well below the relay's `game.sync.give-up-after` (2 days) | `completeBattle` answers `410 BATTLE_EXPIRED` after it, so old days' totals and leaderboards stop changing |
| Players log in with an identity provider that issues JWTs (RS256, `sub` = playerId, `aud` = `snowprint-game-api`) and publishes its public keys as a JWK set; the mock issues tokens to anyone | Security; the token's `sub` must match the URL's `playerId` |
| Ties on the leaderboard are ordered by player id (mock) | Ranking |
| Calls from the backend to the Leaderboard, Profile, News and Config services need no API key or token: they run on an internal network, and the task describes them without authentication | Outgoing calls carry no credentials; the mocks accept any request (see next steps) |

---

## Testing

`./mvnw verify` runs the unit and integration tests:

- **Concurrency:** 20 parallel `startBattle` with a limit of 3 → exactly 3 succeed; 10 parallel
  completions of one battle → the score is counted once; 8 parallel starts with one
  `Idempotency-Key` → one battle.
- **Time:** a battle across midnight counts for its start day; the limit resets on the next UTC
  day; an expired battle → `410` (fixed, movable clock).
- **Failures:** Leaderboard down → `PENDING`, then the relay delivers once it recovers; slow News →
  `getPlayer` stays fast and reports `degraded`; Config down after a restart → the snapshot is
  used; a delivered update is removed from the outbox but a newer pending one stays; updates of
  days past the relay window are abandoned and removed without being sent.
- **Security:** no token, or one that is expired, badly signed, from another issuer, for another
  API, without a subject or without an expiry → `401`; another player's token → `403` on every
  endpoint, and nothing is written; an unknown route with a valid token → `403`; a hanging key
  endpoint fails the request within the timeout with `503`; the switch turns it off.
- **Units:** cache freshness rules, leaderboard slicing, versioned updates in the mock.

Integration tests run against a real Postgres (Testcontainers), not H2: correctness depends on
Postgres's `INSERT … ON CONFLICT … RETURNING` and its row locking, which H2 doesn't reproduce.

## Load test

```bash
docker run --rm -i --network snowprint_default -e BASE_URL=http://nginx:8080 \
  -e AUTH_URL=http://mock-services:8081 -e RATE=1000 -e DURATION=60s grafana/k6 run - < load-test/k6.js
```

Mix: 70% of iterations call `getPlayer`, 30% play a full battle (`startBattle` +
`completeBattle`), so about 54% of requests are `getPlayer`; every request carries
a JWT. Each virtual user plays 10 players of its own and fetches each player's token once from the
mock token issuer. Measured with authentication on, on one laptop (MacBook M1 Pro; nginx, 2
backends, Postgres, the mocks and k6 all in Docker Desktop with 10 CPUs), right after a fresh
`docker compose up --build`, then once more on the warm stack:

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

The first run's tail comes from its first few seconds: JVMs that haven't been optimized yet by the
JIT compiler, plus 6,450 token requests to the mock issuer at once while every virtual user fetched
its tokens. Once warm, the same setup answers with p99 under 30 ms. Verifying the JWT on every
request doesn't show up in these numbers: it is a local signature check with a cached key.

The numbers measure one laptop running everything; the tail latency mostly comes from the shared
CPU and the mock. Throughput scales by adding backend instances (they are stateless) and
Postgres capacity.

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

Open `http://localhost:3000` (no login, local only). Prometheus scrapes `/actuator/prometheus` on
each backend every 5 s (directly, not through nginx, so both instances are counted). The
provisioned "Game backend" dashboard shows, over time: requests/s, p95 latency and responses by
status per endpoint; WARN/ERROR log lines; database connections (active, idle, waiting); the
relay's delivered/failed/abandoned rows; circuit breakers that are open or half-open; calls to each
service (successful, failed, rejected); free bulkhead slots; JVM heap. Run the load test while it
is open to watch e.g. a cold start. Without the profile nothing changes; single metrics are also at
`GET /actuator/metrics/<name>`. Grafana's community dashboards (e.g. "JVM (Micrometer)") can be
imported by ID for more JVM detail.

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
- Data retention for the tables that grow every day (see below).
- Change events from Config/Profile/News to invalidate caches immediately instead of TTLs.
- API improvements: a batch display-name call (one call instead of ~15 per `getPlayer`) and a
  "players around me" leaderboard query.
- Production monitoring: alerts (e.g. abandoned updates, open circuit breakers, connection waits,
  p99 latency), and `/actuator` on a separate management port that the public load balancer
  doesn't route (today nginx forwards it, which is fine only locally).
- Load tests on production-like hardware, with the backend and Postgres scaled independently.

### Data retention

Nothing is deleted today except `leaderboard_sync` rows, which are removed once delivered or
abandoned. Queries stay fast as the tables grow (all are key or index lookups); the cost shows
up after months as disk, index size, vacuum and backup time. Not built yet on purpose: how long to
keep the data is a product/legal decision, and where the deletion runs depends on the platform.

| Table | Grows with | The game needs it for | Removable after (minimum) |
|---|---|---|---|
| `battle` | every battle (the largest table) | open battles until completed or expired (`max-duration`, 1 h); replays of a repeated `startBattle`/`completeBattle` | 1 day; longer for support, anti-cheat or analytics |
| `daily_level_starts` | player × level × day played | the daily limit, today only | 1 day |
| `daily_score` | player × day played | today's total; the relay may re-send it within `give-up-after` | `give-up-after` + 1 day; longer as score history |
| `player`, `config_snapshot` | players / fixed | identity, `lastActive` / config fallback | not time-based (deleting players is account deletion) |

How, in two stages:
1. **Batch deletes** — `DELETE … WHERE id IN (SELECT … WHERE day < :cutoff LIMIT 10000)`, repeated
   until a batch is smaller, spread over the day. Needs an index on `day` per table and autovacuum
   tuned for `battle`; deleted space is reused, so tables stop growing at about retention × daily
   volume. Retention per table as settings, off unless set, with the minimums above enforced.
2. **Daily partitions** for `battle` and the daily tables once volume makes the deletes' WAL and
   vacuum load noticeable: removing a day becomes an instant `DROP` of its partition (e.g. with
   `pg_partman`). Needs `day` in the primary keys and the idempotency constraint.

Where it runs: the service that owns the schema owns its data's lifecycle, so not a separate
service with its own code writing to these tables. Either the backend's own code started as a
separate scheduled job (e.g. the same image with a retention profile as a Kubernetes CronJob, off
the request path and run once, not on every instance), or the SQL scheduled in the database
(`pg_cron`, `pg_partman`) if the managed Postgres supports it.

## Project layout

```text
game-backend/     the service (Spring Boot), Flyway schema, unit + integration tests, Dockerfile
mock-services/    Leaderboard, Profile, News, Config mocks with injectable latency/failures,
                  and a mock token issuer (JWTs + JWKS)
nginx/            load balancer config for the two backend instances
load-test/        k6 script
monitoring/       optional Prometheus + Grafana config and dashboard (compose profile `monitoring`)
docker-compose.yml
```
