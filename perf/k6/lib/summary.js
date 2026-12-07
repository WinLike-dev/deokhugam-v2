function metricValue(data, name, key) {
  const metric = data.metrics[name];
  if (!metric || !metric.values || metric.values[key] === undefined) {
    return null;
  }
  return metric.values[key];
}

function fmt(value, unit = '') {
  if (value === null || value === undefined || Number.isNaN(value)) {
    return '-';
  }
  return `${Number(value).toFixed(2)}${unit}`;
}

export function buildSummary(scenarioName, data) {
  const rps = metricValue(data, 'http_reqs', 'rate');
  const totalReqs = metricValue(data, 'http_reqs', 'count');
  const failRate = metricValue(data, 'http_req_failed', 'rate');
  const avg = metricValue(data, 'http_req_duration', 'avg');
  const p50 = metricValue(data, 'http_req_duration', 'med');
  const p95 = metricValue(data, 'http_req_duration', 'p(95)');
  const p99 = metricValue(data, 'http_req_duration', 'p(99)');
  const max = metricValue(data, 'http_req_duration', 'max');
  const checksRate = metricValue(data, 'checks', 'rate');

  const lines = [
    '',
    `=== k6 summary: ${scenarioName} ===`,
    `requests : ${totalReqs ?? 0} (${fmt(rps, ' req/s')})`,
    `failed   : ${fmt((failRate ?? 0) * 100, '%')} | checks: ${fmt((checksRate ?? 0) * 100, '%')}`,
    `latency  : avg=${fmt(avg, 'ms')} p50=${fmt(p50, 'ms')} p95=${fmt(p95, 'ms')} p99=${fmt(p99, 'ms')} max=${fmt(max, 'ms')}`,
    '',
  ];

  const out = { stdout: lines.join('\n') };
  if (__ENV.SUMMARY_JSON) {
    out[__ENV.SUMMARY_JSON] = JSON.stringify(
      {
        scenario: scenarioName,
        timestamp: new Date().toISOString(),
        requests: totalReqs,
        rps,
        failRate,
        checksRate,
        latencyMs: { avg, p50, p95, p99, max },
      },
      null,
      2
    );
  }
  return out;
}
