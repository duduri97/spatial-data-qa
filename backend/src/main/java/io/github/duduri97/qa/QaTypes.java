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

    record Issue(int featureIndex, String featureId, String code, String message, List<Double> location) {}
    record Validation(int featureCount, JsonNode geojson, List<Issue> issues) {}
    record Version(UUID versionId, Status status, OffsetDateTime createdAt, int featureCount) {}
    record VersionDetails(UUID versionId, Status status, OffsetDateTime createdAt, int featureCount,
                          JsonNode geojson, List<Issue> issues) {}
    record Active(UUID versionId, long revision, JsonNode geojson) {}
    record Publication(Action action, UUID previousVersionId, UUID versionId, long revision, OffsetDateTime createdAt) {}
    record PublicationRequest(UUID versionId, Long expectedRevision, Action action) {}
}
