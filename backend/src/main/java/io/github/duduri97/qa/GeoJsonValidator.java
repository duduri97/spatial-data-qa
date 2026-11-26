package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
class GeoJsonValidator {
    private static final int MAX_FEATURES = 1_000;
    private static final int MAX_POSITIONS = 50_000;
    private final ObjectMapper mapper;
    private final JdbcClient jdbc;

    GeoJsonValidator(ObjectMapper mapper, JdbcClient jdbc) {
        this.mapper = mapper;
        this.jdbc = jdbc;
    }

    QaTypes.Validation read(InputStream input) {
        JsonNode root;
        try {
            root = mapper.readTree(input);
        } catch (IOException e) {
            throw QaException.badRequest("GeoJSON 파일을 읽을 수 없습니다.");
        }
        if (root == null || !"FeatureCollection".equals(root.path("type").asText())
                || !root.path("features").isArray() || root.path("features").isEmpty()) {
            throw QaException.badRequest("피처가 있는 GeoJSON FeatureCollection을 업로드하세요.");
        }

        JsonNode features = root.path("features");
        if (features.size() > MAX_FEATURES) {
            throw tooLarge("피처는 최대 " + MAX_FEATURES + "개까지 올릴 수 있습니다.");
        }
        ObjectNode preview = mapper.createObjectNode().put("type", "FeatureCollection");
        ArrayNode previewFeatures = preview.putArray("features");
        ArrayNode candidates = mapper.createArrayNode();
        List<QaTypes.Issue> issues = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        PositionBudget budget = new PositionBudget();

        for (int index = 0; index < features.size(); index++) {
            JsonNode feature = features.get(index);
            if (!"Feature".equals(feature.path("type").asText())) {
                issues.add(new QaTypes.Issue(index, null, "INVALID_FEATURE", "GeoJSON Feature 형식이 필요합니다.", null));
                continue;
            }
            JsonNode geometry = feature.path("geometry");
            budget.count(geometry.path("coordinates"));
            List<Double> location = firstPosition(geometry.path("coordinates"));
            String id = identifier(feature.path("id"));
            String name = requiredText(feature.path("properties").path("name"));
            if (id == null) {
                issues.add(new QaTypes.Issue(index, null, "REQUIRED_ID", "피처 ID가 필요합니다.", location));
            } else if (!ids.add(id)) {
                issues.add(new QaTypes.Issue(index, id, "DUPLICATE_ID", "같은 ID가 이미 파일에 있습니다.", location));
            }
            if (name == null) {
                issues.add(new QaTypes.Issue(index, id, "REQUIRED_NAME", "이름을 1~120자로 입력하세요.", location));
            }

            String geometryIssue = geometryIssue(geometry);
            if (geometryIssue != null) {
                issues.add(new QaTypes.Issue(index, id, "INVALID_COORDINATES", geometryIssue, location));
                continue;
            }
            ObjectNode cleanGeometry = mapper.createObjectNode().put("type", geometry.path("type").asText());
            cleanGeometry.set("coordinates", geometry.path("coordinates"));
            ObjectNode candidate = candidates.addObject().put("featureIndex", index).put("featureId", id);
            candidate.set("geometry", cleanGeometry);
            ObjectNode clean = previewFeatures.addObject().put("type", "Feature");
            if (id != null) {
                clean.put("id", id);
            }
            clean.set("geometry", cleanGeometry);
            clean.putObject("properties").put("name", name == null ? "" : name);
        }
        if (!candidates.isEmpty()) {
            issues.addAll(topologyIssues(candidates));
        }
        issues.sort(Comparator.comparingInt(QaTypes.Issue::featureIndex));
        return new QaTypes.Validation(features.size(), preview, List.copyOf(issues));
    }

