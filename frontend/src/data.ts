import type { FeatureCollection } from 'geojson';
import seedFile from '../../samples/valid-v1.geojson?raw';
import invalidFile from '../../samples/invalid.geojson?raw';
import correctedFile from '../../samples/valid-v2.geojson?raw';

export interface ValidationIssue {
  featureIndex: number;
  featureId: string | null;
  code: string;
  message: string;
  location: [number, number] | null;
}

export interface VersionSummary {
  versionId: string;
  status: 'PASSED' | 'FAILED';
  createdAt: string;
  featureCount: number;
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
const layerPath = '/api/v1/layers/equipment-safety-zones';

export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

async function request<T>(suffix: string, options?: RequestInit): Promise<T> {
  const response = await fetch(layerPath + suffix, { cache: 'no-store', ...options });
  if (!response.ok) {
    const detail = await response.json().catch(() => null) as { message?: string } | null;
    throw new ApiError(response.status, detail?.message || `서버 요청에 실패했습니다 (${response.status}).`);
  }
  return response.json() as Promise<T>;
}

export const api = {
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

export function versionLabel(id: string | null): string {
  if (!id) return '—';
  if (id === SEED_ID) return 'v1';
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

function demoIssues(collection: FeatureCollection): ValidationIssue[] {
  const issues: ValidationIssue[] = [];
  const seen = new Set<unknown>();
  collection.features.forEach((feature, featureIndex) => {
    const featureId = feature.id == null ? null : String(feature.id);
    const geometry = feature.geometry;
    const ring = geometry?.type === 'Polygon' ? geometry.coordinates[0] : undefined;
    const point = ring?.[0];
    const shapeLocation: [number, number] | null = point ? [point[0], point[1]] : null;
    if (feature.id != null && seen.has(feature.id)) {
      issues.push({ featureId, featureIndex, code: 'DUPLICATE_ID', message: '이미 사용된 피처 ID입니다.', location: shapeLocation });
    }
    if (feature.id != null) seen.add(feature.id);
    if (!feature.properties?.name) {
      issues.push({ featureId, featureIndex, code: 'REQUIRED_NAME', message: '필수 속성 properties.name이 비어 있습니다.', location: shapeLocation });
    }
    if (ring?.length === 5) {
      const [a, b, c, d] = ring;
      // The shipped bow-tie fixture crosses its first and third line segments.
      const cross = (x: number[], y: number[], z: number[]) =>
        (y[0] - x[0]) * (z[1] - x[1]) - (y[1] - x[1]) * (z[0] - x[0]);
      if (cross(a, b, c) * cross(a, b, d) < 0 && cross(c, d, a) * cross(c, d, b) < 0) {
        const offset = cross(c, d, a) / (cross(c, d, a) - cross(c, d, b));
        issues.push({
          featureId, featureIndex, code: 'INVALID_GEOMETRY', message: '폴리곤의 경계선이 서로 교차합니다.',
          location: [a[0] + offset * (b[0] - a[0]), a[1] + offset * (b[1] - a[1])],
        });
      }
    }
  });
  return issues;
}

export const samples: VersionDetail[] = [
  { versionId: 'v2', createdAt: '2026-11-26T02:30:00Z', status: 'PASSED', featureCount: corrected.features.length, geojson: corrected, issues: [] },
  { versionId: '검토본', createdAt: '2026-11-26T02:10:00Z', status: 'FAILED', featureCount: invalid.features.length, geojson: invalid, issues: demoIssues(invalid) },
  { versionId: SEED_ID, createdAt: '2026-11-26T02:00:00Z', status: 'PASSED', featureCount: seed.features.length, geojson: seed, issues: [] },
];

export const sampleActive: ActiveSnapshot = { versionId: SEED_ID, revision: 1, geojson: seed };
export const sampleEvents: PublicationEvent[] = [
  { action: 'PUBLISH', versionId: SEED_ID, previousVersionId: null, revision: 1, createdAt: samples[2].createdAt },
];
export const sampleSyncStatuses: GatewaySyncStatus[] = [
  { revision: 1, status: 'SYNCED', attempts: 1, lastError: null },
];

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
