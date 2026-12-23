package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

final class QaTypes {
    static final String DEMO_LAYER = "equipment-safety-zones";

    enum Status { PASSED, FAILED }
    enum Severity { BLOCK, WARN }
    enum GeometryKind {
        POINT("점"), LINE("선"), POLYGON("면");

        final String label;

        GeometryKind(String label) {
            this.label = label;
        }

        /** Returns null for types that no layer accepts, such as GeometryCollection. */
        static GeometryKind of(String geoJsonType) {
            return switch (geoJsonType) {
                case "Point", "MultiPoint" -> POINT;
                case "LineString", "MultiLineString" -> LINE;
                case "Polygon", "MultiPolygon" -> POLYGON;
                default -> null;
            };
        }
    }
    enum Role { REFERENCE, SUPPORTING, DERIVED }
    enum Action { PUBLISH, ROLLBACK }
    enum ReceiptSource { UPLOAD, COLLECT }
    /** UNCHANGED: everything arrived, but it is the same as the version we already have. */
    enum ReceiptStatus { RUNNING, STORED, UNCHANGED, FAILED }
    /** TEMPORARY and BAD_DATA are tried again the same day. DAILY_LIMIT waits for the next day, NEEDS_FIX for a person. */
    enum Failure { TEMPORARY, BAD_DATA, INTERRUPTED, DAILY_LIMIT, NEEDS_FIX }
    enum Freshness { ON_TIME, LATE, NEVER, NOT_TRACKED }
    enum SyncState { PENDING, SYNCED, SKIPPED_STANDALONE, COMPENSATED_PENDING_RETRY, SUPERSEDED }

    record Issue(int featureIndex, String featureId, String code, String message, List<Double> location,
                 Severity severity) {
        Issue(int featureIndex, String featureId, String code, String message, List<Double> location) {
            this(featureIndex, featureId, code, message, location, Severity.BLOCK);
        }

        Issue withSeverity(Severity next) {
            return new Issue(featureIndex, featureId, code, message, location, next);
        }
    }
    record Validation(int featureCount, JsonNode geojson, List<Issue> issues) {
        Status status() {
            return issues.stream().anyMatch(issue -> issue.severity() == Severity.BLOCK) ? Status.FAILED : Status.PASSED;
        }
    }
    record Version(UUID versionId, Status status, OffsetDateTime createdAt, int featureCount, int warningCount) {}
    record VersionDetails(UUID versionId, Status status, OffsetDateTime createdAt, int featureCount, int warningCount,
                          JsonNode geojson, List<Issue> issues) {}

    /** role is null while the dataset is not classified. */
    record Layer(String code, GeometryKind geometryKind, Role role, boolean classified) {}
    record CheckRule(String code, int allowedPercent) {}
    /** collectable: this server knows where to collect the layer from. */
    record LayerSummary(String code, String name, GeometryKind geometryKind, List<CheckRule> rules,
                        OffsetDateTime lastReceivedAt, Freshness freshness, boolean collectable) {}
    record Receipt(UUID id, ReceiptSource source, ReceiptStatus status, OffsetDateTime startedAt,
                   OffsetDateTime finishedAt, Integer rowCount, int duplicateRows, int retries,
                   Failure failure, String message, UUID versionId) {}
    record Topic(String name, String parentName) {}
    record Dataset(String code, String name, Topic topic, String changeMode, String cadence, Role role,
                   boolean classified, List<LayerSummary> layers) {}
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
