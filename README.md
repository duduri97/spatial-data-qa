# 공간데이터 QA·배포 대시보드

설비 안전구역 GeoJSON을 검증하고, 지도에서 오류를 확인한 뒤 검증을 통과한 버전을 배포하거나 복구하는 로컬 포트폴리오 데모입니다. 모든 피처는 합성 데이터입니다.

## 실행

Docker Compose가 있는 환경에서는 PowerShell에서 아래 명령으로 시작합니다. `QA_DB_PASSWORD`는 이 데모에만 사용할 값을 선택하고, 같은 DB 볼륨을 다시 쓸 때 같은 값을 사용하세요.

```powershell
$env:QA_DB_PASSWORD = Read-Host 'Local QA DB password' -MaskInput
docker compose up --build
```

대시보드는 `http://127.0.0.1:5174`, QA API는 `http://127.0.0.1:8082`, PostGIS는 `127.0.0.1:55432`에 바인딩됩니다. 초기 활성 버전에는 북쪽 안전구역 1개가 들어 있습니다.

PostGIS를 별도로 실행하는 환경에서는 `QA_DB_URL`, `QA_DB_USER`, `QA_DB_PASSWORD`를 설정하고 `backend`에서 `.\mvnw.cmd spring-boot:run`을 실행합니다. 전용 로컬 DB를 사용하고, 초기 마이그레이션 계정에 `postgis` 확장을 만들 수 있는 권한을 부여하거나 확장을 미리 활성화합니다. 별도 터미널의 `frontend`에서 `npm ci`, `npm run dev`를 실행합니다.

## 시연

1. [오류 샘플](samples/invalid.geojson)을 업로드합니다. 중복 ID, 필수 이름 누락, 자기 교차가 표시됩니다. 자기 교차 항목을 선택해 지도 위치를 확인합니다.
2. [수정 샘플](samples/valid-v2.geojson)을 올립니다. 대시보드의 활성 버전은 초기 버전이고, 검토 화면에는 수정본의 안전구역 2개가 표시됩니다.
3. 수정본을 배포합니다. 대시보드, SDK 응답, 트윈의 버전 ID와 활성 도형을 비교합니다.
4. 버전 목록에서 [초기 샘플](samples/valid-v1.geojson)에 해당하는 첫 배포본을 복구합니다. 배포 이력에는 복구 이벤트가 새로 기록됩니다.

## 레포 연동

| 프로젝트 | 실행과 연결 |
| --- | --- |
| [Spatial OpenAPI SDK](https://github.com/duduri97/spatial-openapi-sdk) | SDK에서 `SPATIAL_QA_BASE_URL=http://127.0.0.1:8082`를 설정합니다. `GET /openapi/v1/published-layers/equipment-safety-zones/geojson`을 기존 API 키로 요청하면 GeoJSON과 `versionId`, `revision`을 받습니다. |
| [Realtime 3D Twin](https://github.com/duduri97/realtime-3d-twin) | 트윈에서 `npm run dev:qa`로 열고 2D 지도에서 **안전구역 새로고침**을 사용합니다. Standalone 빌드는 합성 샘플을 표시합니다. |
| [SQL Tuning Lab](https://github.com/duduri97/sql-tuning-lab) | 동시 요청 검증 패턴을 이 레포의 `LayerFlowTest`에 적용했습니다. 배포 경쟁에서는 동일 리비전으로 요청한 두 버전 중 하나만 성공합니다. |

## API와 검증

기준 경로는 `/api/v1/layers/equipment-safety-zones`입니다. 로컬의 두 POST 요청에는 `X-QA-Client: dashboard` 헤더가 필요합니다.

| 메서드와 경로 | 동작 |
| --- | --- |
| `POST /versions` | multipart `file` 검증 및 버전 생성. 최대 2 MiB, 1,000개 피처, 50,000개 좌표. |
| `GET /versions` · `GET /versions/{id}` | 버전 목록, GeoJSON 미리보기와 위치가 있는 검증 오류 조회. |
| `GET /active` | 활성 버전 ID, 현재 리비전, EPSG:4326 GeoJSON 조회. |
| `POST /publications` | `versionId`, `expectedRevision`, `action`을 받아 `PUBLISH` 또는 `ROLLBACK` 수행. 활성 상태가 먼저 바뀌면 409 응답. |
| `GET /publications` | 배포·복구 이력 조회. |

별도 테스트 DB로 `QA_TEST_DB_URL`, `QA_TEST_DB_USER`, `QA_TEST_DB_PASSWORD`를 지정하고 `backend`에서 `.\mvnw.cmd -B verify`를 실행합니다. 통합 테스트는 HTTP로 요청해 PostGIS 검사와 동시 배포·복구를 확인합니다. CI에도 별도 PostGIS 서비스를 구성했습니다.

`frontend`에서 `npm run build`를 실행해 통합 모드를 빌드합니다. 공개 데모 빌드는 `VITE_DEMO_MODE=true`로 실행하고 `npm run preview`에서 확인합니다. GitHub Pages 배포는 읽기 전용 빌드용 수동 워크플로로 구성했습니다.
