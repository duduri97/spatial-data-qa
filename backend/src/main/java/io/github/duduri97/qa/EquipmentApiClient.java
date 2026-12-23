package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads every page of the equipment API and accepts the result only when all of it arrived.
 * It does not use the database, so nothing holds a connection while the API is slow.
 */
@Component
class EquipmentApiClient {
    /** GeoJsonValidator accepts no more than this. */
    private static final int MAX_ROWS = 1_000;
    private static final int MAX_PAGE_BYTES = 2 * 1024 * 1024;
    private static final int ATTEMPTS = 3;
    private static final Pattern XML_CODE = Pattern.compile("<returnReasonCode>\\s*(\\d+)\\s*</returnReasonCode>");

    record Result(byte[] geojson, int rowCount, int duplicateRows, int retries, String contentHash) {}

    private record Answer(int status, byte[] body) {}

    private record Page(int totalCount, List<JsonNode> rows) {}

    private static final class Run {
        private final long deadline;
        private int retries;

        private Run(Duration limit) {
            this.deadline = System.nanoTime() + limit.toNanos();
        }

        private long millisLeft() {
            return TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        }
    }

    private final CollectSettings settings;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor();

    EquipmentApiClient(CollectSettings settings, ObjectMapper mapper) {
        this.settings = settings;
        this.mapper = mapper;
    }

    Result readAll() {
        Run run = new Run(settings.timeLimit());
        try {
            List<JsonNode> rows = readRows(run);
            Set<JsonNode> distinct = new LinkedHashSet<>(rows);
            ObjectNode geojson = toGeoJson(distinct);
            return new Result(geojson.toString().getBytes(StandardCharsets.UTF_8), distinct.size(),
                    rows.size() - distinct.size(), run.retries, contentHash(geojson.path("features")));
        } catch (CollectException ex) {
            throw ex.after(run.retries);
        }
    }

    private List<JsonNode> readRows(Run run) {
        Page first = readPage(1, run);
        int total = first.totalCount();
        if (total == 0) {
            throw badData("받은 데이터가 없습니다.");
        }
        if (total > MAX_ROWS) {
            throw badData("한 번에 받을 수 있는 1,000건을 넘었습니다(" + total + "건).");
        }
        List<JsonNode> rows = new ArrayList<>(first.rows());
        int pages = Math.ceilDiv(total, settings.pageSize());
        for (int pageNo = 2; pageNo <= pages; pageNo++) {
            Page page = readPage(pageNo, run);
            if (page.totalCount() != total) {
                throw badData("받는 동안 전체 건수가 " + total + "건에서 " + page.totalCount() + "건으로 바뀌었습니다.");
            }
            // One repeated row can be a real duplicate, which is removed and counted later. A whole page cannot.
            if (page.rows().size() > 1 && rows.containsAll(page.rows())) {
                throw badData(pageNo + "쪽: 앞에서 받은 데이터가 그대로 다시 왔습니다.");
            }
            rows.addAll(page.rows());
        }
        if (rows.size() != total) {
            throw badData("전체 " + total + "건 중 " + rows.size() + "건만 왔습니다.");
        }
        return rows;
    }

    private Page readPage(int pageNo, Run run) {
        for (int attempt = 1; ; attempt++) {
            try {
                return parse(pageNo, request(pageNo, run));
            } catch (CollectException ex) {
                if (ex.failure() != QaTypes.Failure.TEMPORARY || attempt == ATTEMPTS) {
                    throw ex;
                }
                waitBeforeRetry(attempt, run);
                run.retries++;
            }
        }
    }

    /** Waits twice as long each time, plus up to half as much again so that several servers do not retry together. */
    private void waitBeforeRetry(int attempt, Run run) {
        long wait = settings.retryWait().toMillis() << (attempt - 1);
        wait += ThreadLocalRandom.current().nextLong(wait / 2 + 1);
        if (wait >= run.millisLeft()) {
            throw outOfTime();
        }
        try {
            Thread.sleep(wait);
        } catch (InterruptedException ex) {
            throw interrupted();
        }
    }

    /**
     * HttpRequest.timeout ends when the headers arrive, so a response that stops halfway would still hang.
     * Reading the whole response in one task and limiting that task covers both.
     */
    private Answer request(int pageNo, Run run) {
        long limit = Math.min(settings.pageTimeout().toMillis(), run.millisLeft());
        if (limit <= 0) {
            throw outOfTime();
        }
        HttpRequest request = HttpRequest.newBuilder(address(pageNo)).header("Accept", "application/json").build();
        Future<Answer> reading = readers.submit(() -> {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                return new Answer(response.statusCode(), body.readNBytes(MAX_PAGE_BYTES + 1));
            }
        });
        try {
            return reading.get(limit, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            throw temporary(pageNo + "쪽: 정한 시간 안에 응답이 오지 않았습니다.");
        } catch (ExecutionException ex) {
            throw temporary(pageNo + "쪽: 연결하지 못했습니다.");
        } catch (InterruptedException ex) {
            throw interrupted();
        } finally {
            reading.cancel(true);
        }
    }

