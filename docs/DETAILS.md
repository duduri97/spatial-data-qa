> 짧은 소개는 [README](../README.md)에 있습니다. 이 문서는 설계와 검증 상세입니다.

# spatial-data-qa (`v2.6.0`)

[![Verify MVP & PostGIS](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml)
[![Deploy Demo](https://github.com/duduri97/spatial-data-qa/actions/workflows/pages.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/pages.yml)
[![Vitest 24/24 + PostGIS 3.4 CI](https://img.shields.io/badge/Tests-24%2F24_Vitest_%2B_PostGIS_3.4_CI-10b981)](https://github.com/duduri97/spatial-data-qa/actions)

**PostGIS로 공간데이터 위상 오류를 찾아 보정하고, 검증을 통과한 버전만 배포·롤백하는 콘솔입니다.** 브라우저에서 바로 쓰는 좌표계 변환·데이터 품질 진단 도구도 함께 있습니다.

- **결과:** 서울 기준 Web Mercator 면적 과대 `+59.1%`를 `EPSG:5186`으로 보정 · 좌표를 지나치게 많이 넣은 파일은 객체로 만들기 전에 차단 · Vitest `24/24` + PostGIS 3.4 CI
- **바로 보기:** [라이브 QA 콘솔](https://duduri97.github.io/spatial-data-qa/?from=github) · [좌표계 변환기](https://duduri97.github.io/tools/crs-converter/?from=github) · [WKT ↔ GeoJSON 편집기](https://duduri97.github.io/tools/wkt-geojson/?from=github)

> **English Overview**: Full-stack **PostGIS 3.4 + Spring Boot + React/OpenLayers** spatial data quality gate & versioned publishing console paired with a **zero-upload client-side GIS workbench**:
> - **Backend QA & Safe Publishing**: coordinate-bomb guard that counts tokens before building objects (2 MiB cap), `ST_IsValidDetail` self-intersection pinpointing, 1-click `ST_MakeValid` repair (`+59.1%` Web Mercator area distortion corrected via `EPSG:5186`), optimistic revision locking (`409 Conflict`), `CWE-113`-safe streaming NDJSON export, and a transactional outbox for gateway cache invalidation.
> - **Browser-Local Workbench (`GeoToolWorkbench.tsx`)**: Map-click 4-CRS picker (`EPSG:4326 / 5179 UTM-K / 5186 Central Belt / 3857`), batch CSV converter with `CWE-1236` formula neutralization, **100-point CSV/GeoJSON Data Quality Profiler**, client-side spatial operations (Buffer / Distance / Intersection), HikariCP × PgBouncer calculator, and PII stacktrace redactor.

- **🚀 Live QA Console & Workbench**: https://duduri97.github.io/spatial-data-qa/?from=github
- **🧭 Standalone CRS Converter (`ko` / `en`)**: [한국어](https://duduri97.github.io/tools/crs-converter/?from=github) · [English](https://duduri97.github.io/en/tools/crs-converter/?from=github)
- **📐 Interactive WKT ↔ GeoJSON Map Editor (`ko` / `en`)**: [한국어](https://duduri97.github.io/tools/wkt-geojson/?from=github) · [English](https://duduri97.github.io/en/tools/wkt-geojson/?from=github)

![Spatial Data QA Console Preview](preview.png)

---

## 🏗️ Spatial QA & Outbox Publishing Pipeline

```mermaid
flowchart LR
    Api["External API, page by page"] -->|"only when the total matches"| PostGIS
    Upload["GeoJSON Upload (<= 2 MiB)"] --> Guard["Token count check before parsing"]
    Guard --> PostGIS["PostGIS 3.4: ST_IsValidDetail & EPSG:5186 Area"]
    PostGIS -->|"Self-Intersection"| Repair["1-Click ST_MakeValid Candidate Promotion"]
    PostGIS -->|"PASSED"| Pub["Optimistic Lock Publish / Rollback (409 Guard)"]
    Pub -->|"same transaction"| Outbox["gateway_sync_outbox (PENDING)"]
    Outbox -.->|"sent later, no DB connection held"| Gateway["Gateway cache invalidation"]
```

---

## 🔬 Engineering Deep-Dives (`v1.4 ~ v2.6`)

### 1. Why `EPSG:3857` Overstates Area by `+59.1%` in Korea — and How We Fix It
- Web Mercator (`EPSG:3857`) stretches scale by $\sec(\varphi)$ along both axes, inflating planar area by $\sec^2(37.566^\circ) \approx 1.591$ (`+59.12%`) around Seoul.
- Both our PostGIS repair preview (`ST_Area(ST_Transform(geom, 5186))`) and our pure-TypeScript GRS80 Transverse Mercator engine (`frontend/src/crsTransform.ts`) project coordinates to **Korea 2000 / Central Belt 2010 (`EPSG:5186`)** before computing metric area, perimeter, or buffer distances (`< 2mm` round-trip error verified in Vitest).

### 2. Coordinate-Bomb Defense Before Parsing
- Parsing untrusted GeoJSON directly with `ObjectMapper.readTree()` allows deeply nested arrays or millions of coordinates to trigger `OutOfMemoryError` before validation even starts.
- Our `JsonParser` streaming pre-pass rejects non-JSON magic bytes, nesting depth overflows, and coordinate scalar bombs before any object tree is built. The upload itself is read into memory, capped at 2 MiB, prior to PostGIS `ST_GeomFromGeoJSON` evaluation.

### 3. Transactional Outbox (`gateway_sync_outbox`)
- The first version called the gateway inside `TransactionSynchronization.afterCommit()`. Spring returns the JDBC connection only after those callbacks, so a slow gateway held it for up to 3 seconds, and saving the result took a second connection. The row was also written after the call, so a crash in between lost the notice.
- Now the notice is saved as `PENDING` in the publishing transaction. A scheduled job sends it with no transaction open, so no connection is held while waiting. Failed notices are sent again after 5, 10, 15 … seconds (at most 5 minutes), and older revisions become `SUPERSEDED` once a newer one is delivered.
- `LayerFlowTest` checks this with a gateway that does not answer: publishing still returns, and the pool shows 0 connections in use while the sender waits.
- Known limit: with several servers the same notice can be sent more than once. Clearing a cache twice is harmless.

### 4. Browser-Local 100-Point CSV/GeoJSON Data Quality Profiler (`v2.6`)
- `frontend/src/dataQualityProfiler.ts` evaluates **Completeness** (30%), **Uniqueness** (25%), **Korean/WGS84 Spatial Range Validity** (45%), and **CSV Formula Injection (`CWE-1236`) penalties** locally in browser memory, flagging swapped `(lat, lon)` coordinates and exporting structured JSON audit reports.

### 5. Classification Decides the Checks (`V4__dataset_catalog.sql`)
- A dataset has a **topic**, used only for finding it, and four values that change processing: geometry kind, change mode, cadence and role. Only `FULL` is accepted as the change mode for now. Cadence decides when a dataset counts as late.
- `check_rule(code, geometry_kind, role, allowed_percent)` picks the checks. No row means the check does not run. Up to `allowed_percent` of the features may have the problem as a warning; above that it blocks. Broken input (`INVALID_COORDINATES`, `REQUIRED_ID`, `DUPLICATE_ID`, `INVALID_FEATURE`) has no row and always blocks.
- `CheckPolicy` counts features, not problems, so one zone overlapping five others is one affected feature.
- An unclassified dataset is checked with the strictest rules and cannot be published. A derived dataset cannot be repaired in place, because the next calculation would bring the problem back.
- A file with none of the expected shapes is rejected with `422` before a version is made. A mixed file is kept, and only the wrong features are reported.

### 6. Collecting From an External API (`V5__dataset_receipt.sql`)
- **Read, then store.** `EquipmentApiClient` reads every page with no transaction open. The version and the receipt are then saved together in one short transaction. An answer without data, a page that only repeats earlier rows, a changed total or a missing row ends the run as `FAILED` and leaves the versions alone.
- **Errors.** A page is tried up to three times, and only for temporary errors (timeout, connection failure, 5xx, codes `01`, `05`, `23`). The daily limit (`22`) and errors a person has to fix (for example an unknown key) wait for the next day or the button. Other failures are tried again after 10, 20, 40 … minutes, at most 2 hours.
- **Time limits.** 10 seconds per page and 90 seconds per run. `HttpRequest.timeout` stops counting once the headers arrive, so the whole read of a page is limited instead.
- **One run at a time.** A partial unique index allows one `RUNNING` receipt per layer. A session lock would have needed a connection for the whole run. A run that is still open after 2 minutes is closed as `INTERRUPTED`, and if its server wakes up later, its data is refused. A server that is shut down normally closes its run itself. The dashboard locks uploading and publishing while it waits for a run it started.
- **Separate thread.** Scheduled jobs share one thread, so a run starts on a virtual thread and does not delay the gateway notices.
- **Late** means the last successful receipt is older than the cadence plus some slack (daily +6 hours, weekly +1 day, monthly +3 days). The day starts at 04:00 in Korea.
- **The key** never appears in messages, receipts or logs, and redirects are not followed because the address contains the key.
- Settings: `QA_COLLECT_URL` and `QA_COLLECT_API_KEY`. Without them nothing is collected and the button is hidden. Give every server the same `qa.collect.time-limit`, because any of them may close a run that has been open longer than its own limit.
- Measurements and the two-server check: [COLLECTOR_BENCHMARK.md](COLLECTOR_BENCHMARK.md)

---

## 📡 Core Backend API (`/api/v1/layers/{layer}`)

`GET /api/v1/datasets` lists the datasets with their classification, layers and checks. The paths below are under a layer: `equipment-safety-zones`, `equipment-points` or `underground-pipe-lines`.

| Method & Path | Description |
| :--- | :--- |
| `POST /versions` | Multipart GeoJSON upload with streaming DoS guard + PostGIS topology & overlap validation |
| `GET /versions` · `GET /versions/{id}` | Version history, GeoJSON payload, and pinpointed `ST_IsValidDetail` failure coordinates |
| `GET /versions/{id}/delta` | Round-over-round diff (`RESOLVED` / `NEW` / `PERSISTENT` topology & attribute defects) |
| `GET /versions/{id}/repair-preview` | PostGIS `ST_MakeValid` preview + `EPSG:5186` vs `EPSG:3857` area distortion comparison |
| `POST /versions/{id}/promote-repaired` | One-click `ST_MakeValid` repair, re-validation, and new candidate version promotion |
| `POST /collections` | Start collecting from the external API (`202`; `409` while a run is open; `422` if the layer has no source) |
| `GET /receipts` | Last 20 uploads and collections with result, row count, retries and message |
| `POST /publications` | Optimistic revision (`409 Conflict`) `PUBLISH` / `ROLLBACK`; the gateway notice is saved in the same transaction |
| `GET /sync-status` · `POST /sync-retry` | Inspect and replay pending `gateway_sync_outbox` invalidation events |

---

## ⚡ Quick Start

```powershell
# Full stack (PostGIS 3.4 + Spring Boot API :8082 + Frontend :5174)
$env:QA_DB_PASSWORD = Read-Host 'Local QA DB password' -MaskInput
docker compose up --build

# Frontend unit tests (24/24 Vitest) & production build
cd frontend
npm install
npm test
npm run build
```

## 관련 저장소·도구

> **Ecosystem Navigation**: [🌐 Tool Hub (`duduri97.github.io`)](https://duduri97.github.io/?from=github) · [🧊 `realtime-3d-twin`](https://github.com/duduri97/realtime-3d-twin) · [🛡️ `spatial-openapi-sdk`](https://github.com/duduri97/spatial-openapi-sdk) · [⚡ `sql-tuning-lab`](https://github.com/duduri97/sql-tuning-lab) · [**🗺️ `spatial-data-qa`**](https://github.com/duduri97/spatial-data-qa) · [👤 Profile](https://github.com/duduri97)

## License

[MIT](../LICENSE)
