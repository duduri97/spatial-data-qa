import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import {
  ArrowDownToLine, ArrowRight, Check, ChevronRight, CircleAlert, Clock3,
  FileCheck2, FileWarning, History, Layers3, LoaderCircle, MapPin, RefreshCw,
  RotateCcw, ScanLine, ShieldCheck, TriangleAlert, UploadCloud,
} from 'lucide-react';
import { CADENCE_LABEL, checkLabel, FRESHNESS_LABEL, KIND_LABEL, mainTopic, ROLE_LABEL } from './catalog';
import type { Dataset, LayerSummary } from './catalog';
import { dateLabel, DEMO, demoDatasets, demoStart, fetchDatasets, versionLabel } from './data';
import type { GatewaySyncStatus, ValidationIssue, VersionDetail, VersionSummary } from './data';
import { errorMessage, useDashboard } from './useDashboard';
import { DatasetSidebar } from './DatasetSidebar';
import { ReceiptPanel } from './ReceiptPanel';
import { trackCoordinateResultCopy, trackPortfolioAction } from './portfolioAnalytics';
import { GeoToolWorkbench } from './GeoToolWorkbench';
import { transformPoint, type SupportedCrs } from './crsTransform';
import { DBar } from './DBar';
const ZoneMap = lazy(() => import('./ZoneMap').then(({ ZoneMap }) => ({ default: ZoneMap })));

const SYNC_LABEL: Record<GatewaySyncStatus['status'], string> = {
  PENDING: '전송 대기',
  SYNCED: '전송 완료',
  SKIPPED_STANDALONE: '연결 안 함',
  COMPENSATED_PENDING_RETRY: '실패, 다시 보낼 예정',
  SUPERSEDED: '새 버전으로 대체'
};
const EMPTY_ISSUES: VersionDetail['issues'] = [];

function VersionStatus({ status, warningCount }: Pick<VersionSummary, 'status' | 'warningCount'>) {
  return status === 'PASSED' && warningCount > 0 ? (
    <span className="status-label warned"><TriangleAlert size={13} />경고 {warningCount}</span>
  ) : status === 'PASSED' ? (
    <span className="status-label passed"><Check size={13} />통과</span>
  ) : (
    <span className="status-label failed"><CircleAlert size={13} />실패</span>
  );
}

function VersionTag({ id }: { id: string | null }) {
  return <span className="version-tag" title={id || undefined}>{versionLabel(id)}</span>;
}

function IssueItem({ issue, selected, onSelect }: {
  issue: ValidationIssue;
  selected: boolean;
  onSelect: () => void;
}) {
  const warning = issue.severity === 'WARN';
  const tone = warning ? ' warn' : '';
  const content = <>
    <span className="issue-marker">{warning ? <TriangleAlert size={16} /> : <CircleAlert size={16} />}</span>
    <span className="issue-copy">
      <strong>{checkLabel(issue.code)}<em>{warning ? '경고' : '배포 막음'}</em></strong>
      <span>{issue.message}</span>
      <small>{issue.featureId ?? `피처 ${issue.featureIndex + 1}`}</small>
    </span>
  </>;
  return issue.location ? (
    <button type="button" className={`issue-button${tone}`} aria-pressed={selected} onClick={onSelect}>
      {content}<MapPin size={15} className="issue-pin" aria-label="지도 위치 있음" />
    </button>
  ) : <div className={`issue-button issue-static${tone}`}>{content}<span className="issue-location-note">위치 없음</span></div>;
}

