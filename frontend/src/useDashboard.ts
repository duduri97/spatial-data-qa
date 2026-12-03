import { useEffect, useRef, useState } from 'react';
import { trackPortfolioAction } from './portfolioAnalytics';
import {
  api,
  ApiError,
  computeDemoRepairPreview,
  computeDemoVersionDelta,
  DEMO,
  sampleActive,
  sampleEvents,
  samples,
  sampleSyncStatuses,
  versionLabel,
} from './data';
import type {
  ActiveSnapshot,
  GatewaySyncStatus,
  PublicationAction,
  PublicationEvent,
  RepairPreviewSummary,
  VersionDeltaSummary,
  VersionDetail,
  VersionSummary,
} from './data';

interface Dashboard {
  active: ActiveSnapshot | null;
  versions: VersionSummary[];
  events: PublicationEvent[];
  syncStatuses: GatewaySyncStatus[];
}

type Notice = { tone: 'success' | 'error' | 'warning'; text: string };

const empty: Dashboard = { active: null, versions: [], events: [], syncStatuses: [] };
const example: Dashboard = {
  active: sampleActive,
  versions: samples,
  events: sampleEvents,
  syncStatuses: sampleSyncStatuses,
};

async function readDashboard(): Promise<Dashboard> {
  const [active, versions, events, syncStatuses] = await Promise.all([
    api.active(),
    api.versions(),
    api.events(),
    api.syncStatuses().catch(() => []),
  ]);
  return { active, versions, events, syncStatuses };
}

function errorMessage(error: unknown): string {
  return error instanceof ApiError ? error.message : 'QA 서비스에 연결할 수 없습니다. 로컬 서비스가 실행 중인지 확인하세요.';
}

function resolveDemoDelta(detail: VersionDetail): VersionDeltaSummary {
  const idx = samples.findIndex((s) => s.versionId === detail.versionId);
  const base = idx >= 0 && idx + 1 < samples.length ? samples[idx + 1] : samples[samples.length - 1];
  return computeDemoVersionDelta(base, detail);
}

export function useDashboard() {
  const [dashboard, setDashboard] = useState<Dashboard>(DEMO ? example : empty);
  const [review, setReview] = useState<VersionDetail | null>(DEMO ? samples[1] : null);
  const [repairPreview, setRepairPreview] = useState<RepairPreviewSummary | null>(
    DEMO ? computeDemoRepairPreview(samples[1]) : null
  );
  const [versionDelta, setVersionDelta] = useState<VersionDeltaSummary | null>(
    DEMO ? resolveDemoDelta(samples[1]) : null
  );
  const [selectedIssueIndex, setSelectedIssueIndex] = useState<number | null>(null);
  const [loading, setLoading] = useState(!DEMO);
  const [detailLoading, setDetailLoading] = useState(false);
  const [busy, setBusy] = useState<'upload' | 'publication' | 'repair' | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const detailRequest = useRef(0);
  const locked = useRef(false);

  useEffect(() => {
    if (DEMO) return;
    let obsolete = false;
    readDashboard()
      .then((result) => { if (!obsolete) setDashboard(result); })
      .catch((error: unknown) => { if (!obsolete) setNotice({ tone: 'error', text: errorMessage(error) }); })
      .finally(() => { if (!obsolete) setLoading(false); });
    return () => { obsolete = true; };
  }, []);

  const { active, versions, events } = dashboard;
  const isActiveReview = review != null && review.versionId === active?.versionId;
  const wasPublished = review != null && events.some((event) =>
    event.versionId === review.versionId || event.previousVersionId === review.versionId,
  );
  const canPublish = !DEMO && !!active && review?.status === 'PASSED' && !isActiveReview;
  const action: PublicationAction = wasPublished ? 'ROLLBACK' : 'PUBLISH';

  async function refresh() {
    if (loading || locked.current) return;
    locked.current = true;
    setLoading(true);
    try {
      setDashboard(await readDashboard());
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
      const detail = DEMO ? samples.find((sample) => sample.versionId === id) : await api.version(id);
      if (!detail) throw new Error('Sample version missing');
      const repair = DEMO
        ? computeDemoRepairPreview(detail)
        : await api.repairPreview(id).catch(() => null);
      const delta = DEMO
        ? resolveDemoDelta(detail)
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
      setReview(uploaded);
      const repair = await api.repairPreview(uploaded.versionId).catch(() => null);
      const delta = await api.versionDelta(uploaded.versionId).catch(() => null);
      setRepairPreview(repair);
      setVersionDelta(delta);
      setSelectedIssueIndex(null);
      setNotice(uploaded.status === 'PASSED'
        ? { tone: 'success', text: '검증을 통과했습니다. 검토 패널에서 이 버전을 배포할 수 있습니다.' }
        : { tone: 'warning', text: '검증 오류가 발견됐습니다. 현재 배포 버전은 유지됩니다.' });
    } catch (error: unknown) {
      setNotice({ tone: 'error', text: errorMessage(error) });
    } finally {
      setBusy(null);
      locked.current = false;
    }
  }

  async function publish() {
    if (!canPublish || !active || !review || loading || locked.current) return;
    const targetId = review.versionId;
    locked.current = true;
    setNotice(null);
    setBusy('publication');
    try {
      const snapshot = await api.publish(targetId, active.revision, action);
      setDashboard((previous) => ({ ...previous, active: snapshot }));
      const verb = action === 'ROLLBACK' ? '복구' : '배포';
      try {
        setDashboard(await readDashboard());
        setNotice({ tone: 'success', text: `${versionLabel(targetId)} 버전을 ${verb}했습니다.` });
      } catch {
        setNotice({ tone: 'warning', text: `${verb}가 완료됐습니다. 전체 이력을 다시 읽으려면 새로고침하세요.` });
      }
    } catch (error: unknown) {
      if (error instanceof ApiError && error.status === 409) {
        try {
          setDashboard(await readDashboard());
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
        text: 'ST_MakeValid 위상 자동 보정 시뮬레이션이 적용되어 검증 통과 후보(v2, 오류 -3건 해결)로 전환되었습니다.',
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
          ? { tone: 'success', text: `ST_MakeValid 보정본(${versionLabel(promoted.versionId)})이 생성되어 즉시 배포할 수 있습니다.` }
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
    promoteRepaired,
    publish,
  };
}
