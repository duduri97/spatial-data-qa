import assert from 'node:assert/strict';
import { test } from 'node:test';
import worker from './worker.mjs';

const page = 'https://duduri97.github.io';
const base = { site: 'qa', event: 'page_open', source: 'direct', environment: 'test', entry: 'default', scenario: 'none' };

function run(body, headers = {}, path = '/event') {
  const writes = [];
  const request = new Request(`https://analytics.example${path}`, {
    method: 'POST',
    headers: { origin: page, 'content-type': 'text/plain;charset=UTF-8', ...headers },
    body: JSON.stringify(body),
  });
  return worker.fetch(request, { METRICS: { writeDataPoint: (data) => writes.push(data) } })
    .then((response) => ({ response, writes }));
}

test('records accepted events, and a time interval contributes exactly 15 seconds', async () => {
  const result = await run({ ...base, site: 'twin', event: 'active_15s', entry: 'filter' });
  assert.equal(result.response.status, 204);
  assert.equal(result.response.headers.get('access-control-allow-origin'), page);
  assert.deepEqual(result.writes, [{
    indexes: ['twin:test'],
    blobs: ['twin', 'active_15s', 'direct', 'test', 'filter', 'none'],
    doubles: [1, 15],
  }]);
});

test('rejects unknown data, oversized payloads and other apps; honors privacy headers', async () => {
  for (const [body, headers, expected] of [
    [{ ...base, coordinates: [0, 1] }, {}, 400],
    [{ ...base, source: 'a'.repeat(512) }, {}, 400],
    [{ ...base, event: 'twin_equipment_selected' }, {}, 400],
    [base, { origin: 'https://other.example' }, 403],
    [base, { 'Sec-GPC': '1' }, 204],
    [base, { DNT: '1' }, 204],
  ]) {
    const result = await run(body, headers);
    assert.equal(result.response.status, expected);
    assert.equal(result.writes.length, 0);
  }
});
