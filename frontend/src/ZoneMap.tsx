import { useEffect, useRef, useState } from 'react';
import { LocateFixed, Minus, Plus } from 'lucide-react';
import 'ol/ol.css';
import OLMap from 'ol/Map';
import View from 'ol/View';
import Feature from 'ol/Feature';
import { unByKey } from 'ol/Observable';
import type { FeatureCollection } from 'geojson';
import { defaults as defaultsControls } from 'ol/control/defaults';
import { createEmpty, extend, isEmpty, type Extent } from 'ol/extent';
import GeoJSON from 'ol/format/GeoJSON';
import Geometry from 'ol/geom/Geometry';
import LineString from 'ol/geom/LineString';
import Point from 'ol/geom/Point';
import Polygon from 'ol/geom/Polygon';
import VectorLayer from 'ol/layer/Vector';
import { fromLonLat, toLonLat } from 'ol/proj';
import VectorSource from 'ol/source/Vector';
import { Circle, Fill, Stroke, Style, Text } from 'ol/style';
import type { ValidationIssue } from './data';

const origin = fromLonLat([126.978, 37.5665]);
const viewExtent: Extent = [origin[0] - 1600, origin[1] - 1100, origin[0] + 1600, origin[1] + 1100];

const activeStyle = new Style({
  fill: new Fill({ color: '#30a78b55' }),
  stroke: new Stroke({ color: '#137968', width: 2.5 }),
  image: new Circle({ radius: 7, fill: new Fill({ color: '#30a78bcc' }), stroke: new Stroke({ color: '#137968', width: 2 }) }),
});
const reviewStyle = new Style({
  fill: new Fill({ color: '#c8844355' }),
  stroke: new Stroke({ color: '#a86932', width: 2.2, lineDash: [6, 3] }),
  image: new Circle({ radius: 7, fill: new Fill({ color: '#c88443cc' }), stroke: new Stroke({ color: '#a86932', width: 2 }) }),
});
const issueStyle = new Style({
  image: new Circle({
    radius: 5,
    fill: new Fill({ color: '#d95c46' }),
    stroke: new Stroke({ color: '#fff', width: 1.5 }),
  }),
});
const warningStyle = new Style({
  image: new Circle({
    radius: 5,
    fill: new Fill({ color: '#e0a100' }),
    stroke: new Stroke({ color: '#fff', width: 1.5 }),
  }),
});
const focusStyle = new Style({
  image: new Circle({
    radius: 10,
    fill: new Fill({ color: '#d95c46' }),
    stroke: new Stroke({ color: '#fff', width: 3 }),
  }),
});
const blockStyle = new Style({
  fill: new Fill({ color: '#dce5e6' }),
  stroke: new Stroke({ color: '#d2dddf', width: 0.8 }),
});
const sideStreetStyle = new Style({ stroke: new Stroke({ color: '#f7fafa', width: 2 }) });
const mainStreetStyles = [
  new Style({ stroke: new Stroke({ color: '#c1ced1', width: 6 }) }),
  new Style({ stroke: new Stroke({ color: '#f8fbfa', width: 4 }) }),
];
const waterStyles = [
  new Style({ stroke: new Stroke({ color: '#c4d8db', width: 62 }) }),
  new Style({ stroke: new Stroke({ color: '#cadfe2', width: 57 }) }),
];
const parkStyle = new Style({
  fill: new Fill({ color: '#d3e3d8' }),
  stroke: new Stroke({ color: '#c9ded0', width: 1 }),
});

