import { lazy, Suspense, useRef, useState } from 'react';
import {
  Activity, ArrowDownToLine, ArrowRight, Check, ChevronRight, CircleAlert, Clock3,
  Database, FileCheck2, FileWarning, History, Layers3, LoaderCircle, MapPin, RefreshCw,
  RotateCcw, ScanLine, ShieldCheck, UploadCloud,
} from 'lucide-react';
import { dateLabel, DEMO, samples, versionLabel } from './data';
import type { ValidationIssue, VersionDetail, VersionSummary } from './data';
import { useDashboard } from './useDashboard';
import { trackCoordinateResultCopy, trackPortfolioAction } from './portfolioAnalytics';
import { GeoToolWorkbench } from './GeoToolWorkbench';
import { transformPoint, type SupportedCrs } from './crsTransform';
const ZoneMap = lazy(() => import('./ZoneMap').then(({ ZoneMap }) => ({ default: ZoneMap })));

const EMPTY_ISSUES: VersionDetail['issues'] = [];

function VersionStatus({ status }: { status: VersionSummary['status'] }) {
  return status === 'PASSED' ? (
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
  const content = <>
    <span className="issue-marker"><CircleAlert size={16} /></span>
    <span className="issue-copy">
      <strong>{issue.code.replaceAll('_', ' ')}</strong>
      <span>{issue.message}</span>
      <small>{issue.featureId ?? `피처 ${issue.featureIndex + 1}`}</small>
    </span>
  </>;
  return issue.location ? (
    <button type="button" className="issue-button" aria-pressed={selected} onClick={onSelect}>
      {content}<MapPin size={15} className="issue-pin" aria-label="지도 위치 있음" />
    </button>
  ) : <div className="issue-button issue-static">{content}<span className="issue-location-note">위치 없음</span></div>;
}

export function App() {
  const state = useDashboard();
  const { active, versions, events, syncStatuses, review, repairPreview, versionDelta, selectedIssueIndex, loading, detailLoading, busy, notice } = state;
  const latestSync = syncStatuses[0] ?? null;
  const issues = review?.issues ?? EMPTY_ISSUES;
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
    const sample = samples[1];
    const index = sample.issues.findIndex((issue) => issue.location);
    if (index === -1) return;
    if (review?.versionId !== sample.versionId && !(await state.loadVersion(sample.versionId))) return;
    selectIssue(index);
    mapHeading.current?.focus();
  }

  return (
    <div className="shell">
      <a className="skip-link" href="#main-content">본문 바로가기</a>
      <aside className="sidebar" aria-label="대시보드 탐색">
        <a href="#overview" className="brand">
          <span className="brand-mark"><Layers3 size={22} /></span>
          <span><strong>공간데이터 QA</strong><small>배포 대시보드</small></span>
        </a>
        <nav className="navigation" aria-label="섹션">
          <a className="overview-link" href="#overview"><Activity size={17} />레이어 개요<ChevronRight size={14} className="navigation-arrow" /></a>
          <a href="#review"><ScanLine size={17} />검증 결과</a>
          <a href="#versions"><History size={17} />버전 및 배포 이력</a>
          <a href="#crs-tools"><MapPin size={17} />좌표 변환 · API 도구</a>
        </nav>
        <div className="sidebar-tail">
          <div className="layer-context">
            <span className="layer-icon"><Database size={17} /></span>
            <div><strong>설비 안전구역</strong><small>GeoJSON · EPSG:4326</small></div>
          </div>
          <div className="mode-indicator"><span className={DEMO ? 'mode-dot demo' : 'mode-dot'} />{DEMO ? '읽기 전용 샘플' : '로컬 작업 환경'}</div>
        </div>
      </aside>
      <main className="main-content" id="main-content">
        <header className="topbar">
          <span className="breadcrumb"><Layers3 size={15} />레이어<ChevronRight size={13} />설비 안전구역 <span className="small-badge">PostGIS 검증</span></span>
          <div className="tool-cross-links" aria-label="공통 포털 이동">
            <a href="https://duduri97.github.io/">포털 홈</a>
            <a href="https://duduri97.github.io/realtime-3d-twin/?from=portfolio#preset=subsurface" target="_blank" rel="noreferrer">2D·3D 트윈 ↗</a>
            <a href="https://github.com/duduri97" target="_blank" rel="noreferrer">GitHub ↗</a>
          </div>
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
                <h1 id="overview-title">설비 안전구역</h1>
                <p>레이어 검증 결과를 확인하고 배포 버전을 관리합니다.</p>
              </div>
              <div style={{ display: 'flex', gap: '8px', alignItems: 'center', flexWrap: 'wrap' }}>
                {DEMO && (
                  <button type="button" className="button primary" onClick={() => { void showSampleIssue(); }}
                    disabled={detailLoading || !!busy}>
                    <MapPin size={17} />샘플 오류 보기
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
                      a.download = `equipment-safety-zones-${review.versionId.slice(0, 8)}.ndjson`;
                      a.click();
                      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
                    }}
                  >
                    NDJSON 스트림 내보내기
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
                <div><p>검토 오류</p><strong>{review ? issues.length.toLocaleString('ko-KR') : '—'}</strong><small>{review ? `${versionLabel(review.versionId)} 검증 결과` : '버전을 선택하세요'}</small></div>
                <span className="metric-icon amber"><FileWarning size={20} /></span>
              </div>
            </div>
          </section>
          <div className="notice-slot" aria-live="polite">
            {loading && <div className="notice"><LoaderCircle size={16} className="spin" />레이어 데이터를 불러오는 중입니다.</div>}
            {notice && <div className={`notice ${notice.tone}`}>{notice.tone === 'success' ? <Check size={16} /> : <CircleAlert size={16} />}{notice.text}</div>}
          </div>

          <section
            aria-label="3초 원클릭 체험"
            style={{
              display: 'flex',
              flexWrap: 'wrap',
              alignItems: 'center',
              gap: 8,
              padding: '10px 14px',
              marginBottom: 14,
              borderRadius: 12,
              background: 'rgba(14, 165, 233, 0.1)',
              border: '1px solid rgba(56, 189, 248, 0.35)',
              fontSize: 13,
            }}
          >
            <strong style={{ color: '#0369a1' }}>⚡ 3초 바로 체험:</strong>
            {issues.length > 0 && (
              <button
                type="button"
                className="button primary"
                style={{ padding: '6px 12px', fontSize: 12.5 }}
                onClick={() => {
                  selectIssue(0);
                  document.getElementById('review')?.scrollIntoView({ behavior: 'smooth', block: 'center' });
                }}
              >
                ① 자기교차 오류 선택 · ST_MakeValid 보정
              </button>
            )}
            <button
              type="button"
              className="button secondary"
              style={{ padding: '6px 12px', fontSize: 12.5 }}
              onClick={() => {
                trackPortfolioAction('qa_profiler_used');
                document.getElementById('crs-tools')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
              }}
            >
              ② 한국 4종 좌표 변환 · 100점 품질 프로파일러
            </button>
            <a
              href="https://duduri97.github.io/tools/wkt-geojson/"
              className="button button-quiet"
              style={{ padding: '6px 12px', fontSize: 12.5, textDecoration: 'none' }}
            >
              ③ WKT↔GeoJSON 지도 에디터 ↗
            </a>
          </section>

          <section className="workspace" aria-label="지도와 검증 결과">
            <div className="panel map-panel">
              <div className="panel-heading"><h2 ref={mapHeading} tabIndex={-1}><MapPin size={18} />레이어 지도</h2><span className="small-badge">설비 안전구역</span></div>
              <Suspense fallback={<div className="map-stage map-loading" role="status">지도를 불러오는 중입니다.</div>}><ZoneMap active={active?.geojson ?? null} review={state.isActiveReview ? null : review?.geojson ?? null}
                issues={issues} selectedIssue={selectedIssueIndex == null ? null : issues[selectedIssueIndex] ?? null}
                onPickLonLat={(lon, lat) => setPickedLonLat([lon, lat])} /></Suspense>
              <div className="crs-pick-bar" aria-label="지도 클릭 4종 좌표계 즉시 복사">
                <span className="crs-pick-hint">지도 클릭 좌표 (1클릭 복사):</span>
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
              <div className="panel-heading"><h2><ScanLine size={18} />검증 결과</h2>{review && <VersionStatus status={review.status} />}</div>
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
                      <strong>ST_MakeValid 보정 · EPSG:5186 정밀 면적</strong>
                      <span>
                        중부원점(5186) {repairPreview.totalArea5186Sqm.toLocaleString('ko-KR')} m² vs Web Mercator(3857){' '}
                        {repairPreview.totalArea3857Sqm.toLocaleString('ko-KR')} m² (+{repairPreview.webMercatorDistortionPercent}% 왜곡 보정)
                      </span>
                      <small>
                        자동 보정 가능 자기교차 도형: {repairPreview.repairedCount}건
                        {latestSync ? ` · 게이트웨이 아웃박스: ${latestSync.status}` : ''}
                      </small>
                      {repairPreview.repairedCount > 0 && (
                        <button
                          type="button"
                          className="button primary promote-btn"
                          disabled={!!busy}
                          onClick={() => { void state.promoteRepaired(); }}
                        >
                          {busy === 'repair' ? <LoaderCircle size={14} className="spin" /> : <FileCheck2 size={14} />}
                          {DEMO ? 'ST_MakeValid 자동 보정 시뮬레이션 (v2 전환)' : 'ST_MakeValid 보정본 후보 버전 승격'}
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
                          <td><VersionStatus status={version.status} /></td>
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
        <div className="confirmation-actions">
          <button className="button secondary" type="button" onClick={() => confirmation.current?.close()} autoFocus>취소</button>
          <button className="button primary" type="button" onClick={() => { confirmation.current?.close(); void state.publish(); }}>
            {rollback ? '복구' : '배포'}
          </button>
        </div>
      </dialog>
    </div>
  );
}
