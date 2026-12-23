export type GeometryKind = 'POINT' | 'LINE' | 'POLYGON';
export type Role = 'REFERENCE' | 'SUPPORTING' | 'DERIVED';
export type Cadence = 'DAILY' | 'WEEKLY' | 'MONTHLY' | 'ON_DEMAND';
export type Severity = 'BLOCK' | 'WARN';
export type Freshness = 'ON_TIME' | 'LATE' | 'NEVER' | 'NOT_TRACKED';

/** Up to allowedPercent of the features may have the problem. 0 means one is enough to block. */
export interface CheckRule {
  code: string;
  allowedPercent: number;
}

export interface LayerSummary {
  code: string;
  name: string;
  geometryKind: GeometryKind;
  rules: CheckRule[];
  lastReceivedAt: string | null;
  freshness: Freshness;
  /** The server knows where to collect this layer from. */
  collectable: boolean;
}

export interface Dataset {
  code: string;
  name: string;
  topic: { name: string; parentName: string | null } | null;
  changeMode: 'FULL' | null;
  cadence: Cadence | null;
  role: Role | null;
  classified: boolean;
  layers: LayerSummary[];
}

export const KIND_LABEL: Record<GeometryKind, string> = { POINT: '점', LINE: '선', POLYGON: '면' };
export const ROLE_LABEL: Record<Role, string> = { REFERENCE: '기준', SUPPORTING: '참고', DERIVED: '계산 결과' };
export const CADENCE_LABEL: Record<Cadence, string> = { DAILY: '매일', WEEKLY: '매주', MONTHLY: '매월', ON_DEMAND: '수시' };
export const FRESHNESS_LABEL: Record<Freshness, string> = {
  ON_TIME: '제때 받음', LATE: '늦음', NEVER: '받은 적 없음', NOT_TRACKED: '정해진 때 없음',
};
export const CHECK_LABEL: Record<string, string> = {
  INVALID_FEATURE: '형식 오류',
  INVALID_COORDINATES: '좌표 오류',
  REQUIRED_ID: 'ID 없음',
  DUPLICATE_ID: 'ID 중복',
  REQUIRED_NAME: '이름 없음',
  INVALID_GEOMETRY: '꼬인 도형',
  POLYGON_OVERLAP: '겹친 도형',
  ZERO_LENGTH_LINE: '길이 0인 선',
  DUPLICATE_LOCATION: '같은 위치',
};

export function checkLabel(code: string): string {
  return CHECK_LABEL[code] ?? code.replaceAll('_', ' ');
}

export function mainTopic(dataset: Dataset): string | null {
  return dataset.topic ? dataset.topic.parentName ?? dataset.topic.name : null;
}

export function filterDatasets(datasets: Dataset[], topic: string, role: string): Dataset[] {
  return datasets.filter((dataset) =>
    (!topic || mainTopic(dataset) === topic) && (!role || dataset.role === role));
}

/** Same decision as CheckPolicy.grade on the server. Only the read-only demo uses it. */
export function gradeIssues<T extends { code: string; featureIndex: number }>(
  issues: T[], rules: CheckRule[], featureCount: number,
): (T & { severity: Severity })[] {
  return issues.map((issue) => {
    const allowed = rules.find((rule) => rule.code === issue.code)?.allowedPercent ?? 0;
    const affected = new Set(issues.filter(({ code }) => code === issue.code).map(({ featureIndex }) => featureIndex)).size;
    return { ...issue, severity: affected * 100 <= allowed * featureCount ? 'WARN' : 'BLOCK' };
  });
}
