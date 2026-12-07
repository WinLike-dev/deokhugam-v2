import http from 'k6/http';
import { check } from 'k6';
import { Counter, Rate } from 'k6/metrics';
import { BASE_URL, SUMMARY_TREND_STATS, pickRandom } from './lib/config.js';
import { buildSummary } from './lib/summary.js';

// 도서 검색: 부분일치(QueryDSL도 매칭)와 띄어쓰기·설명·출판사 키워드를 섞어 ILIKE와 ES+Nori를 비교
const bookKeywords = [
  '자바프로그래밍',
  '스프링부트',
  '데이터베이스설계',
  '분산시스템',
  '도메인주도개발',
  '자바 프로그래밍',
  '스프링 부트',
  '데이터베이스 설계',
  '분산 시스템',
  '성능 튜닝',
  '장애 대응',
];
// 리뷰 검색: 부분일치와 띄어쓰기·조사 변형을 섞어 Nori 분석기 차이를 드러낸다
const reviewKeywords = [
  '트래픽 병목',
  '스프링부트',
  '인덱스',
  '동시성 제어',
  '리팩터링',
  '자바 프로그래밍',
  '데이터베이스 설계',
  '트래픽 병목이',
  '실행 계획을',
];
const endpoints = ['books_search', 'reviews_search'];
const outcomeNames = ['2xx', '4xx', '5xx', 'no_response', 'other'];

const vus = Number(__ENV.VUS || 100);
const warmup = __ENV.WARMUP || '5s';
const duration = __ENV.DURATION || '25s';
const label = __ENV.LABEL || '04-book-review-search';
const measured = '{scenario:measure}';
const durationSeconds = toSeconds(duration);

// 검색 결과 0건 비율과 응답 상태를 엔드포인트별로 따로 집계한다
const searchOutcomes = new Counter('search_outcomes');
const zeroHitRate = new Rate('zero_hit_rate');

function toSeconds(value) {
  const unitSeconds = { h: 3600, m: 60, s: 1, ms: 0.001 };
  const parts = value.match(/\d+(?:\.\d+)?(?:ms|h|m|s)/g);
  if (!parts || parts.join('') !== value) {
    throw new Error(`지원하지 않는 DURATION 값: ${value}`);
  }
  return parts.reduce((total, part) => total + parseFloat(part) * unitSeconds[part.match(/[a-z]+$/)[0]], 0);
}

// 태그 순서에 의존하지 않도록 부분집합으로 찾는다
function tagged(data, base, tags) {
  const fragments = Object.entries(tags).map(([key, value]) => `${key}:${value}`);
  const name = Object.keys(data.metrics).find(
    (key) => key.startsWith(`${base}{`) && fragments.every((fragment) => key.includes(fragment))
  );
  return name ? data.metrics[name] : undefined;
}

function classify(status) {
  if (status === 0) return 'no_response';
  if (status >= 200 && status < 300) return '2xx';
  if (status >= 500) return '5xx';
  if (status >= 400) return '4xx';
  return 'other';
}

