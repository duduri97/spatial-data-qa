# 설비 위치를 자동으로 받을 때의 확인 결과

측정일 2026-12-23. 진짜 공공 API가 아니라 [가짜 공공 API](../backend/src/test/java/io/github/duduri97/qa/FakePublicApi.java)로 GitHub Actions(ubuntu-latest, PostGIS 16-3.4)에서 확인했습니다. 설비 500건을 50건씩 10쪽으로 나눠 줍니다.

"단순한 방식"은 비교하려고 테스트 안에만 새로 만든 코드입니다. 한 트랜잭션 안에서 기존 행을 지우고, 한 쪽씩 받아 저장하고, 데이터가 없는 쪽은 빈 쪽으로 봅니다.

## 5쪽이 "정상"이라면서 데이터 없이 왔을 때

| | 남은 데이터 | 기록 |
| --- | --- | --- |
| 단순한 방식 | 450건 | 성공 (450건) |
| 지금 방식 | 500건 그대로 | 실패, 5쪽에 읽을 데이터가 없음 |

## 한 번 받는 동안 DB 연결을 쓴 시간

쪽마다 200ms 늦게 답하게 하고 3번씩 쟀습니다. 단위는 ms이고, 서로 다른 실행 세 번의 결과입니다.

| 실행 | 단순한 방식 | 지금 방식 |
| --- | --- | --- |
| [1](https://github.com/duduri97/spatial-data-qa/actions/runs/51308319188) | 2438, 2413, 2411 | 91, 31, 29 |
| [2](https://github.com/duduri97/spatial-data-qa/actions/runs/51308893589) | 2557, 2483, 2502 | 100, 56, 60 |
| [3](https://github.com/duduri97/spatial-data-qa/actions/runs/51308892983) | 2442, 2417, 2418 | 52, 28, 45 |

단순한 방식은 기다리는 시간까지 연결을 잡고 있어, API가 느려질수록 길어집니다. 지금 방식은 다 받은 뒤 저장할 때만 연결을 씁니다. 전체 시간이 빨라진 것은 아닙니다.

## 서버 두 대

실제 서버 프로세스 두 개를 한 DB에 붙였습니다([실행 결과](https://github.com/duduri97/spatial-data-qa/actions/runs/51308894037)).

| 상황 | 결과 |
| --- | --- |
| 둘 다 5초마다 예정 시각을 확인, 20초 | 한 번만 받음, API 호출 10번 |
| 양쪽에 동시에 "지금 받기", 5번 | 매번 한쪽은 `202`, 다른 쪽은 `409`. 호출은 매번 10번 |
| 받는 중에 한쪽을 강제 종료 | 39초 뒤 "중단됨"으로 닫히고 다른 서버가 다시 받음 |

마지막 줄은 확인을 빨리 끝내려고 제한 시간을 10초로 줄인 값입니다. 기본 설정은 90초이고, 여기에 30초를 더한 2분 뒤에 닫습니다.

## 다시 해 보기

```bash
cd backend && ./mvnw test -Dtest=CollectorComparisonTest   # PostGIS 필요, 결과는 target/collector-comparison.txt
```

서버 두 대 확인은 Actions의 "Two servers collect"에서 직접 실행할 수 있습니다.
