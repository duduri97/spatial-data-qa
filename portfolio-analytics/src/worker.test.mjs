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

test('records GeekNews visits and coordinate copies in the test dataset slice', async () => {
  for (const event of ['page_open', 'qa_crs_result_copied']) {
    const result = await run({ ...base, event, source: 'geeknews' });
    assert.equal(result.response.status, 204);
    assert.deepEqual(result.writes, [{
      indexes: ['qa:test'],
      blobs: ['qa', event, 'geeknews', 'test', 'default', 'none'],
      doubles: [1, 0],
    }]);
  }
});

test('records portal and standalone tool visits from Google and Naver search engines', async () => {
  const r1 = await run({ ...base, site: 'portal', event: 'portal_search', source: 'naver' });
  assert.equal(r1.response.status, 204);
  assert.deepEqual(r1.writes, [{
    indexes: ['portal:test'],
    blobs: ['portal', 'portal_search', 'naver', 'test', 'default', 'none'],
    doubles: [1, 0],
  }]);

  const r2 = await run({ ...base, site: 'tools', event: 'share_link_copied', source: 'google', entry: 'wkt' });
  assert.equal(r2.response.status, 204);
  assert.deepEqual(r2.writes, [{
    indexes: ['tools:test'],
    blobs: ['tools', 'share_link_copied', 'google', 'test', 'wkt', 'none'],
    doubles: [1, 0],
  }]);

  for (const src of ['remember', 'wanted', 'linkedin', 'jumpit', 'jobkorea', 'saramin', 'jobplanet', 'rallit']) {
    const r3 = await run({ ...base, site: 'portal', event: 'page_open', source: src });
    assert.equal(r3.response.status, 204);
  }
});

test('records the world and the map viewer as their own sites, and visits from the resume PDF and the world', async () => {
  for (const site of ['world', 'map']) {
    for (const event of ['page_open', 'first_action', 'active_15s', 'active_30s']) {
      const { response, writes } = await run({ ...base, site, event, source: 'pdf' });
      assert.equal(response.status, 204);
      assert.deepEqual(writes[0].blobs, [site, event, 'pdf', 'test', 'default', 'none']);
    }
    for (const extra of [{ event: 'portal_search' }, { entry: 'crs' }]) {
      const rejected = await run({ ...base, site, ...extra });
      assert.equal(rejected.response.status, 400);
      assert.equal(rejected.writes.length, 0);
    }
  }
  for (const site of ['portal', 'tools', 'qa', 'twin', 'map']) {
    for (const source of ['pdf', 'world']) {
      assert.equal((await run({ ...base, site, source })).response.status, 204);
    }
  }
});

test('records how far someone got in the world: which building, which story', async () => {
  const world = { ...base, site: 'world' };
  const good = [
    ['world_card_opened', 'twin'], ['world_card_opened', 'map'], ['world_project_opened', 'qa'],
    ['world_try_started', 'sql'], ['world_try_completed', 'twin'], ['world_try_started', 'api'], ['world_try_completed', 'map'],
    ['world_story_started', 'creation'], ['world_story_completed', 'jonah'],
    ['world_story_started', 'sower'], ['world_story_started', 'babel'], ['world_story_completed', 'joseph'], ['world_story_started', 'star'], ['world_story_completed', 'star'],
    ['world_story_started', 'atlas'], ['world_story_completed', 'atlas'],
    ['world_story_started', 'outage'], ['world_story_completed', 'outage'],
    ['world_try_started', 'rewind'], ['world_try_completed', 'stale'], ['world_try_started', 'resume'], ['world_try_completed', 'halt'], ['world_try_completed', 'split'],
    ['world_story_started', 'elijah'], ['world_story_completed', 'nehemiah'], ['world_story_completed', 'david'],
    ['world_story_started', 'emmaus'], ['world_story_completed', 'shore'], ['world_story_completed', 'ruth'],
    ['world_guide_completed', 'tour'], ['world_guide_completed', 'story'],
    ['world_photo_saved', 'save'], ['world_photo_saved', 'share'], ['world_language_used', 'ko'], ['world_language_used', 'en'],
  ];
  for (const [event, scenario] of good) {
    const { response, writes } = await run({ ...world, event, scenario });
    assert.equal(response.status, 204, `${event} ${scenario}`);
    assert.deepEqual(writes, [{ indexes: ['world:test'], blobs: ['world', event, 'direct', 'test', 'default', scenario], doubles: [1, 0] }]);
  }
  for (const bad of [
    { event: 'world_card_opened' }, // which building is required
    { event: 'world_card_opened', scenario: 'jonah' },
    { event: 'world_story_started', scenario: 'qa' },
    { event: 'world_story_started', scenario: 'free text' },
    { event: 'world_try_started', scenario: 'atlas' }, // a story, not a building
    { event: 'world_try_completed' },
    { event: 'world_card_opened', scenario: 'rewind' }, // a step of a story, not a building
    { event: 'world_try_started', scenario: 'outage' },
    { event: 'world_guide_completed', scenario: 'none' },
    { event: 'world_photo_saved', scenario: 'none' },
    { event: 'world_language_used', scenario: 'ja' },
    { event: 'page_open', scenario: 'twin' },
    { event: 'world_card_opened', scenario: 'qa', site: 'portal' },
  ]) {
    const { response, writes } = await run({ ...world, ...bad });
    assert.equal(response.status, 400, JSON.stringify(bad));
    assert.equal(writes.length, 0);
  }
});

test('converter events are scoped to CRS and refuse raw inputs', async () => {
  for (const event of ['crs_result_copied', 'crs_csv_download', 'crs_completed']) {
    const data = { ...base, site: 'tools', entry: 'crs', event };
    const { response, writes } = await run(data);
    assert.equal(response.status, 204);
    assert.deepEqual(writes[0].blobs, ['tools', event, 'direct', 'test', 'crs', 'none']);
    for (const extra of [{entry:'default'}, {entry:'wkt'}, {site:'qa'}, {x: 127}, {csv:'sample'}]) {
      const rejected = await run({ ...data, ...extra });
      assert.equal(rejected.response.status, 400);
      assert.equal(rejected.writes.length, 0);
    }
  }
});

test('rejects unknown data, oversized payloads and other apps; honors privacy headers', async () => {
  for (const [body, headers, expected] of [
    [{ ...base, coordinates: [0, 1] }, {}, 400],
    [{ ...base, source: 'a'.repeat(512) }, {}, 400],
    [{ ...base, event: 'twin_equipment_selected' }, {}, 400],
    [{ ...base, site: 'twin', event: 'qa_crs_result_copied' }, {}, 400],
    [base, { origin: 'https://other.example' }, 403],
    [base, { 'Sec-GPC': '1' }, 204],
    [base, { DNT: '1' }, 204],
  ]) {
    const result = await run(body, headers);
    assert.equal(result.response.status, expected);
    assert.equal(result.writes.length, 0);
  }
});
