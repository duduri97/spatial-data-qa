package io.github.duduri97.qa;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A made-up public data API with 500 made-up devices. It answers in the shape Korean public APIs commonly use and can be
 * told to misbehave. It needs only the JDK, so it also runs by itself:
 * {@code java FakePublicApi.java 8090}, then {@code curl "localhost:8090/control?page=5&fault=NO_BODY&times=1"}.
 */
public final class FakePublicApi implements AutoCloseable {
    static final String KEY = "fake+key/for=tests";
    static final int DEVICES = 500;

    enum Fault {
        /** 200 with a header and nothing else. */
        NO_BODY,
        UNAVAILABLE,
        /** Never answers. */
        HANG,
        /** Sends the status line, then nothing. */
        HANG_IN_BODY,
        DAILY_LIMIT,
        /** An error code with a character that PostgreSQL cannot store. */
        ODD_CODE,
        NOT_JSON,
        REDIRECT,
        /** Reports two devices fewer than the other pages do. */
        COUNT_CHANGED,
        /** Leaves out the first device of the page but still reports 500. */
        ROW_MISSING,
        /** Sends the last device of the page before again. The number of rows still adds up. */
        ROW_REPEATED,
        ROW_WITHOUT_LOCATION,
        /** The ID and the name are null. */
        ROW_WITHOUT_NAME,
        /** Answers with page 1, as a cache or an API that does not know pageNo would. */
        FIRST_PAGE_AGAIN
    }

    private record Plan(Fault fault, AtomicInteger times) {}

    private final HttpServer server;
    private final CountDownLatch closed = new CountDownLatch(1);
    private final Map<Integer, Plan> plans = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile int delayMillis;
    private volatile int day = 1;

