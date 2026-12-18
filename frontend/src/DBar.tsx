import { useEffect, useRef } from 'react';

/* duduri97 UI v1 top bar — the same component is copied into each React demo. Styles live in ds-tokens.css. */
const HOME = 'https://duduri97.github.io/';
const DEMOS = [
  { key: 'home', label: '🏠 홈', href: HOME },
  { key: 'world', label: '🌏 포트폴리오 월드', href: `${HOME}world/`, note: 'NEW' },
  { key: 'map', label: '🗺️ 2D·3D 지도 뷰어', href: `${HOME}spatial-map-viewer/` },
  { key: 'twin', label: '🏙️ 3D 디지털 트윈', href: `${HOME}realtime-3d-twin/` },
  { key: 'qa', label: '✅ 공간데이터 QA', href: `${HOME}spatial-data-qa/` },
  { key: 'tools', label: '🧰 작은 도구', href: `${HOME}#tools` },
] as const;

export type DemoKey = (typeof DEMOS)[number]['key'];

export function DBar({ current, title, repo }: { current: DemoKey; title: string; repo: string }) {
  const menu = useRef<HTMLDetailsElement>(null);
  useEffect(() => {
    const close = (event: Event) => {
      const el = menu.current;
      if (!el?.open) return;
      if (event instanceof KeyboardEvent ? event.key === 'Escape' : !el.contains(event.target as Node)) el.open = false;
    };
    document.addEventListener('click', close);
    document.addEventListener('keydown', close);
    return () => {
      document.removeEventListener('click', close);
      document.removeEventListener('keydown', close);
    };
  }, []);
  return (
    <header className="d-bar">
      <div className="d-bar-left">
        <a className="d-logo" href={`${HOME}#projects`} aria-label="duduri97 홈으로">
          <i aria-hidden="true">d</i>duduri97
        </a>
        <span className="d-sep" aria-hidden="true">/</span>
        <span className="d-title">{title}</span>
      </div>
      <nav className="d-bar-right" aria-label="포트폴리오 이동">
        <details className="d-menu" ref={menu}>
          <summary>다른 데모</summary>
          <div className="d-drop">
            {DEMOS.map((demo) => (
              <a key={demo.key} href={demo.href} aria-current={demo.key === current ? 'page' : undefined}>
                {demo.label}
                {'note' in demo && <small>{demo.note}</small>}
              </a>
            ))}
          </div>
        </details>
        <a className="d-link d-hide-sm" href={`https://github.com/duduri97/${repo}`} target="_blank" rel="noreferrer">
          GitHub
        </a>
      </nav>
    </header>
  );
}
