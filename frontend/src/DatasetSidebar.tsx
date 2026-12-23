import { useState } from 'react';
import { Activity, Database, History, Inbox, Layers3, MapPin, ScanLine } from 'lucide-react';
import { filterDatasets, FRESHNESS_LABEL, KIND_LABEL, mainTopic, ROLE_LABEL } from './catalog';
import type { Dataset, Role } from './catalog';
import { DEMO } from './data';

interface Props {
  datasets: Dataset[];
  selected: string | null;
  onSelect: (layerCode: string) => void;
}

export function DatasetSidebar({ datasets, selected, onSelect }: Props) {
  const [topic, setTopic] = useState('');
  const [role, setRole] = useState('');
  const topics = [...new Set(datasets.map(mainTopic).filter((name) => name != null))];
  const roles = (Object.keys(ROLE_LABEL) as Role[]).filter((code) => datasets.some((dataset) => dataset.role === code));
  const visible = filterDatasets(datasets, topic, role);

  return (
    <aside className="sidebar" aria-label="대시보드 탐색">
      <a href="#overview" className="brand">
        <span className="brand-mark"><Layers3 size={22} /></span>
        <span><strong>공간데이터 QA</strong><small>배포 대시보드</small></span>
      </a>
      <section className="catalog" aria-labelledby="catalog-title">
        <h2 id="catalog-title"><Database size={14} />데이터셋</h2>
        <div className="catalog-filters">
          <select aria-label="주제로 거르기" value={topic} onChange={(event) => setTopic(event.target.value)}>
            <option value="">모든 주제</option>
            {topics.map((name) => <option key={name} value={name}>{name}</option>)}
          </select>
          <select aria-label="역할로 거르기" value={role} onChange={(event) => setRole(event.target.value)}>
            <option value="">모든 역할</option>
            {roles.map((code) => <option key={code} value={code}>{ROLE_LABEL[code]}</option>)}
          </select>
        </div>
        {visible.length ? (
          <ul>
            {visible.flatMap((dataset) => dataset.layers.map((layer) => (
              <li key={layer.code}>
                <button type="button" className="catalog-item" aria-pressed={layer.code === selected} onClick={() => onSelect(layer.code)}>
                  <strong>
                    {layer.name}
                    {(layer.freshness === 'LATE' || layer.freshness === 'NEVER') && (
                      <span className="late-tag">{FRESHNESS_LABEL[layer.freshness]}</span>
                    )}
                  </strong>
                  <small>
                    {mainTopic(dataset) ?? '주제 없음'} · {KIND_LABEL[layer.geometryKind]}
                    <span className={`role-tag ${(dataset.role ?? 'none').toLowerCase()}`}>
                      {dataset.classified && dataset.role ? ROLE_LABEL[dataset.role] : '분류 전'}
                    </span>
                  </small>
                </button>
              </li>
            )))}
          </ul>
        ) : <p className="catalog-empty">맞는 데이터셋이 없습니다.</p>}
      </section>
      <nav className="navigation" aria-label="섹션">
        <a href="#overview"><Activity size={17} />레이어 개요</a>
        <a href="#review"><ScanLine size={17} />검증 결과</a>
        <a href="#receipts"><Inbox size={17} />받은 이력</a>
        <a href="#versions"><History size={17} />버전 및 배포 이력</a>
        <a href="#crs-tools"><MapPin size={17} />좌표 변환 · API 도구</a>
      </nav>
      <div className="sidebar-tail">
        <div className="mode-indicator"><span className={DEMO ? 'mode-dot demo' : 'mode-dot'} />{DEMO ? '읽기 전용 샘플' : '로컬 작업 환경'}</div>
      </div>
    </aside>
  );
}
