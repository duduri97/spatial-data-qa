package io.github.duduri97.qa;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class LayerRepository {
    private static final String VERSION_COLUMNS = """
            id, status, created_at, feature_count,
            (SELECT count(*) FROM validation_issue i WHERE i.version_id = v.id AND i.severity = 'WARN') AS warning_count
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    LayerRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    void insertVersion(String layer, UUID id, QaTypes.Status status, QaTypes.Validation validation) {
        jdbc.sql("""
                INSERT INTO layer_version (id, layer_code, status, feature_count, geojson)
                VALUES (:id, :layer, :status, :count, CAST(:geojson AS jsonb))
                ON CONFLICT (id) DO NOTHING
                """)
                .param("id", id).param("layer", layer).param("status", status.name())
                .param("count", validation.featureCount()).param("geojson", validation.geojson().toString())
                .update();

        for (int position = 0; position < validation.issues().size(); position++) {
            QaTypes.Issue issue = validation.issues().get(position);
            List<Double> location = issue.location();
            jdbc.sql("""
                    INSERT INTO validation_issue (version_id, position, feature_index, feature_id, code, message, severity, location)
                    VALUES (:id, :position, :featureIndex, :featureId, :code, :message, :severity,
                            ST_SetSRID(ST_MakePoint(:lon, :lat), 4326))
                    """)
                    .param("id", id).param("position", position).param("featureIndex", issue.featureIndex())
                    .param("featureId", issue.featureId()).param("code", issue.code()).param("message", issue.message())
                    .param("severity", issue.severity().name())
                    .param("lon", location == null ? null : location.get(0), java.sql.Types.DOUBLE)
                    .param("lat", location == null ? null : location.get(1), java.sql.Types.DOUBLE)
                    .update();
        }
    }

    List<QaTypes.Version> versions(String layer) {
        return jdbc.sql("""
                SELECT %s FROM layer_version v WHERE layer_code = :layer ORDER BY created_at DESC, id
                """.formatted(VERSION_COLUMNS)).param("layer", layer).query(LayerRepository::version).list();
    }

    Optional<QaTypes.Version> version(String layer, UUID id) {
        return jdbc.sql("""
                SELECT %s FROM layer_version v WHERE layer_code = :layer AND id = :id
                """.formatted(VERSION_COLUMNS)).param("layer", layer).param("id", id).query(LayerRepository::version).optional();
    }

    JsonNode snapshot(UUID id) {
        return jdbc.sql("SELECT geojson FROM layer_version WHERE id = :id")
                .param("id", id).query((rs, row) -> json(rs.getString(1))).single();
    }

    List<QaTypes.Issue> issues(UUID id) {
        return jdbc.sql("""
                SELECT feature_index, feature_id, code, message, severity, ST_X(location) AS lon, ST_Y(location) AS lat
                FROM validation_issue WHERE version_id = :id ORDER BY position
                """).param("id", id).query((rs, row) -> {
                    Double lon = rs.getObject("lon", Double.class);
                    Double lat = rs.getObject("lat", Double.class);
                    return new QaTypes.Issue(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            lon == null || lat == null ? null : List.of(lon, lat),
                            QaTypes.Severity.valueOf(rs.getString("severity")));
                }).list();
    }

    QaTypes.Active active(String layer) {
        return jdbc.sql("""
                SELECT l.active_version_id, l.revision, v.geojson
                FROM layer l LEFT JOIN layer_version v
                  ON v.layer_code = l.code AND v.id = l.active_version_id
                WHERE l.code = :layer
                """).param("layer", layer).query((rs, row) -> {
                    UUID id = rs.getObject(1, UUID.class);
                    return new QaTypes.Active(id, rs.getLong(2), id == null ? null : json(rs.getString(3)));
                }).single();
    }

    boolean advance(String layer, UUID target, long expectedRevision) {
        return jdbc.sql("""
                UPDATE layer SET active_version_id = :target, revision = revision + 1
                WHERE code = :layer AND revision = :expected
                """).param("layer", layer).param("target", target).param("expected", expectedRevision).update() == 1;
    }

    void recordPublication(String layer, long revision, QaTypes.Action action, UUID previous, UUID target) {
        jdbc.sql("""
                INSERT INTO publication_event (layer_code, revision, action, previous_version_id, version_id)
                VALUES (:layer, :revision, :action, :previous, :target)
                """)
                .param("layer", layer).param("revision", revision).param("action", action.name())
                .param("previous", previous).param("target", target).update();
    }

    boolean wasPublished(String layer, UUID target) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM publication_event WHERE layer_code = :layer AND version_id = :target)
                """).param("layer", layer).param("target", target).query(Boolean.class).single();
    }

    List<QaTypes.Publication> publications(String layer) {
        return jdbc.sql("""
                SELECT action, previous_version_id, version_id, revision, created_at
                FROM publication_event WHERE layer_code = :layer ORDER BY revision DESC
                """).param("layer", layer).query((rs, row) -> new QaTypes.Publication(
                    QaTypes.Action.valueOf(rs.getString(1)), rs.getObject(2, UUID.class),
                    rs.getObject(3, UUID.class), rs.getLong(4), rs.getObject(5, OffsetDateTime.class)
                )).list();
    }

    private static QaTypes.Version version(ResultSet rs, int row) throws SQLException {
        return new QaTypes.Version(rs.getObject(1, UUID.class), QaTypes.Status.valueOf(rs.getString(2)),
                rs.getObject(3, OffsetDateTime.class), rs.getInt(4), rs.getInt(5));
    }

    private JsonNode json(String value) {
        try {
            return mapper.readTree(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid stored GeoJSON", ex);
        }
    }
}
