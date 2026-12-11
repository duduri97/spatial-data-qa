/**
 * Clean-room browser-local Data Quality Profiler (CSV & GeoJSON):
 * Scores dataset quality (0..100) across completeness (null %), uniqueness (duplicate IDs),
 * spatial bounds (Korea WGS84 envelope 124..132E, 33..39N), and security hygiene (CSV formula cells).
 */

export interface ColumnProfile {
  name: string;
  nullCount: number;
  nullRatioPct: number;
}

export interface DataQualityReport {
  format: 'CSV' | 'GEOJSON';
  rowCount: number;
  columnCount: number;
  duplicateIdCount: number;
  outOfKoreaBoundsCount: number;
  formulaInjectionCount: number;
  overallNullPct: number;
  score: number;
  grade: 'A' | 'B' | 'C' | 'D';
  columns: ColumnProfile[];
  recommendations: string[];
}

function isInKoreaWgs84(lon: number, lat: number): boolean {
  return lon >= 124.0 && lon <= 132.0 && lat >= 33.0 && lat <= 39.0;
}

export function profileDataset(rawText: string): DataQualityReport {
  const trimmed = rawText.trim();
  if (!trimmed) {
    return {
      format: 'CSV',
      rowCount: 0,
      columnCount: 0,
      duplicateIdCount: 0,
      outOfKoreaBoundsCount: 0,
      formulaInjectionCount: 0,
      overallNullPct: 0,
      score: 0,
      grade: 'D',
      columns: [],
      recommendations: ['데이터를 입력하거나 파일을 선택해 주세요.'],
    };
  }

  if (trimmed.startsWith('{')) {
    return profileGeoJson(trimmed);
  }
  return profileCsv(trimmed);
}

function profileGeoJson(rawJson: string): DataQualityReport {
  const parsed = JSON.parse(rawJson) as {
    features?: Array<{
      id?: string | number;
      properties?: Record<string, unknown>;
      geometry?: { type?: string; coordinates?: unknown } | null;
    }>;
  };
  const features = Array.isArray(parsed.features) ? parsed.features : [];
  const keySet = new Set<string>();
  for (const f of features) {
    Object.keys(f.properties ?? {}).forEach((k) => keySet.add(k));
  }
  const colNames = Array.from(keySet);
  const nullCounts: Record<string, number> = Object.fromEntries(colNames.map((k) => [k, 0]));
  const seenIds = new Set<string>();
  let dupIds = 0;
  let outOfBounds = 0;
  let formulaCells = 0;

  for (const f of features) {
    const props = f.properties ?? {};
    const idVal = f.id ?? props.id ?? props.name;
    if (idVal !== undefined && idVal !== null && String(idVal).trim() !== '') {
      const s = String(idVal).trim();
      if (seenIds.has(s)) dupIds++;
      else seenIds.add(s);
    }
    for (const k of colNames) {
      const v = props[k];
      if (v === undefined || v === null || String(v).trim() === '') {
        nullCounts[k]++;
      } else if (/^[=+\-@]/.test(String(v))) {
        formulaCells++;
      }
    }
    const coord = extractFirstPoint(f.geometry);
    if (!coord || !isInKoreaWgs84(coord[0], coord[1])) {
      outOfBounds++;
    }
  }

  return finalizeReport('GEOJSON', features.length, colNames, nullCounts, dupIds, outOfBounds, formulaCells);
}

function extractFirstPoint(geom: { type?: string; coordinates?: unknown } | null | undefined): [number, number] | null {
  if (!geom || !geom.coordinates) return null;
  const c = geom.coordinates;
  if (geom.type === 'Point' && Array.isArray(c) && c.length >= 2) {
    return [Number(c[0]), Number(c[1])];
  }
  if (geom.type === 'Polygon' && Array.isArray(c) && Array.isArray(c[0]) && Array.isArray(c[0][0])) {
    const pt = c[0][0] as number[];
    return [Number(pt[0]), Number(pt[1])];
  }
  if (geom.type === 'LineString' && Array.isArray(c) && Array.isArray(c[0])) {
    const pt = c[0] as number[];
    return [Number(pt[0]), Number(pt[1])];
  }
  return null;
}

