import { describe, expect, it } from 'vitest';
import { filterDatasets, gradeIssues } from '../catalog';
import { demoDatasets, demoLayers, demoStart, versionLabel } from '../data';

const codes = (topic: string, role: string) => filterDatasets(demoDatasets, topic, role).map(({ code }) => code);

describe('dataset catalog', () => {
  it('filters by main topic and role together', () => {
    expect(codes('', '')).toHaveLength(3);
    expect(codes('시설', '')).toEqual(['equipment', 'underground-pipes']);
    expect(codes('시설', 'REFERENCE')).toEqual(['equipment']);
    expect(codes('안전', 'SUPPORTING')).toEqual([]);
  });

  it('blocks reference data and only warns about supporting data for the same share of problems', () => {
    const equipment = demoStart('equipment-points');
    expect(equipment.status).toBe('FAILED');
    expect(equipment.issues.map(({ code, severity }) => [code, severity])).toEqual([
      ['REQUIRED_NAME', 'BLOCK'], ['DUPLICATE_LOCATION', 'BLOCK'],
    ]);

    const pipes = demoStart('underground-pipe-lines');
    expect(pipes.status).toBe('PASSED');
    expect(pipes.warningCount).toBe(2);
    expect(pipes.issues.map(({ code, severity }) => [code, severity])).toEqual([
      ['REQUIRED_NAME', 'WARN'], ['ZERO_LENGTH_LINE', 'WARN'],
    ]);
  });

  it('blocks supporting data above the allowed share', () => {
    const missing = [0, 1, 2].map((featureIndex) => ({ code: 'REQUIRED_NAME', featureIndex }));
    const rules = [{ code: 'REQUIRED_NAME', allowedPercent: 20 }];
    expect(gradeIssues(missing.slice(0, 2), rules, 10).every(({ severity }) => severity === 'WARN')).toBe(true);
    expect(gradeIssues(missing, rules, 10).every(({ severity }) => severity === 'BLOCK')).toBe(true);
  });

  it('starts every layer from a published v1 that passed', () => {
    for (const { active, samples } of Object.values(demoLayers)) {
      expect(versionLabel(active.versionId)).toBe('v1');
      expect(samples.find(({ versionId }) => versionId === active.versionId)?.status).toBe('PASSED');
    }
  });
});