    public FakePublicApi(String host, int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/equipment", this::equipment);
        server.createContext("/control", this::control);
        server.start();
    }

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8090;
        new FakePublicApi("0.0.0.0", port);
        System.out.println("Fake public API: http://localhost:" + port + "/equipment (key: " + KEY + ")");
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/equipment";
    }

    /** Makes one page fail the next {@code times} times it is asked for. */
    void fail(int page, Fault fault, int times) {
        plans.put(page, new Plan(fault, new AtomicInteger(times)));
    }

    void delay(int millis) {
        delayMillis = millis;
    }

    /** Every day three other devices have moved. */
    void day(int next) {
        day = next;
    }

    int calls() {
        return calls.get();
    }

    void reset() {
        plans.clear();
        calls.set(0);
        delayMillis = 0;
    }

    @Override
    public void close() {
        closed.countDown();
        server.stop(0);
    }

    private void control(HttpExchange exchange) throws IOException {
        Map<String, String> query = query(exchange);
        try {
            if (query.containsKey("fault")) {
                fail(Integer.parseInt(query.get("page")), Fault.valueOf(query.get("fault")),
                        Integer.parseInt(query.getOrDefault("times", "1")));
            }
            if (query.containsKey("delay")) {
                delay(Integer.parseInt(query.get("delay")));
            }
            if (query.containsKey("day")) {
                day(Integer.parseInt(query.get("day")));
            }
            answer(exchange, 200, "application/json", "{\"calls\":" + calls() + "}");
        } catch (IllegalArgumentException ex) {
            answer(exchange, 400, "text/plain", "page, fault, times, delay, day");
        }
    }

    private void equipment(HttpExchange exchange) throws IOException {
        calls.incrementAndGet();
        Map<String, String> query = query(exchange);
        if (!KEY.equals(query.get("serviceKey"))) {
            unknownKey(exchange);
            return;
        }
        int page = Integer.parseInt(query.get("pageNo"));
        int size = Integer.parseInt(query.get("numOfRows"));
        pause(delayMillis);

        Plan plan = plans.get(page);
        Fault fault = plan != null && plan.times().getAndDecrement() > 0 ? plan.fault() : null;
        int total = fault == Fault.COUNT_CHANGED ? DEVICES - 2 : DEVICES;
        switch (fault) {
            case NO_BODY -> answer(exchange, 200, "application/json", """
                    {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL_SERVICE"}}}""");
            case UNAVAILABLE -> answer(exchange, 503, "text/html", "<h1>503 Service Unavailable</h1>");
            case HANG -> pause(60_000);
            case HANG_IN_BODY -> {
                exchange.sendResponseHeaders(200, 1_000);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                pause(60_000);
                exchange.close();
            }
            case DAILY_LIMIT -> answer(exchange, 200, "application/json", """
                    {"response":{"header":{"resultCode":"22",
                    "resultMsg":"LIMITED_NUMBER_OF_SERVICE_REQUESTS_EXCEEDS_ERROR"}}}""");
            case ODD_CODE -> answer(exchange, 200, "application/json", """
                    {"response":{"header":{"resultCode":"9\\u00009"}}}""");
            case NOT_JSON -> answer(exchange, 200, "text/html", "<html><body>점검 중입니다</body></html>");
            case REDIRECT -> {
                exchange.getResponseHeaders().add("Location", "/equipment?serviceKey=elsewhere");
                answer(exchange, 302, "text/plain", "");
            }
            case FIRST_PAGE_AGAIN -> answer(exchange, 200, "application/json", page(1, size, total, fault));
            case null, default -> answer(exchange, 200, "application/json", page(page, size, total, fault));
        }
    }

    private String page(int page, int size, int total, Fault fault) {
        List<String> rows = new ArrayList<>();
        for (int number = (page - 1) * size + 1; number <= Math.min(page * size, DEVICES); number++) {
            boolean first = number == (page - 1) * size + 1;
            if (fault == Fault.ROW_MISSING && first) {
                continue;
            }
            String row = device(fault == Fault.ROW_REPEATED && first ? number - 1 : number,
                    fault != Fault.ROW_WITHOUT_LOCATION || !first);
            rows.add(fault == Fault.ROW_WITHOUT_NAME && first
                    ? row.replaceAll("\"(equip_id|equip_nm)\":\"[^\"]*\"", "\"$1\":null") : row);
        }
        return """
                {"response":{"header":{"resultCode":"00","resultMsg":"NORMAL_SERVICE"},
                "body":{"items":{"item":[%s]},"numOfRows":%d,"pageNo":%d,"totalCount":%d}}}"""
                .formatted(String.join(",", rows), size, page, total);
    }

    /** Coordinates are text, as they often are in public data. */
    private String device(int number, boolean located) {
        String[] kinds = {"펌프", "밸브", "변압기", "계량기"};
        int moved = number % 100 == day % 100 && number <= 300 ? 1 : 0;
        double lon = 126.9700 + (number % 25) * 0.0004 + moved * 0.0001;
        double lat = 37.5620 + (number / 25) * 0.0004;
        return String.format(Locale.ROOT, "{\"equip_id\":\"EQ-%04d\",\"equip_nm\":\"%s %d\",\"lon\":\"%s\",\"lat\":\"%s\"}",
                number, kinds[number % 4], number,
                located ? String.format(Locale.ROOT, "%.4f", lon) : "",
                located ? String.format(Locale.ROOT, "%.4f", lat) : "");
    }

    private static void unknownKey(HttpExchange exchange) throws IOException {
        answer(exchange, 403, "text/xml", """
                <OpenAPI_ServiceResponse><cmmMsgHeader><errMsg>SERVICE ERROR</errMsg>
                <returnAuthMsg>SERVICE_KEY_IS_NOT_REGISTERED_ERROR</returnAuthMsg>
                <returnReasonCode>30</returnReasonCode></cmmMsgHeader></OpenAPI_ServiceResponse>""");
    }

    private static void answer(HttpExchange exchange, int status, String type, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", type + ";charset=UTF-8");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (exchange) {
            if (body.length > 0) {
                exchange.getResponseBody().write(body);
            }
        }
    }

    private void pause(int millis) {
        try {
            closed.await(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static Map<String, String> query(HttpExchange exchange) {
        Map<String, String> values = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        for (String pair : raw == null ? new String[0] : raw.split("&")) {
            String[] parts = pair.split("=", 2);
            values.put(parts[0], parts.length < 2 ? "" : java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return values;
    }
}