    private List<QaTypes.Issue> topologyIssues(ArrayNode candidates) {
        return jdbc.sql("""
                SELECT p."featureIndex", p."featureId", detail.reason,
                       ST_X(detail.location) AS lon, ST_Y(detail.location) AS lat
                FROM jsonb_to_recordset(CAST(:features AS jsonb))
                     AS p("featureIndex" integer, "featureId" text, geometry jsonb)
                CROSS JOIN LATERAL ST_IsValidDetail(ST_SetSRID(ST_GeomFromGeoJSON(p.geometry), 4326)) detail
                WHERE NOT detail.valid
                ORDER BY p."featureIndex"
                """).param("features", candidates.toString()).query((rs, row) -> {
                    Double lon = rs.getObject("lon", Double.class);
                    Double lat = rs.getObject("lat", Double.class);
                    return new QaTypes.Issue(rs.getInt(1), rs.getString(2), "INVALID_GEOMETRY",
                            rs.getString("reason"), lon == null || lat == null ? null : List.of(lon, lat));
                }).list();
    }

    private static String geometryIssue(JsonNode geometry) {
        JsonNode coordinates = geometry.path("coordinates");
        switch (geometry.path("type").asText()) {
            case "Polygon":
                return polygonIssue(coordinates);
            case "MultiPolygon":
                if (!coordinates.isArray() || coordinates.isEmpty()) {
                    return "MultiPolygon에 폴리곤이 필요합니다.";
                }
                for (JsonNode polygon : coordinates) {
                    String issue = polygonIssue(polygon);
                    if (issue != null) {
                        return issue;
                    }
                }
                return null;
            default:
                return "Polygon 또는 MultiPolygon만 사용할 수 있습니다.";
        }
    }

    private static String polygonIssue(JsonNode polygon) {
        if (!polygon.isArray() || polygon.isEmpty()) {
            return "폴리곤에 외곽 링이 필요합니다.";
        }
        for (JsonNode ring : polygon) {
            if (!ring.isArray() || ring.size() < 4) {
                return "링은 시작점과 끝점을 포함해 좌표가 4개 이상이어야 합니다.";
            }
            for (JsonNode position : ring) {
                if (!validPosition(position)) {
                    return "좌표는 유효한 범위의 [경도, 위도] 두 값이어야 합니다.";
                }
            }
            JsonNode first = ring.get(0);
            JsonNode last = ring.get(ring.size() - 1);
            if (first.get(0).asDouble() != last.get(0).asDouble()
                    || first.get(1).asDouble() != last.get(1).asDouble()) {
                return "링의 시작점과 끝점이 같아야 합니다.";
            }
        }
        return null;
    }

    private static boolean validPosition(JsonNode position) {
        if (!position.isArray() || position.size() != 2
                || !position.get(0).isNumber() || !position.get(1).isNumber()) {
            return false;
        }
        double lon = position.get(0).asDouble();
        double lat = position.get(1).asDouble();
        return lon >= -180 && lon <= 180 && lat >= -90 && lat <= 90;
    }

    private static List<Double> firstPosition(JsonNode coordinates) {
        JsonNode item = coordinates;
        for (int depth = 0; depth < 4 && item.isArray(); depth++) {
            if (validPosition(item)) {
                return List.of(item.get(0).asDouble(), item.get(1).asDouble());
            }
            item = item.path(0);
        }
        return null;
    }

    private static String identifier(JsonNode id) {
        return id.isTextual() || id.isNumber() ? cleanText(id.asText()) : null;
    }

    private static String requiredText(JsonNode node) {
        return node.isTextual() ? cleanText(node.asText()) : null;
    }

    private static String cleanText(String text) {
        String value = text.strip();
        return value.isEmpty() || value.length() > 120 || value.indexOf(0) >= 0 ? null : value;
    }

    private static QaException tooLarge(String message) {
        return new QaException(HttpStatus.PAYLOAD_TOO_LARGE, message);
    }

    private static final class PositionBudget {
        private int used;

        void count(JsonNode coordinates) {
            ArrayDeque<JsonNode> arrays = new ArrayDeque<>();
            if (coordinates.isArray()) {
                arrays.push(coordinates);
            }
            while (!arrays.isEmpty()) {
                JsonNode array = arrays.pop();
                boolean hasValues = false;
                for (JsonNode item : array) {
                    if (item.isArray()) {
                        arrays.push(item);
                    } else {
                        hasValues = true;
                    }
                }
                if (hasValues && ++used > MAX_POSITIONS) {
                    throw tooLarge("파일에는 최대 " + MAX_POSITIONS + "개의 좌표를 넣을 수 있습니다.");
                }
            }
        }
    }
}
