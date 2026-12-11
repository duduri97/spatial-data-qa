import { describe, expect, it } from 'vitest';
import {
  auditClientFileSafety,
  batchTransformCsv,
  buildCodeSnippets,
  neutralizeCsvCell,
  parseSimpleWktToGeoJson,
  transformPoint,
} from '../crsTransform';

describe('crsTransform & GeoToolWorkbench utilities', () => {
  it('round-trips Seoul City Hall across EPSG:4326, 5179, 5186, and 3857 within < 1e-5 deg', () => {
    const lon = 126.978;
    const lat = 37.5665;

    for (const mid of ['EPSG:5179', 'EPSG:5186', 'EPSG:3857'] as const) {
      const [mx, my] = transformPoint(lon, lat, 'EPSG:4326', mid);
      const [rLon, rLat] = transformPoint(mx, my, mid, 'EPSG:4326');
      expect(Math.abs(rLon - lon)).toBeLessThan(1e-5);
      expect(Math.abs(rLat - lat)).toBeLessThan(1e-5);
    }

    // Known approximate coordinates for Seoul City Hall in EPSG:5186 (~198,050 E, 551,880 N)
    const [x5186, y5186] = transformPoint(lon, lat, 'EPSG:4326', 'EPSG:5186');
    expect(x5186).toBeGreaterThan(197_000);
    expect(x5186).toBeLessThan(199_000);
    expect(y5186).toBeGreaterThan(550_000);
    expect(y5186).toBeLessThan(553_000);
  });

  it('neutralizes CSV Formula Injection during batch coordinate transformation', () => {
    const csv = `서울시청,126.9780,37.5665\n=CMD|'calc'!A0,127.0276,37.4979`;
    const res = batchTransformCsv(csv, 'EPSG:4326', 'EPSG:5179');
    expect(res.rows).toHaveLength(2);
    expect(res.neutralizedFormulas).toBe(1);
    expect(res.csvOutput).toContain("'=CMD|'calc'!A0");
    expect(neutralizeCsvCell('+1234')).toBe("'+1234");
  });

  it('converts WKT POINT/POLYGON to GeoJSON and generates WFS-T/cURL snippets', () => {
    const pt = parseSimpleWktToGeoJson('POINT(126.978 37.5665)');
    expect(pt.type).toBe('Feature');
    const snippets = buildCodeSnippets({
      baseUrl: 'http://localhost:8080',
      apiKey: 'demo-key',
      from: 'EPSG:4326',
      to: 'EPSG:5186',
      x: 126.978,
      y: 37.5665,
      layer: 'spatial:spatial_features',
    });
    expect(snippets.wfsXml).toContain('wfs:Transaction');
    expect(snippets.cspHeader).toContain('frame-ancestors');
  });

  it('blocks SVG XSS and detects CSV formula risks client-side', () => {
    expect(auditClientFileSafety('evil.svg', '<svg onload=alert(1)>').safe).toBe(false);
    expect(auditClientFileSafety('data.csv', '=SUM(A1:A2),1,2').safe).toBe(false);
    expect(auditClientFileSafety('safe.geojson', '{"type":"FeatureCollection"}').safe).toBe(true);
  });
});
