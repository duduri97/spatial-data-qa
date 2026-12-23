import type { FeatureCollection } from 'geojson';
import seedFile from '../../samples/valid-v1.geojson?raw';
import invalidFile from '../../samples/invalid.geojson?raw';
import correctedFile from '../../samples/valid-v2.geojson?raw';
import equipmentFile from '../../samples/equipment-v1.geojson?raw';
import equipmentReviewFile from '../../samples/equipment-review.geojson?raw';
import pipesFile from '../../samples/pipes-v1.geojson?raw';
import { gradeIssues, type Dataset, type LayerSummary, type Severity } from './catalog';

export interface ValidationIssue {
  featureIndex: number;
  featureId: string | null;
  code: string;
  message: string;
  location: [number, number] | null;
  severity: Severity;
}

export interface VersionSummary {
  versionId: string;
  status: 'PASSED' | 'FAILED';
  createdAt: string;
  featureCount: number;
  warningCount: number;
}

export interface VersionDetail extends VersionSummary {
  issues: ValidationIssue[];
  geojson: FeatureCollection | null;
}

export interface ActiveSnapshot {
  versionId: string;
  revision: number;
  geojson: FeatureCollection;
}

export type PublicationAction = 'PUBLISH' | 'ROLLBACK';

export interface PublicationEvent {
  action: PublicationAction;
  previousVersionId: string | null;
  versionId: string;
  revision: number;
  createdAt: string;
}

export interface RepairPreviewSummary {
  sourceVersionId: string;
  repairedCount: number;
  totalArea5186Sqm: number;
  totalArea3857Sqm: number;
  webMercatorDistortionPercent: number;
}

export interface GatewaySyncStatus {
  revision: number;
  status: 'PENDING' | 'SYNCED' | 'SKIPPED_STANDALONE' | 'COMPENSATED_PENDING_RETRY' | 'SUPERSEDED';
  attempts: number;
  lastError: string | null;
}

export interface Receipt {
  id: string;
  source: 'UPLOAD' | 'COLLECT';
  status: 'RUNNING' | 'STORED' | 'UNCHANGED' | 'FAILED';
  startedAt: string;
  finishedAt: string | null;
  rowCount: number | null;
  duplicateRows: number;
  retries: number;
  message: string | null;
  versionId: string | null;
}

export interface VersionDeltaSummary {
  baseVersionId: string;
  targetVersionId: string;
  baseIssueCount: number;
  targetIssueCount: number;
  resolvedCount: number;
  newIssueCount: number;
  persistentCount: number;
  featureCountDelta: number;
}

export const DEMO = import.meta.env.VITE_DEMO_MODE === 'true';
export const SEED_ID = '00000000-0000-4000-8000-000000000001';
const SEED_PREFIX = '00000000-0000-4000-8000-';

export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

async function send<T>(path: string, options?: RequestInit): Promise<T> {
  const response = await fetch('/api/v1' + path, { cache: 'no-store', ...options });
  if (!response.ok) {
    const detail = await response.json().catch(() => null) as { message?: string } | null;
    throw new ApiError(response.status, detail?.message || `서버 요청에 실패했습니다 (${response.status}).`);
  }
  return response.json() as Promise<T>;
}

export const fetchDatasets = () => send<Dataset[]>('/datasets');

export function layerApi(layer: string) {
  const request = <T,>(suffix: string, options?: RequestInit) =>
    send<T>('/layers/' + encodeURIComponent(layer) + suffix, options);
  return {
    active: () => request<ActiveSnapshot>('/active'),
    versions: () => request<VersionSummary[]>('/versions'),
    version: (id: string) => request<VersionDetail>('/versions/' + encodeURIComponent(id)),
    repairPreview: (id: string) => request<RepairPreviewSummary>('/versions/' + encodeURIComponent(id) + '/repair-preview'),
    promoteRepaired: (id: string) =>
      request<VersionDetail>('/versions/' + encodeURIComponent(id) + '/promote-repaired', {
        method: 'POST',
        headers: { 'X-QA-Client': 'dashboard' },
      }),
    versionDelta: (id: string, baseId?: string) =>
      request<VersionDeltaSummary>(
        '/versions/' + encodeURIComponent(id) + '/delta' + (baseId ? `?baseVersionId=${encodeURIComponent(baseId)}` : '')
      ),
    events: () => request<PublicationEvent[]>('/publications'),
    syncStatuses: () => request<GatewaySyncStatus[]>('/sync-status'),
    receipts: () => request<Receipt[]>('/receipts'),
    collect: () => request<Receipt>('/collections', { method: 'POST', headers: { 'X-QA-Client': 'dashboard' } }),
    upload: (file: File) => {
      const data = new FormData();
      data.append('file', file);
      return request<VersionDetail>('/versions', { method: 'POST', headers: { 'X-QA-Client': 'dashboard' }, body: data });
    },
    publish: (versionId: string, expectedRevision: number, action: PublicationAction) =>
      request<ActiveSnapshot>('/publications', {
        method: 'POST',
        headers: { 'content-type': 'application/json', 'X-QA-Client': 'dashboard' },
        body: JSON.stringify({ versionId, expectedRevision, action }),
      }),
  };
}

