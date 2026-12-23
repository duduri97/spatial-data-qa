# ✅ 공간데이터 QA

[![CI](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml)

꼬인 도형을 찾아 고치고, 검사를 통과한 버전만 배포하는 공간데이터 검수 콘솔입니다.

**[▶ 데모 열기](https://duduri97.github.io/spatial-data-qa/?from=github)** · [좌표 변환기](https://duduri97.github.io/tools/crs-converter/?from=github) · [WKT ↔ GeoJSON](https://duduri97.github.io/tools/wkt-geojson/?from=github)

![공간데이터 QA 콘솔](docs/preview-v160-qa.png)

## 흐름

```mermaid
flowchart LR
    U[GeoJSON 올리기] --> C[PostGIS로 검사]
    C -->|문제 있음| F[도형 고치기] -->|새 버전| C
    C -->|통과| P[배포 · 되돌리기]
    P --> N[알림 기록] -.->|저장이 끝난 뒤| G[공간 OpenAPI 캐시 비우기]
    G ~~~ pad["&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;"]
    style pad fill:none,stroke:none
```

## 할 수 있는 것

- 🔍 스스로 꼬인 도형을 찾아 어디가 문제인지 표시
- 🛠️ 버튼 한 번으로 꼬인 도형을 고쳐 새 버전 만들기
- 🚀 검사를 통과한 버전만 배포
- ↩️ 배포 이력을 보고 이전 버전으로 되돌리기
- 📏 한국 좌표계로 다시 재서 면적 왜곡(+59.1%) 바로잡기

## 이렇게 만든 이유

- **고친 도형도 새 버전으로:** 원본을 덮어쓰지 않아 무엇이 바뀌었는지 비교하고 되돌릴 수 있습니다. 고친 뒤에도 같은 검사를 다시 받습니다.
- **배포는 한 명만 성공:** 처음 본 배포 번호를 수정 조건에 넣었습니다. 두 사람이 동시에 배포하면 늦은 쪽은 `409`를 받고 새 상태를 확인합니다.
- **알림은 저장과 따로:** 보낼 알림을 배포와 함께 저장하고, 전송은 DB 연결을 돌려준 뒤에 합니다. 받는 쪽이 느리거나 꺼져 있어도 배포는 멈추지 않습니다.

## 한계

- 자동으로 고치는 것은 스스로 꼬인 도형뿐입니다. 서로 겹친 도형은 사람이 고쳐야 합니다.
- 자동으로 고치면 모양이 달라질 수 있어, 배포 전에 미리보기로 확인해야 합니다.
- 파일은 2MB, 도형 1,000개까지 받습니다. 큰 파일을 나눠 처리하는 기능은 없습니다.

## 실행

```bash
QA_DB_PASSWORD=local-demo docker compose up --build   # PostGIS + API + 화면 (http://localhost:5174)
cd frontend && npm install && npm test
```

설계와 API 상세는 [docs/DETAILS.md](docs/DETAILS.md)에 있습니다.

`PostGIS` · `Spring Boot` · `React` · `OpenLayers` · MIT License
