package io.github.duduri97.qa;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
class GeoJsonValidator {
    private static final int MAX_FEATURES = 1_000;
    private static final int MAX_POSITIONS = 50_000;
    private static final int MAX_JSON_NESTING_DEPTH = 12;
    private static final int MAX_STREAMING_NUMERIC_SCALARS = MAX_POSITIONS * 2 + 2_000;
    private static final int MAX_RAW_BYTES = 2 * 1024 * 1024;
    private static final String BAD_POSITION = "좌표는 유효한 범위의 [경도, 위도] 두 값이어야 합니다.";
    private final ObjectMapper mapper;
    private final JdbcClient jdbc;

    GeoJsonValidator(ObjectMapper mapper, JdbcClient jdbc) {
        this.mapper = mapper;
        this.jdbc = jdbc;
    }

    QaTypes.Validation read(InputStream input, QaTypes.GeometryKind kind, CheckPolicy policy) {
        byte[] rawBytes;
        try {
            rawBytes = input.readNBytes(MAX_RAW_BYTES + 1);
        } catch (IOException e) {
            throw QaException.badRequest("GeoJSON 파일을 읽을 수 없습니다.");
        }
        if (rawBytes.length > MAX_RAW_BYTES) {
            throw tooLarge("파일 크기는 2 MiB까지 허용됩니다.");
        }
        preScreenJsonStream(mapper.getFactory(), rawBytes);

        JsonNode root;
        try (JsonParser treeParser = mapper.getFactory().createParser(new ByteArrayInputStream(rawBytes))) {
            root = mapper.readTree(treeParser);
            if (treeParser.nextToken() != null) {
                throw QaException.badRequest("GeoJSON 본문 뒤에 불필요한 데이터가 포함되어 있습니다.");
            }
        } catch (QaException ex) {
            throw ex;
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
        rejectOtherKind(features, kind);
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
            if (name == null && policy.runs("REQUIRED_NAME")) {
                issues.add(new QaTypes.Issue(index, id, "REQUIRED_NAME", "이름을 1~120자로 입력하세요.", location));
            }

            String geometryIssue = geometryIssue(geometry, kind);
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
            if (policy.runs("INVALID_GEOMETRY")) {
                issues.addAll(topologyIssues(candidates));
            }
            if (policy.runs("POLYGON_OVERLAP")) {
                issues.addAll(overlapIssues(candidates));
            }
            if (policy.runs("ZERO_LENGTH_LINE")) {
                issues.addAll(zeroLengthIssues(candidates));
            }
            if (policy.runs("DUPLICATE_LOCATION")) {
                issues.addAll(duplicateLocationIssues(candidates));
            }
        }
        issues.sort(Comparator.comparingInt(QaTypes.Issue::featureIndex));
        return new QaTypes.Validation(features.size(), preview, policy.grade(issues, features.size()));
    }

