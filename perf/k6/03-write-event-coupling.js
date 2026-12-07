import http from 'k6/http';
import { check, sleep } from 'k6';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { SharedArray } from 'k6/data';

// MODE=coupling: 100명이 같은 작성자의 서로 다른 20개 리뷰에 좋아요/댓글을 섞어 동시 요청
// MODE=lost_update: 20명이 최대 5회씩 댓글을 요청해 생성 건수와 작성자 통계 증가분을 대조
// MODE=unlike_check: 한 사용자가 좋아요를 켰다 끄며 취소 시 차감 여부를 확인
const mode = __ENV.MODE || 'coupling';
const baseUrl = __ENV.BASE_URL || 'http://localhost:8080';
const targets = new SharedArray('event-coupling-targets', () => [
  JSON.parse(open(__ENV.EVENT_TARGETS || '../results/event-coupling-targets.json')),
])[0];

const outcomes = new Counter('outcomes');
const outcomeNames = ['2xx', '4xx', '5xx', 'no_response', 'other'];

const scenarios = {
  coupling: {
    coupling_mixed: {
      executor: 'constant-vus',
      exec: 'coupling',
      vus: 100,
      duration: __ENV.COUPLING_DURATION || '20s',
      gracefulStop: '10s',
    },
  },
  lost_update: {
    lost_update_comments: {
      executor: 'per-vu-iterations',
      exec: 'lostUpdate',
      vus: 20,
      iterations: 5,
      maxDuration: '120s',
    },
  },
  unlike_check: {
    unlike_toggle: {
      executor: 'per-vu-iterations',
      exec: 'unlikeCheck',
      vus: 1,
      iterations: 1,
      maxDuration: '30s',
    },
  },
}[mode];

if (!scenarios) {
  throw new Error(`지원하지 않는 MODE입니다: ${mode}`);
}
const measured = Object.keys(scenarios);

export const options = {
  scenarios,
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  thresholds: Object.fromEntries(
    measured.flatMap((scenario) => [
      [`http_req_duration{scenario:${scenario}}`, ['min>=0']],
      [`http_reqs{scenario:${scenario}}`, ['count>=0']],
      ...outcomeNames.map((name) => [`outcomes{scenario:${scenario},outcome:${name}}`, ['count>=0']]),
    ])
  ),
};

export function setup() {
  const requiredActors = scenarios[measured[0]].vus;
  if (!targets.reviewIds?.length || targets.actors?.length < requiredActors ||
      !targets.actors?.slice(0, requiredActors).every((actor) => actor.token)) {
    throw new Error(`대상 리뷰와 유효한 사용자 토큰 ${requiredActors}개가 필요합니다`);
  }
}

function headers(actor) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${actor.token}` };
}

function record(response) {
  let outcome = 'other';
  if (response.status === 0) {
    outcome = 'no_response';
  } else if (response.status >= 200 && response.status < 300) {
    outcome = '2xx';
  } else if (response.status >= 500) {
    outcome = '5xx';
  } else if (response.status >= 400) {
    outcome = '4xx';
  }
  outcomes.add(1, { outcome });
}

function postLike(actor, reviewId) {
  return http.post(`${baseUrl}/api/reviews/${reviewId}/like`, null, { headers: headers(actor) });
}

function postComment(actor, reviewId, content) {
  const body = JSON.stringify({ reviewId, content });
  return http.post(`${baseUrl}/api/comments`, body, { headers: headers(actor) });
}

function likedIs(response, expected) {
  try {
    return response.status === 200 && response.json('liked') === expected;
  } catch (error) {
    return false;
  }
}

// 같은 시점에 요청이 몰리도록 시나리오 시작 1초 뒤로 맞춘다
function alignStart() {
  const wait = exec.scenario.startTime + 1000 - Date.now();
  if (wait > 0) {
    sleep(wait / 1000);
  }
}

function actorAt(index) {
  return targets.actors[index % targets.actors.length];
}

export function coupling() {
  const vu = exec.vu.idInTest - 1;
  const iteration = exec.vu.iterationInInstance;
  const actor = actorAt(vu);
  const reviewId = targets.reviewIds[(vu + iteration) % targets.reviewIds.length];
  // VU 홀짝으로 좋아요/댓글을 50:50으로 나눈다
  const response =
    vu % 2 === 0
      ? postLike(actor, reviewId)
      : postComment(actor, reviewId, `perf-eda-c-${vu}-${iteration}`);
  check(response, { 'coupling 2xx': (r) => r.status >= 200 && r.status < 300 });
  record(response);
}

export function lostUpdate() {
  const vu = exec.vu.idInTest - 1;
  const iteration = exec.vu.iterationInInstance;
  if (iteration === 0) {
    alignStart();
  }
  const actor = actorAt(vu);
  const reviewId = targets.reviewIds[(vu + iteration) % targets.reviewIds.length];
  const response = postComment(actor, reviewId, `perf-eda-l-${vu}-${iteration}`);
  check(response, { 'comment created': (r) => r.status === 201 });
  record(response);
}

export function unlikeCheck() {
  const actor = actorAt(0);
  const reviewId = targets.reviewIds[0];
  const added = postLike(actor, reviewId);
  check(added, { 'like added': (r) => likedIs(r, true) });
  record(added);
  const removed = postLike(actor, reviewId);
  check(removed, { 'like removed': (r) => likedIs(r, false) });
  record(removed);
}

function value(data, metric, key) {
  return data.metrics[metric]?.values?.[key] ?? null;
}

export function handleSummary(data) {
  const result = { label: __ENV.LABEL || mode, mode, timestamp: new Date().toISOString(), scenarios: {} };
  const lines = ['', `=== k6 summary: 03-${mode} (${result.label}) ===`];
  const measuredSeconds = (data.state?.testRunDurationMs ?? 0) / 1000;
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
    const rps = measuredSeconds > 0 ? requests / measuredSeconds : null;
    result.scenarios[scenario] = { requests, rps, outcomes: counts, latencyMs: latency };
    const fmt = (v) => (v === null ? '-' : v.toFixed(2));
    lines.push(
      `${scenario}: requests=${requests} rps=${rps === null ? '-' : rps.toFixed(2)} ` +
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