    private URI address(int pageNo) {
        return URI.create(settings.url() + (settings.url().contains("?") ? "&" : "?")
                + "serviceKey=" + URLEncoder.encode(settings.apiKey(), StandardCharsets.UTF_8)
                + "&pageNo=" + pageNo + "&numOfRows=" + settings.pageSize() + "&_type=json");
    }

    /** Errors can come with any status, and as XML although JSON was asked for, so the code in the body goes first. */
    private Page parse(int pageNo, Answer answer) {
        JsonNode response = json(answer.body()).path("response");
        String code = response.path("header").path("resultCode").asText("");
        if (code.isEmpty()) {
            Matcher xml = XML_CODE.matcher(new String(answer.body(), StandardCharsets.UTF_8));
            code = xml.find() ? xml.group(1) : "";
        }
        if (!code.matches("0*")) {
            throw rejected(pageNo, code);
        }
        int status = answer.status();
        if (status == 408 || status == 429 || status >= 500) {
            throw temporary(pageNo + "쪽: HTTP " + status + " 오류가 왔습니다.");
        }
        if (status != 200) {
            throw new CollectException(QaTypes.Failure.NEEDS_FIX,
                    pageNo + "쪽: HTTP " + status + " 응답이 왔습니다. 주소와 설정을 확인하세요.");
        }
        if (answer.body().length > MAX_PAGE_BYTES) {
            throw badData(pageNo + "쪽: 응답이 2 MiB를 넘었습니다.");
        }
        int totalCount = response.path("body").path("totalCount").asInt(-1);
        if (totalCount < 0) {
            throw badData(pageNo + "쪽: 정상이라고 답했지만 읽을 데이터가 없습니다.");
        }
        JsonNode item = response.path("body").path("items").path("item");
        List<JsonNode> rows = new ArrayList<>();
        if (item.isArray()) {
            item.forEach(rows::add);
        } else if (item.isObject()) {
            rows.add(item); // a single row is often sent without the array
        }
        return new Page(totalCount, rows);
    }

    private JsonNode json(byte[] body) {
        try {
            return mapper.readTree(body);
        } catch (IOException ex) {
            return mapper.missingNode();
        }
    }

    /** Codes from https://www.data.go.kr/tcs/dss/selectErrCodePopupView.do */
    private static CollectException rejected(int pageNo, String code) {
        String shown = code.replaceAll("[^A-Za-z0-9_-]", ""); // PostgreSQL refuses some characters
        String suffix = "(코드 " + (shown.length() > 10 ? shown.substring(0, 10) : shown) + ")";
        return switch (code.replaceFirst("^0+", "")) {
            case "1", "5", "23" -> temporary(pageNo + "쪽: API가 잠시 답하지 못했습니다" + suffix + ".");
            case "22" -> new CollectException(QaTypes.Failure.DAILY_LIMIT, "하루 호출 한도를 넘었습니다" + suffix + ".");
            case "10", "12", "20", "29", "30", "31" -> new CollectException(QaTypes.Failure.NEEDS_FIX,
                    "API가 요청을 거절했습니다" + suffix + ". 주소와 인증키를 확인하세요.");
            default -> badData(pageNo + "쪽: API가 오류로 답했습니다" + suffix + ".");
        };
    }

    /**
     * Broken rows are passed on, because the checks after this can show people which row is wrong.
     * A null must become empty text: asText() alone would turn it into the word "null", which passes as a name.
     */
    private ObjectNode toGeoJson(Set<JsonNode> rows) {
        ObjectNode collection = mapper.createObjectNode().put("type", "FeatureCollection");
        ArrayNode features = collection.putArray("features");
        for (JsonNode row : rows) {
            ObjectNode feature = features.addObject().put("type", "Feature").put("id", row.path("equip_id").asText(""));
            feature.putObject("properties").put("name", row.path("equip_nm").asText(""));
            ArrayNode position = feature.putObject("geometry").put("type", "Point").putArray("coordinates");
            addNumber(position, row.path("lon"));
            addNumber(position, row.path("lat"));
        }
        return collection;
    }

    private static void addNumber(ArrayNode position, JsonNode value) {
        try {
            position.add(Double.parseDouble(value.asText()));
        } catch (NumberFormatException ex) {
            position.addNull();
        }
    }

    /** The order of the rows does not matter. */
    private static String contentHash(JsonNode features) {
        List<String> lines = new ArrayList<>();
        features.forEach(feature -> lines.add(feature.toString()));
        lines.sort(null);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static CollectException temporary(String message) {
        return new CollectException(QaTypes.Failure.TEMPORARY, message);
    }

    private static CollectException badData(String message) {
        return new CollectException(QaTypes.Failure.BAD_DATA, message);
    }

    private CollectException outOfTime() {
        return temporary("정한 시간(" + settings.timeLimit().toSeconds() + "초) 안에 다 받지 못했습니다.");
    }

    private static CollectException interrupted() {
        Thread.currentThread().interrupt();
        return new CollectException(QaTypes.Failure.INTERRUPTED, "서버가 꺼지면서 멈췄습니다.");
    }
}
