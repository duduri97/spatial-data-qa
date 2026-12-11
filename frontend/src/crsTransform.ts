/**
 * Pure TypeScript, 100% client-side (zero server transfer) geospatial utility engine:
 * - EPSG:4326 <-> EPSG:3857 <-> EPSG:5179 (UTM-K) <-> EPSG:5186 (Korea Central Belt 2010)
 * - Batch CSV coordinate transformation with CSV Formula Injection neutralization
 * - WKT <-> GeoJSON conversion & OGC WFS-T 1.1.0 / cURL / JS / Python code generation
 * - Client-side upload magic-byte & SVG/XSS pre-flight security audit
 */

export type SupportedCrs = 'EPSG:4326' | 'EPSG:3857' | 'EPSG:5179' | 'EPSG:5186';

interface TmParams {
  lat0Deg: number;
  lon0Deg: number;
  k0: number;
  x0: number;
  y0: number;
}

const GRS80_A = 6378137.0;
const GRS80_F = 1 / 298.257222101;
const GRS80_E2 = 2 * GRS80_F - GRS80_F * GRS80_F;
const GRS80_EP2 = GRS80_E2 / (1 - GRS80_E2);
const DEG2RAD = Math.PI / 180;
const RAD2DEG = 180 / Math.PI;

const TM_DEFS: Record<'EPSG:5179' | 'EPSG:5186', TmParams> = {
  'EPSG:5179': { lat0Deg: 38.0, lon0Deg: 127.5, k0: 0.9996, x0: 1_000_000.0, y0: 2_000_000.0 },
  'EPSG:5186': { lat0Deg: 38.0, lon0Deg: 127.0, k0: 1.0, x0: 200_000.0, y0: 600_000.0 },
};

function meridionalArc(latRad: number): number {
  const e2 = GRS80_E2;
  const e4 = e2 * e2;
  const e6 = e4 * e2;
  return (
    GRS80_A *
    ((1 - e2 / 4 - (3 * e4) / 64 - (5 * e6) / 256) * latRad -
      ((3 * e2) / 8 + (3 * e4) / 32 + (45 * e6) / 1024) * Math.sin(2 * latRad) +
      ((15 * e4) / 256 + (45 * e6) / 1024) * Math.sin(4 * latRad) -
      ((35 * e6) / 3072) * Math.sin(6 * latRad))
  );
}

function wgs84ToTm(lonDeg: number, latDeg: number, p: TmParams): [number, number] {
  const phi = latDeg * DEG2RAD;
  const lam = lonDeg * DEG2RAD;
  const phi0 = p.lat0Deg * DEG2RAD;
  const lam0 = p.lon0Deg * DEG2RAD;

  const sinP = Math.sin(phi);
  const cosP = Math.cos(phi);
  const tanP = Math.tan(phi);

  const N = GRS80_A / Math.sqrt(1 - GRS80_E2 * sinP * sinP);
  const T = tanP * tanP;
  const C = GRS80_EP2 * cosP * cosP;
  const A = cosP * (lam - lam0);
  const M = meridionalArc(phi);
  const M0 = meridionalArc(phi0);

  const x =
    p.x0 +
    p.k0 *
      N *
      (A +
        ((1 - T + C) * Math.pow(A, 3)) / 6 +
        ((5 - 18 * T + T * T + 72 * C - 58 * GRS80_EP2) * Math.pow(A, 5)) / 120);
  const y =
    p.y0 +
    p.k0 *
      (M -
        M0 +
        N *
          tanP *
          ((A * A) / 2 +
            ((5 - T + 9 * C + 4 * C * C) * Math.pow(A, 4)) / 24 +
            ((61 - 58 * T + T * T + 600 * C - 330 * GRS80_EP2) * Math.pow(A, 6)) / 720));
  return [x, y];
}

