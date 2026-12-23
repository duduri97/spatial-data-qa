#!/usr/bin/env bash
# Two real servers, one database, one fake API. Needs the built jar and PostGIS; see .github/workflows/two-servers.yml.
set -euo pipefail

API=http://127.0.0.1:8090
LAYER=api/v1/layers/equipment-points

serve() { # serve <port>
  QA_PORT=$1 QA_COLLECT_URL=$API/equipment QA_COLLECT_API_KEY='fake+key/for=tests' \
    java -jar backend/target/spatial-data-qa-*.jar --qa.collect.check-every=PT5S --qa.collect.time-limit=10s \
    > "server-$1.log" 2>&1 &
  echo $! > "server-$1.pid"
}
up() { for _ in $(seq 60); do curl -sf -o /dev/null "$1" && return; sleep 1; done; echo "$1 did not start"; exit 1; }
control() { curl -sf "$API/control?$1"; }
calls() { control "" | jq .calls; }
runs() { curl -sf "http://127.0.0.1:$1/$LAYER/receipts" | jq -r "[.[] | select(.source==\"COLLECT\")] | $2"; }
ask() { curl -s -o /dev/null -w '%{http_code}' -X POST -H 'X-QA-Client: dashboard' "http://127.0.0.1:$1/$LAYER/collections"; }
ended() { for _ in $(seq 100); do [ "$(runs "$1" '.[0].status')" != RUNNING ] && return; sleep 0.2; done; echo "run did not end"; exit 1; }
expect() { [ "$2" = "$3" ] && echo "ok    $1: $2" || { echo "WRONG $1: $2, expected $3"; exit 1; }; }

java backend/src/test/java/io/github/duduri97/qa/FakePublicApi.java 8090 > fake.log 2>&1 &
up $API/control
serve 8082
up http://127.0.0.1:8082/api/v1/datasets   # the first server also creates the tables
serve 8083
up http://127.0.0.1:8083/api/v1/datasets

echo "-- both servers check the schedule every 5 seconds, and one run takes 6 seconds"
for _ in $(seq 100); do [ "$(runs 8082 '.[0].status')" = STORED ] && break; sleep 0.2; done
expect "first run" "$(runs 8082 '.[0].status')" STORED
control delay=600 > /dev/null
before=$(calls)
PGPASSWORD=$QA_DB_PASSWORD psql -q -h 127.0.0.1 -p 55432 -U spatial_qa -d spatial_qa -c "DELETE FROM dataset_receipt WHERE source = 'COLLECT'"
sleep 20
expect "runs" "$(runs 8082 length)" 1
expect "calls to the API" "$(($(calls) - before))" 10
control delay=200 > /dev/null

echo "-- somebody presses the button on both at the same moment, five times"
for round in 1 2 3 4 5; do
  control "day=$((round + 10))" > /dev/null
  before=$(calls)
  ask 8082 > a.txt & first=$!
  ask 8083 > b.txt & second=$!
  wait $first $second
  expect "answers in round $round" "$(sort a.txt b.txt | tr '\n' ' ' | sed 's/202409/202 409/; s/ $//')" "202 409"
  ended 8082
  expect "calls in round $round" "$(($(calls) - before))" 10
  expect "result of round $round" "$(runs 8083 '.[0].status')" STORED
done

echo "-- a server dies while it is collecting"
control "day=30&delay=1000" > /dev/null
expect "start on the first server" "$(ask 8082)" 202
sleep 3
kill -9 "$(cat server-8082.pid)"
killed=$(date +%s)
expect "the other server while the run looks alive" "$(ask 8083)" 409
until [ "$(runs 8083 '.[0].failure')" = INTERRUPTED ]; do
  [ $(($(date +%s) - killed)) -lt 60 ] || { echo "WRONG the run was never closed"; exit 1; }
  sleep 1
done
echo "ok    closed as interrupted $(($(date +%s) - killed)) seconds after the server died (limit 10 + 30 seconds)"
control delay=0 > /dev/null
expect "start on the other server" "$(ask 8083)" 202
ended 8083
expect "result" "$(runs 8083 '.[0].status')" STORED
