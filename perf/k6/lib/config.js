import { SharedArray } from 'k6/data';

export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
export const AUTH_MODE = __ENV.AUTH_MODE || 'legacy'; // legacy | jwt
export const ACCESS_TOKEN = __ENV.ACCESS_TOKEN || '';
export const SUMMARY_TREND_STATS = ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'];

const TARGETS_PATH = __ENV.TARGETS_PATH || '../../seed/targets.json';

export const targets = new SharedArray('seed-targets', () => {
  const parsed = JSON.parse(open(TARGETS_PATH));
  return [parsed];
})[0];

export function pickRandom(items) {
  return items[Math.floor(Math.random() * items.length)];
}

export function authHeaders(userId, token = ACCESS_TOKEN) {
  const headers = { 'Content-Type': 'application/json' };
  if (AUTH_MODE === 'jwt' && token) {
    headers['Authorization'] = `Bearer ${token}`;
  } else if (userId) {
    headers['Deokhugam-Request-User-ID'] = userId;
  }
  return headers;
}