function tmToWgs84(x: number, y: number, p: TmParams): [number, number] {
  const e2 = GRS80_E2;
  const e4 = e2 * e2;
  const e6 = e4 * e2;
  const e1 = (1 - Math.sqrt(1 - e2)) / (1 + Math.sqrt(1 - e2));

  const M0 = meridionalArc(p.lat0Deg * DEG2RAD);
  const M = M0 + (y - p.y0) / p.k0;
  const mu = M / (GRS80_A * (1 - e2 / 4 - (3 * e4) / 64 - (5 * e6) / 256));

  const phi1 =
    mu +
    ((3 * e1) / 2 - (27 * Math.pow(e1, 3)) / 32) * Math.sin(2 * mu) +
    ((21 * e1 * e1) / 16 - (55 * Math.pow(e1, 4)) / 32) * Math.sin(4 * mu) +
    ((151 * Math.pow(e1, 3)) / 96) * Math.sin(6 * mu) +
    ((1097 * Math.pow(e1, 4)) / 512) * Math.sin(8 * mu);

  const sinP1 = Math.sin(phi1);
  const cosP1 = Math.cos(phi1);
  const tanP1 = Math.tan(phi1);

  const C1 = GRS80_EP2 * cosP1 * cosP1;
  const T1 = tanP1 * tanP1;
  const N1 = GRS80_A / Math.sqrt(1 - e2 * sinP1 * sinP1);
  const R1 = (GRS80_A * (1 - e2)) / Math.pow(1 - e2 * sinP1 * sinP1, 1.5);
  const D = (x - p.x0) / (N1 * p.k0);

  const latRad =
    phi1 -
    ((N1 * tanP1) / R1) *
      ((D * D) / 2 -
        ((5 + 3 * T1 + 10 * C1 - 4 * C1 * C1 - 9 * GRS80_EP2) * Math.pow(D, 4)) / 24 +
        ((61 + 90 * T1 + 298 * C1 + 45 * T1 * T1 - 252 * GRS80_EP2 - 3 * C1 * C1) * Math.pow(D, 6)) / 720);

  const lonRad =
    p.lon0Deg * DEG2RAD +
    (D -
      ((1 + 2 * T1 + C1) * Math.pow(D, 3)) / 6 +
      ((5 - 2 * C1 + 28 * T1 - 3 * C1 * C1 + 8 * GRS80_EP2 + 24 * T1 * T1) * Math.pow(D, 5)) / 120) /
      cosP1;

  return [lonRad * RAD2DEG, latRad * RAD2DEG];
}

export function transformPoint(
  x: number,
  y: number,
  from: SupportedCrs,
  to: SupportedCrs
): [number, number] {
  if (!Number.isFinite(x) || !Number.isFinite(y)) {
    throw new Error('유효한 숫자 좌표를 입력해 주세요.');
  }
  if (from === to) return [x, y];

  // Step 1: Convert source CRS -> WGS84 (lon, lat)
  let lon = x;
  let lat = y;
  if (from === 'EPSG:3857') {
    lon = (x / GRS80_A) * RAD2DEG;
    lat = (2 * Math.atan(Math.exp(y / GRS80_A)) - Math.PI / 2) * RAD2DEG;
  } else if (from === 'EPSG:5179' || from === 'EPSG:5186') {
    [lon, lat] = tmToWgs84(x, y, TM_DEFS[from]);
  }

  // Step 2: Convert WGS84 -> target CRS
  if (to === 'EPSG:4326') return [lon, lat];
  if (to === 'EPSG:3857') {
    const clampedLat = Math.max(-85.05112878, Math.min(85.05112878, lat));
    const mx = GRS80_A * lon * DEG2RAD;
    const my = GRS80_A * Math.log(Math.tan(Math.PI / 4 + (clampedLat * DEG2RAD) / 2));
    return [mx, my];
  }
  return wgs84ToTm(lon, lat, TM_DEFS[to]);
}

export interface BatchTransformRow {
  line: number;
  label: string;
  srcX: number;
  srcY: number;
  dstX: number;
  dstY: number;
}

export function batchTransformCsv(
  rawCsv: string,
  from: SupportedCrs,
  to: SupportedCrs
): { rows: BatchTransformRow[]; csvOutput: string; neutralizedFormulas: number } {
  const lines = rawCsv
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean);
  const rows: BatchTransformRow[] = [];
  let neutralizedFormulas = 0;

  lines.forEach((line, idx) => {
    const parts = line.split(/[,\t]+/).map((s) => s.trim());
    if (parts.length < 2) return;
    let label = `PT-${idx + 1}`;
    let sx: number;
    let sy: number;
    if (parts.length >= 3 && Number.isNaN(Number(parts[0]))) {
      label = parts[0];
      sx = Number(parts[1]);
      sy = Number(parts[2]);
    } else {
      sx = Number(parts[0]);
      sy = Number(parts[1]);
    }
    if (!Number.isFinite(sx) || !Number.isFinite(sy)) return;
    const [dx, dy] = transformPoint(sx, sy, from, to);
    rows.push({ line: idx + 1, label, srcX: sx, srcY: sy, dstX: dx, dstY: dy });
  });

  const precision = to === 'EPSG:4326' ? 6 : 3;
  const csvLines = [`label,${from}_x,${from}_y,${to}_x,${to}_y`];
  for (const r of rows) {
    const safeLabel = neutralizeCsvCell(r.label);
    if (safeLabel !== r.label) neutralizedFormulas++;
    csvLines.push(
      `${safeLabel},${r.srcX},${r.srcY},${r.dstX.toFixed(precision)},${r.dstY.toFixed(precision)}`
    );
  }
  return { rows, csvOutput: csvLines.join('\n'), neutralizedFormulas };
}