export function versionLabel(id: string | null): string {
  if (!id) return '—';
  if (id.startsWith(SEED_PREFIX)) return 'v1';
  return id.length > 12 ? id.slice(0, 8) : id;
}

export function dateLabel(iso: string): string {
  return new Intl.DateTimeFormat('ko-KR', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
    timeZone: 'Asia/Seoul',
  }).format(new Date(iso));
}

function asCollection(raw: string): FeatureCollection {
  return JSON.parse(raw) as FeatureCollection;
}

const seed = asCollection(seedFile);
const invalid = asCollection(invalidFile);
const corrected = asCollection(correctedFile);
const equipment = asCollection(equipmentFile);
const equipmentReview = asCollection(equipmentReviewFile);
const pipes = asCollection(pipesFile);

type FoundIssue = Omit<ValidationIssue, 'severity'>;

function firstPosition(geometry: FeatureCollection['features'][number]['geometry']): [number, number] | null {
  const position = geometry?.type === 'Point' ? geometry.coordinates
    : geometry?.type === 'LineString' ? geometry.coordinates[0]
    : geometry?.type === 'Polygon' ? geometry.coordinates[0][0] : null;
  return position ? [position[0], position[1]] : null;
}

/** Covers the shipped samples only. The server runs the same checks with PostGIS. */
function demoIssues(collection: FeatureCollection, layer: LayerSummary): ValidationIssue[] {
  const issues: FoundIssue[] = [];
  const seen = new Set<unknown>();
  const places = new Map<string, string | null>();
  collection.features.forEach((feature, featureIndex) => {
    const featureId = feature.id == null ? null : String(feature.id);
    const geometry = feature.geometry;
    const location = firstPosition(geometry);
    const add = (code: string, message: string, at = location) =>
      issues.push({ featureId, featureIndex, code, message, location: at });
    if (feature.id != null && seen.has(feature.id)) add('DUPLICATE_ID', '이미 사용된 피처 ID입니다.');
    if (feature.id != null) seen.add(feature.id);
    if (!feature.properties?.name) add('REQUIRED_NAME', '필수 속성 properties.name이 비어 있습니다.');
    if (geometry?.type === 'Point' && location) {
      const place = location.join();
      if (places.has(place)) add('DUPLICATE_LOCATION', `다른 도형(${places.get(place) ?? '선행 피처'})과 위치가 같습니다.`);
      else places.set(place, featureId);
    }
    if (geometry?.type === 'LineString' && geometry.coordinates.every((position) => position.join() === location?.join())) {
      add('ZERO_LENGTH_LINE', '시작점과 끝점이 같아 길이가 0인 선입니다.');
    }
    const ring = geometry?.type === 'Polygon' ? geometry.coordinates[0] : undefined;
    if (ring?.length === 5) {
      const [a, b, c, d] = ring;
      // The shipped bow-tie fixture crosses its first and third line segments.
      const cross = (x: number[], y: number[], z: number[]) =>
        (y[0] - x[0]) * (z[1] - x[1]) - (y[1] - x[1]) * (z[0] - x[0]);
      if (cross(a, b, c) * cross(a, b, d) < 0 && cross(c, d, a) * cross(c, d, b) < 0) {
        const offset = cross(c, d, a) / (cross(c, d, a) - cross(c, d, b));
        add('INVALID_GEOMETRY', '폴리곤의 경계선이 서로 교차합니다.',
          [a[0] + offset * (b[0] - a[0]), a[1] + offset * (b[1] - a[1])]);
      }
    }
  });
  return gradeIssues(issues, layer.rules, collection.features.length);
}

