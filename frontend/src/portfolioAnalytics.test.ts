import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

function setupPage(href: string, localStorage?: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>) {
  const documentHandlers = new Map<string, (event: Event) => void>();
  const windowHandlers = new Map<string, () => void>();
  const page = {
    referrer: '',
    visibilityState: 'visible',
    addEventListener: (name: string, handler: (event: Event) => void) => documentHandlers.set(name, handler),
  };
  const fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
  vi.stubGlobal('window', {
    location: new URL(href),
    localStorage,
    setInterval,
    addEventListener: (name: string, handler: () => void) => windowHandlers.set(name, handler),
  });
  vi.stubGlobal('document', page);
  vi.stubGlobal('navigator', {});
  vi.stubGlobal('fetch', fetchMock);
  const activity = () => documentHandlers.get('pointerdown')?.({ isTrusted: true } as Event);
  const visible = (value: boolean) => {
    page.visibilityState = value ? 'visible' : 'hidden';
    documentHandlers.get('visibilitychange')?.(new Event('visibilitychange'));
  };
  const events = () => fetchMock.mock.calls.map(([, request]) => JSON.parse(request.body));
  return { activity, visible, events };
}

describe('public demo analytics', () => {
  beforeEach(() => {
    vi.resetModules();
    vi.useFakeTimers({ toFake: ['setInterval', 'performance'] });
    vi.stubEnv('VITE_PORTFOLIO_ANALYTICS_URL', 'https://collector.example/event');
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllEnvs();
    vi.unstubAllGlobals();
  });

  it('counts one page open and one of each action, with test records labeled separately', async () => {
    const page = setupPage('https://duduri97.github.io/realtime-3d-twin/?analytics=test&from=blog#preset=filter');
    const { startPortfolioAnalytics, trackPortfolioAction } = await import('./portfolioAnalytics');
    startPortfolioAnalytics('twin');
    startPortfolioAnalytics('twin');
    trackPortfolioAction('twin_preset_selected', 'replay');
    trackPortfolioAction('twin_preset_selected', 'filter');
    expect(page.events()).toEqual([
      { site: 'twin', event: 'page_open', environment: 'test', source: 'blog', entry: 'filter', scenario: 'none' },
      { site: 'twin', event: 'first_action', environment: 'test', source: 'blog', entry: 'filter', scenario: 'none' },
      { site: 'twin', event: 'twin_preset_selected', environment: 'test', source: 'blog', entry: 'filter', scenario: 'replay' },
    ]);
  });

  it('records the first successful coordinate copy separately from existing QA actions', async () => {
    const page = setupPage('https://duduri97.github.io/spatial-data-qa/?from=geeknews&analytics=test#crs-tools');
    const { startPortfolioAnalytics, trackCoordinateResultCopy, trackPortfolioAction } = await import('./portfolioAnalytics');
    startPortfolioAnalytics('qa');
    trackCoordinateResultCopy();
    trackCoordinateResultCopy();
    trackPortfolioAction('qa_issue_selected');
    const metadata = { site: 'qa', environment: 'test', source: 'geeknews', entry: 'default', scenario: 'none' };
    expect(page.events()).toEqual([
      { ...metadata, event: 'page_open' },
      { ...metadata, event: 'qa_crs_result_copied' },
      { ...metadata, event: 'first_action' },
      { ...metadata, event: 'qa_issue_selected' },
    ]);
  });

  it('keeps visits from the resume PDF and the portfolio world apart from direct visits', async () => {
    for (const source of ['pdf', 'world']) {
      vi.resetModules();
      const page = setupPage(`https://duduri97.github.io/spatial-data-qa/?from=${source}`);
      (await import('./portfolioAnalytics')).startPortfolioAnalytics('qa');
      expect(page.events().map((event) => event.source)).toEqual([source]);
    }
  });

  it('pauses timing when hidden and stops counting after the inactivity window', async () => {
    const page = setupPage('https://duduri97.github.io/spatial-data-qa/');
    const { startPortfolioAnalytics } = await import('./portfolioAnalytics');
    startPortfolioAnalytics('qa');
    vi.advanceTimersByTime(60_000);
    expect(page.events().map(({ event }) => event)).toEqual(['page_open']);
    page.activity();
    vi.advanceTimersByTime(16_000);
    page.visible(false);
    vi.advanceTimersByTime(60_000);
    expect(page.events().map(({ event }) => event)).toEqual(['page_open', 'active_15s']);
    page.visible(true);
    page.activity();
    vi.advanceTimersByTime(70_000);
    expect(page.events().map(({ event }) => event)).toEqual(['page_open', 'active_15s', 'active_15s', 'active_30s', 'active_15s']);
  });

  it('respects opt-out and does not collect from local or other origins', async () => {
    const optedOut = setupPage('https://duduri97.github.io/spatial-data-qa/?analytics=off');
    const { startPortfolioAnalytics } = await import('./portfolioAnalytics');
    startPortfolioAnalytics('qa');
    expect(optedOut.events()).toEqual([]);
    const local = setupPage('http://localhost:4174/spatial-data-qa/');
    startPortfolioAnalytics('qa');
    expect(local.events()).toEqual([]);
  });

  it('keeps the owner browser out of the counts after analytics=off until analytics=on', async () => {
    const stored = new Map<string, string>();
    const storage = {
      getItem: (key: string) => stored.get(key) ?? null,
      setItem: (key: string, value: string) => void stored.set(key, value),
      removeItem: (key: string) => void stored.delete(key),
    };
    const open = async (href: string) => {
      vi.resetModules();
      const page = setupPage(href, storage);
      (await import('./portfolioAnalytics')).startPortfolioAnalytics('qa');
      return page.events().map(({ event }) => event);
    };
    expect(await open('https://duduri97.github.io/spatial-data-qa/?analytics=off')).toEqual([]);
    expect(await open('https://duduri97.github.io/spatial-data-qa/?from=github')).toEqual([]);
    expect(await open('https://duduri97.github.io/spatial-data-qa/?analytics=test')).toEqual(['page_open']);
    expect(await open('https://duduri97.github.io/spatial-data-qa/?analytics=on')).toEqual(['page_open']);
    expect(await open('https://duduri97.github.io/spatial-data-qa/')).toEqual(['page_open']);
  });
});
