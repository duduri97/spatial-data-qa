package io.github.duduri97.qa;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
class DatasetRepository {
    private static final String CLASSIFIED = """
            (d.topic_code IS NOT NULL AND d.change_mode IS NOT NULL AND d.cadence IS NOT NULL AND d.role IS NOT NULL)
            """;

    private final JdbcClient jdbc;
    private final CollectSettings collect;

    DatasetRepository(JdbcClient jdbc, CollectSettings collect) {
        this.jdbc = jdbc;
        this.collect = collect;
    }

    Optional<QaTypes.Layer> layer(String code) {
        return jdbc.sql("""
                SELECT l.code, l.geometry_kind, d.role, %s AS classified
                FROM layer l JOIN dataset d ON d.code = l.dataset_code
                WHERE l.code = :code
                """.formatted(CLASSIFIED)).param("code", code)
                .query((rs, row) -> new QaTypes.Layer(rs.getString("code"),
                        QaTypes.GeometryKind.valueOf(rs.getString("geometry_kind")), role(rs),
                        rs.getBoolean("classified")))
                .optional();
    }

    /** Data without a role is checked as strictly as reference data. */
    List<QaTypes.CheckRule> rules(QaTypes.GeometryKind kind, QaTypes.Role role) {
        return jdbc.sql("""
                SELECT code, allowed_percent FROM check_rule
                WHERE geometry_kind = :kind AND role = :role ORDER BY allowed_percent, code
                """)
                .param("kind", kind.name())
                .param("role", (role == null ? QaTypes.Role.REFERENCE : role).name())
                .query((rs, row) -> new QaTypes.CheckRule(rs.getString(1), rs.getInt(2))).list();
    }

    List<QaTypes.Dataset> datasets() {
        record Row(QaTypes.Dataset dataset, String layerCode, String layerName, QaTypes.GeometryKind kind,
                   OffsetDateTime lastReceivedAt) {}
        OffsetDateTime now = OffsetDateTime.now();
        List<Row> rows = jdbc.sql("""
                SELECT d.code, d.name, d.change_mode, d.cadence, d.role, %s AS classified,
                       t.name AS topic_name, parent.name AS parent_topic_name,
                       l.code AS layer_code, l.name AS layer_name, l.geometry_kind,
                       (SELECT max(r.finished_at) FROM dataset_receipt r
                        WHERE r.layer_code = l.code AND r.status IN ('STORED', 'UNCHANGED')) AS last_received_at
                FROM dataset d
                JOIN layer l ON l.dataset_code = d.code
                LEFT JOIN dataset_topic t ON t.code = d.topic_code
                LEFT JOIN dataset_topic parent ON parent.code = t.parent_code
                ORDER BY parent.name, t.name, d.name, l.name
                """.formatted(CLASSIFIED)).query((rs, row) -> {
                    String topic = rs.getString("topic_name");
                    QaTypes.Dataset dataset = new QaTypes.Dataset(rs.getString("code"), rs.getString("name"),
                            topic == null ? null : new QaTypes.Topic(topic, rs.getString("parent_topic_name")),
                            rs.getString("change_mode"), rs.getString("cadence"), role(rs),
                            rs.getBoolean("classified"), new ArrayList<>());
                    return new Row(dataset, rs.getString("layer_code"), rs.getString("layer_name"),
                            QaTypes.GeometryKind.valueOf(rs.getString("geometry_kind")),
                            rs.getObject("last_received_at", OffsetDateTime.class));
                }).list();

        Map<String, QaTypes.Dataset> byCode = new LinkedHashMap<>();
        for (Row row : rows) {
            QaTypes.Dataset dataset = byCode.computeIfAbsent(row.dataset().code(), code -> row.dataset());
            dataset.layers().add(new QaTypes.LayerSummary(row.layerCode(), row.layerName(), row.kind(),
                    rules(row.kind(), dataset.role()), row.lastReceivedAt(),
                    CollectSchedule.freshness(dataset.cadence(), row.lastReceivedAt(), now),
                    collect.covers(row.layerCode())));
        }
        return List.copyOf(byCode.values());
    }

    private static QaTypes.Role role(ResultSet rs) throws SQLException {
        String role = rs.getString("role");
        return role == null ? null : QaTypes.Role.valueOf(role);
    }
}
