import { describe, expect, it } from 'vitest';
import { profileDataset } from '../dataQualityProfiler';

describe('dataQualityProfiler (DCQ clean-room browser utility)', () => {
  it('scores clean Korean CSV datasets as Grade A', () => {
    const csv = `id,name,lon,lat\nS1,Seoul,126.978,37.5665\nS2,Pangyo,127.1112,37.4019`;
    const r = profileDataset(csv);
    expect(r.format).toBe('CSV');
    expect(r.rowCount).toBe(2);
    expect(r.score).toBe(100);
    expect(r.grade).toBe('A');
    expect(r.outOfKoreaBoundsCount).toBe(0);
  });

  it('penalizes null cells, duplicate IDs, out-of-bounds coords, and CSV formula cells', () => {
    const badCsv = `id,name,lon,lat\nS1,Seoul,126.978,37.5665\nS1,,37.5665,126.978\nS3,=CMD|calc,127.1,37.4`;
    const r = profileDataset(badCsv);
    expect(r.duplicateIdCount).toBe(1);
    expect(r.outOfKoreaBoundsCount).toBe(1);
    expect(r.formulaInjectionCount).toBe(1);
    expect(r.overallNullPct).toBeGreaterThan(0);
    expect(r.score).toBeLessThan(75);
  });

  it('profiles GeoJSON FeatureCollections cleanly', () => {
    const gj = JSON.stringify({
      type: 'FeatureCollection',
      features: [
        { id: 'F1', properties: { name: 'Zone-1', grade: 'PUBLIC' }, geometry: { type: 'Point', coordinates: [126.98, 37.56] } },
        { id: 'F2', properties: { name: 'Zone-2', grade: '' }, geometry: { type: 'Point', coordinates: [10.0, 10.0] } },
      ],
    });
    const r = profileDataset(gj);
    expect(r.format).toBe('GEOJSON');
    expect(r.rowCount).toBe(2);
    expect(r.outOfKoreaBoundsCount).toBe(1);
    expect(r.columns.find((c) => c.name === 'grade')?.nullCount).toBe(1);
  });
});
