# 공개 데모 방문 집계

QA·3D 트윈과 홈·도구·월드·지도 뷰어가 공용 Worker로 이벤트를 보냅니다. 뒤의 네 곳은 `duduri97.github.io/assets/portal-beacon.js`를 함께 쓰고, 사이트 이름은 `portal`·`tools`·`world`·`map`입니다. Worker는 Cloudflare Analytics Engine의 `portfolio_demo_events`에 씁니다. 집계 조회는 Cloudflare 계정에서 합니다.

## 값의 의미

- `page_open`은 데모 페이지가 처음 보일 때 한 번 기록합니다. 새로고침은 새 열림으로 셉니다.
- `first_action`은 페이지에서 처음으로 오류, 보정, 시나리오, 설비 또는 리플레이를 사용했을 때 한 번 기록합니다. 행동별 숫자는 페이지를 연 뒤 해당 종류를 한 번이라도 사용한 횟수입니다. 시나리오 선택은 첫 선택만 집계하고 URL로 직접 들어올 때의 프리셋은 별도로 기록합니다.
- 월드(`world`)는 어디까지 했는지도 셉니다. `world_card_opened`(건물 카드 열림)·`world_project_opened`(카드에서 데모·저장소로 이동)는 건물 이름, `world_try_started`·`world_try_completed`(건물 안 30초 체험 시작·완료)는 체험이 있는 건물 이름이나 '불 꺼진 밤'의 단계 이름(`rewind`·`stale`·`resume`·`halt`·`split`), `world_story_started`·`world_story_completed`(이야기 시작·완료)는 이야기 이름, `world_guide_completed`(첫 1분 안내 완료)는 모드, `world_photo_saved`(기념사진)는 저장·공유 중 어느 쪽인지, `world_language_used`(월드에 들어감)는 화면 언어를 `scenario`에 담습니다. 사진 자체는 브라우저 밖으로 나가지 않습니다. 페이지를 한 번 연 동안 같은 이름은 한 번만 셉니다.
- 입력 후 30초 동안 화면이 보인 시간을 쌓습니다. `active_15s`는 15초 간격의 총 활동 시간이며 `active_30s`는 30초 이상 활동한 페이지 열림 수입니다. 숨겨진 탭과 15초 미만의 남은 시간은 집계하지 않습니다.
- `from=github`, `from=notion`, `from=blog`, `from=portfolio`, `from=pdf`(이력서 PDF), `from=world`(포트폴리오 월드) 링크로 유입을 구분할 수 있습니다. 표식이 없는 링크는 허용된 참조 호스트 분류를 사용합니다. `analytics=test`는 점검용으로 표시하고, `analytics=off`는 수집을 끕니다. `Do Not Track`과 `Global Privacy Control` 신호도 존중합니다.

## 배포 및 조회

Worker는 목록에 없는 사이트나 출처를 400으로 거절합니다. 새 값을 넣을 때는 Worker를 먼저 배포하고, 사이트는 그다음에 배포합니다.

```sh
node --test portfolio-analytics/src/worker.test.mjs
npx wrangler deploy --config portfolio-analytics/wrangler.jsonc
```

Pages 워크플로의 `VITE_PORTFOLIO_ANALYTICS_URL`에는 공개 수신 주소만 둡니다. 조회 자격 증명은 Cloudflare 계정에서 관리합니다. 앱이 수집하는 항목은 사이트와 이벤트 이름, 출처 분류, 점검 여부, 진입 및 선택 프리셋입니다.

주간 비교는 한국 시간 범위를 UTC로 바꿔 다음 쿼리의 범위에 입력합니다. 기간이 짧거나 건수가 적으면 페이지 열림과 행동 건수를 먼저 봅니다. Analytics Engine이 샘플링한 경우 `_sample_interval`로 가중 집계합니다.

```sql
SELECT blob1 AS site, blob2 AS event, blob3 AS source,
       SUM(_sample_interval * double1) AS records,
       SUM(_sample_interval * double2) AS active_seconds
FROM portfolio_demo_events
WHERE blob4 = 'production'
  AND timestamp >= toDateTime('2026-12-02 15:00:00')
  AND timestamp < toDateTime('2026-12-09 15:00:00')
GROUP BY blob1, blob2, blob3
ORDER BY site, event, source
```

실제 점검은 공개 데모를 `?analytics=test`로 열어 핵심 행동을 실행한 뒤 `blob4 = 'test'`로 조회합니다. 도입 전 구간과 실제로 집계된 0건은 구분합니다.
