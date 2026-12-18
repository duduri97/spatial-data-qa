# ✅ 공간데이터 QA

[![CI](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml/badge.svg)](https://github.com/duduri97/spatial-data-qa/actions/workflows/ci.yml)

꼬인 도형을 찾아 고치고, 검사를 통과한 버전만 배포하는 공간데이터 검수 콘솔입니다.

**[▶ 데모 열기](https://duduri97.github.io/spatial-data-qa/?from=github)** · [좌표 변환기](https://duduri97.github.io/tools/crs-converter/?from=github) · [WKT ↔ GeoJSON](https://duduri97.github.io/tools/wkt-geojson/?from=github)

![공간데이터 QA 콘솔](docs/preview-v160-qa.png)

## 할 수 있는 것

- 🔍 스스로 꼬인 도형을 찾아 어디가 문제인지 표시
- 🛠️ 버튼 한 번으로 도형을 고치고 새 버전으로 배포
- ↩️ 배포 이력을 보고 이전 버전으로 되돌리기
- 📏 한국 좌표계로 다시 재서 면적 왜곡(+59.1%) 바로잡기

## 실행

```bash
docker compose up --build   # PostGIS + API + 화면
cd frontend && npm install && npm test
```

설계와 API 상세는 [docs/DETAILS.md](docs/DETAILS.md)에 있습니다.

`PostGIS` · `Spring Boot` · `React` · `OpenLayers` · MIT License
