# spatial-data-qa

[![Verify MVP & PostGIS](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml)
[![Deploy Demo](https://github.com/duduri97/spatial-data-qa/actions/workflows/pages.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/pages.yml)

**라이브 데모 & 무료 브라우저 도구**: [https://duduri97.github.io/spatial-data-qa/](https://duduri97.github.io/spatial-data-qa/?from=github) · [좌표 변환기 & HikariCP 풀 계산기 바로가기](https://duduri97.github.io/spatial-data-qa/?from=github#crs-tools)

PostGIS 기반 **공간데이터 위상 검수(`ST_IsValidDetail` · `ST_Overlaps`), 위상 자동 보정(`ST_MakeValid`) 및 한국 중부원점(`EPSG:5186`) 정밀 면적 검증, 낙관적 리비전(`409 Conflict`) 배포·롤백, 비원자적 게이트웨이 보상 아웃박스(`Outbox`)** 대시보드와 **100% 브라우저 로컬 한국 좌표계(`4326↔5179↔5186↔3857`) 일괄 변환기 · WKT/WFS-T 코드 생성기 · HikariCP×PgBouncer 풀 계산기**를 함께 제공합니다.

> **English TL;DR**: PostGIS spatial QA & versioned publishing console (`ST_IsValidDetail`, 1-click `ST_MakeValid`, `O(1)` streaming DoS guard, `409` optimistic locking, Outbox sync) plus zero-upload client-side **Korean CRS batch converter (`EPSG:4326/5179/5186/3857`)**, WKT/WFS-T code generator, CSV Formula defense, and **HikariCP x PgBouncer pool sizing calculator**.

![공간데이터 QA 대시보드 프리뷰](docs/preview-v160-qa.png)

## 만든 배경

- **실무 경험:** 하천 공간정보(SHP)와 시설물 속성의 정합성을 검증해 DB로 옮기고, 상수도 요금관리시스템 전환에서 이관 데이터와 배치 결과를 검증했습니다.
- **이 저장소에서 한 것:** 공간 레이어를 올리는 단계에서 PostGIS로 도형 오류를 검수하고, 통과한 버전만 배포·롤백하는 흐름을 합성 데이터로 재현했습니다.
- **실무와의 연결:** 검증 결과와 배포 상태를 한 화면에서 보고, 두 배포 요청이 동시에 들어와도 한 건만 반영되는지 PostGIS 통합 테스트로 확인했습니다.

## 핵심 설계 포인트

1. **Jackson 스트리밍 좌표 폭탄(DoS) 가드 & 다중 위상 검수**: DOM 트리 생성 전 `JsonParser` 스트리밍 패스로 비정상 중첩 깊이·좌표 스칼라 폭탄·비-JSON 시그니처를 `O(1)` 메모리에서 선차단한 뒤, PostGIS `ST_IsValidDetail` 자기교차 정점 추출과 `ST_Overlaps` 중첩 검출을 수행합니다.
2. **PostGIS `ST_MakeValid` 원클릭 보정본 승격 & `EPSG:5186` 면적 검증**: 서울 위도(`37.566°N`) Web Mercator(`EPSG:3857`) **`+59.1%` 면적 왜곡**을 중부원점(`EPSG:5186`) 미터 투영으로 바로잡고, `POST /versions/{id}/promote-repaired`로 자기교차 도형을 자동 보정·재검증해 즉시 배포 가능한 후보 버전을 생성합니다.
3. **낙관적 리비전(`409`) 제어 & 비원자적 게이트웨이 아웃박스 보상(`gateway_sync_outbox`)**:
   - 동일 리비전에 대한 동시 배포 경합 시 정확히 1건만 승인(`200`)하고 나머지는 `409 Conflict`로 차단합니다.
   - DB 커밋 이후(`TransactionSynchronization.afterCommit`)에만 하위 게이트웨이(`:8080`) 캐시 무효화 웹훅을 호출해 DB 커넥션 점유를 막고, 타임아웃·장애 시 `COMPENSATED_PENDING_RETRY` 아웃박스 기록 및 `/sync-retry` 재구동을 지원합니다.

## 빠른 실행

```powershell
$env:QA_DB_PASSWORD = Read-Host 'Local QA DB password' -MaskInput
docker compose up --build
```

- QA 대시보드: `http://127.0.0.1:5174` · QA API: `http://127.0.0.1:8082` · PostGIS: `127.0.0.1:55432`
- 읽기 전용 온라인 시연: [https://duduri97.github.io/spatial-data-qa/](https://duduri97.github.io/spatial-data-qa/?from=github)

## 주요 API (`/api/v1/layers/equipment-safety-zones`)

| Method & Path | 설명 |
| --- | --- |
| `POST /versions` | multipart GeoJSON 업로드 및 위상·중첩 검증 (`X-QA-Client: dashboard`, 최대 2 MiB) |
| `GET /versions` · `GET /versions/{id}` | 버전 목록, GeoJSON 미리보기 및 오류 위치 좌표 조회 |
| `GET /versions/{id}/delta` | **이전 검수 차수 대비 위상·속성 오류 증감(`RESOLVED` / `NEW` / `PERSISTENT`) 정량 비교** |
| `GET /versions/{id}/repair-preview` | **PostGIS `ST_MakeValid` 보정 미리보기 및 `EPSG:5186` vs `3857` 면적 왜곡률 조회** |
| `POST /versions/{id}/promote-repaired` | **자기교차 도형 `ST_MakeValid` 자동 보정·재검증 후 신규 후보 버전 원클릭 승격** |
| `GET /active` | 현재 배포된 활성 버전 ID · 리비전 · GeoJSON 조회 (`spatial-openapi-sdk` 연동) |
| `POST /publications` | 낙관적 리비전 기반 `PUBLISH` / `ROLLBACK` 전환 (`409` 충돌 방어 + `afterCommit` 웹훅) |
| `GET /sync-status` · `POST /sync-retry` | **하위 게이트웨이 캐시 무효화 아웃박스 상태 조회 및 실패 건 재동기화** |

## 4-Repo 생태계 연동

- **[spatial-openapi-sdk](https://github.com/duduri97/spatial-openapi-sdk)**: `QA_GATEWAY_BASE_URL=http://127.0.0.1:8080` 설정 시 배포·복구 즉시 게이트웨이 WMS 타일 캐시를 무효화하며, 게이트웨이의 `/openapi/v1/published-layers/equipment-safety-zones/geojson` 및 OGC API Features와 직결됩니다.
- **[realtime-3d-twin](https://github.com/duduri97/realtime-3d-twin)**: 검수를 통과한 안전구역 폴리곤을 2D OpenLayers 지도와 3D `ExtrudeGeometry` 볼륨으로 동시 렌더링하고 내부 이상 설비를 감지합니다.
