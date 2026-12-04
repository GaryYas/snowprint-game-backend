// Load test: a mix of the three endpoints at a constant request rate.
//
//   docker run --rm -i --network snowprint_default -e BASE_URL=http://nginx:8080 \
//     -e AUTH_URL=http://mock-services:8081 -e RATE=1000 -e DURATION=60s grafana/k6 run - < load-test/k6.js
//
// 70% of iterations open the player screen (getPlayer); 30% play a battle (startBattle, then
// completeBattle). Daily limits make some starts return 429 by design, so 429 is not an error.
//
// Each request gets a fixed `name` tag (the URL pattern), so k6 groups its metrics per endpoint
// instead of creating a time series for every player id and battle id in the URL.
//
// Every request carries an access token for its player. Each virtual user plays a small set of its
// own players and fetches each player's token once from the mock token issuer, so token requests
// are a negligible share of the load (and are excluded from the thresholds).
import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const AUTH_URL = __ENV.AUTH_URL || 'http://localhost:8081';
const PLAYERS_PER_VU = parseInt(__ENV.PLAYERS_PER_VU || '10', 10);

export const options = {
    scenarios: {
        mixed: {
            executor: 'constant-arrival-rate',
            rate: parseInt(__ENV.RATE || '1000', 10),
            timeUnit: '1s',
            duration: __ENV.DURATION || '60s',
            preAllocatedVUs: 200,
            maxVUs: 2000,
        },
    },
    thresholds: {
        'http_req_failed{endpoint:getPlayer}': ['rate<0.01'],
        'http_req_failed{endpoint:startBattle}': ['rate<0.01'],
        'http_req_failed{endpoint:completeBattle}': ['rate<0.01'],
        'http_req_duration{endpoint:getPlayer}': ['p(95)<300', 'p(99)<600'],
        'http_req_duration{endpoint:startBattle}': ['p(95)<200'],
        'http_req_duration{endpoint:completeBattle}': ['p(95)<300'],
    },
};

http.setResponseCallback(http.expectedStatuses({ min: 200, max: 299 }, 429));

const tokens = {};   // per virtual user: playerId → access token

function auth(playerId) {
    if (!tokens[playerId]) {
        const res = http.post(`${AUTH_URL}/auth/token/${playerId}`, null,
            { tags: { endpoint: 'token', name: '/auth/token/{playerId}' } });
        tokens[playerId] = res.json('accessToken');
    }
    return { Authorization: `Bearer ${tokens[playerId]}` };
}

export default function () {
    const playerId = `player-${__VU}-${Math.floor(Math.random() * PLAYERS_PER_VU)}`;
    const headers = auth(playerId);

    if (Math.random() < 0.7) {
        const res = http.get(`${BASE_URL}/getPlayer/${playerId}`,
            { headers, tags: { endpoint: 'getPlayer', name: '/getPlayer/{playerId}' } });
        check(res, { 'getPlayer 200': (r) => r.status === 200 });
        return;
    }

    const levelId = 1 + Math.floor(Math.random() * 4);
    const start = http.post(`${BASE_URL}/startBattle/${playerId}/levelId/${levelId}`, null,
        { headers, tags: { endpoint: 'startBattle', name: '/startBattle/{playerId}/levelId/{levelId}' } });
    check(start, { 'startBattle 200 or 429': (r) => r.status === 200 || r.status === 429 });
    if (start.status !== 200) {
        return;
    }
    const battleId = start.json('battleId');
    const score = Math.floor(Math.random() * 1000);
    const complete = http.post(`${BASE_URL}/completeBattle/${playerId}/battleId/${battleId}/score/${score}`, null,
        { headers, tags: { endpoint: 'completeBattle',
                           name: '/completeBattle/{playerId}/battleId/{battleId}/score/{score}' } });
    check(complete, { 'completeBattle 200': (r) => r.status === 200 });
}