function basemap() {
  const features: Feature<Geometry>[] = [];
  const xy = (x: number, y: number) => [origin[0] + x, origin[1] + y];
  const grid = (x: number, y: number, angle: number, offsetX: number, offsetY: number) =>
    xy(x * Math.cos(angle) - y * Math.sin(angle) + offsetX, x * Math.sin(angle) + y * Math.cos(angle) + offsetY);
  function add(geometry: Geometry, style: Style | Style[]) {
    const feature = new Feature<Geometry>(geometry);
    feature.setStyle(style);
    features.push(feature);
  }
  function drawNeighborhood(offsetX: number, offsetY: number, angle: number, cols: number, rows: number) {
    const step = 86;
    const point = (x: number, y: number) => grid(x, y, angle, offsetX, offsetY);
    for (let x = 0; x < cols; x++) {
      for (let y = 0; y < rows; y++) {
        const left = x * step + 11;
        const bottom = y * step + 10;
        const margin = 12 + ((x * 11 + y * 5) % 7);
        const width = step - margin - 10;
        const height = step - margin;
        const block = [point(left, bottom), point(left + width, bottom), point(left + width, bottom + height), point(left, bottom + height), point(left, bottom)];
        add(new Polygon([block]), (x * 7 + y * 11) % 19 === 0 ? parkStyle : blockStyle);
      }
    }
    for (let x = 0; x <= cols; x++) {
      add(new LineString([point(x * step, 0), point(x * step, rows * step)]), x % 4 === 0 ? mainStreetStyles : sideStreetStyle);
    }
    for (let y = 0; y <= rows; y++) {
      add(new LineString([point(0, y * step), point(cols * step, y * step)]), y % 4 === 0 ? mainStreetStyles : sideStreetStyle);
    }
  }
  drawNeighborhood(-1450, -350, 0.16, 17, 14);
  drawNeighborhood(20, -320, -0.30, 20, 18);
  drawNeighborhood(-1550, -930, -0.13, 29, 6);
  add(new LineString([xy(-1900, -450), xy(-1270, -500), xy(-680, -490), xy(-280, -390), xy(100, -385), xy(510, -510), xy(840, -570), xy(1250, -555), xy(1850, -420)]), waterStyles);
  add(new LineString([xy(-1600, 330), xy(-910, 260), xy(-420, 245), xy(140, 195), xy(600, 110), xy(1520, 100)]), mainStreetStyles);
  add(new LineString([xy(-354, -850), xy(-204, -507), xy(-173, -322), xy(-60, -30), xy(185, 600), xy(250, 1140)]), mainStreetStyles);
  for (const [x, y, label] of [[-570, 325, '서측 구역'], [480, 300, '동측 구역'], [465, -130, '중앙 구역']] as const) {
    add(new Point(xy(x, y)), new Style({
      text: new Text({ text: label, fill: new Fill({ color: '#566b72' }), font: '12px sans-serif' }),
    }));
  }
  return new VectorLayer({ source: new VectorSource({ features }) });
}

function toFeatures(collection: FeatureCollection | null): Feature<Geometry>[] {
  if (!collection?.features) return [];
  const parser = new GeoJSON();
  return collection.features.flatMap((feature) => {
    try {
      const [shape] = parser.readFeatures(feature, { dataProjection: 'EPSG:4326', featureProjection: 'EPSG:3857' });
      if (!shape?.getGeometry()?.getExtent().every(Number.isFinite)) return [];
      // Keep source slots even when an upload contains repeated IDs.
      shape.setId(undefined);
      return [shape];
    } catch {
      return [];
    }
  });
}

function issuePosition(issue: ValidationIssue) {
  return issue.location?.every(Number.isFinite) ? fromLonLat(issue.location) : null;
}

interface Props {
  active: FeatureCollection | null;
  review: FeatureCollection | null;
  issues: ValidationIssue[];
  selectedIssue: ValidationIssue | null;
  onPickLonLat?: (lon: number, lat: number) => void;
}

function fit(view: View, collections: VectorSource<Feature<Geometry>>[]) {
  const extent = createEmpty();
  for (const source of collections) {
    for (const feature of source.getFeatures()) {
      const geometry = feature.getGeometry();
      if (geometry) extend(extent, geometry.getExtent());
    }
  }
  view.fit(isEmpty(extent) ? viewExtent : extent, { padding: [52, 48, 52, 48], maxZoom: 17 });
}

