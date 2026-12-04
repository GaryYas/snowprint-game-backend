# Design details

The details behind the [README](README.md).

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

-- player: created on first contact, last_active moved forward at most every 30 s
INSERT INTO player (id, created_at, last_active) VALUES (:id, :now, :now)
ON CONFLICT (id) DO UPDATE SET last_active = EXCLUDED.last_active
WHERE player.last_active < :threshold;            -- threshold = now − 30 s
```

Completion works the same way: `UPDATE battle … WHERE status = 'STARTED' … RETURNING day`, so of
many parallel completions exactly one gets a row back. The player upsert runs at the start of every
endpoint: two first requests can't both insert the player, and comparing with `now − 30 s`
(`game.player.last-active-throttle`) means at most one row update per player every 30 s.

**Plain SQL through Spring's `JdbcClient`, no ORM:** these atomic `ON CONFLICT` and conditional
writes would need native SQL in an ORM anyway, and its usual "load, check, save" would race. Every
statement is visible in its repository, and `RETURNING` saves a round trip.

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
once, and that read starts a background reload (no timer: without reads nothing reloads). If the
reload fails, the **last known value** stays in use (10 min; names 24 h; the config until a newer
one loads), so an outage degrades freshness, not availability. Concurrent misses share one load.
Every TTL is configurable; `0` means "always call the service". Instances can disagree for about
one TTL; change events would remove that (README [next steps](README.md#next-steps-for-production)).

### 5. Resilience on every external call

- **Timeouts:** connect 200 ms, read 300 ms.
- **Bulkhead:** at most 200 concurrent calls per service; more fail immediately. Virtual threads
  would otherwise pile unlimited calls onto a slow service.
- **Circuit breaker:** after repeated failures, stop calling the service for 5 s and fail fast.
- **Retry:** one quick retry, only for safe calls (reads and versioned updates).
- **Partial responses:** after its database step, `getPlayer` waits at most 500 ms for the
  external parts; each part that fails or misses the deadline is listed in `degraded`.
- **Virtual threads** (`spring.threads.virtual.enabled: true`): requests and parallel calls use
  Spring Boot's shared executor, which without this setting is a small pool and would queue.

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
reorder. Returning the new position from the update saves a second call, which could be answered
from a ranking that doesn't include the score yet.

**Contract of the extended Leaderboard API** (implemented by the mock in `mock-services`):

```
POST /updateLeaderboardScore/{playerId}/score/{score}?day=2026-11-30&version=3
GET  /getLeaderboardPosition/{playerId}?day=2026-11-30
GET  /getLeaderboard/{startPosition}/{endPosition}?day=2026-11-30
```

- **`day`**: the UTC game day's board; optional, defaults to today.
- **`score`**: the player's total for that day (absolute, not an increment).
- **`version`**: per player and day, from 1, +1 with every change of that day's total. An update is
  applied only if its version is newer; a duplicate or late one still answers `200` with the
  stored state, so senders can retry freely. Without `version` the update is always applied, as in
  the original API.

The update answers `{ "applied": true, "score": 450, "version": 3, "position": 7 }`: whether it
changed the board, what the board now stores, and the player's rank including that score.

`getLeaderboardPosition` answers `{ "playerId": "alice", "position": 4, "score": 1800 }`: the score
is added (the original returns only the position) so `getPlayer` needs no second call. A player
with no score that day gets `404`, read as "not on the board" (not as `degraded`).

`getLeaderboard` is unchanged apart from `day`: entries in rank order, fewer when the board is short.

The reads take `day` so one `getPlayer` response describes one day, even if the Leaderboard's
clock is already past midnight.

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

All other APIs are used unchanged. Improvements that would help further are listed under the README's
[next steps](README.md#next-steps-for-production).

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
| Calls from the backend to the Leaderboard, Profile, News and Config services need no API key or token: they run on an internal network, and the task describes them without authentication | Outgoing calls carry no credentials; the mocks accept any request (see the README's next steps) |

---

## API details

**Interactive docs:** `/openapi.yaml` and `/swagger-ui.html` are open without a token
(`API_DOCS_ENABLED=false` closes them); `ApiDocsIT` fails if the file and the real endpoints differ.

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

## Code and data

### Packages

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

---

## Load-test setup

70% of iterations call `getPlayer`, 30% play a full battle, so about 54% of requests are
`getPlayer`; each virtual user plays 10 players and fetches each token once. Measured with
authentication on, on one laptop (MacBook M1 Pro; everything in Docker Desktop with 10 CPUs), right
after `docker compose up --build`, then again warm (results in the README). The cold tail comes from
unoptimized JVMs and 6,450 token requests at once; JWT checks are local and don't show up. Tail
latency mostly comes from the shared CPU; throughput scales with backend instances and Postgres.

---

## Data retention

Only `leaderboard_sync` rows are deleted today. Queries stay fast as tables grow (index lookups);
the cost shows up after months as disk, vacuum and backup time. Not built yet: how long to keep
data is a product/legal decision, and where deletion runs depends on the platform.

| Table | Grows with | The game needs it for | Removable after (minimum) |
|---|---|---|---|
| `battle` | every battle (the largest table) | open battles until completed or expired (`max-duration`, 1 h); replays of a repeated `startBattle`/`completeBattle` | 1 day; longer for support, anti-cheat or analytics |
| `daily_level_starts` | player × level × day played | the daily limit, today only | 1 day |
| `daily_score` | player × day played | today's total; the relay may re-send it within `give-up-after` | `give-up-after` + 1 day; longer as score history |
| `player`, `config_snapshot` | players / fixed | identity, `lastActive` / config fallback | not time-based (deleting players is account deletion) |

How, in two stages:
1. **Batch deletes** (`DELETE … WHERE id IN (SELECT … WHERE day < :cutoff LIMIT 10000)`, repeated),
   with an index on `day` and autovacuum tuned for `battle`; retention per table as settings, off
   unless set, minimums enforced.
2. **Daily partitions** once the deletes' WAL and vacuum load matter: a day is dropped instantly
   (e.g. `pg_partman`); needs `day` in the primary keys.

Where it runs: the schema owner owns the data's lifecycle, so not a separate service writing to
these tables, but the backend's own code as a scheduled job (e.g. a Kubernetes CronJob), or the
SQL scheduled in the database (`pg_cron`, `pg_partman`).
