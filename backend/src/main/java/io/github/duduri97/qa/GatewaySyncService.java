package io.github.duduri97.qa;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Outbox-backed downstream gateway cache invalidator & compensation service.
 * Executes outbound HTTP calls strictly AFTER DB commit (never holding JDBC connections during network I/O)
 * and persists compensation state in REQUIRES_NEW transactions so transient gateway outages can be retried safely.
 */
@Service
class GatewaySyncService {

    private final JdbcClient jdbc;
    private final TransactionTemplate requiresNewTx;
    private final HttpClient httpClient;
    private volatile String gatewayBaseUrl;

    GatewaySyncService(
            JdbcClient jdbc,
            PlatformTransactionManager txManager,
            @Value("${qa.gateway.base-url:}") String configuredBaseUrl) {
        this.jdbc = jdbc;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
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

    QaTypes.SyncStatus syncAfterCommit(String layer, long revision, UUID versionId) {
        String base = this.gatewayBaseUrl;
        if (base.isEmpty()) {
            return upsertOutbox(layer, revision, versionId, QaTypes.SyncState.SKIPPED_STANDALONE, null);
        }

        try {
            String safeLayerPath = java.net.URLEncoder.encode(layer, StandardCharsets.UTF_8);
            String payload = "{\"layer\":\"" + layer + "\",\"revision\":" + revision
                    + ",\"versionId\":\"" + versionId + "\"}";
            HttpRequest req = HttpRequest.newBuilder(
                            URI.create(base + "/api/v1/layers/" + safeLayerPath + "/invalidate"))
                    .timeout(Duration.ofSeconds(2))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return upsertOutbox(layer, revision, versionId, QaTypes.SyncState.SYNCED, null);
            }
            return upsertOutbox(
                    layer,
                    revision,
                    versionId,
                    QaTypes.SyncState.COMPENSATED_PENDING_RETRY,
                    "Gateway HTTP " + resp.statusCode()
            );
        } catch (Exception ex) {
            String err = ex.getClass().getSimpleName() + ": " + (ex.getMessage() == null ? "io-error" : ex.getMessage());
            if (err.length() > 180) {
                err = err.substring(0, 180);
            }
            return upsertOutbox(layer, revision, versionId, QaTypes.SyncState.COMPENSATED_PENDING_RETRY, err);
        }
    }

    List<QaTypes.SyncStatus> listSyncStatuses(String layer) {
        return jdbc.sql("""
                SELECT layer_code, revision, version_id, status, attempts, last_error, updated_at
                FROM gateway_sync_outbox
                WHERE layer_code = :layer
                ORDER BY revision DESC
                """)
                .param("layer", layer)
                .query((rs, row) -> new QaTypes.SyncStatus(
                        rs.getString("layer_code"),
                        rs.getLong("revision"),
                        rs.getObject("version_id", UUID.class),
                        QaTypes.SyncState.valueOf(rs.getString("status")),
                        rs.getInt("attempts"),
                        rs.getString("last_error"),
                        rs.getObject("updated_at", OffsetDateTime.class)
                ))
                .list();
    }

    QaTypes.SyncStatus retryLatest(String layer, long activeRevision, UUID activeVersionId) {
        return syncAfterCommit(layer, activeRevision, activeVersionId);
    }

    private QaTypes.SyncStatus upsertOutbox(
            String layer,
            long revision,
            UUID versionId,
            QaTypes.SyncState state,
            String lastError) {
        return requiresNewTx.execute(tx -> jdbc.sql("""
                INSERT INTO gateway_sync_outbox (layer_code, revision, version_id, status, attempts, last_error, updated_at)
                VALUES (:layer, :revision, :versionId, :status, 1, :lastError, now())
                ON CONFLICT (layer_code, revision) DO UPDATE
                SET status = EXCLUDED.status,
                    attempts = gateway_sync_outbox.attempts + 1,
                    last_error = EXCLUDED.last_error,
                    updated_at = now()
                RETURNING layer_code, revision, version_id, status, attempts, last_error, updated_at
                """)
                .param("layer", layer)
                .param("revision", revision)
                .param("versionId", versionId)
                .param("status", state.name())
                .param("lastError", lastError)
                .query((rs, row) -> new QaTypes.SyncStatus(
                        rs.getString("layer_code"),
                        rs.getLong("revision"),
                        rs.getObject("version_id", UUID.class),
                        QaTypes.SyncState.valueOf(rs.getString("status")),
                        rs.getInt("attempts"),
                        rs.getString("last_error"),
                        rs.getObject("updated_at", OffsetDateTime.class)
                ))
                .single());
    }
}
