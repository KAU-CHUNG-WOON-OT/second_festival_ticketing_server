// 티켓 발급 부하 테스트
// 실행은 run.sh가 한다: ./loadtest/run.sh <시나리오> [재고]
//
// 시나리오
//   burst1000 : 서로 다른 사용자 1,000명이 동시에 1번씩 요청
//   burst3000 : 서로 다른 사용자 3,000명이 동시에 1번씩 요청 (1학기에 46% 실패했던 규모)
//   semester1 : 1학기 EC2 테스트와 같은 조건. VU 500개가 1,001건을 나눠 보내고, 토큰은 VU 기준이라 한 사용자가 약 2번 요청
//   warmup    : 측정 전 JIT 워밍업 (다른 이벤트, 다른 사용자)
//
// 토큰은 인증 서버와 같은 클레임 구조로 k6가 직접 서명한다 (HS256, 서버와 같은 테스트 시크릿).
import http from 'k6/http';
import { check } from 'k6';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const EVENT_ID = __ENV.EVENT_ID || 'day1';
const SCENARIO = __ENV.SCENARIO || 'burst1000';
const USER_OFFSET = Number(__ENV.USER_OFFSET || 0);
const JWT_SECRET = __ENV.JWT_SECRET;
const RESULT_FILE = __ENV.RESULT_FILE || '';

const SCENARIOS = {
  burst1000: { executor: 'per-vu-iterations', vus: 1000, iterations: 1, maxDuration: '60s' },
  burst3000: { executor: 'per-vu-iterations', vus: 3000, iterations: 1, maxDuration: '60s' },
  semester1: { executor: 'shared-iterations', vus: 500, iterations: 1001, maxDuration: '60s' },
  warmup: { executor: 'shared-iterations', vus: 50, iterations: 3000, maxDuration: '120s' },
};

export const options = {
  scenarios: { [SCENARIO]: SCENARIOS[SCENARIO] },
  // 매진(410)은 정상 응답이다. 실패율(http_req_failed)에서 빼기 위해 기대 상태로 둔다
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};
http.setResponseCallback(http.expectedStatuses(200, 410));

const issued = new Counter('result_issued');
const alreadyIssued = new Counter('result_already_issued');
const soldOut = new Counter('result_sold_out');
const rateLimited = new Counter('result_rate_limited');
const unexpected = new Counter('result_unexpected');

const HEADER = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));

function b64url(text) {
  return encoding.b64encode(text, 'rawurl');
}

function token(userId) {
  const now = Math.floor(Date.now() / 1000);
  const payload = b64url(JSON.stringify({
    sub: String(userId), userId, role: 'ROLE_USER', studentType: 'UNDERGRADUATE',
    iss: 'auth-backend', iat: now, exp: now + 3600,
  }));
  const signature = crypto.hmac('sha256', JWT_SECRET, `${HEADER}.${payload}`, 'base64rawurl');
  return `${HEADER}.${payload}.${signature}`;
}

function userId() {
  if (SCENARIO === 'warmup') {
    return USER_OFFSET + exec.scenario.iterationInTest + 1;
  }
  return USER_OFFSET + exec.vu.idInTest;
}

export default function () {
  const res = http.post(`${BASE_URL}/api/tickets/events/${EVENT_ID}`, null, {
    headers: { Authorization: `Bearer ${token(userId())}` },
    timeout: '30s',
  });

  if (res.status === 200) {
    const status = res.json('data.status');
    (status === 'ISSUED' ? issued : alreadyIssued).add(1);
  } else if (res.status === 410) {
    soldOut.add(1);
  } else if (res.status === 429) {
    rateLimited.add(1);
  } else {
    unexpected.add(1);
    if (Math.random() < 0.05) {
      console.log(`unexpected status=${res.status} body=${res.body}`);
    }
  }
  check(res, { '200 또는 410': (r) => r.status === 200 || r.status === 410 });
}

export function handleSummary(data) {
  const m = data.metrics;
  const count = (name) => (m[name] ? m[name].values.count : 0);
  const trend = (name) => (m[name] ? m[name].values : {});
  const fmt = (v) => (v === undefined ? '-' : v.toFixed(2));
  const d = trend('http_req_duration');

  const result = {
    scenario: SCENARIO,
    eventId: EVENT_ID,
    requests: count('http_reqs'),
    durationMs: data.state.testRunDurationMs,
    failedRate: m.http_req_failed ? m.http_req_failed.values.rate : null,
    outcomes: {
      issued: count('result_issued'),
      alreadyIssued: count('result_already_issued'),
      soldOut: count('result_sold_out'),
      rateLimited: count('result_rate_limited'),
      unexpected: count('result_unexpected'),
    },
    phasesMs: {
      total: d,
      blocked: trend('http_req_blocked'),
      connecting: trend('http_req_connecting'),
      sending: trend('http_req_sending'),
      waiting: trend('http_req_waiting'),
      receiving: trend('http_req_receiving'),
    },
  };

  const text = `
=== ${SCENARIO} (${EVENT_ID}) ===
요청 ${result.requests}건 / ${(result.durationMs / 1000).toFixed(2)}초
결과  발급 ${result.outcomes.issued} · 이미 발급 ${result.outcomes.alreadyIssued} · 매진 ${result.outcomes.soldOut} · 요청 제한 ${result.outcomes.rateLimited} · 기타 ${result.outcomes.unexpected}
응답 시간(ms)  p50 ${fmt(d.med)} · p90 ${fmt(d['p(90)'])} · p95 ${fmt(d['p(95)'])} · p99 ${fmt(d['p(99)'])} · max ${fmt(d.max)}
  연결 p95 ${fmt(trend('http_req_connecting')['p(95)'])} · 서버 대기(waiting) p95 ${fmt(trend('http_req_waiting')['p(95)'])}
`;
  const out = { stdout: text };
  if (RESULT_FILE) {
    out[RESULT_FILE] = JSON.stringify(result, null, 2);
  }
  return out;
}
