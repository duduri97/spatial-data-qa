> 짧은 소개는 [README](../README.md)에 있습니다. 이 문서는 설계와 검증 상세입니다.

# spatial-data-qa (`v2.6.0`)

[![Verify MVP & PostGIS](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml)
[![Deploy Demo](https://github.com/duduri97/spatial-data-qa/actions/workflows/pages.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/pages.yml)
[![Vitest 15/15 + PostGIS 3.4 CI](https://img.shields.io/badge/Tests-15%2F15_Vitest_%2B_PostGIS_3.4_CI-10b981)](https://github.com/duduri97/spatial-data-qa/actions)

**PostGIS로 공간데이터 위상 오류를 찾아 보정하고, 검증을 통과한 버전만 배포·롤백하는 콘솔입니다.** 브라우저에서 바로 쓰는 좌표계 변환·데이터 품질 진단 도구도 함께 있습니다.

- **결과:** 서울 기준 Web Mercator 면적 과대 `+59.1%`를 `EPSG:5186`으로 보정 · 좌표 폭탄 업로드를 메모리 `O(1)` 스트리밍으로 차단 · Vitest `15/15` + PostGIS 3.4 CI
- **바로 보기:** [라이브 QA 콘솔](https://duduri97.github.io/spatial-data-qa/?from=github) · [좌표계 변환기](https://duduri97.github.io/tools/crs-converter/?from=github) · [WKT ↔ GeoJSON 편집기](https://duduri97.github.io/tools/wkt-geojson/?from=github)

> **English Overview**: Full-stack **PostGIS 3.4 + Spring Boot + React/OpenLayers** spatial data quality gate & versioned publishing console paired with a **zero-upload client-side GIS workbench**:
> - **Backend QA & Safe Publishing**: `O(1)` Jackson streaming coordinate-bomb DoS guard, `ST_IsValidDetail` self-intersection pinpointing, 1-click `ST_MakeValid` repair (`+59.1%` Web Mercator area distortion corrected via `EPSG:5186`), optimistic revision locking (`409 Conflict`), `CWE-113`-safe streaming NDJSON export, and `afterCommit` Outbox cache invalidation.
> - **Browser-Local Workbench (`GeoToolWorkbench.tsx`)**: Map-click 4-CRS picker (`EPSG:4326 / 5179 UTM-K / 5186 Central Belt / 3857`), batch CSV converter with `CWE-1236` formula neutralization, **100-point CSV/GeoJSON Data Quality Profiler**, client-side spatial operations (Buffer / Distance / Intersection), HikariCP × PgBouncer calculator, and PII stacktrace redactor.

- **🚀 Live QA Console & Workbench**: https://duduri97.github.io/spatial-data-qa/?from=github
- **🧭 Standalone CRS Converter (`ko` / `en`)**: [한국어](https://duduri97.github.io/tools/crs-converter/?from=github) · [English](https://duduri97.github.io/en/tools/crs-converter/?from=github)
- **📐 Interactive WKT ↔ GeoJSON Map Editor (`ko` / `en`)**: [한국어](https://duduri97.github.io/tools/wkt-geojson/?from=github) · [English](https://duduri97.github.io/en/tools/wkt-geojson/?from=github)

![Spatial Data QA Console Preview](preview-v160-qa.png)

---

## 🏗️ Spatial QA & Outbox Publishing Pipeline

```mermaid
flowchart LR
    Upload["GeoJSON Upload (<= 2 MiB)"] --> Guard["Jackson Streaming O(1) DoS Guard"]
    Guard --> PostGIS["PostGIS 3.4: ST_IsValidDetail & EPSG:5186 Area"]
    PostGIS -->|"Self-Intersection"| Repair["1-Click ST_MakeValid Candidate Promotion"]
    PostGIS -->|"PASSED"| Pub["Optimistic Lock Publish / Rollback (409 Guard)"]
    Pub -->|"afterCommit"| Outbox["Gateway Cache Invalidation Webhook + Outbox Retry"]
```

---

## 🔬 Engineering Deep-Dives (`v1.4 ~ v2.6`)

### 1. Why `EPSG:3857` Overstates Area by `+59.1%` in Korea — and How We Fix It
- Web Mercator (`EPSG:3857`) stretches scale by $\sec(\varphi)$ along both axes, inflating planar area by $\sec^2(37.566^\circ) \approx 1.591$ (`+59.12%`) around Seoul.
- Both our PostGIS repair preview (`ST_Area(ST_Transform(geom, 5186))`) and our pure-TypeScript GRS80 Transverse Mercator engine (`frontend/src/crsTransform.ts`) project coordinates to **Korea 2000 / Central Belt 2010 (`EPSG:5186`)** before computing metric area, perimeter, or buffer distances (`< 2mm` round-trip error verified in Vitest).

### 2. Zero-DOM `O(1)` Streaming Coordinate-Bomb Defense
- Parsing untrusted GeoJSON directly with `ObjectMapper.readTree()` allows deeply nested arrays or millions of coordinates to trigger `OutOfMemoryError` before validation even starts.
- Our `JsonParser` streaming pre-pass rejects non-JSON magic bytes, nesting depth overflows, and coordinate scalar bombs in **`O(1)` heap memory** prior to PostGIS `ST_GeomFromGeoJSON` evaluation.

### 3. `afterCommit` Outbox Compensation (`gateway_sync_outbox`)
- Calling downstream gateway webhooks (`spatial-openapi-sdk`) *inside* a `@Transactional` method holds scarceHikariCP connections open across network timeouts and risks cache desynchronization on rollback.
- We decouple downstream cache invalidation via `TransactionSynchronization.afterCommit()`: if the gateway is unreachable, the state transitions to `COMPENSATED_PENDING_RETRY` in `gateway_sync_outbox` and can be replayed idempotently via `POST /sync-retry`.

### 4. Browser-Local 100-Point CSV/GeoJSON Data Quality Profiler (`v2.6`)
- `frontend/src/dataQualityProfiler.ts` evaluates **Completeness** (30%), **Uniqueness** (25%), **Korean/WGS84 Spatial Range Validity** (45%), and **CSV Formula Injection (`CWE-1236`) penalties** locally in browser memory, flagging swapped `(lat, lon)` coordinates and exporting structured JSON audit reports.

---

## 📡 Core Backend API (`/api/v1/layers/equipment-safety-zones`)

| Method & Path | Description |
| :--- | :--- |
| `POST /versions` | Multipart GeoJSON upload with streaming DoS guard + PostGIS topology & overlap validation |
| `GET /versions` · `GET /versions/{id}` | Version history, GeoJSON payload, and pinpointed `ST_IsValidDetail` failure coordinates |
| `GET /versions/{id}/delta` | Round-over-round diff (`RESOLVED` / `NEW` / `PERSISTENT` topology & attribute defects) |
| `GET /versions/{id}/repair-preview` | PostGIS `ST_MakeValid` preview + `EPSG:5186` vs `EPSG:3857` area distortion comparison |
| `POST /versions/{id}/promote-repaired` | One-click `ST_MakeValid` repair, re-validation, and new candidate version promotion |
| `POST /publications` | Optimistic revision (`409 Conflict`) `PUBLISH` / `ROLLBACK` + `afterCommit` gateway sync |
| `GET /sync-status` · `POST /sync-retry` | Inspect and replay pending `gateway_sync_outbox` invalidation events |

---

## ⚡ Quick Start

```powershell
# Full stack (PostGIS 3.4 + Spring Boot API :8082 + Frontend :5174)
$env:QA_DB_PASSWORD = Read-Host 'Local QA DB password' -MaskInput
docker compose up --build

# Frontend unit tests (15/15 Vitest) & production build
cd frontend
npm install
npm test
npm run build
```

## 관련 저장소·도구

> **Ecosystem Navigation**: [🌐 Tool Hub (`duduri97.github.io`)](https://duduri97.github.io/?from=github) · [🧊 `realtime-3d-twin`](https://github.com/duduri97/realtime-3d-twin) · [🛡️ `spatial-openapi-sdk`](https://github.com/duduri97/spatial-openapi-sdk) · [⚡ `sql-tuning-lab`](https://github.com/duduri97/sql-tuning-lab) · [**🗺️ `spatial-data-qa`**](https://github.com/duduri97/spatial-data-qa) · [👤 Profile](https://github.com/duduri97)

## License

[MIT](../LICENSE)
