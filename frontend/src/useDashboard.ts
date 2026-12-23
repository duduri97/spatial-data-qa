import { useEffect, useRef, useState } from 'react';
import { trackPortfolioAction } from './portfolioAnalytics';
import {
  ApiError,
  computeDemoRepairPreview,
  computeDemoVersionDelta,
  DEMO,
  demoLayers,
  demoStart,
  layerApi,
  versionLabel,
} from './data';
import type {
  ActiveSnapshot,
  GatewaySyncStatus,
  PublicationAction,
  PublicationEvent,
  Receipt,
  RepairPreviewSummary,
  VersionDeltaSummary,
  VersionDetail,
  VersionSummary,
} from './data';
import type { LayerSummary } from './catalog';
import { collectOutcome, type Outcome } from './receipts';

interface Dashboard {
  active: ActiveSnapshot | null;
  versions: VersionSummary[];
  events: PublicationEvent[];
  syncStatuses: GatewaySyncStatus[];
  receipts: Receipt[];
}

const COLLECT_CHECK_MS = 1_000;
/** The server gives up on a run after two minutes. */
const COLLECT_CHECKS = 130;

const empty: Dashboard = { active: null, versions: [], events: [], syncStatuses: [], receipts: [] };
function example(layer: string): Dashboard {
  const { active, samples, events, syncStatuses, receipts } = demoLayers[layer];
  return { active, versions: samples, events, syncStatuses, receipts };
}

async function readDashboard(api: ReturnType<typeof layerApi>): Promise<Dashboard> {
  const [active, versions, events, syncStatuses, receipts] = await Promise.all([
    // A layer without a published version is not an error.
    api.active().catch((error: unknown) => {
      if (error instanceof ApiError && error.status === 404) return null;
      throw error;
    }),
    api.versions(),
    api.events(),
    api.syncStatuses().catch(() => []),
    api.receipts().catch(() => []),
  ]);
  return { active, versions, events, syncStatuses, receipts };
}

export function errorMessage(error: unknown): string {
  return error instanceof ApiError ? error.message : 'QA 서비스에 연결할 수 없습니다. 로컬 서비스가 실행 중인지 확인하세요.';
}

function resolveDemoDelta(layer: string, detail: VersionDetail): VersionDeltaSummary {
  const { samples } = demoLayers[layer];
  const idx = samples.findIndex((s) => s.versionId === detail.versionId);
  const base = idx >= 0 && idx + 1 < samples.length ? samples[idx + 1] : samples[samples.length - 1];
  return computeDemoVersionDelta(base, detail);
}