function DatasetFacts({ dataset, layer }: { dataset: Dataset; layer: LayerSummary }) {
  const facts = [
    ['주제', dataset.topic && [dataset.topic.parentName, dataset.topic.name].filter(Boolean).join(' › ')],
    ['형태', KIND_LABEL[layer.geometryKind]],
    ['받는 방식', dataset.changeMode && '전체 교체'],
    ['주기', dataset.cadence && CADENCE_LABEL[dataset.cadence]],
    ['역할', dataset.role && ROLE_LABEL[dataset.role]],
    ['마지막으로 받음', [layer.lastReceivedAt && dateLabel(layer.lastReceivedAt), FRESHNESS_LABEL[layer.freshness]].filter(Boolean).join(' · ')],
  ];
  return (
    <div className="dataset-facts">
      <dl aria-label="데이터셋 분류">
        {facts.map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value || '미정'}</dd></div>)}
      </dl>
      <ul aria-label="이 데이터에 적용하는 검사">
        {layer.rules.map((rule) => (
          <li key={rule.code} className={rule.allowedPercent ? 'warn' : undefined}>
            <strong>{checkLabel(rule.code)}</strong>{rule.allowedPercent ? `${rule.allowedPercent}%까지 경고` : '하나라도 막음'}
          </li>
        ))}
      </ul>
    </div>
  );
}

export function App() {
  const [datasets, setDatasets] = useState<Dataset[]>(DEMO ? demoDatasets : []);
  const [selected, setSelected] = useState<string | null>(DEMO ? demoDatasets[0].layers[0].code : null);
  const [error, setError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (DEMO) return;
    let obsolete = false;
    setError(null);
    fetchDatasets()
      .then((result) => {
        if (obsolete) return;
        setDatasets(result);
        setSelected(result.find(({ code }) => code === 'safety-zones')?.layers[0].code ?? result[0]?.layers[0].code ?? null);
      })
      .catch((reason: unknown) => { if (!obsolete) setError(errorMessage(reason)); });
    return () => { obsolete = true; };
  }, [attempt]);

  function refreshDatasets() {
    if (!DEMO) void fetchDatasets().then(setDatasets).catch(() => undefined);
  }

  const dataset = datasets.find(({ layers }) => layers.some(({ code }) => code === selected));
  const layer = dataset?.layers.find(({ code }) => code === selected);

  return (
    <div className="page">
      <a className="skip-link" href="#main-content">본문 바로가기</a>
      <DBar current="qa" title="공간데이터 QA" repo="spatial-data-qa" />
      <div className="shell">
        <DatasetSidebar datasets={datasets} selected={selected} onSelect={setSelected} />
        {dataset && layer ? <LayerWorkspace key={layer.code} dataset={dataset} layer={layer} onReceived={refreshDatasets} /> : (
          <main className="main-content" id="main-content">
            <div className="content" aria-live="polite">
              {error ? (
                <div className="notice error"><CircleAlert size={16} />{error}
                  <button type="button" className="button button-quiet" onClick={() => setAttempt(attempt + 1)}>다시 시도</button>
                </div>
              ) : <div className="notice"><LoaderCircle size={16} className="spin" />데이터셋을 불러오는 중입니다.</div>}
            </div>
          </main>
        )}
      </div>
    </div>
  );
}

