// Load test: a mix of the three endpoints at a constant request rate.
//
//   docker run --rm -i --network snowprint_default -e BASE_URL=http://nginx:8080 \
//     -e RATE=1000 -e DURATION=60s grafana/k6 run - < load-test/k6.js
//
// 70% of iterations open the player screen (getPlayer); 30% play a battle (startBattle, then
// completeBattle). Daily limits make some starts return 429 by design, so 429 is not an error.
import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PLAYERS = parseInt(__ENV.PLAYERS || '20000', 10);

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
        http_req_failed: ['rate<0.01'],
        'http_req_duration{endpoint:getPlayer}': ['p(95)<300', 'p(99)<600'],
        'http_req_duration{endpoint:startBattle}': ['p(95)<200'],
        'http_req_duration{endpoint:completeBattle}': ['p(95)<300'],
    },
};

http.setResponseCallback(http.expectedStatuses({ min: 200, max: 299 }, 429));

export default function () {
    const playerId = `player-${Math.floor(Math.random() * PLAYERS)}`;

    if (Math.random() < 0.7) {
        const res = http.get(`${BASE_URL}/getPlayer/${playerId}`, { tags: { endpoint: 'getPlayer' } });
        check(res, { 'getPlayer 200': (r) => r.status === 200 });
        return;
    }

    const levelId = 1 + Math.floor(Math.random() * 4);
    const start = http.post(`${BASE_URL}/startBattle/${playerId}/levelId/${levelId}`, null,
        { tags: { endpoint: 'startBattle' } });
    check(start, { 'startBattle 200 or 429': (r) => r.status === 200 || r.status === 429 });
    if (start.status !== 200) {
        return;
    }
    const battleId = start.json('battleId');
    const score = Math.floor(Math.random() * 1000);
    const complete = http.post(`${BASE_URL}/completeBattle/${playerId}/battleId/${battleId}/score/${score}`, null,
        { tags: { endpoint: 'completeBattle' } });
    check(complete, { 'completeBattle 200': (r) => r.status === 200 });
}