function profileCsv(rawCsv: string): DataQualityReport {
  const lines = rawCsv.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  if (lines.length < 2) {
    return finalizeReport('CSV', 0, [], {}, 0, 0, 0);
  }
  const headers = lines[0].split(',').map((h) => h.trim());
  const nullCounts: Record<string, number> = Object.fromEntries(headers.map((h) => [h, 0]));
  const lonIdx = headers.findIndex((h) => /^(lon|lng|longitude|x)$/i.test(h));
  const latIdx = headers.findIndex((h) => /^(lat|latitude|y)$/i.test(h));

  const seenIds = new Set<string>();
  let dupIds = 0;
  let outOfBounds = 0;
  let formulaCells = 0;
  const dataLines = lines.slice(1);

  for (const line of dataLines) {
    const cols = line.split(',').map((c) => c.trim());
    const idKey = cols[0] ?? '';
    if (idKey !== '') {
      if (seenIds.has(idKey)) dupIds++;
      else seenIds.add(idKey);
    }
    headers.forEach((h, idx) => {
      const cell = cols[idx] ?? '';
      if (cell === '' || cell.toLowerCase() === 'null') {
        nullCounts[h]++;
      } else if (/^[=+\-@]/.test(cell) && Number.isNaN(Number(cell))) {
        formulaCells++;
      }
    });
    if (lonIdx >= 0 && latIdx >= 0) {
      const lon = Number(cols[lonIdx]);
      const lat = Number(cols[latIdx]);
      if (!Number.isFinite(lon) || !Number.isFinite(lat) || !isInKoreaWgs84(lon, lat)) {
        outOfBounds++;
      }
    }
  }

  return finalizeReport('CSV', dataLines.length, headers, nullCounts, dupIds, outOfBounds, formulaCells);
}

function finalizeReport(
  format: 'CSV' | 'GEOJSON',
  rowCount: number,
  colNames: string[],
  nullCounts: Record<string, number>,
  duplicateIdCount: number,
  outOfKoreaBoundsCount: number,
  formulaInjectionCount: number
): DataQualityReport {
  const totalCells = Math.max(1, rowCount * Math.max(1, colNames.length));
  let totalNulls = 0;
  const columns: ColumnProfile[] = colNames.map((name) => {
    const nc = nullCounts[name] ?? 0;
    totalNulls += nc;
    const pct = rowCount === 0 ? 0 : Math.round((nc * 1000) / rowCount) / 10;
    return { name, nullCount: nc, nullRatioPct: pct };
  });
  const overallNullPct = rowCount === 0 ? 0 : Math.round((totalNulls * 1000) / totalCells) / 10;

  let penalty = 0;
  penalty += Math.min(35, overallNullPct * 0.9);
  if (rowCount > 0) {
    penalty += Math.min(25, (duplicateIdCount / rowCount) * 60);
    penalty += Math.min(25, (outOfKoreaBoundsCount / rowCount) * 70);
  }
  penalty += Math.min(20, formulaInjectionCount * 10);

  const score = rowCount === 0 ? 0 : Math.max(0, Math.round(100 - penalty));
  const grade: 'A' | 'B' | 'C' | 'D' = score >= 90 ? 'A' : score >= 75 ? 'B' : score >= 60 ? 'C' : 'D';

  const recs: string[] = [];
  if (overallNullPct > 5) recs.push(`전체 결측률 ${overallNullPct}% → 필수 컬럼 NOT NULL 제약 또는 기본값 보정 권장`);
  if (duplicateIdCount > 0) recs.push(`중복 식별자 ${duplicateIdCount}건 감지 → UNIQUE 인덱스 또는 적재 전 중복 제거 필요`);
  if (outOfKoreaBoundsCount > 0) recs.push(`한국 WGS84 영역(124~132°E, 33~39°N) 이탈 ${outOfKoreaBoundsCount}건 → 좌표계(5179/5186) 혼용 또는 X/Y 반전 확인`);
  if (formulaInjectionCount > 0) recs.push(`CSV 수식 주입 패턴 ${formulaInjectionCount}건 감지 → 다운로드 전 "'" 접두어 중화 필수`);
  if (recs.length === 0 && rowCount > 0) recs.push('우수한 품질입니다. 바로 PostGIS/공간 파이프라인에 적재할 수 있습니다.');

  return {
    format,
    rowCount,
    columnCount: colNames.length,
    duplicateIdCount,
    outOfKoreaBoundsCount,
    formulaInjectionCount,
    overallNullPct,
    score,
    grade,
    columns,
    recommendations: recs,
  };
}