export function ZoneMap({ active, review, issues, selectedIssue, onPickLonLat }: Props) {
  const target = useRef<HTMLDivElement>(null);
  const mapRef = useRef<OLMap | null>(null);
  const onPickRef = useRef(onPickLonLat);
  onPickRef.current = onPickLonLat;
  const [sources] = useState(() => ({
    active: new VectorSource<Feature<Geometry>>(),
    review: new VectorSource<Feature<Geometry>>(),
    issues: new VectorSource<Feature<Geometry>>(),
    focus: new VectorSource<Feature<Geometry>>(),
  }));
  const [coordinates, setCoordinates] = useState('126.97800, 37.56650');

  useEffect(() => {
    if (!target.current) return;
    const container = target.current;
    const view = new View({ center: origin, zoom: 15, minZoom: 11, maxZoom: 20 });
    const map = new OLMap({
      target: container,
      view,
      layers: [
        basemap(),
        new VectorLayer({ source: sources.active, style: activeStyle }),
        new VectorLayer({ source: sources.review, style: reviewStyle }),
        new VectorLayer({ source: sources.issues, style: issueStyle }),
        new VectorLayer({ source: sources.focus, style: focusStyle }),
      ],
      controls: defaultsControls({ zoom: false, attribution: false, rotate: false }),
    });
    mapRef.current = map;
    const pointerListener = map.on('pointermove', (event) => {
      const [lon, lat] = toLonLat(event.coordinate);
      setCoordinates(`${lon.toFixed(5)}, ${lat.toFixed(5)}`);
    });
    const clickListener = map.on('singleclick', (event) => {
      const [lon, lat] = toLonLat(event.coordinate);
      setCoordinates(`${lon.toFixed(5)}, ${lat.toFixed(5)}`);
      sources.focus.clear();
      sources.focus.addFeature(new Feature(new Point(event.coordinate)));
      onPickRef.current?.(lon, lat);
    });
    const resizeObserver = new ResizeObserver(() => map.updateSize());
    resizeObserver.observe(container);
    return () => {
      resizeObserver.disconnect();
      unByKey(pointerListener);
      unByKey(clickListener);
      map.setTarget(undefined);
      map.dispose();
      mapRef.current = null;
    };
  }, [sources]);

  useEffect(() => {
    sources.active.clear();
    sources.review.clear();
    sources.active.addFeatures(toFeatures(active));
    sources.review.addFeatures(toFeatures(review));
    const view = mapRef.current?.getView();
    if (view) fit(view, [sources.active, sources.review]);
  }, [active, review, sources]);

  useEffect(() => {
    sources.issues.clear();
    for (const issue of issues) {
      const point = issuePosition(issue);
      if (!point) continue;
      const marker = new Feature<Geometry>(new Point(point));
      if (issue.severity === 'WARN') marker.setStyle(warningStyle);
      sources.issues.addFeature(marker);
    }
  }, [issues, review, sources]);

  useEffect(() => {
    sources.focus.clear();
    if (!selectedIssue) return;
    const center = issuePosition(selectedIssue);
    const view = mapRef.current?.getView();
    if (view && center) {
      sources.focus.addFeature(new Feature(new Point(center)));
      const duration = window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 210;
      view.animate({ center, zoom: Math.max(view.getZoom() ?? 16, 17), duration });
      const [lon, lat] = toLonLat(center);
      setCoordinates(`${lon.toFixed(5)}, ${lat.toFixed(5)}`);
    }
  }, [review, selectedIssue, sources]);

  function zoom(delta: number) {
    const view = mapRef.current?.getView();
    if (view) view.setZoom((view.getZoom() ?? 15) + delta);
  }

  function frameLayers() {
    const view = mapRef.current?.getView();
    if (view) fit(view, [sources.active, sources.review]);
  }

  return (
    <div className="map-stage">
      <div className="map-canvas" ref={target} tabIndex={0} aria-label="레이어 지도. 화살표로 이동하고 더하기, 빼기로 확대하거나 축소합니다." />
      <div className="map-legend" aria-label="지도 범례">
        <span><i className="legend-active" />배포 레이어</span>
        {review && <span><i className="legend-review" />검토 레이어</span>}
        {issues.some(({ severity }) => severity === 'BLOCK') && <span><i className="legend-issue" />막는 문제</span>}
        {issues.some(({ severity }) => severity === 'WARN') && <span><i className="legend-warning" />경고</span>}
      </div>
      <div className="map-tools" role="group" aria-label="지도 조작">
        <button type="button" onClick={() => zoom(1)} aria-label="지도 확대" title="확대"><Plus size={16} /></button>
        <button type="button" onClick={() => zoom(-1)} aria-label="지도 축소" title="축소"><Minus size={16} /></button>
        <button type="button" onClick={frameLayers} aria-label="레이어 전체 보기" title="레이어 전체 보기"><LocateFixed size={16} /></button>
      </div>
      <div className="map-attribution"><span>합성 배경지도</span><span>EPSG:4326 · {coordinates}</span></div>
    </div>
  );
}