export function neutralizeCsvCell(cell: string): string {
  if (!cell) return '';
  const ch = cell.charAt(0);
  if (ch === '=' || ch === '+' || ch === '-' || ch === '@' || ch === '\t' || ch === '\r') {
    return `'${cell}`;
  }
  return cell;
}

export function parseSimpleWktToGeoJson(rawWkt: string): Record<string, unknown> {
  const wkt = rawWkt.trim();
  const ptMatch = /^POINT\s*\(\s*([-+]?\d+(?:\.\d+)?)\s+([-+]?\d+(?:\.\d+)?)\s*\)$/i.exec(wkt);
  if (ptMatch) {
    return {
      type: 'Feature',
      properties: { source: 'WKT' },
      geometry: { type: 'Point', coordinates: [Number(ptMatch[1]), Number(ptMatch[2])] },
    };
  }
  const polyMatch = /^POLYGON\s*\(\(\s*(.+?)\s*\)\)$/i.exec(wkt);
  if (polyMatch) {
    const ring = polyMatch[1].split(',').map((pair) => {
      const [x, y] = pair.trim().split(/\s+/).map(Number);
      if (!Number.isFinite(x) || !Number.isFinite(y)) throw new Error('잘못된 POLYGON 좌표입니다.');
      return [x, y];
    });
    return {
      type: 'Feature',
      properties: { source: 'WKT' },
      geometry: { type: 'Polygon', coordinates: [ring] },
    };
  }
  throw new Error('POINT(x y) 또는 POLYGON((x1 y1, ...)) 형식의 WKT를 입력해 주세요.');
}

export function buildCodeSnippets(options: {
  baseUrl: string;
  apiKey: string;
  from: SupportedCrs;
  to: SupportedCrs;
  x: number;
  y: number;
  layer: string;
}): { curl: string; js: string; python: string; wfsXml: string; cspHeader: string } {
  const base = options.baseUrl.replace(/\/+$/, '');
  const curl = `curl -s "${base}/openapi/v1/transform?x=${options.x}&y=${options.y}&from=${options.from}&to=${options.to}" \\\n  -H "X-API-Key: ${options.apiKey}"`;
  const js = `const res = await fetch(\n  "${base}/openapi/v1/transform?x=${options.x}&y=${options.y}&from=${options.from}&to=${options.to}",\n  { headers: { "X-API-Key": "${options.apiKey}" } }\n);\nconsole.log(await res.json());`;
  const python = `import requests\nr = requests.get(\n    "${base}/openapi/v1/transform",\n    params={"x": ${options.x}, "y": ${options.y}, "from": "${options.from}", "to": "${options.to}"},\n    headers={"X-API-Key": "${options.apiKey}"},\n    timeout=5,\n)\nprint(r.json())`;
  const wfsXml = `<?xml version="1.0" encoding="UTF-8"?>\n<wfs:Transaction service="WFS" version="1.1.0"\n  xmlns:wfs="http://www.opengis.net/wfs"\n  xmlns:gml="http://www.opengis.net/gml">\n  <wfs:Insert>\n    <feature name="${options.layer}">\n      <geom>\n        <gml:Point srsName="${options.to}">\n          <gml:pos>${options.x} ${options.y}</gml:pos>\n        </gml:Point>\n      </geom>\n    </feature>\n  </wfs:Insert>\n</wfs:Transaction>`;
  const cspHeader = `Content-Security-Policy: frame-ancestors 'self' https://duduri97.github.io`;
  return { curl, js, python, wfsXml, cspHeader };
}

export function auditClientFileSafety(fileName: string, contentSample: string): {
  safe: boolean;
  risks: string[];
} {
  const risks: string[] = [];
  const lower = fileName.toLowerCase();
  if (lower.endsWith('.svg') || lower.endsWith('.html') || lower.endsWith('.htm')) {
    risks.push('XSS 위험: 활성 마크업(.svg/.html) 업로드는 차단됩니다.');
  }
  const head = contentSample.trim().slice(0, 128).toLowerCase();
  if (head.includes('<svg') || head.includes('<script') || head.includes('<!doctype')) {
    risks.push('매직바이트/시그니처 불일치: 내부에 HTML/SVG/XXE 마크업이 감지되었습니다.');
  }
  if (/^[=+\-@]/m.test(contentSample) && lower.endsWith('.csv')) {
    risks.push('CSV Formula Injection 패턴(=, +, -, @ 시작 셀) 감지 → 자동 중화 필요.');
  }
  return { safe: risks.length === 0, risks };
}