    /**
     * Repairs invalid self-intersecting polygons via PostGIS ST_MakeValid and compares true Korean Central Belt
     * area (EPSG:5186, meters) against distorted Web Mercator area (EPSG:3857).
     */
    QaTypes.RepairPreview previewTopologyRepair(UUID versionId, JsonNode snapshot) {
        ObjectNode repairedCollection = mapper.createObjectNode().put("type", "FeatureCollection");
        ArrayNode repairedFeatures = repairedCollection.putArray("features");
        JsonNode rawFeatures = snapshot == null ? mapper.createArrayNode() : snapshot.path("features");
        if (!rawFeatures.isArray() || rawFeatures.isEmpty()) {
            return new QaTypes.RepairPreview(versionId, 0, 0.0, 0.0, 0.0, repairedCollection, List.of());
        }

        record Row(int idx, String fid, String fname, boolean wasValid, boolean nowValid,
                   double area5186, double area3857, String geomJson) {}

        List<Row> rows = jdbc.sql("""
                WITH raw_feats AS (
                    SELECT (ord - 1)::integer AS feature_index,
                           elem->>'id' AS feature_id,
                           COALESCE(elem->'properties'->>'name', '') AS feature_name,
                           ST_SetSRID(ST_GeomFromGeoJSON(elem->'geometry'), 4326) AS raw_geom
                    FROM jsonb_array_elements(CAST(:features AS jsonb)) WITH ORDINALITY AS t(elem, ord)
                    WHERE elem->'geometry' IS NOT NULL
                ),
                repaired AS (
                    SELECT feature_index,
                           feature_id,
                           feature_name,
                           ST_IsValid(raw_geom) AS was_valid,
                           ST_CollectionExtract(ST_MakeValid(raw_geom), 3) AS fixed_geom
                    FROM raw_feats
                )
                SELECT feature_index,
                       feature_id,
                       feature_name,
                       was_valid,
                       (ST_IsValid(fixed_geom) AND NOT ST_IsEmpty(fixed_geom)) AS now_valid,
                       ROUND(CAST(ST_Area(ST_Transform(fixed_geom, 5186)) AS numeric), 2)::double precision AS area_5186,
                       ROUND(CAST(ST_Area(ST_Transform(fixed_geom, 3857)) AS numeric), 2)::double precision AS area_3857,
                       CAST(ST_AsGeoJSON(fixed_geom) AS text) AS geom_json
                FROM repaired
                ORDER BY feature_index
                """)
                .param("features", rawFeatures.toString())
                .query((rs, rowNum) -> new Row(
                        rs.getInt("feature_index"),
                        rs.getString("feature_id"),
                        rs.getString("feature_name"),
                        rs.getBoolean("was_valid"),
                        rs.getBoolean("now_valid"),
                        rs.getDouble("area_5186"),
                        rs.getDouble("area_3857"),
                        rs.getString("geom_json")
                ))
                .list();

        int repairedCount = 0;
        double sum5186 = 0.0;
        double sum3857 = 0.0;
        List<QaTypes.FeatureRepairMetric> metrics = new ArrayList<>();

        for (Row r : rows) {
            if (!r.wasValid() && r.nowValid()) {
                repairedCount++;
            }
            sum5186 += r.area5186();
            sum3857 += r.area3857();
            metrics.add(new QaTypes.FeatureRepairMetric(
                    r.idx(), r.fid(), r.wasValid(), r.nowValid(), r.area5186(), r.area3857()));

            try {
                ObjectNode feat = repairedFeatures.addObject().put("type", "Feature");
                if (r.fid() != null) {
                    feat.put("id", r.fid());
                }
                if (r.geomJson() != null && !r.geomJson().isBlank()) {
                    feat.set("geometry", mapper.readTree(r.geomJson()));
                } else {
                    feat.putNull("geometry");
                }
                feat.putObject("properties")
                        .put("name", r.fname())
                        .put("repaired", !r.wasValid() && r.nowValid())
                        .put("area5186Sqm", r.area5186());
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to serialize repaired GeoJSON", ex);
            }
        }

        double distortionPct = computeAreaDistortionPercent(sum5186, sum3857);
        return new QaTypes.RepairPreview(
                versionId,
                repairedCount,
                round2(sum5186),
                round2(sum3857),
                distortionPct,
                repairedCollection,
                List.copyOf(metrics)
        );
    }

