# Changelog

All notable changes to `spatial-data-qa` will be documented in this file.

## [Unreleased]

## [2.7.0] - 2026-12-24

### Added
- **Dataset catalog** (`GET /api/v1/datasets`, `V4__dataset_catalog.sql`): three datasets (polygons, points, lines) with a topic, geometry kind, change mode, cadence and role, and a sidebar list filtered by topic and role.
- **Checks chosen by classification**: a rule table sets which checks run and how many features may fail before publishing is blocked. Problems are now either blocking or a warning.
- **Collecting from an external API** (`POST /collections`, `V5__dataset_receipt.sql`): equipment points are read page by page once a day or on request, and stored as a new version only when every page arrived and the total matches. People still publish.
- **Receipt history** (`GET /receipts`): every upload and collection with its result, and a late or never-received mark for datasets that have a cadence.
- A fake public API for tests and the local demo, and a workflow that checks two real servers on one database.
- New checks for zero-length lines and points in the same place. Files of the wrong geometry kind are rejected.

### Fixed
- **Gateway notice** no longer holds a JDBC connection while waiting for the gateway, and is saved in the same transaction as the publication so a crash cannot lose it (`V3__gateway_sync_pending.sql`). Failed notices are sent again automatically.
- Docs: the start command sets `QA_DB_PASSWORD`, and one-click repair creates a new version rather than publishing it.

### Changed
- Light theme shared with the other demos, and plainer labels in the console.
- The version in `pom.xml` and `package.json` follows the release number again.

## 2.3.0 to 2.6.0 - 2026-12-11

Browser-side coordinate tools and the data quality profiler. See the [releases page](https://github.com/duduri97/spatial-data-qa/releases).

## [1.7.0] - 2026-12-02

### Added
- **Streaming GeoJSON / NDJSON Layer Export** (`GET /api/v1/layers/{layer}/versions/{versionId}/export?format=geojson|ndjson`): streams validated features via `StreamingResponseBody` with `CWE-113`-sanitized `Content-Disposition` filenames, paired with a 1-click NDJSON export button in the QA dashboard (Live & GitHub Pages `DEMO`).

## [1.6.0] - 2026-12-02

### Added
- **One-Click `ST_MakeValid` Repaired Version Promotion** (`POST /api/v1/layers/{layer}/versions/{versionId}/promote-repaired` & interactive dashboard simulation/action): promotes PostGIS-healed geometries through full re-validation into a new candidate version.
- **Zero-DOM Jackson Streaming Upload Guard** (`GeoJsonValidator.preScreenJsonStream`): blocks deeply nested JSON bombs, non-JSON binary signatures, and coordinate scalar floods in `O(1)` memory before DOM tree allocation.
- **Docker & Maven Hygiene**: fixed multi-stage `Dockerfile` JAR wildcard and disabled unauthenticated GitHub Packages `flyway-community-db-support` metadata probes (`0` `HTTP 401` build warnings).

## [1.5.0] - 2026-12-01

### Added
- **Version-to-Version QA Round Delta Comparison** (`GET /api/v1/layers/{layer}/versions/{versionId}/delta` & dashboard `차수 증감 비교` card): computes multiset-accurate `RESOLVED`, `NEW`, and `PERSISTENT` validation issue deltas across consecutive GeoJSON uploads (`v1 -> 검토본 -> v2`).
- **CI Modernization**: upgraded GitHub Actions (`actions/checkout@v6`, `actions/setup-java@v5`, `actions/setup-node@v6`) and runner `mvn -B` execution.

## [1.4.0] - 2026-12-01

### Added
- **PostGIS `ST_MakeValid` Topology Repair & `EPSG:5186` Area Verification** (`GET /versions/{versionId}/repair-preview` & dashboard review card): repairs self-intersecting bow-tie geometries and quantifies Web Mercator (`EPSG:3857`) `+59.1%` area distortion against Korean Central Belt (`EPSG:5186`).
- **Multi-Feature Overlap Detection (`POLYGON_OVERLAP`)**: detects overlapping or duplicate valid polygons via PostGIS `ST_Overlaps` / `ST_Equals` and pinpoints surface intersection coordinates.
- **After-Commit Gateway Outbox & Retry Compensation** (`V2__gateway_sync_outbox.sql`, `GatewaySyncService`, `/sync-status`, `/sync-retry`): decouples outbound gateway cache-invalidation HTTP calls from DB transactions and tracks `SYNCED` / `COMPENSATED_PENDING_RETRY` recovery.
- **Frontend `Vitest` Suite & Automated GitHub Pages Deployment** on `main` pushes, plus standalone `QaValidationAndMathUnitTest` for Docker-free local test execution.

## [0.1.0] - 2026-11-26

### Added
- Synthetic equipment safety-zone GeoJSON attribute, coordinate, and PostGIS `ST_IsValidDetail` validation with interactive map pin focusing.
- Optimistic revision (`409 Conflict`) `PUBLISH` / `ROLLBACK` workflow backed by composite foreign keys and PostGIS 16 CI container tests.
