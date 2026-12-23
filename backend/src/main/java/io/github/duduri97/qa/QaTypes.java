package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

final class QaTypes {
    static final String DEMO_LAYER = "equipment-safety-zones";
    static final UUID INITIAL_VERSION = UUID.fromString("00000000-0000-4000-8000-000000000001");

    enum Status { PASSED, FAILED }
    enum Action { PUBLISH, ROLLBACK }
    enum SyncState { PENDING, SYNCED, SKIPPED_STANDALONE, COMPENSATED_PENDING_RETRY, SUPERSEDED }

    record Issue(int featureIndex, String featureId, String code, String message, List<Double> location) {}
    record Validation(int featureCount, JsonNode geojson, List<Issue> issues) {}
    record Version(UUID versionId, Status status, OffsetDateTime createdAt, int featureCount) {}
    record VersionDetails(UUID versionId, Status status, OffsetDateTime createdAt, int featureCount,
                          JsonNode geojson, List<Issue> issues) {}
    record Active(UUID versionId, long revision, JsonNode geojson) {}
    record Publication(Action action, UUID previousVersionId, UUID versionId, long revision, OffsetDateTime createdAt) {}
    record PublicationRequest(UUID versionId, Long expectedRevision, Action action) {}

    record FeatureRepairMetric(
            int featureIndex,
            String featureId,
            boolean wasValid,
            boolean nowValid,
            double area5186Sqm,
            double area3857Sqm
    ) {}

    record RepairPreview(
            UUID sourceVersionId,
            int repairedCount,
            double totalArea5186Sqm,
            double totalArea3857Sqm,
            double webMercatorDistortionPercent,
            JsonNode repairedGeojson,
            List<FeatureRepairMetric> features
    ) {}

    record SyncStatus(
            String layerCode,
            long revision,
            UUID versionId,
            SyncState status,
            int attempts,
            String lastError,
            OffsetDateTime updatedAt
    ) {}

    record VersionDelta(
            UUID baseVersionId,
            UUID targetVersionId,
            int baseIssueCount,
            int targetIssueCount,
            int resolvedCount,
            int newIssueCount,
            int persistentCount,
            int featureCountDelta,
            List<Issue> resolvedIssues,
            List<Issue> newIssues
    ) {}
}
