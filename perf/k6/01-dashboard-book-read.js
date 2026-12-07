import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { BASE_URL, SUMMARY_TREND_STATS, pickRandom, targets } from './lib/config.js';
import { buildSummary } from './lib/summary.js';

const hotBooks = targets.hotBookIds.slice(0, 20);
const periods = ['DAILY', 'WEEKLY', 'MONTHLY', 'ALL_TIME'];
const vus = Number(__ENV.VUS || 150);
const duration = __ENV.DURATION || '30s';
const warmup = __ENV.WARMUP || '10s';
const measured = '{scenario:measure}';
const durationSeconds = toSeconds(duration);
const trackWindows = __ENV.STAMPEDE_WINDOWS === 'true';
const windows = trackWindows ? Array.from({ length: Math.ceil(durationSeconds) }, (_, i) => i) : [];
const latencyMetric = 'http_req_duration';

function toSeconds(value) {
  const unitSeconds = { h: 3600, m: 60, s: 1, ms: 0.001 };
  const parts = value.match(/\d+(?:\.\d+)?(?:ms|h|m|s)/g);
  if (!parts || parts.join('') !== value) {
    throw new Error(`지원하지 않는 DURATION 값: ${value}`);
  }
  return parts.reduce((total, part) => total + parseFloat(part) * unitSeconds[part.match(/[a-z]+$/)[0]], 0);
}

export const options = {
  scenarios: {
    warmup: { executor: 'constant-vus', vus, duration: warmup, gracefulStop: '0s' },
    measure: { executor: 'constant-vus', vus, startTime: warmup, duration },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: {
    ['http_req_failed' + measured]: ['rate<0.01'],
    ['checks' + measured]: ['rate>0.99'],
    ['http_req_duration' + measured]: ['min>=0'],
    ['http_reqs' + measured]: ['count>0'],
    ...Object.fromEntries(windows.map((second) => [`${latencyMetric}{second:${second}}`, ['min>=0']])),
  },
};

export default function () {
  const period = pickRandom(periods);
  const [endpoint, path] = pickRandom([
    ['books_popular', `books/popular?period=${period}&direction=ASC&limit=20`],
    ['reviews_popular', `reviews/popular?period=${period}&direction=DESC&limit=20`],
    ['users_power', `users/power?period=${period}&direction=DESC&limit=20`],
    ['book_detail', `books/${pickRandom(hotBooks)}`],
  ]);
  const tags = { endpoint, name: endpoint };
  if (trackWindows && exec.scenario.name === 'measure') {
    tags.second = String(Math.floor((Date.now() - exec.scenario.startTime) / 1000));
  }
  const response = http.get(`${BASE_URL}/api/${path}`, { tags });
  check(response, {
    [`${endpoint} 200 + payload`]: (r) => r.status === 200 &&
      (endpoint === 'book_detail' ? Boolean(r.json('id')) : r.json('content').length > 0),
  });
}

export function handleSummary(data) {
  const metrics = {};
  for (const name of ['http_req_duration', 'http_reqs', 'http_req_failed', 'checks']) {
    metrics[name] = data.metrics[name + measured];
  }
  metrics.http_reqs.values.rate = metrics.http_reqs.values.count / durationSeconds;
  const summary = buildSummary(__ENV.LABEL || '01-dashboard-book-read', { metrics });
  if (trackWindows && __ENV.SUMMARY_JSON) {
    const result = JSON.parse(summary[__ENV.SUMMARY_JSON]);
    result.latencyBySecond = windows.map((second) => {
      const values = data.metrics[`${latencyMetric}{second:${second}}`]?.values;
      return { second, p95: values?.['p(95)'], p99: values?.['p(99)'] };
    });
    summary[__ENV.SUMMARY_JSON] = JSON.stringify(result, null, 2);
  }
  return summary;
}
