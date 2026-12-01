# Changelog

All notable changes to `spatial-data-qa` will be documented in this file.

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
