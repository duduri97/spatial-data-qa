const ORIGIN = 'https://duduri97.github.io';
const MAX_BYTES = 512;
const COMMON_EVENTS = new Set(['page_open', 'active_15s', 'active_30s', 'first_action']);
const CRS_EVENTS = new Set(['crs_result_copied', 'crs_csv_download', 'crs_completed']);
const SITE_EVENTS = new Map([
  ['qa', new Set(['qa_issue_selected', 'qa_repair_succeeded', 'qa_crs_result_copied', 'qa_profiler_used'])],
  ['twin', new Set(['twin_preset_selected', 'twin_equipment_selected', 'twin_replay_started', 'twin_valve_simulated', 'twin_mission_completed'])],
  ['portal', new Set(['portal_search', 'portal_preview_opened', 'qa_crs_result_copied'])],
  ['tools', new Set(['tool_used', 'share_link_copied', 'qa_crs_result_copied'])],
  ['world', new Set(['world_card_opened', 'world_project_opened', 'world_try_started', 'world_try_completed', 'world_story_started', 'world_story_completed', 'world_guide_completed', 'world_photo_saved', 'world_language_used'])],
  ['map', new Set()],
]);
const SOURCES = new Set([
  'direct', 'github', 'notion', 'blog', 'portfolio', 'geeknews',
  'google', 'naver', 'reddit', 'devto', 'okky',
  'remember', 'wanted', 'linkedin', 'jumpit', 'jobkorea', 'saramin', 'jobplanet', 'rallit',
  'pdf', 'world',
  'other',
]);
const PRESETS = new Set(['subsurface', 'parallel', 'filter', 'monitor', 'replay', 'reconcile', 'auth']);
const WORLD_BUILDINGS = new Set(['twin', 'qa', 'api', 'sql', 'map']);
// Every building has a thirty-second try inside; the last five are the steps of the story 'outage'.
const WORLD_TRIES = new Set([...WORLD_BUILDINGS, 'rewind', 'stale', 'resume', 'halt', 'split']);
const WORLD_STORIES = new Set([
  'creation', 'noah', 'sea', 'cana', 'bread', 'samaritan', 'sheep', 'home',
  'zacchaeus', 'water', 'jonah', 'sower', 'babel', 'joseph', 'star', 'elijah', 'nehemiah', 'david',
  'emmaus', 'shore', 'ruth',
  // The stories through the five project buildings.
  'atlas', 'outage',
]);
// Events that say which one: any other event must send 'none'.
const SCENARIOS = new Map([
  ['twin_preset_selected', PRESETS],
  ['world_card_opened', WORLD_BUILDINGS],
  ['world_project_opened', WORLD_BUILDINGS],
  ['world_try_started', WORLD_TRIES],
  ['world_try_completed', WORLD_TRIES],
  ['world_story_started', WORLD_STORIES],
  ['world_story_completed', WORLD_STORIES],
  ['world_guide_completed', new Set(['tour', 'story'])],
  ['world_photo_saved', new Set(['save', 'share'])],
  ['world_language_used', new Set(['ko', 'en'])],
]);
const TOOL_ENTRIES = new Set(['default', 'crs', 'wkt', 'explain', 'hikaricp', 'geojson-qa', 'crypto']);
const ENVIRONMENTS = new Set(['production', 'test']);
const HEADERS = {
  'Access-Control-Allow-Origin': ORIGIN,
  'Access-Control-Allow-Methods': 'POST, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type',
  'Cache-Control': 'no-store',
  'Vary': 'Origin',
};

function validEvent(data) {
  if (data === null || typeof data !== 'object' || Object.keys(data).length !== 6) return false;
  const { site, event, source, environment, entry, scenario } = data;
  const events = SITE_EVENTS.get(site);
  const validEntry =
    entry === 'default' ||
    (site === 'twin' && PRESETS.has(entry)) ||
    (site === 'tools' && TOOL_ENTRIES.has(entry));
  const isConverterEvent = site === 'tools' && entry === 'crs' && CRS_EVENTS.has(event);
  return events && (COMMON_EVENTS.has(event) || events.has(event) || isConverterEvent) &&
    SOURCES.has(source) && ENVIRONMENTS.has(environment) &&
    validEntry &&
    (SCENARIOS.has(event) ? SCENARIOS.get(event).has(scenario) : scenario === 'none');
}

async function readEvent(request) {
  if (Number(request.headers.get('content-length')) > MAX_BYTES || !request.body) return undefined;
  const reader = request.body.getReader();
  const decoder = new TextDecoder();
  let text = '';
  let length = 0;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    length += value.byteLength;
    if (length > MAX_BYTES) {
      await reader.cancel();
      return undefined;
    }
    text += decoder.decode(value, { stream: true });
  }
  return JSON.parse(text + decoder.decode());
}

export default {
  async fetch(request, env) {
    if (new URL(request.url).pathname !== '/event') return new Response(null, { status: 404 });
    if (request.headers.get('origin') !== ORIGIN) return new Response(null, { status: 403 });
    const respond = (status) => new Response(null, { status, headers: HEADERS });
    if (request.method === 'OPTIONS') return respond(204);
    if (request.method !== 'POST') return respond(405);
    if (request.headers.get('Sec-GPC') === '1' || request.headers.get('DNT') === '1') return respond(204);
    if (!request.headers.get('content-type')?.toLowerCase().startsWith('text/plain')) return respond(415);

    const data = await readEvent(request).catch(() => undefined);
    if (!validEvent(data)) return respond(400);

    const { site, event, source, environment, entry, scenario } = data;
    env.METRICS.writeDataPoint({
      indexes: [`${site}:${environment}`],
      blobs: [site, event, source, environment, entry, scenario],
      doubles: [1, event === 'active_15s' ? 15 : 0],
    });
    return respond(204);
  },
};
