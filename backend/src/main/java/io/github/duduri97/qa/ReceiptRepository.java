package io.github.duduri97.qa;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Every statement here is short and stands alone, so a collecting run holds no connection between them. */
@Repository
class ReceiptRepository {
    private static final String COLUMNS = """
            id, source, status, started_at, finished_at, row_count, duplicate_rows, retries, failure, message, version_id
            """;

    private final JdbcClient jdbc;

    ReceiptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<QaTypes.Receipt> latest(String layer) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM dataset_receipt WHERE layer_code = :layer ORDER BY started_at DESC, id LIMIT 20")
                .param("layer", layer).query(ReceiptRepository::receipt).list();
    }

    List<QaTypes.Receipt> collectedSince(String layer, OffsetDateTime since) {
        return jdbc.sql("SELECT " + COLUMNS + """
                 FROM dataset_receipt
                WHERE layer_code = :layer AND source = 'COLLECT' AND started_at >= :since ORDER BY started_at DESC, id
                """).param("layer", layer).param("since", since).query(ReceiptRepository::receipt).list();
    }

    QaTypes.Receipt find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM dataset_receipt WHERE id = :id")
                .param("id", id).query(ReceiptRepository::receipt).single();
    }

    /** Call in the transaction that stores the version. */
    void recordUpload(String layer, UUID versionId) {
        jdbc.sql("""
                INSERT INTO dataset_receipt (id, layer_code, source, status, started_at, finished_at, row_count, version_id)
                SELECT :id, layer_code, 'UPLOAD', 'STORED', now(), now(), feature_count, id
                FROM layer_version WHERE layer_code = :layer AND id = :versionId
                """).param("id", UUID.randomUUID()).param("layer", layer).param("versionId", versionId).update();
    }

    /**
     * Starts a run unless one is already going, here or on another server.
     * @param unlessCollectedSince also gives up when a run succeeded after this time; null to start anyway
     */
    Optional<UUID> claim(String layer, OffsetDateTime unlessCollectedSince) {
        UUID id = UUID.randomUUID();
        int started = jdbc.sql("""
                INSERT INTO dataset_receipt (id, layer_code, source, status)
                SELECT :id, :layer, 'COLLECT', 'RUNNING'
                WHERE CAST(:since AS timestamptz) IS NULL OR NOT EXISTS (
                    SELECT 1 FROM dataset_receipt
                    WHERE layer_code = :layer AND source = 'COLLECT' AND status IN ('STORED', 'UNCHANGED')
                      AND started_at >= CAST(:since AS timestamptz))
                ON CONFLICT (layer_code) WHERE status = 'RUNNING' DO NOTHING
                """).param("id", id).param("layer", layer)
                .param("since", unlessCollectedSince, java.sql.Types.TIMESTAMP_WITH_TIMEZONE).update();
        return started == 1 ? Optional.of(id) : Optional.empty();
    }

    /** Null when the newest version was uploaded by a person. */
    String newestContentHash(String layer) {
        return jdbc.sql("""
                SELECT content_hash FROM dataset_receipt
                WHERE layer_code = :layer AND version_id IS NOT NULL ORDER BY finished_at DESC, id LIMIT 1
                """).param("layer", layer).query((rs, row) -> Optional.ofNullable(rs.getString(1)))
                .optional().flatMap(hash -> hash).orElse(null);
    }

    /** @return false when the run was already closed as abandoned, so its data must not be stored */
    boolean finish(UUID id, QaTypes.ReceiptStatus status, EquipmentApiClient.Result result, UUID versionId) {
        return jdbc.sql("""
                UPDATE dataset_receipt
                SET status = :status, finished_at = clock_timestamp(), row_count = :rows, duplicate_rows = :duplicates,
                    retries = :retries, content_hash = :hash, version_id = :versionId
                WHERE id = :id AND status = 'RUNNING'
                """).param("id", id).param("status", status.name()).param("rows", result.rowCount())
                .param("duplicates", result.duplicateRows()).param("retries", result.retries())
                .param("hash", result.contentHash()).param("versionId", versionId, java.sql.Types.OTHER).update() == 1;
    }

    void fail(UUID id, QaTypes.Failure failure, String message, int retries) {
        jdbc.sql("""
                UPDATE dataset_receipt
                SET status = 'FAILED', finished_at = clock_timestamp(), failure = :failure, message = :message, retries = :retries
                WHERE id = :id AND status = 'RUNNING'
                """).param("id", id).param("failure", failure.name()).param("message", message)
                .param("retries", retries).update();
    }

    /** A run whose server died cannot close itself. */
    void closeAbandoned(Duration after) {
        jdbc.sql("""
                UPDATE dataset_receipt
                SET status = 'FAILED', finished_at = clock_timestamp(), failure = 'INTERRUPTED',
                    message = '서버가 꺼져 중간에 멈췄습니다.'
                WHERE status = 'RUNNING' AND started_at < now() - :seconds * interval '1 second'
                """).param("seconds", after.toSeconds()).update();
    }

    private static QaTypes.Receipt receipt(ResultSet rs, int row) throws SQLException {
        String failure = rs.getString("failure");
        return new QaTypes.Receipt(rs.getObject("id", UUID.class), QaTypes.ReceiptSource.valueOf(rs.getString("source")),
                QaTypes.ReceiptStatus.valueOf(rs.getString("status")), rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class), rs.getObject("row_count", Integer.class),
                rs.getInt("duplicate_rows"), rs.getInt("retries"),
                failure == null ? null : QaTypes.Failure.valueOf(failure), rs.getString("message"),
                rs.getObject("version_id", UUID.class));
    }
}
