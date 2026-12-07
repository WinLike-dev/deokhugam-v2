import http from 'k6/http';
import { check, sleep } from 'k6';
import { BASE_URL, SUMMARY_TREND_STATS, pickRandom, targets } from './lib/config.js';
import { buildSummary } from './lib/summary.js';

export const options = {
  vus: Number(__ENV.VUS || 5),
  duration: __ENV.DURATION || '10s',
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<1000'],
  },
};

export default function () {
  const bookId = pickRandom(targets.hotBookIds);

  const health = http.get(`${BASE_URL}/actuator/health`, { tags: { endpoint: 'health' } });
  check(health, { 'health 200': (r) => r.status === 200 });

  const popularBooks = http.get(`${BASE_URL}/api/books/popular?period=DAILY&direction=ASC&limit=20`, {
    tags: { endpoint: 'books_popular' },
  });
  check(popularBooks, { 'popular books 200': (r) => r.status === 200 });

  const popularReviews = http.get(
    `${BASE_URL}/api/reviews/popular?period=DAILY&direction=DESC&limit=20`,
    { tags: { endpoint: 'reviews_popular' } }
  );
  check(popularReviews, { 'popular reviews 200': (r) => r.status === 200 });

  const powerUsers = http.get(`${BASE_URL}/api/users/power?period=DAILY&direction=DESC&limit=20`, {
    tags: { endpoint: 'users_power' },
  });
  check(powerUsers, { 'power users 200': (r) => r.status === 200 });

  const bookDetail = http.get(`${BASE_URL}/api/books/${bookId}`, {
    tags: { endpoint: 'book_detail' },
  });
  check(bookDetail, { 'book detail 200': (r) => r.status === 200 });

  sleep(0.2);
}

export function handleSummary(data) {
  return buildSummary('00-smoke', data);
}