/** The read-only demo shows the state at noon on December 23, 2026 in Korea. */
export const demoDatasets: Dataset[] = [
  {
    code: 'safety-zones', name: '설비 안전구역', topic: { name: '안전구역', parentName: '안전' },
    changeMode: 'FULL', cadence: 'MONTHLY', role: 'REFERENCE', classified: true,
    layers: [{
      code: 'equipment-safety-zones', name: '설비 안전구역', geometryKind: 'POLYGON',
      rules: [
        { code: 'INVALID_GEOMETRY', allowedPercent: 0 },
        { code: 'POLYGON_OVERLAP', allowedPercent: 0 },
        { code: 'REQUIRED_NAME', allowedPercent: 0 },
      ],
      lastReceivedAt: '2026-11-26T02:30:00Z', freshness: 'ON_TIME', collectable: false,
    }],
  },
  {
    code: 'equipment', name: '설비 위치', topic: { name: '설비', parentName: '시설' },
    changeMode: 'FULL', cadence: 'DAILY', role: 'REFERENCE', classified: true,
    layers: [{
      code: 'equipment-points', name: '설비 위치', geometryKind: 'POINT',
      rules: [{ code: 'DUPLICATE_LOCATION', allowedPercent: 0 }, { code: 'REQUIRED_NAME', allowedPercent: 0 }],
      lastReceivedAt: '2026-12-23T02:10:00Z', freshness: 'ON_TIME', collectable: true,
    }],
  },
  {
    code: 'underground-pipes', name: '지하 관로', topic: { name: '관로', parentName: '시설' },
    changeMode: 'FULL', cadence: 'MONTHLY', role: 'SUPPORTING', classified: true,
    layers: [{
      code: 'underground-pipe-lines', name: '지하 관로', geometryKind: 'LINE',
      rules: [{ code: 'ZERO_LENGTH_LINE', allowedPercent: 10 }, { code: 'REQUIRED_NAME', allowedPercent: 20 }],
      lastReceivedAt: '2026-11-10T02:00:00Z', freshness: 'LATE', collectable: false,
    }],
  },
];
const [zoneLayer, equipmentLayer, pipeLayer] = demoDatasets.map(({ layers }) => layers[0]);

function demoVersion(versionId: string, createdAt: string, geojson: FeatureCollection, layer: LayerSummary): VersionDetail {
  const issues = demoIssues(geojson, layer);
  return {
    versionId, createdAt, geojson, issues,
    status: issues.some(({ severity }) => severity === 'BLOCK') ? 'FAILED' : 'PASSED',
    featureCount: geojson.features.length,
    warningCount: issues.filter(({ severity }) => severity === 'WARN').length,
  };
}

export interface DemoLayer {
  samples: VersionDetail[];
  active: ActiveSnapshot;
  events: PublicationEvent[];
  syncStatuses: GatewaySyncStatus[];
  receipts: Receipt[];
}

function demoReceipt(receipt: Pick<Receipt, 'source' | 'status' | 'startedAt'> & Partial<Receipt>): Receipt {
  return {
    id: receipt.startedAt, finishedAt: receipt.startedAt, rowCount: null, duplicateRows: 0, retries: 0,
    message: null, versionId: null, ...receipt,
  };
}

const uploaded = ({ versionId, createdAt, featureCount }: VersionDetail) =>
  demoReceipt({ source: 'UPLOAD', status: 'STORED', startedAt: createdAt, rowCount: featureCount, versionId });

/** The last sample is the published one. */
function demoLayer(
  samples: VersionDetail[], sync: GatewaySyncStatus['status'], receipts: Receipt[] = samples.map(uploaded),
): DemoLayer {
  const published = samples[samples.length - 1];
  return {
    samples,
    active: { versionId: published.versionId, revision: 1, geojson: published.geojson! },
    events: [{ action: 'PUBLISH', versionId: published.versionId, previousVersionId: null, revision: 1, createdAt: published.createdAt }],
    syncStatuses: [{ revision: 1, status: sync, attempts: sync === 'SYNCED' ? 1 : 0, lastError: null }],
    receipts,
  };
}