/** @param onReceived called when new data may have arrived, so the dataset list can show it is no longer late */
export function useDashboard({ code: layer, geometryKind }: LayerSummary, classified: boolean, onReceived: () => void) {
  const [api] = useState(() => layerApi(layer));
  const repairable = geometryKind === 'POLYGON';
  const [dashboard, setDashboard] = useState<Dashboard>(DEMO ? () => example(layer) : empty);
  const [review, setReview] = useState<VersionDetail | null>(DEMO ? () => demoStart(layer) : null);
  const [repairPreview, setRepairPreview] = useState<RepairPreviewSummary | null>(
    DEMO && repairable ? () => computeDemoRepairPreview(demoStart(layer)) : null
  );
  const [versionDelta, setVersionDelta] = useState<VersionDeltaSummary | null>(
    DEMO ? () => resolveDemoDelta(layer, demoStart(layer)) : null
  );
  const [selectedIssueIndex, setSelectedIssueIndex] = useState<number | null>(null);
  const [loading, setLoading] = useState(!DEMO);
  const [detailLoading, setDetailLoading] = useState(false);
  const [busy, setBusy] = useState<'upload' | 'publication' | 'repair' | 'collect' | null>(null);
  const [notice, setNotice] = useState<Outcome | null>(null);
  const detailRequest = useRef(0);
  const locked = useRef(false);
  const shown = useRef(true);

  useEffect(() => {
    shown.current = true;
    return () => { shown.current = false; };
  }, []);

  useEffect(() => {
    if (DEMO) return;
    let obsolete = false;
    readDashboard(api)
      .then((result) => { if (!obsolete) setDashboard(result); })
      .catch((error: unknown) => { if (!obsolete) setNotice({ tone: 'error', text: errorMessage(error) }); })
      .finally(() => { if (!obsolete) setLoading(false); });
    return () => { obsolete = true; };
  }, [api]);

  const { active, versions, events } = dashboard;
  const isActiveReview = review != null && review.versionId === active?.versionId;
  const wasPublished = review != null && events.some((event) =>
    event.versionId === review.versionId || event.previousVersionId === review.versionId,
  );
  const revision = active?.revision ?? 0;
  const canPublish = !DEMO && classified && review?.status === 'PASSED' && !isActiveReview;
  const action: PublicationAction = wasPublished ? 'ROLLBACK' : 'PUBLISH';

  async function refresh() {
    if (loading || locked.current) return;
    locked.current = true;
    setLoading(true);
    try {
      setDashboard(await readDashboard(api));
      onReceived();
      setNotice(null);
    } catch (error: unknown) {
      setNotice({ tone: 'error', text: errorMessage(error) });
    } finally {
      setLoading(false);
      locked.current = false;
    }
  }

  async function loadVersion(id: string) {
    if (busy || (locked.current && !loading)) return;
    const current = ++detailRequest.current;
    setSelectedIssueIndex(null);
    setReview(null);
    setDetailLoading(true);
    setNotice(null);
    try {
      const detail = DEMO ? demoLayers[layer].samples.find((sample) => sample.versionId === id) : await api.version(id);
      if (!detail) throw new Error('Sample version missing');
      const repair = !repairable ? null : DEMO
        ? computeDemoRepairPreview(detail)
        : await api.repairPreview(id).catch(() => null);
      const delta = DEMO
        ? resolveDemoDelta(layer, detail)
        : await api.versionDelta(id).catch(() => null);
      if (current === detailRequest.current) {
        setReview(detail);
        setRepairPreview(repair);
        setVersionDelta(delta);
        return true;
      }
    } catch (error: unknown) {
      if (current === detailRequest.current) setNotice({ tone: 'error', text: errorMessage(error) });
    } finally {
      if (current === detailRequest.current) setDetailLoading(false);
    }
  }

  async function upload(file: File) {
    if (DEMO || loading || locked.current) return;
    if (file.size > 2 * 1024 * 1024) {
      setNotice({ tone: 'error', text: '최대 2 MiB까지 업로드할 수 있습니다.' });
      return;
    }
    locked.current = true;
    ++detailRequest.current;
    setDetailLoading(false);
    setBusy('upload');
    setNotice(null);
    try {
      const uploaded = await api.upload(file);
      setDashboard((previous) => ({
        ...previous,
        versions: [uploaded, ...previous.versions.filter(({ versionId }) => versionId !== uploaded.versionId)],
      }));
      void api.receipts().then((receipts) => setDashboard((previous) => ({ ...previous, receipts }))).catch(() => undefined);
      onReceived();
      setReview(uploaded);
      const repair = repairable ? await api.repairPreview(uploaded.versionId).catch(() => null) : null;
      const delta = await api.versionDelta(uploaded.versionId).catch(() => null);
      setRepairPreview(repair);
      setVersionDelta(delta);
      setSelectedIssueIndex(null);
      setNotice(uploaded.status === 'PASSED' && uploaded.warningCount > 0
        ? { tone: 'warning', text: `경고 ${uploaded.warningCount}건이 있지만 허용 범위 안입니다. 확인한 뒤 배포할 수 있습니다.` }
        : uploaded.status === 'PASSED' ? { tone: 'success', text: '검증을 통과했습니다. 검토 패널에서 이 버전을 배포할 수 있습니다.' }
        : { tone: 'warning', text: '검증 오류가 발견됐습니다. 현재 배포 버전은 유지됩니다.' });
    } catch (error: unknown) {
      setNotice({ tone: 'error', text: errorMessage(error) });
    } finally {
      setBusy(null);
      locked.current = false;
    }
  }

  /** The server answers at once and goes on reading, so this asks for the receipt until the run has ended. */
  async function collect() {
    if (DEMO || loading || locked.current) return;
    locked.current = true;
    setBusy('collect');
    setNotice(null);
    let run: Receipt | null = null;
    let problem: Outcome | null = null;
    try {
      const started = await api.collect();
      run = started;
      for (let check = 0; run.status === 'RUNNING' && check < COLLECT_CHECKS && shown.current; check++) {
        await new Promise((resolve) => { window.setTimeout(resolve, COLLECT_CHECK_MS); });
        run = (await api.receipts().catch(() => [])).find(({ id }) => id === started.id) ?? run;
      }
      if (shown.current) setDashboard(await readDashboard(api));
      onReceived();
    } catch (error: unknown) {
      problem = { tone: 'error', text: errorMessage(error) };
    } finally {
      setBusy(null);
      locked.current = false;
    }
    if (!shown.current) return;
    if (run?.status === 'STORED' && run.versionId) await loadVersion(run.versionId);
    setNotice(problem ?? (run && collectOutcome(run)));
  }

  async function publish() {
    if (!canPublish || !review || loading || locked.current) return;
    const targetId = review.versionId;
    locked.current = true;
    setNotice(null);
    setBusy('publication');
    try {
      const snapshot = await api.publish(targetId, revision, action);
      setDashboard((previous) => ({ ...previous, active: snapshot }));
      const verb = action === 'ROLLBACK' ? '복구' : '배포';
      try {
        setDashboard(await readDashboard(api));
        setNotice({ tone: 'success', text: `${versionLabel(targetId)} 버전을 ${verb}했습니다.` });
      } catch {
        setNotice({ tone: 'warning', text: `${verb}가 완료됐습니다. 전체 이력을 다시 읽으려면 새로고침하세요.` });
      }
    } catch (error: unknown) {
      if (error instanceof ApiError && error.status === 409) {
        try {
          setDashboard(await readDashboard(api));
          setNotice({ tone: 'warning', text: '다른 요청이 먼저 반영됐습니다. 갱신된 활성 버전을 확인한 뒤 다시 진행하세요.' });
        } catch {
          setNotice({ tone: 'error', text: '배포 상태가 바뀌었습니다. 새로고침해 현재 버전을 확인하세요.' });
        }
      } else {
        setNotice({ tone: 'error', text: errorMessage(error) });
      }
    } finally {
      setBusy(null);
      locked.current = false;
    }
  }

  async function promoteRepaired() {
    if (!review || !repairPreview || repairPreview.repairedCount <= 0 || loading || locked.current) return;
    if (DEMO) {
      if (!await loadVersion('v2')) return;
      trackPortfolioAction('qa_repair_succeeded');
      setNotice({
        tone: 'success',
        text: '꼬인 도형과 속성 문제 3건을 모두 고친 v2를 불러왔습니다.',
      });
      return;
    }
    locked.current = true;
    ++detailRequest.current;
    setBusy('repair');
    setNotice(null);
    try {
      const promoted = await api.promoteRepaired(review.versionId);
      setDashboard((previous) => ({
        ...previous,
        versions: [promoted, ...previous.versions.filter(({ versionId }) => versionId !== promoted.versionId)],
      }));
      setReview(promoted);
      const [nextRepair, nextDelta] = await Promise.all([
        api.repairPreview(promoted.versionId).catch(() => null),
        api.versionDelta(promoted.versionId, review.versionId).catch(() => null),
      ]);
      setRepairPreview(nextRepair);
      setVersionDelta(nextDelta);
      setSelectedIssueIndex(null);
      setNotice(
        promoted.status === 'PASSED'
          ? { tone: 'success', text: `고친 버전(${versionLabel(promoted.versionId)})을 만들었습니다. 바로 배포할 수 있습니다.` }
          : { tone: 'warning', text: '도형 자기교차는 보정되었으나 속성 오류(ID·이름)가 남아 있어 추가 확인이 필요합니다.' }
      );
    } catch (error: unknown) {
      setNotice({ tone: 'error', text: errorMessage(error) });
    } finally {
      setBusy(null);
      locked.current = false;
    }
  }

  return {
    active,
    versions,
    events,
    syncStatuses: dashboard.syncStatuses,
    receipts: dashboard.receipts,
    review,
    repairPreview,
    versionDelta,
    selectedIssueIndex,
    setSelectedIssueIndex,
    loading,
    detailLoading,
    busy,
    notice,
    isActiveReview,
    canPublish,
    action,
    refresh,
    loadVersion,
    upload,
    collect,
    promoteRepaired,
    publish,
  };
}