    static double computeAreaDistortionPercent(double trueMetersArea5186, double webMercatorArea3857) {
        if (trueMetersArea5186 <= 0.0) {
            return 0.0;
        }
        return round2(((webMercatorArea3857 - trueMetersArea5186) / trueMetersArea5186) * 100.0);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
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

    private List<QaTypes.Issue> overlapIssues(ArrayNode candidates) {
        return jdbc.sql("""
                WITH valid_polys AS MATERIALIZED (
                    SELECT p."featureIndex" AS idx, p."featureId" AS fid,
                           ST_SetSRID(ST_GeomFromGeoJSON(p.geometry), 4326) AS geom
                    FROM jsonb_to_recordset(CAST(:features AS jsonb))
                         AS p("featureIndex" integer, "featureId" text, geometry jsonb)
                    WHERE ST_IsValid(ST_SetSRID(ST_GeomFromGeoJSON(p.geometry), 4326))
                )
                SELECT b.idx, b.fid, a.fid AS other_fid,
                       ST_X(ST_PointOnSurface(ST_Intersection(a.geom, b.geom))) AS lon,
                       ST_Y(ST_PointOnSurface(ST_Intersection(a.geom, b.geom))) AS lat
                FROM valid_polys a
                JOIN valid_polys b ON a.idx < b.idx
                WHERE ST_Overlaps(a.geom, b.geom) OR ST_Equals(a.geom, b.geom)
                ORDER BY b.idx
                """).param("features", candidates.toString()).query((rs, row) -> {
                    Double lon = rs.getObject("lon", Double.class);
                    Double lat = rs.getObject("lat", Double.class);
                    String other = rs.getString("other_fid");
                    String msg = "다른 도형(" + (other == null ? "선행 피처" : other) + ")과 폴리곤 영역이 중첩됩니다.";
                    return new QaTypes.Issue(
                            rs.getInt("idx"),
                            rs.getString("fid"),
                            "POLYGON_OVERLAP",
                            msg,
                            lon == null || lat == null ? null : List.of(lon, lat)
                    );
                }).list();
    }

    private List<QaTypes.Issue> zeroLengthIssues(ArrayNode candidates) {
        return jdbc.sql("""
                SELECT p."featureIndex", p."featureId", ST_X(part.start) AS lon, ST_Y(part.start) AS lat
                FROM jsonb_to_recordset(CAST(:features AS jsonb))
                     AS p("featureIndex" integer, "featureId" text, geometry jsonb)
                CROSS JOIN LATERAL (
                    SELECT ST_StartPoint(d.geom) AS start
                    FROM ST_Dump(ST_SetSRID(ST_GeomFromGeoJSON(p.geometry), 4326)) d
                    WHERE ST_Length(d.geom) = 0
                    LIMIT 1
                ) part
                ORDER BY p."featureIndex"
                """).param("features", candidates.toString()).query((rs, row) -> new QaTypes.Issue(
                    rs.getInt(1), rs.getString(2), "ZERO_LENGTH_LINE", "시작점과 끝점이 같아 길이가 0인 선입니다.",
                    List.of(rs.getDouble("lon"), rs.getDouble("lat")))).list();
    }

    private List<QaTypes.Issue> duplicateLocationIssues(ArrayNode candidates) {
        return jdbc.sql("""
                WITH points AS MATERIALIZED (
                    SELECT p."featureIndex" AS idx, p."featureId" AS fid,
                           ST_SetSRID(ST_GeomFromGeoJSON(p.geometry), 4326) AS geom
                    FROM jsonb_to_recordset(CAST(:features AS jsonb))
                         AS p("featureIndex" integer, "featureId" text, geometry jsonb)
                )
                SELECT DISTINCT ON (b.idx) b.idx, b.fid, a.fid AS other_fid,
                       ST_X(ST_PointOnSurface(b.geom)) AS lon, ST_Y(ST_PointOnSurface(b.geom)) AS lat
                FROM points a
                JOIN points b ON a.idx < b.idx AND a.geom && b.geom AND ST_Equals(a.geom, b.geom)
                ORDER BY b.idx, a.idx
                """).param("features", candidates.toString()).query((rs, row) -> {
                    String other = rs.getString("other_fid");
                    return new QaTypes.Issue(rs.getInt("idx"), rs.getString("fid"), "DUPLICATE_LOCATION",
                            "다른 도형(" + (other == null ? "선행 피처" : other) + ")과 위치가 같습니다.",
                            List.of(rs.getDouble("lon"), rs.getDouble("lat")));
                }).list();
    }

    /** A file with none of the expected shapes was most likely sent to the wrong layer, so no version is made. */
    static void rejectOtherKind(JsonNode features, QaTypes.GeometryKind expected) {
        QaTypes.GeometryKind other = null;
        for (JsonNode feature : features) {
            QaTypes.GeometryKind kind = QaTypes.GeometryKind.of(feature.path("geometry").path("type").asText());
            if (kind == expected) {
                return;
            }
            other = other == null ? kind : other;
        }
        if (other != null) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "이 레이어는 " + expected.label
                    + " 데이터를 받습니다. 올린 파일은 " + other.label + " 데이터입니다.");
        }
    }

    static String geometryIssue(JsonNode geometry, QaTypes.GeometryKind expected) {
        JsonNode coordinates = geometry.path("coordinates");
        String type = geometry.path("type").asText();
        if (QaTypes.GeometryKind.of(type) != expected) {
            return expected.label + " 도형만 사용할 수 있습니다.";
        }
        switch (type) {
            case "Point":
                return validPosition(coordinates) ? null : BAD_POSITION;
            case "MultiPoint":
                return positionsIssue(coordinates, 1, "MultiPoint에 좌표가 필요합니다.");
            case "LineString":
                return lineIssue(coordinates);
            case "MultiLineString":
                if (!coordinates.isArray() || coordinates.isEmpty()) {
                    return "MultiLineString에 선이 필요합니다.";
                }
                for (JsonNode line : coordinates) {
                    String issue = lineIssue(line);
                    if (issue != null) {
                        return issue;
                    }
                }
                return null;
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
                throw new IllegalStateException("Unhandled geometry type " + type);
        }
    }

    private static String lineIssue(JsonNode line) {
        return positionsIssue(line, 2, "선은 좌표가 2개 이상이어야 합니다.");
    }

    private static String positionsIssue(JsonNode positions, int minimum, String tooFew) {
        if (!positions.isArray() || positions.size() < minimum) {
            return tooFew;
        }
        for (JsonNode position : positions) {
            if (!validPosition(position)) {
                return BAD_POSITION;
            }
        }
        return null;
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
                    return BAD_POSITION;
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

    static String cleanText(String text) {
        String value = text.strip();
        return value.isEmpty() || value.length() > 120 || value.indexOf(0) >= 0 ? null : value;
    }

    /**
     * Zero-DOM streaming pre-screen guarding against deeply nested JSON bombs, binary masquerading,
     * and coordinate scalar floods before Jackson allocates a full JsonNode tree in heap.
     */
    static void preScreenJsonStream(JsonFactory factory, byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw QaException.badRequest("빈 파일은 업로드할 수 없습니다.");
        }
        int idx = 0;
        // Skip optional UTF-8 BOM
        if (rawBytes.length >= 3
                && (rawBytes[0] & 0xFF) == 0xEF
                && (rawBytes[1] & 0xFF) == 0xBB
                && (rawBytes[2] & 0xFF) == 0xBF) {
            idx = 3;
        }
        while (idx < rawBytes.length && Character.isWhitespace((char) (rawBytes[idx] & 0xFF))) {
            idx++;
        }
        if (idx >= rawBytes.length || rawBytes[idx] != '{') {
            throw QaException.badRequest("유효한 JSON 객체('{') 시그니처로 시작하는 GeoJSON 파일만 허용됩니다.");
        }

        int depth = 0;
        int numericScalars = 0;
        try (JsonParser parser = factory.createParser(rawBytes)) {
            JsonToken token;
            while ((token = parser.nextToken()) != null) {
                if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
                    depth++;
                    if (depth > MAX_JSON_NESTING_DEPTH) {
                        throw QaException.badRequest(
                                "비정상 JSON 중첩 깊이(" + depth + "단계)가 감지되어 스트리밍 단계에서 차단했습니다.");
                    }
                } else if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) {
                    depth--;
                } else if (token.isNumeric()) {
                    numericScalars++;
                    if (numericScalars > MAX_STREAMING_NUMERIC_SCALARS) {
                        throw tooLarge("파일에는 최대 " + MAX_POSITIONS + "개의 좌표를 넣을 수 있습니다.");
                    }
                }
            }
        } catch (QaException ex) {
            throw ex;
        } catch (IOException ex) {
            throw QaException.badRequest("GeoJSON 구문 형식이 올바르지 않습니다.");
        }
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