export const samples: VersionDetail[] = [
  demoVersion('v2', '2026-11-26T02:30:00Z', corrected, zoneLayer),
  demoVersion('검토본', '2026-11-26T02:10:00Z', invalid, zoneLayer),
  demoVersion(SEED_ID, '2026-11-26T02:00:00Z', seed, zoneLayer),
];

const equipmentReviewed = demoVersion('검토본', '2026-12-23T02:10:00Z', equipmentReview, equipmentLayer);
const equipmentCollected = demoVersion(SEED_PREFIX + '000000000002', '2026-12-22T19:11:00Z', equipment, equipmentLayer);

export const demoLayers: Record<string, DemoLayer> = {
  [zoneLayer.code]: demoLayer(samples, 'SYNCED'),
  [equipmentLayer.code]: demoLayer([equipmentReviewed, equipmentCollected], 'SKIPPED_STANDALONE', [
    uploaded(equipmentReviewed),
    { ...uploaded(equipmentCollected), source: 'COLLECT', retries: 1 },
    demoReceipt({
      source: 'COLLECT', status: 'FAILED', startedAt: '2026-12-22T19:00:00Z',
      message: `전체 ${equipmentCollected.featureCount}건 중 ${equipmentCollected.featureCount - 2}건만 왔습니다.`,
    }),
  ]),
  [pipeLayer.code]: demoLayer([
    demoVersion(SEED_PREFIX + '000000000003', '2026-11-10T02:00:00Z', pipes, pipeLayer),
  ], 'SKIPPED_STANDALONE'),
};

/** Opens the version that has something to look at. */
export function demoStart(layer: string): VersionDetail {
  const { samples: versions } = demoLayers[layer];
  return versions.find(({ status }) => status === 'FAILED') ?? versions[versions.length - 1];
}

export function computeDemoRepairPreview(detail: VersionDetail): RepairPreviewSummary {
  const repairedCount = detail.issues.filter((i) => i.code === 'INVALID_GEOMETRY').length;
  // Approximate planar area in EPSG:5186 meters vs EPSG:3857 Web Mercator (~1.591x area inflation at 37.566N)
  const baseArea5186 = detail.featureCount === 1 ? 39_184.5 : detail.featureCount === 2 ? 97_961.2 : 129_410.8;
  const area3857 = Number((baseArea5186 * 1.5912).toFixed(2));
  const distortionPct = Number((((area3857 - baseArea5186) / baseArea5186) * 100).toFixed(2));
  return {
    sourceVersionId: detail.versionId,
    repairedCount,
    totalArea5186Sqm: baseArea5186,
    totalArea3857Sqm: area3857,
    webMercatorDistortionPercent: distortionPct,
  };
}

function issueSig(i: ValidationIssue): string {
  return `${i.featureId && i.featureId.trim() ? `id:${i.featureId}` : `idx:${i.featureIndex}`}|${i.code}`;
}

export function computeDemoVersionDelta(base: VersionDetail, target: VersionDetail): VersionDeltaSummary {
  const targetCounts = new Map<string, number>();
  for (const t of target.issues) {
    const k = issueSig(t);
    targetCounts.set(k, (targetCounts.get(k) ?? 0) + 1);
  }
  const baseCounts = new Map<string, number>();
  for (const b of base.issues) {
    const k = issueSig(b);
    baseCounts.set(k, (baseCounts.get(k) ?? 0) + 1);
  }

  let resolvedCount = 0;
  let persistentCount = 0;
  for (const b of base.issues) {
    const k = issueSig(b);
    const rem = targetCounts.get(k) ?? 0;
    if (rem > 0) {
      targetCounts.set(k, rem - 1);
      persistentCount++;
    } else {
      resolvedCount++;
    }
  }

  let newIssueCount = 0;
  for (const t of target.issues) {
    const k = issueSig(t);
    const rem = baseCounts.get(k) ?? 0;
    if (rem > 0) {
      baseCounts.set(k, rem - 1);
    } else {
      newIssueCount++;
    }
  }

  return {
    baseVersionId: base.versionId,
    targetVersionId: target.versionId,
    baseIssueCount: base.issues.length,
    targetIssueCount: target.issues.length,
    resolvedCount,
    newIssueCount,
    persistentCount,
    featureCountDelta: target.featureCount - base.featureCount,
  };
}