function LayerWorkspace({ dataset, layer, onReceived }: { dataset: Dataset; layer: LayerSummary; onReceived: () => void }) {
  const state = useDashboard(layer, dataset.classified, onReceived);
  const { active, versions, events, syncStatuses, review, repairPreview, versionDelta, selectedIssueIndex, loading, detailLoading, busy, notice } = state;
  const latestSync = syncStatuses[0] ?? null;
  const issues = review?.issues ?? EMPTY_ISSUES;
  const blocking = issues.filter(({ severity }) => severity === 'BLOCK').length;
  const brokenShape = issues.findIndex(({ code }) => code === 'INVALID_GEOMETRY');
  const fileInput = useRef<HTMLInputElement>(null);
  const confirmation = useRef<HTMLDialogElement>(null);
  const mapHeading = useRef<HTMLHeadingElement>(null);
  const rollback = state.action === 'ROLLBACK';
  const [pickedLonLat, setPickedLonLat] = useState<[number, number]>([126.978, 37.5665]);
  const [copiedCrs, setCopiedCrs] = useState<string | null>(null);

  const pickedAllCrs = (['EPSG:4326', 'EPSG:5179', 'EPSG:5186', 'EPSG:3857'] as SupportedCrs[]).map((code) => {
    const [x, y] = transformPoint(pickedLonLat[0], pickedLonLat[1], 'EPSG:4326', code);
    const p = code === 'EPSG:4326' ? 6 : 2;
    return { code, formatted: `${x.toFixed(p)}, ${y.toFixed(p)}` };
  });

  function selectIssue(index: number) {
    state.setSelectedIssueIndex(index);
    trackPortfolioAction('qa_issue_selected');
  }

  async function showSampleIssue() {
    const sample = demoStart(layer.code);
    const index = sample.issues.findIndex((issue) => issue.location);
    if (index === -1) return;
    if (review?.versionId !== sample.versionId && !(await state.loadVersion(sample.versionId))) return;
    selectIssue(index);
    mapHeading.current?.focus();
  }

  return (
    <>
      <main className="main-content" id="main-content">
        <header className="topbar">
          <span className="breadcrumb"><Layers3 size={15} />{mainTopic(dataset) ?? '주제 없음'}<ChevronRight size={13} />{layer.name} <span className="small-badge">PostGIS 검증</span></span>
          {DEMO ? (
            <span className="environment-label"><ShieldCheck size={15} />인터랙티브 시뮬레이션 데모</span>
          ) : (
            <button className="button button-quiet" type="button" onClick={() => { void state.refresh(); }} disabled={loading || !!busy}>
              <RefreshCw size={15} className={loading ? 'spin' : ''} />새로고침
            </button>
          )}
        </header>
        <div className="content">
          <section id="overview" aria-labelledby="overview-title">
            <div className="titlebar">
              <div>
                <h1 id="overview-title">{layer.name}</h1>
                <p>{dataset.classified ? '레이어 검증 결과를 확인하고 배포 버전을 관리합니다.' : '분류를 정해야 배포할 수 있습니다. 올리기와 검사는 할 수 있습니다.'}</p>
              </div>
              <div style={{ display: 'flex', gap: '8px', alignItems: 'center', flexWrap: 'wrap' }}>
                {DEMO && (
                  <button type="button" className="button primary" onClick={() => { void showSampleIssue(); }}
                    disabled={detailLoading || !!busy}>
                    <MapPin size={17} />샘플 문제 보기
                  </button>
                )}
                {review && (
                  <button
                    type="button"
                    className="button button-quiet"
                    onClick={() => {
                      const features = review.geojson?.features ?? [];
                      const ndjson = features.map((f) => JSON.stringify(f)).join('\n');
                      const blob = new Blob([ndjson], { type: 'application/x-ndjson;charset=utf-8' });
                      const url = URL.createObjectURL(blob);
                      const a = document.createElement('a');
                      a.href = url;
                      a.download = `${layer.code}-${review.versionId.slice(0, 8)}.ndjson`;
                      a.click();
                      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
                    }}
                  >
                    데이터 내려받기
                  </button>
                )}
                {!DEMO && <>
                  <input ref={fileInput} type="file" accept=".geojson,.json,application/geo+json,application/json" hidden
                    onChange={(event) => {
                      const file = event.currentTarget.files?.[0];
                      event.currentTarget.value = '';
                      if (file) void state.upload(file);
                    }} />
                  <button type="button" className="button primary upload-button" onClick={() => fileInput.current?.click()} disabled={loading || !!busy}>
                    {busy === 'upload' ? <LoaderCircle size={17} className="spin" /> : <UploadCloud size={17} />}
                    {busy === 'upload' ? '파일 검증 중' : 'GeoJSON 업로드'}
                  </button>
                </>}
              </div>
            </div>
            <DatasetFacts dataset={dataset} layer={layer} />
            <div className="metrics" aria-label="레이어 상태">
              <div className="metric">
                <div><p>활성 버전</p><strong title={active?.versionId}>{versionLabel(active?.versionId ?? null)}</strong><small>배포 리비전 {active?.revision ?? '—'}</small></div>
                <span className="metric-icon mint"><Layers3 size={20} /></span>
              </div>
              <div className="metric">
                <div><p>배포 피처</p><strong>{active ? active.geojson.features.length.toLocaleString('ko-KR') : '—'}</strong><small>현재 지도 데이터</small></div>
                <span className="metric-icon blue"><MapPin size={20} /></span>
              </div>
              <div className="metric">
                <div><p>배포를 막는 문제</p><strong>{review ? blocking.toLocaleString('ko-KR') : '—'}</strong><small>{review ? `${versionLabel(review.versionId)} · 경고 ${issues.length - blocking}건` : '버전을 선택하세요'}</small></div>
                <span className="metric-icon amber"><FileWarning size={20} /></span>
              </div>
            </div>
          </section>
          <div className="notice-slot" aria-live="polite">
            {loading && <div className="notice"><LoaderCircle size={16} className="spin" />레이어 데이터를 불러오는 중입니다.</div>}
            {notice && <div className={`notice ${notice.tone}`}>{notice.tone === 'success' ? <Check size={16} /> : <CircleAlert size={16} />}{notice.text}</div>}
          </div>

          <section aria-label="바로 해 보기" className="quick-strip">
            <strong>바로 해 보기</strong>
            {issues.length > 0 && (
              <button
                type="button"
                className="button primary"
                                onClick={() => {
                  selectIssue(Math.max(brokenShape, 0));
                  document.getElementById('review')?.scrollIntoView({ behavior: 'smooth', block: 'center' });
                }}
              >
                {brokenShape >= 0 ? '① 꼬인 도형 고치기' : '① 문제 위치 보기'}
              </button>
            )}
            <button
              type="button"
              className="button secondary"
                            onClick={() => {
                trackPortfolioAction('qa_profiler_used');
                document.getElementById('crs-tools')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
              }}
            >
              ② 좌표 변환 · 품질 점수
            </button>
            <a
              href="https://duduri97.github.io/tools/wkt-geojson/"
              className="button button-quiet"
                          >
              ③ 지도에 그려 보기 ↗
            </a>
          </section>

          <section className="workspace" aria-label="지도와 검증 결과">
            <div className="panel map-panel">
              <div className="panel-heading"><h2 ref={mapHeading} tabIndex={-1}><MapPin size={18} />레이어 지도</h2><span className="small-badge">{layer.name}</span></div>
              <Suspense fallback={<div className="map-stage map-loading" role="status">지도를 불러오는 중입니다.</div>}><ZoneMap active={active?.geojson ?? null} review={state.isActiveReview ? null : review?.geojson ?? null}
                issues={issues} selectedIssue={selectedIssueIndex == null ? null : issues[selectedIssueIndex] ?? null}
                onPickLonLat={(lon, lat) => setPickedLonLat([lon, lat])} /></Suspense>
              <div className="crs-pick-bar" aria-label="지도 클릭 4종 좌표계 즉시 복사">
                <span className="crs-pick-hint">지도를 누른 위치 (눌러서 복사):</span>
                {pickedAllCrs.map((item) => (
                  <button
                    key={item.code}
                    type="button"
                    className="crs-pick-chip"
                    onClick={() => {
                      void navigator.clipboard?.writeText(item.formatted);
                      trackCoordinateResultCopy();
                      setCopiedCrs(item.code);
                      window.setTimeout(() => setCopiedCrs(null), 1200);
                    }}
                  >
                    <strong>{item.code}</strong> {item.formatted} {copiedCrs === item.code ? '✓' : ''}
                  </button>
                ))}
              </div>
            </div>
            <div className="panel review-panel" id="review">
              <div className="panel-heading"><h2><ScanLine size={18} />검증 결과</h2>{review && <VersionStatus {...review} />}</div>
              {detailLoading ? (
                <div className="empty-panel"><LoaderCircle size={24} className="spin" /><p>검증 결과를 불러오는 중입니다.</p></div>
              ) : review ? (
                <>
                  <div className="review-summary"><VersionTag id={review.versionId} /><span>피처 {review.featureCount.toLocaleString('ko-KR')}개</span></div>
                  {versionDelta && versionDelta.baseVersionId !== versionDelta.targetVersionId && (
                    <div className="delta-card" aria-label="이전 검수 차수 대비 오류 증감 비교">
                      <strong>차수 증감 비교 (vs {versionLabel(versionDelta.baseVersionId)})</strong>
                      <div className="delta-chips">
                        <span className="delta-chip resolved">해결 -{versionDelta.resolvedCount}건</span>
                        <span className="delta-chip added">신규 +{versionDelta.newIssueCount}건</span>
                        <span className="delta-chip persistent">잔존 {versionDelta.persistentCount}건</span>
                      </div>
                    </div>
                  )}
                  {repairPreview && (
                    <div className="repair-card" aria-label="PostGIS ST_MakeValid 및 EPSG:5186 면적 검증">
                      <strong>자동으로 고치기 · 실제 면적</strong>
                      <span>
                        중부원점(5186) {repairPreview.totalArea5186Sqm.toLocaleString('ko-KR')} m² vs Web Mercator(3857){' '}
                        {repairPreview.totalArea3857Sqm.toLocaleString('ko-KR')} m² (+{repairPreview.webMercatorDistortionPercent}% 왜곡 보정)
                      </span>
                      <small>
                        고칠 수 있는 꼬인 도형: {repairPreview.repairedCount}건
                        {latestSync ? ` · 게이트웨이 알림: ${SYNC_LABEL[latestSync.status]}` : ''}
                      </small>
                      {dataset.role === 'DERIVED' && <small>계산으로 만든 데이터는 원본을 고친 뒤 다시 만드세요.</small>}
                      {repairPreview.repairedCount > 0 && (
                        <button
                          type="button"
                          className="button primary promote-btn"
                          disabled={!!busy || dataset.role === 'DERIVED'}
                          onClick={() => { void state.promoteRepaired(); }}
                        >
                          {busy === 'repair' ? <LoaderCircle size={14} className="spin" /> : <FileCheck2 size={14} />}
                          {DEMO ? '꼬인 도형 고치기 (v2 만들기)' : '고친 버전 만들기'}
                        </button>
                      )}
                    </div>
                  )}
                  {issues.length ? (
                    <ul className="issue-list">
                      {issues.map((issue, index) => (
                        <li key={`${issue.featureIndex}-${issue.code}-${index}`}>
                          <IssueItem issue={issue} selected={selectedIssueIndex === index}
                            onSelect={() => selectIssue(index)} />
                        </li>
                      ))}
                    </ul>
                  ) : (
                    <div className="empty-panel compact"><FileCheck2 size={25} /><p>검증 오류가 없습니다.</p></div>
                  )}
                  {state.canPublish && (
                    <div className="review-actions">
                      <button type="button" className={`button ${rollback ? 'secondary' : 'primary'}`}
                        onClick={() => confirmation.current?.showModal()} disabled={!!busy || loading}>
                        {rollback ? <RotateCcw size={16} /> : <ArrowDownToLine size={16} />}
                        {rollback ? '이 버전으로 복구' : '이 버전 배포'}
                      </button>
                    </div>
                  )}
                </>
              ) : (
                <div className="empty-panel"><FileCheck2 size={26} /><p>버전을 선택하면 검증 결과가 표시됩니다.</p></div>
              )}
            </div>
          </section>

          <ReceiptPanel layer={layer} receipts={state.receipts} loading={loading} collecting={busy === 'collect'}
            disabled={loading || !!busy} onCollect={() => { void state.collect(); }} />

          <section className="ledger" id="versions" aria-label="버전 및 배포 이력">
            <div className="panel">
              <div className="panel-heading"><h2><Layers3 size={18} />버전 기록</h2><span className="small-badge">{versions.length}개</span></div>
              {versions.length ? (
                <div className="table-scroll">
                  <table>
                    <thead><tr><th scope="col">버전</th><th scope="col">검증</th><th scope="col">피처</th><th scope="col">등록 시각</th><th scope="col"><span className="sr-only">결과 보기</span></th></tr></thead>
                    <tbody>
                      {versions.map((version) => (
                        <tr key={version.versionId} data-selected={review?.versionId === version.versionId ? true : undefined}>
                          <td><VersionTag id={version.versionId} />{version.versionId === active?.versionId && <span className="active-note">활성</span>}</td>
                          <td><VersionStatus {...version} /></td>
                          <td>{version.featureCount.toLocaleString('ko-KR')}</td>
                          <td><time dateTime={version.createdAt}>{dateLabel(version.createdAt)}</time></td>
                          <td><button className="icon-button" type="button" disabled={!!busy} onClick={() => { void state.loadVersion(version.versionId); }}
                            aria-label={`${versionLabel(version.versionId)} 검증 결과 보기`}><ChevronRight size={17} /></button></td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : <p className="table-empty">{loading ? '버전을 불러오는 중입니다.' : '등록된 버전이 없습니다.'}</p>}
            </div>
            <div className="panel">
              <div className="panel-heading"><h2><History size={18} />배포 이력</h2></div>
              {events.length ? (
                <div className="table-scroll">
                  <table>
                    <thead><tr><th scope="col">작업</th><th scope="col">이전 → 활성</th><th scope="col">리비전</th><th scope="col">시각</th></tr></thead>
                    <tbody>
                      {events.map((event) => (
                        <tr key={event.revision}>
                          <td>{event.action === 'ROLLBACK' ? '복구' : '배포'}</td>
                          <td><div className="event-versions"><VersionTag id={event.previousVersionId} /><ArrowRight size={13} /><VersionTag id={event.versionId} /></div></td>
                          <td>{event.revision}</td>
                          <td><time dateTime={event.createdAt}>{dateLabel(event.createdAt)}</time></td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : <p className="table-empty">{loading ? '이력을 불러오는 중입니다.' : '아직 배포 이력이 없습니다. 검증을 통과한 버전을 배포하면 여기에 기록됩니다.'}</p>}
            </div>
          </section>
          <GeoToolWorkbench pickedLonLat={pickedLonLat} />
          <footer className="footer"><Clock3 size={14} />시각은 한국 표준시로 표시됩니다.</footer>
        </div>
      </main>
      <dialog ref={confirmation} className="confirmation" aria-labelledby="confirm-title" aria-describedby="confirm-summary">
        <h2 id="confirm-title">{rollback ? '이전 버전으로 복구할까요?' : '이 버전을 배포할까요?'}</h2>
        <p id="confirm-summary"><VersionTag id={active?.versionId ?? null} /> <ArrowRight size={15} /> <VersionTag id={review?.versionId ?? null} /></p>
        {!!review?.warningCount && <p className="confirmation-warning"><TriangleAlert size={14} />경고 {review.warningCount}건이 남아 있습니다.</p>}
        <div className="confirmation-actions">
          <button className="button secondary" type="button" onClick={() => confirmation.current?.close()} autoFocus>취소</button>
          <button className="button primary" type="button" onClick={() => { confirmation.current?.close(); void state.publish(); }}>
            {rollback ? '복구' : '배포'}
          </button>
        </div>
      </dialog>
    </>
  );
}
