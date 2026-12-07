import http from 'k6/http';
import { check, sleep } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { SharedArray } from 'k6/data';
import { BASE_URL, SUMMARY_TREND_STATS } from './lib/config.js';

// MODE=review: 서로 다른 50명이 같은 도서에 동시 작성 + 한 사용자가 같은 도서에 동시 10회 작성
// MODE=like: 100명이 같은 리뷰에 좋아요 토글을 반복
const mode = __ENV.MODE || 'review';
const likeDuration = __ENV.LIKE_DURATION || '25s';
const likeSeconds = Number.parseInt(likeDuration, 10);
const targets = new SharedArray('lock-contention-targets', () => [
  JSON.parse(open(__ENV.CONTENTION_TARGETS || '../results/lock-contention-targets.json')),
])[0];

const outcomes = new Counter('outcomes');
const outcomeNames = ['2xx', 'REVIEW_ALREADY_EXISTS', 'COMMON_CONFLICT', '5xx', 'other'];
const measured = {
  review: ['review_same_book', 'review_duplicate'],
  like: ['like_hot_review'],
}[mode];

const warmupScenario = {
  executor: 'constant-vus',
  exec: 'warmup',
  vus: 10,
  duration: '5s',
  gracefulStop: '10s',
};

const scenarios = {
  review: {
    warmup: warmupScenario,
    review_same_book: {
      executor: 'per-vu-iterations',
      exec: 'reviewSameBook',
      vus: 50,
      iterations: 1,
      startTime: '6s',
      maxDuration: '60s',
    },
    review_duplicate: {
      executor: 'per-vu-iterations',
      exec: 'reviewDuplicate',
      vus: 10,
      iterations: 1,
      startTime: '15s',
      maxDuration: '60s',
    },
  },
  like: {
    warmup: warmupScenario,
    like_hot_review: {
      executor: 'constant-vus',
      exec: 'likeHotReview',
      vus: targets.likeUsers.length,
      startTime: '6s',
      duration: likeDuration,
    },
  },
}[mode];

export const options = {
  scenarios,
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: Object.fromEntries(
    measured.flatMap((scenario) => [
      [`http_req_duration{scenario:${scenario}}`, ['min>=0']],
      [`http_reqs{scenario:${scenario}}`, ['count>=0']],
      ...outcomeNames.map((name) => [`outcomes{scenario:${scenario},outcome:${name}}`, ['count>=0']]),
    ])
  ),
};

function headers(user) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${user.token}` };
}

function record(response) {
  let outcome = 'other';
  if (response.status >= 200 && response.status < 300) {
    outcome = '2xx';
  } else if (response.status >= 500 || response.status === 0) {
    outcome = '5xx';
  } else if (response.status === 409) {
    const code = response.json('code');
    outcome = outcomeNames.includes(code) ? code : 'other';
  }
  outcomes.add(1, { outcome });
  return outcome;
}

// 같은 시나리오의 VU가 같은 시각에 요청을 보내도록 시작 1초 뒤로 맞춘다
function alignStart() {
  const wait = exec.scenario.startTime + 1000 - Date.now();
  if (wait > 0) {
    sleep(wait / 1000);
  }
}

function createReview(user, index) {
  const body = JSON.stringify({
    bookId: targets.bookId,
    rating: (index % 5) + 1,
    content: `동시 작성 리뷰 ${index}`,
  });
  return http.post(`${BASE_URL}/api/reviews`, body, { headers: headers(user) });
}

export function warmup() {
  const user = targets.likeUsers[exec.vu.idInTest % targets.likeUsers.length];
  const list = http.get(`${BASE_URL}/api/reviews?bookId=${targets.bookId}&limit=20`, {
    headers: headers(user),
  });
  const detail = http.get(`${BASE_URL}/api/reviews/${targets.reviewId}`, { headers: headers(user) });
  check(list, { 'warmup list 200': (r) => r.status === 200 });
  check(detail, { 'warmup detail 200': (r) => r.status === 200 });
}

export function reviewSameBook() {
  const index = exec.scenario.iterationInTest;
  const user = targets.reviewUsers[index];
  alignStart();
  const response = createReview(user, index);
  check(response, { 'review created or conflict': (r) => r.status === 201 || r.status === 409 });
  record(response);
}

export function reviewDuplicate() {
  const user = targets.reviewUsers[targets.reviewUsers.length - 1];
  alignStart();
  const response = createReview(user, exec.scenario.iterationInTest);
  check(response, { 'duplicate created or conflict': (r) => r.status === 201 || r.status === 409 });
  record(response);
}

export function likeHotReview() {
  const user = targets.likeUsers[(exec.vu.idInTest - 1) % targets.likeUsers.length];
  const response = http.post(`${BASE_URL}/api/reviews/${targets.reviewId}/like`, null, {
    headers: headers(user),
  });
  check(response, { 'like 200': (r) => r.status === 200 });
  record(response);
}

function value(data, metric, key) {
  return data.metrics[metric]?.values?.[key] ?? null;
}

export function handleSummary(data) {
  const result = { label: __ENV.LABEL || mode, mode, timestamp: new Date().toISOString(), scenarios: {} };
  const lines = ['', `=== k6 summary: 02-${mode} (${result.label}) ===`];
  for (const scenario of measured) {
    const duration = `http_req_duration{scenario:${scenario}}`;
    const requests = value(data, `http_reqs{scenario:${scenario}}`, 'count') ?? 0;
    const counts = Object.fromEntries(
      outcomeNames.map((name) => [name, value(data, `outcomes{scenario:${scenario},outcome:${name}}`, 'count') ?? 0])
    );
    const latency = {
      avg: value(data, duration, 'avg'),
      p50: value(data, duration, 'med'),
      p95: value(data, duration, 'p(95)'),
      p99: value(data, duration, 'p(99)'),
      max: value(data, duration, 'max'),
    };
    const rps = scenario === 'like_hot_review' ? requests / likeSeconds : null;
    result.scenarios[scenario] = { requests, rps, outcomes: counts, latencyMs: latency };
    const fmt = (v) => (v === null ? '-' : v.toFixed(2));
    lines.push(
      `${scenario}: requests=${requests}${rps === null ? '' : ` rps=${rps.toFixed(2)}`} ` +
        Object.entries(counts).map(([k, v]) => `${k}=${v}`).join(' '),
      `  latency avg=${fmt(latency.avg)} p50=${fmt(latency.p50)} p95=${fmt(latency.p95)} ` +
        `p99=${fmt(latency.p99)} max=${fmt(latency.max)}`
    );
  }
  lines.push('');
  const out = { stdout: lines.join('\n') };
  if (__ENV.SUMMARY_JSON) {
    out[__ENV.SUMMARY_JSON] = JSON.stringify(result, null, 2);
  }
  return out;
}
