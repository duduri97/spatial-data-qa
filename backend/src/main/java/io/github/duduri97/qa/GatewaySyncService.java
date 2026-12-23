package io.github.duduri97.qa;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Tells the gateway to drop its cached layer after a publication.
 * The notice is saved in the same transaction as the publication, so it cannot be lost. It is sent later, outside any
 * transaction: Spring keeps the JDBC connection until after afterCommit callbacks, so sending there would hold it.
 */
@Service
class GatewaySyncService {

    private static final String COLUMNS = "layer_code, revision, version_id, status, attempts, last_error, updated_at";

    /** The gateway only knows this layer. Notices about the others are recorded but not sent. */
    private static final Set<String> GATEWAY_LAYERS = Set.of(QaTypes.DEMO_LAYER);

    private final JdbcClient jdbc;
    private final HttpClient httpClient;
    private volatile String gatewayBaseUrl;

    GatewaySyncService(JdbcClient jdbc, @Value("${qa.gateway.base-url:}") String configuredBaseUrl) {
        this.jdbc = jdbc;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        setGatewayBaseUrl(configuredBaseUrl);
    }

    final void setGatewayBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            this.gatewayBaseUrl = "";
            return;
        }
        String trimmed = rawUrl.trim().replaceAll("/+$", "");
        URI parsed = URI.create(trimmed);
        if ((!"http".equalsIgnoreCase(parsed.getScheme()) && !"https".equalsIgnoreCase(parsed.getScheme()))
                || parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new IllegalArgumentException("Gateway base URL must use http or https with a valid host");
        }
        this.gatewayBaseUrl = trimmed;
    }

    /** Call inside the publishing transaction. */
    void enqueue(String layer, long revision, UUID versionId) {
        QaTypes.SyncState state = gatewayBaseUrl.isEmpty() || !GATEWAY_LAYERS.contains(layer)
                ? QaTypes.SyncState.SKIPPED_STANDALONE : QaTypes.SyncState.PENDING;
        jdbc.sql("""
                INSERT INTO gateway_sync_outbox (layer_code, revision, version_id, status)
                VALUES (:layer, :revision, :versionId, :status)
                """)
                .param("layer", layer).param("revision", revision)
                .param("versionId", versionId).param("status", state.name())
                .update();
    }

    /** Sends the newest unsent notice of each layer. Waits 5 seconds longer after each failure, up to 5 minutes. */
    @Scheduled(fixedDelay = 1_000)
    void sendWaiting() {
        if (gatewayBaseUrl.isEmpty()) {
            return;
        }
        List<QaTypes.SyncStatus> waiting = jdbc.sql("""
                SELECT %s FROM (
                    SELECT DISTINCT ON (layer_code) * FROM gateway_sync_outbox ORDER BY layer_code, revision DESC
                ) newest
                WHERE status IN ('PENDING', 'COMPENSATED_PENDING_RETRY')
                  AND updated_at <= now() - LEAST(attempts * 5, 300) * interval '1 second'
                """.formatted(COLUMNS)).query(GatewaySyncService::status).list();
        for (QaTypes.SyncStatus notice : waiting) {
            send(notice.layerCode(), notice.revision(), notice.versionId());
        }
    }

    /** Do not call inside a transaction: this waits for the gateway for up to 3 seconds. */
    QaTypes.SyncStatus send(String layer, long revision, UUID versionId) {
        String base = this.gatewayBaseUrl;
        if (base.isEmpty() || !GATEWAY_LAYERS.contains(layer)) {
            return record(layer, revision, versionId, QaTypes.SyncState.SKIPPED_STANDALONE, null);
        }
        String error = post(base, layer, revision, versionId);
        if (error != null) {
            return record(layer, revision, versionId, QaTypes.SyncState.COMPENSATED_PENDING_RETRY, error);
        }
        QaTypes.SyncStatus sent = record(layer, revision, versionId, QaTypes.SyncState.SYNCED, null);
        jdbc.sql("""
                UPDATE gateway_sync_outbox SET status = 'SUPERSEDED', updated_at = now()
                WHERE layer_code = :layer AND revision < :revision
                  AND status IN ('PENDING', 'COMPENSATED_PENDING_RETRY')
                """).param("layer", layer).param("revision", revision).update();
        return sent;
    }

    List<QaTypes.SyncStatus> listSyncStatuses(String layer) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM gateway_sync_outbox WHERE layer_code = :layer ORDER BY revision DESC")
                .param("layer", layer).query(GatewaySyncService::status).list();
    }

    /** Returns null when the gateway accepted the notice, otherwise the reason it did not. */
    private String post(String base, String layer, long revision, UUID versionId) {
        String payload = "{\"layer\":\"" + layer + "\",\"revision\":" + revision
                + ",\"versionId\":\"" + versionId + "\"}";
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/api/v1/layers/"
                            + URLEncoder.encode(layer, StandardCharsets.UTF_8) + "/invalidate"))
                    .timeout(Duration.ofSeconds(2))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            int code = httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return code >= 200 && code < 300 ? null : "Gateway HTTP " + code;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "Interrupted";
        } catch (Exception ex) {
            String error = ex.getClass().getSimpleName() + ": " + (ex.getMessage() == null ? "io-error" : ex.getMessage());
            return error.length() > 180 ? error.substring(0, 180) : error;
        }
    }

    private QaTypes.SyncStatus record(
            String layer, long revision, UUID versionId, QaTypes.SyncState state, String lastError) {
        return jdbc.sql("""
                INSERT INTO gateway_sync_outbox (layer_code, revision, version_id, status, attempts, last_error)
                VALUES (:layer, :revision, :versionId, :status, 1, :lastError)
                ON CONFLICT (layer_code, revision) DO UPDATE
                SET status = EXCLUDED.status,
                    attempts = gateway_sync_outbox.attempts + 1,
                    last_error = EXCLUDED.last_error,
                    updated_at = now()
                RETURNING %s
                """.formatted(COLUMNS))
                .param("layer", layer).param("revision", revision).param("versionId", versionId)
                .param("status", state.name()).param("lastError", lastError)
                .query(GatewaySyncService::status).single();
    }

    private static QaTypes.SyncStatus status(ResultSet rs, int row) throws SQLException {
        return new QaTypes.SyncStatus(rs.getString("layer_code"), rs.getLong("revision"),
                rs.getObject("version_id", UUID.class), QaTypes.SyncState.valueOf(rs.getString("status")),
                rs.getInt("attempts"), rs.getString("last_error"), rs.getObject("updated_at", OffsetDateTime.class));
    }
}
