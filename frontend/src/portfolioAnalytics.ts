type Site = 'qa' | 'twin';
type Action = 'qa_issue_selected' | 'qa_repair_succeeded' | 'qa_profiler_used' | 'twin_preset_selected' | 'twin_equipment_selected' | 'twin_replay_started' | 'twin_valve_simulated' | 'twin_mission_completed';
type EventName = Action | 'page_open' | 'active_15s' | 'active_30s' | 'first_action' | 'qa_crs_result_copied';

const SOURCES = new Set([
  'github', 'notion', 'blog', 'portfolio', 'geeknews',
  'google', 'naver', 'reddit', 'devto', 'okky',
  'remember', 'wanted', 'linkedin', 'jumpit', 'jobkorea', 'saramin', 'jobplanet', 'rallit',
  'pdf', 'world',
]);
const PRESETS = new Set(['subsurface', 'parallel', 'filter', 'monitor', 'replay', 'reconcile', 'auth']);
const ACTIVITY_WINDOW = 30_000;
const INTERVAL = 15_000;
const ACTIONS_SEEN = new Set<Action>();
let coordinateCopySeen = false;
const OPT_OUT_KEY = 'portfolio-analytics-opt-out';
let send: ((event: EventName, scenario?: string) => void) | undefined;

// The owner opens any demo once with ?analytics=off; this browser then stays out of the counts until ?analytics=on.
function optedOut(mode: string | null): boolean {
  try {
    const storage = window.localStorage;
    if (mode === 'off') storage.setItem(OPT_OUT_KEY, '1');
    if (mode === 'on') storage.removeItem(OPT_OUT_KEY);
    return mode === 'off' || (mode !== 'test' && storage.getItem(OPT_OUT_KEY) === '1');
  } catch {
    return mode === 'off';
  }
}

function inboundSource(url: URL, referrer: string): string {
  const marked = url.searchParams.get('from');
  if (marked && SOURCES.has(marked)) return marked;
  if (!referrer) return 'direct';
  try {
    const host = new URL(referrer).hostname;
    if (host === 'github.com' || host === 'www.github.com') return 'github';
    if (host === 'notion.so' || host.endsWith('.notion.so') || host.endsWith('.notion.site') || host === 'app.notion.com') return 'notion';
    if (host === 'dudurian.tistory.com') return 'blog';
    if (host === 'news.hada.io') return 'geeknews';
    if (host === 'duduri97.github.io') return 'portfolio';
    if (host === 'google.com' || host.endsWith('.google.com') || host.endsWith('.google.co.kr')) return 'google';
    if (host === 'naver.com' || host.endsWith('.naver.com')) return 'naver';
    if (host === 'reddit.com' || host.endsWith('.reddit.com')) return 'reddit';
    if (host === 'dev.to') return 'devto';
    if (host === 'okky.kr' || host.endsWith('.okky.kr')) return 'okky';
    if (host.includes('rememberapp.co.kr')) return 'remember';
    if (host.includes('wanted.co.kr')) return 'wanted';
    if (host.includes('linkedin.com') || host === 'lnkd.in') return 'linkedin';
    if (host.includes('jumpit.')) return 'jumpit';
    if (host.includes('jobkorea.co.kr')) return 'jobkorea';
    if (host.includes('saramin.co.kr')) return 'saramin';
    if (host.includes('jobplanet.co.kr')) return 'jobplanet';
    if (host.includes('rallit.com')) return 'rallit';
  } catch {
    return 'other';
  }
  return 'other';
}

export function startPortfolioAnalytics(site: Site) {
  const endpoint = import.meta.env.VITE_PORTFOLIO_ANALYTICS_URL;
  if (send || !endpoint || window.location.origin !== 'https://duduri97.github.io') return;
  const url = new URL(window.location.href);
  const mode = url.searchParams.get('analytics');
  if (optedOut(mode) || navigator.doNotTrack === '1' ||
      (navigator as Navigator & { globalPrivacyControl?: boolean }).globalPrivacyControl) return;

  const source = inboundSource(url, document.referrer);
  const environment = mode === 'test' ? 'test' : 'production';
  const preset = new URLSearchParams(url.hash.slice(1)).get('preset');
  const entry = site === 'twin' && preset && PRESETS.has(preset) ? preset : 'default';
  let open = false;
  let foreground = false;
  let lastInput = Number.NEGATIVE_INFINITY;
  let checkedAt = performance.now();
  let activeTime = 0;
  let emittedIntervals = 0;

  send = (event, scenario = 'none') => {
    void fetch(endpoint, {
      method: 'POST',
      body: JSON.stringify({ site, event, source, environment, entry, scenario }),
      credentials: 'omit',
      referrerPolicy: 'no-referrer',
      keepalive: true,
    }).catch(() => { /* The demo remains usable if collection is unavailable. */ });
  };

  function checkpoint(now: number) {
    if (foreground) activeTime += Math.max(0, Math.min(now, lastInput + ACTIVITY_WINDOW) - checkedAt);
    checkedAt = now;
    const intervals = Math.floor(activeTime / INTERVAL);
    while (emittedIntervals < intervals) {
      emittedIntervals += 1;
      send?.('active_15s');
      if (emittedIntervals === 2) send?.('active_30s');
    }
  }

  function show() {
    if (foreground || document.visibilityState !== 'visible') return;
    foreground = true;
    checkedAt = performance.now();
    if (!open) {
      open = true;
      send?.('page_open');
    }
  }

  function hide() {
    checkpoint(performance.now());
    foreground = false;
    lastInput = Number.NEGATIVE_INFINITY;
  }

  function recordInput(event: Event) {
    if (!event.isTrusted || !foreground || document.visibilityState !== 'visible') return;
    const now = performance.now();
    if (now - lastInput < 1_000) return;
    checkpoint(now);
    lastInput = now;
  }

  for (const event of ['pointerdown', 'keydown', 'wheel', 'touchstart']) {
    document.addEventListener(event, recordInput, { capture: true, passive: true });
  }
  document.addEventListener('visibilitychange', () => document.visibilityState === 'visible' ? show() : hide());
  window.addEventListener('pagehide', hide);
  window.addEventListener('pageshow', show);
  window.setInterval(() => checkpoint(performance.now()), 5_000);
  show();
}

export function trackPortfolioAction(event: Action, preset = 'none') {
  if (!send || document.visibilityState !== 'visible' || ACTIONS_SEEN.has(event)) return;
  if (ACTIONS_SEEN.size === 0) send('first_action');
  ACTIONS_SEEN.add(event);
  send(event, PRESETS.has(preset) ? preset : 'none');
}

export function trackCoordinateResultCopy() {
  if (!send || document.visibilityState !== 'visible' || coordinateCopySeen) return;
  coordinateCopySeen = true;
  send('qa_crs_result_copied');
}
