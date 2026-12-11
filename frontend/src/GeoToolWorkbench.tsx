import { useEffect, useMemo, useState } from 'react';
import {
  auditClientFileSafety,
  batchTransformCsv,
  buildCodeSnippets,
  parseSimpleWktToGeoJson,
  transformPoint,
  type SupportedCrs,
} from './crsTransform';

const CRS_OPTIONS: { code: SupportedCrs; label: string }[] = [
  { code: 'EPSG:4326', label: 'EPSG:4326 (WGS84 경위도)' },
  { code: 'EPSG:5179', label: 'EPSG:5179 (UTM-K 통합원점)' },
  { code: 'EPSG:5186', label: 'EPSG:5186 (중부원점 2010)' },
  { code: 'EPSG:3857', label: 'EPSG:3857 (Web Mercator)' },
];

const SAMPLE_CSV = `서울시청,126.9780,37.5665
광화문광장,126.9769,37.5759
판교테크노밸리,127.1112,37.4019
=HYPERLINK("http://evil.invalid"),127.0276,37.4979`;

export function GeoToolWorkbench({ pickedLonLat }: { pickedLonLat?: [number, number] }) {
  const [fromCrs, setFromCrs] = useState<SupportedCrs>('EPSG:4326');
  const [toCrs, setToCrs] = useState<SupportedCrs>('EPSG:5186');
  const [singleX, setSingleX] = useState('126.9780');
  const [singleY, setSingleY] = useState('37.5665');

  useEffect(() => {
    if (!pickedLonLat) return;
    setFromCrs('EPSG:4326');
    setSingleX(pickedLonLat[0].toFixed(6));
    setSingleY(pickedLonLat[1].toFixed(6));
  }, [pickedLonLat]);
  const [csvInput, setCsvInput] = useState(SAMPLE_CSV);
  const [wktInput, setWktInput] = useState('POINT(126.9780 37.5665)');
  const [codeTab, setCodeTab] = useState<'curl' | 'js' | 'python' | 'wfsXml'>('curl');
  const [copiedKey, setCopiedKey] = useState<string | null>(null);
  const [securitySampleName, setSecuritySampleName] = useState('upload.csv');
  const [securitySampleBody, setSecuritySampleBody] = useState('name,lon,lat\n=CMD|\'calc\'!A0,126.97,37.56');
  const [svcInstances, setSvcInstances] = useState(4);
  const [poolPerInstance, setPoolPerInstance] = useState(15);
  const [peakRps, setPeakRps] = useState(250);
  const [avgQueryMs, setAvgQueryMs] = useState(35);
  const [pgMaxConns, setPgMaxConns] = useState(100);
  const [rawStackTrace, setRawStackTrace] = useState(
    'SQLTransientConnectionException: HikariPool-1 timeout user=ops@example.com ip=10.20.30.40 bearer eyJhbGciOi req=918273'
  );

  const poolCalc = useMemo(() => {
    const totalPool = svcInstances * poolPerInstance;
    const usableDb = Math.max(1, pgMaxConns - 10);
    const demand = peakRps * (avgQueryMs / 1000);
    const overDb = totalPool > usableDb;
    const poolStarved = demand >= totalPool * 0.85;
    const recommendedPerInst = Math.max(5, Math.ceil((demand * 1.4) / Math.max(1, svcInstances)));
    return { totalPool, usableDb, demand: demand.toFixed(1), overDb, poolStarved, recommendedPerInst };
  }, [svcInstances, poolPerInstance, peakRps, avgQueryMs, pgMaxConns]);

  const redactedStack = useMemo(() => {
    return rawStackTrace
      .replace(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g, '[EMAIL_REDACTED]')
      .replace(/(bearer\s+|apikey=|token=|password=)[^\s,&"']+/gi, '$1[SECRET_REDACTED]')
      .replace(/\b(?:\d{1,3}\.){3}\d{1,3}\b/g, '[IP_REDACTED]')
      .replace(/\b\d{4,}\b/g, '<ID>');
  }, [rawStackTrace]);

  const singleResult = useMemo(() => {
    try {
      const [dx, dy] = transformPoint(Number(singleX), Number(singleY), fromCrs, toCrs);
      const precision = toCrs === 'EPSG:4326' ? 6 : 3;
      return { ok: true as const, x: dx.toFixed(precision), y: dy.toFixed(precision) };
    } catch (err) {
      return { ok: false as const, message: err instanceof Error ? err.message : '변환 오류' };
    }
  }, [singleX, singleY, fromCrs, toCrs]);

  const batchResult = useMemo(
    () => batchTransformCsv(csvInput, fromCrs, toCrs),
    [csvInput, fromCrs, toCrs]
  );

  const wktGeoJson = useMemo(() => {
    try {
      return { ok: true as const, text: JSON.stringify(parseSimpleWktToGeoJson(wktInput), null, 2) };
    } catch (err) {
      return { ok: false as const, text: err instanceof Error ? err.message : 'WKT 파싱 실패' };
    }
  }, [wktInput]);

  const snippets = useMemo(
    () =>
      buildCodeSnippets({
        baseUrl: 'http://localhost:8080',
        apiKey: 'demo-spatial-key-2026',
        from: fromCrs,
        to: toCrs,
        x: Number(singleX) || 126.978,
        y: Number(singleY) || 37.5665,
        layer: 'spatial:spatial_features',
      }),
    [fromCrs, toCrs, singleX, singleY]
  );

  const securityAudit = useMemo(
    () => auditClientFileSafety(securitySampleName, securitySampleBody),
    [securitySampleName, securitySampleBody]
  );

  const copyText = (key: string, text: string) => {
    void navigator.clipboard?.writeText(text);
    setCopiedKey(key);
    window.setTimeout(() => setCopiedKey(null), 1500);
  };

  return (
    <section id="crs-tools" className="tool-workbench" aria-labelledby="crs-tools-title">
      <div className="titlebar">
        <div>
          <h2 id="crs-tools-title">한국 좌표계 변환기 · OpenAPI 플레이그라운드 (100% 브라우저 로컬 처리)</h2>
          <p className="muted-copy">
            입력한 좌표·CSV·WKT는 서버로 전송되지 않고 브라우저에서 즉시 계산됩니다. (`EPSG:4326 ↔ 5179 ↔ 5186 ↔ 3857`)
          </p>
        </div>
        <div className="tool-cross-links">
          <a href="https://duduri97.github.io/realtime-3d-twin/?from=portfolio#preset=subsurface" target="_blank" rel="noreferrer">
            3D 지하관로 트윈 ↗
          </a>
          <a href="https://github.com/duduri97/spatial-openapi-sdk/blob/main/docs/LOAD_TEST_REPORT.md" target="_blank" rel="noreferrer">
            MVT 11k TPS 리포트 ↗
          </a>
        </div>
      </div>

      <div className="tool-grid">
        <article className="tool-card">
          <h3>① 단건 좌표 변환 &amp; 코드 생성</h3>
          <div className="tool-row">
            <label>
              원본 CRS
              <select value={fromCrs} onChange={(e) => setFromCrs(e.target.value as SupportedCrs)}>
                {CRS_OPTIONS.map((c) => (
                  <option key={c.code} value={c.code}>{c.label}</option>
                ))}
              </select>
            </label>
            <label>
              목표 CRS
              <select value={toCrs} onChange={(e) => setToCrs(e.target.value as SupportedCrs)}>
                {CRS_OPTIONS.map((c) => (
                  <option key={c.code} value={c.code}>{c.label}</option>
                ))}
              </select>
            </label>
          </div>
          <div className="tool-row">
            <label>
              X (경도/Easting)
              <input value={singleX} onChange={(e) => setSingleX(e.target.value)} />
            </label>
            <label>
              Y (위도/Northing)
              <input value={singleY} onChange={(e) => setSingleY(e.target.value)} />
            </label>
          </div>
          <div className="tool-result">
            {singleResult.ok ? (
              <>
                <strong>{toCrs} 결과:</strong> <code>{singleResult.x}, {singleResult.y}</code>
                <button
                  type="button"
                  className="button button-quiet"
                  onClick={() => copyText('single', `${singleResult.x}, ${singleResult.y}`)}
                >
                  {copiedKey === 'single' ? '복사됨 ✓' : '결과 복사'}
                </button>
              </>
            ) : (
              <span className="tool-error">{singleResult.message}</span>
            )}
          </div>

          <div className="code-tabs">
            {(['curl', 'js', 'python', 'wfsXml'] as const).map((tab) => (
              <button
                key={tab}
                type="button"
                className={codeTab === tab ? 'code-tab active' : 'code-tab'}
                onClick={() => setCodeTab(tab)}
              >
                {tab === 'wfsXml' ? 'WFS-T XML' : tab.toUpperCase()}
              </button>
            ))}
            <button
              type="button"
              className="code-tab"
              onClick={() => copyText('snippet', snippets[codeTab])}
            >
              {copiedKey === 'snippet' ? '복사됨 ✓' : '코드 복사'}
            </button>
          </div>
          <pre className="tool-pre">{snippets[codeTab]}</pre>
          <p className="tool-footnote">
            동적 임베드 헤더 예시: <code>{snippets.cspHeader}</code>
          </p>
        </article>

        <article className="tool-card">
          <h3>② CSV 일괄 변환 (CSV Formula Injection 자동 중화)</h3>
          <textarea
            className="tool-textarea"
            rows={5}
            value={csvInput}
            onChange={(e) => setCsvInput(e.target.value)}
            aria-label="CSV 좌표 입력"
          />
          <div className="tool-row between">
            <span>
              변환 완료: <strong>{batchResult.rows.length}건</strong>
              {batchResult.neutralizedFormulas > 0 && (
                <> · Formula Injection 중화 <strong>{batchResult.neutralizedFormulas}건</strong></>
              )}
            </span>
            <button
              type="button"
              className="button button-quiet"
              onClick={() => copyText('csv', batchResult.csvOutput)}
            >
              {copiedKey === 'csv' ? 'CSV 복사됨 ✓' : '안전 CSV 복사'}
            </button>
          </div>
          <pre className="tool-pre">{batchResult.csvOutput}</pre>
        </article>

        <article className="tool-card">
          <h3>③ WKT → GeoJSON 즉시 변환 &amp; 업로드 보안 사전 진단</h3>
          <label>
            WKT 입력 (POINT / POLYGON)
            <input value={wktInput} onChange={(e) => setWktInput(e.target.value)} />
          </label>
          <pre className="tool-pre">{wktGeoJson.text}</pre>

          <div className="tool-row">
            <label>
              파일명 시뮬레이션
              <input value={securitySampleName} onChange={(e) => setSecuritySampleName(e.target.value)} />
            </label>
          </div>
          <textarea
            className="tool-textarea"
            rows={2}
            value={securitySampleBody}
            onChange={(e) => setSecuritySampleBody(e.target.value)}
            aria-label="업로드 파일 헤더 샘플"
          />
          <div className={securityAudit.safe ? 'tool-audit ok' : 'tool-audit warn'}>
            {securityAudit.safe ? (
              <strong>안전 통과 (XSS · XXE · Formula Injection 없음)</strong>
            ) : (
              <ul>
                {securityAudit.risks.map((r) => (
                  <li key={r}>{r}</li>
                ))}
              </ul>
            )}
          </div>
        </article>

        <article className="tool-card">
          <h3>④ HikariCP × PgBouncer 풀 용량 계산기 &amp; PII 오류 핑거프린터</h3>
          <div className="tool-row">
            <label>
              인스턴스 수
              <input type="number" min={1} max={50} value={svcInstances} onChange={(e) => setSvcInstances(Number(e.target.value) || 1)} />
            </label>
            <label>
              풀/인스턴스
              <input type="number" min={1} max={100} value={poolPerInstance} onChange={(e) => setPoolPerInstance(Number(e.target.value) || 1)} />
            </label>
            <label>
              DB max_conn
              <input type="number" min={20} max={1000} value={pgMaxConns} onChange={(e) => setPgMaxConns(Number(e.target.value) || 20)} />
            </label>
          </div>
          <div className="tool-row">
            <label>
              피크 RPS
              <input type="number" min={1} max={10000} value={peakRps} onChange={(e) => setPeakRps(Number(e.target.value) || 1)} />
            </label>
            <label>
              평균 쿼리(ms)
              <input type="number" min={1} max={2000} value={avgQueryMs} onChange={(e) => setAvgQueryMs(Number(e.target.value) || 1)} />
            </label>
          </div>
          <div className={poolCalc.overDb || poolCalc.poolStarved ? 'tool-audit warn' : 'tool-audit ok'}>
            <strong>
              총 풀 {poolCalc.totalPool} / 가용 DB {poolCalc.usableDb} · 동시 수요 {poolCalc.demand} conns
            </strong>
            <div>
              {poolCalc.overDb
                ? '⚠ DB max_connections 초과 → PgBouncer transaction pooling 도입 또는 인스턴스당 풀 축소 필요'
                : poolCalc.poolStarved
                  ? `⚠ 풀 포화 임박(>=85%) → 인스턴스당 권장 풀 ${poolCalc.recommendedPerInst}`
                  : `✓ 여유 확보 (인스턴스당 권장 풀 ${poolCalc.recommendedPerInst})`}
            </div>
          </div>
          <label>
            오류 스택트레이스 PII 자동 마스킹
            <textarea
              className="tool-textarea"
              rows={2}
              value={rawStackTrace}
              onChange={(e) => setRawStackTrace(e.target.value)}
            />
          </label>
          <pre className="tool-pre">{redactedStack}</pre>
        </article>
      </div>
    </section>
  );
}