export const options = {
  scenarios: {
    warmup: { executor: 'constant-vus', vus, duration: warmup, gracefulStop: '0s' },
    measure: { executor: 'constant-vus', vus, startTime: warmup, duration },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: {
    [`http_req_failed${measured}`]: ['rate<0.01'],
    [`checks${measured}`]: ['rate>0.99'],
    [`http_req_duration${measured}`]: ['min>=0'],
    [`http_reqs${measured}`]: ['count>0'],
    // handleSummary에서 읽는 하위 메트릭을 materialize 시키는 용도
    ...Object.fromEntries(
      endpoints.flatMap((endpoint) => [
        [`http_req_duration{scenario:measure,endpoint:${endpoint}}`, ['min>=0']],
        [`http_reqs{scenario:measure,endpoint:${endpoint}}`, ['count>=0']],
        [`zero_hit_rate{scenario:measure,endpoint:${endpoint}}`, ['rate>=0']],
        ...outcomeNames.map((outcome) => [
          `search_outcomes{scenario:measure,endpoint:${endpoint},outcome:${outcome}}`,
          ['count>=0'],
        ]),
      ])
    ),
  },
};

export default function () {
  const isBook = Math.random() < 0.5;
  const endpoint = isBook ? 'books_search' : 'reviews_search';
  const keyword = pickRandom(isBook ? bookKeywords : reviewKeywords);
  const path = isBook
    ? `books?keyword=${encodeURIComponent(keyword)}&orderBy=title&direction=DESC&limit=20`
    : `reviews?keyword=${encodeURIComponent(keyword)}&orderBy=createdAt&direction=DESC&limit=20`;
  const response = http.get(`${BASE_URL}/api/${path}`, { tags: { endpoint, name: endpoint } });

  check(response, {
    [`${endpoint} 200 + content`]: (r) => r.status === 200 && Array.isArray(r.json('content')),
  });

  let zeroHit = false;
  try {
    zeroHit = response.status === 200 && (response.json('content') || []).length === 0;
  } catch (error) {
    zeroHit = false;
  }
  zeroHitRate.add(zeroHit ? 1 : 0, { endpoint });
  searchOutcomes.add(1, { endpoint, outcome: classify(response.status) });
}

function value(data, metric, key) {
  return data.metrics[metric]?.values?.[key] ?? null;
}

function fmt(value) {
  return value === null || value === undefined || Number.isNaN(value) ? null : Number(value.toFixed(2));
}

function endpointStats(data, endpoint) {
  const duration = tagged(data, 'http_req_duration', { scenario: 'measure', endpoint })?.values;
  const requests = tagged(data, 'http_reqs', { scenario: 'measure', endpoint })?.values?.count ?? 0;
  const counts = Object.fromEntries(
    outcomeNames.map((outcome) => [
      outcome,
      tagged(data, 'search_outcomes', { scenario: 'measure', endpoint, outcome })?.values?.count ?? 0,
    ])
  );
  const zero = tagged(data, 'zero_hit_rate', { scenario: 'measure', endpoint })?.values;
  return {
    requests,
    rps: durationSeconds > 0 ? fmt(requests / durationSeconds) : null,
    '2xx': counts['2xx'],
    '4xx': counts['4xx'],
    '5xx': counts['5xx'],
    latencyMs: {
      avg: fmt(duration?.avg),
      p50: fmt(duration?.med),
      p95: fmt(duration?.['p(95)']),
      p99: fmt(duration?.['p(99)']),
      max: fmt(duration?.max),
    },
    zeroHitRate: fmt(zero?.rate),
  };
}

export function handleSummary(data) {
  const metrics = {};
  for (const name of ['http_req_duration', 'http_reqs', 'http_req_failed', 'checks']) {
    metrics[name] = data.metrics[name + measured];
  }
  const requests = value(data, `http_reqs${measured}`, 'count') ?? 0;
  if (metrics.http_reqs) {
    metrics.http_reqs.values.rate = durationSeconds > 0 ? requests / durationSeconds : 0;
  }

  const summary = buildSummary(label, { metrics });
  const raw = __ENV.SUMMARY_JSON ? summary[__ENV.SUMMARY_JSON] : undefined;
  const result = raw ? JSON.parse(raw) : { scenario: label, timestamp: new Date().toISOString() };

  const stats = { endpoints: {} };
  for (const endpoint of endpoints) {
    stats.endpoints[endpoint] = endpointStats(data, endpoint);
  }
  const sum = (endpoint, key) => stats.endpoints[endpoint][key] ?? 0;
  const zeroPasses = endpoints.reduce(
    (total, endpoint) => total + (tagged(data, 'zero_hit_rate', { scenario: 'measure', endpoint })?.values?.passes ?? 0),
    0
  );
  const zeroTotal = endpoints.reduce((total, endpoint) => {
    const values = tagged(data, 'zero_hit_rate', { scenario: 'measure', endpoint })?.values;
    return total + (values ? values.passes + values.fails : 0);
  }, 0);

  result.outcomes = {
    '2xx': endpoints.reduce((total, endpoint) => total + sum(endpoint, '2xx'), 0),
    '4xx': endpoints.reduce((total, endpoint) => total + sum(endpoint, '4xx'), 0),
    '5xx': endpoints.reduce((total, endpoint) => total + sum(endpoint, '5xx'), 0),
  };
  result.zeroHitRate = zeroTotal > 0 ? fmt(zeroPasses / zeroTotal) : null;
  result.endpoints = stats.endpoints;

  const lines = [
    '',
    `overall : 2xx=${result.outcomes['2xx']} 4xx=${result.outcomes['4xx']} 5xx=${result.outcomes['5xx']} ` +
      `zero_hit_rate=${result.zeroHitRate ?? '-'}`,
  ];
  for (const endpoint of endpoints) {
    const s = stats.endpoints[endpoint];
    lines.push(
      `${endpoint}: requests=${s.requests} rps=${s.rps ?? '-'} 2xx=${s['2xx']} 4xx=${s['4xx']} 5xx=${s['5xx']}`,
      `  latency avg=${s.latencyMs.avg ?? '-'} p50=${s.latencyMs.p50 ?? '-'} p95=${s.latencyMs.p95 ?? '-'} ` +
        `p99=${s.latencyMs.p99 ?? '-'} max=${s.latencyMs.max ?? '-'} zero_hit_rate=${s.zeroHitRate ?? '-'}`
    );
  }
  lines.push('');

  const out = { stdout: summary.stdout + lines.join('\n') };
  if (__ENV.SUMMARY_JSON) {
    out[__ENV.SUMMARY_JSON] = JSON.stringify(result, null, 2);
  }
  return out;
}
