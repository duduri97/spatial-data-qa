import { describe, expect, it } from 'vitest';
import { computeDemoRepairPreview, computeDemoVersionDelta, samples, SEED_ID, versionLabel } from '../data';

describe('spatial-data-qa frontend domain utilities', () => {
  it('formats seed and UUID version labels deterministically', () => {
    expect(versionLabel(null)).toBe('—');
    expect(versionLabel(SEED_ID)).toBe('v1');
    expect(versionLabel('12345678-90ab-cdef-1234-567890abcdef')).toBe('12345678');
  });

  it('detects duplicate ID, missing name, and self-intersecting bow-tie on invalid sample', () => {
    const invalidSample = samples.find((s) => s.versionId === '검토본')!;
    expect(invalidSample.status).toBe('FAILED');
    expect(invalidSample.issues.map((i) => i.code)).toEqual([
      'DUPLICATE_ID',
      'REQUIRED_NAME',
      'INVALID_GEOMETRY',
    ]);
    expect(invalidSample.issues[2].location).not.toBeNull();
  });

  it('computes EPSG:5186 vs EPSG:3857 Web Mercator area distortion (~59.1%) and repair count', () => {
    const invalidSample = samples.find((s) => s.versionId === '검토본')!;
    const repair = computeDemoRepairPreview(invalidSample);
    expect(repair.repairedCount).toBe(1);
    expect(repair.totalArea3857Sqm).toBeGreaterThan(repair.totalArea5186Sqm * 1.55);
    expect(repair.webMercatorDistortionPercent).toBeGreaterThan(58);
  });

  it('computes Round Delta resolved and newly introduced issues across v1 -> draft -> v2', () => {
    const v1 = samples.find((s) => s.versionId === SEED_ID)!;
    const draft = samples.find((s) => s.versionId === '검토본')!;
    const v2 = samples.find((s) => s.versionId === 'v2')!;

    const deltaToDraft = computeDemoVersionDelta(v1, draft);
    expect(deltaToDraft.newIssueCount).toBe(3);
    expect(deltaToDraft.resolvedCount).toBe(0);

    const deltaToV2 = computeDemoVersionDelta(draft, v2);
    expect(deltaToV2.resolvedCount).toBe(3);
    expect(deltaToV2.newIssueCount).toBe(0);
    expect(deltaToV2.persistentCount).toBe(0);
  });
});
