package io.github.duduri97.qa;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
class LayerService {
    private final LayerRepository repository;
    private final GeoJsonValidator validator;
    private final GatewaySyncService gatewaySync;
    private final DatasetRepository datasets;
    private final ReceiptRepository receipts;

    LayerService(LayerRepository repository, DatasetRepository datasets, GeoJsonValidator validator,
                 GatewaySyncService gatewaySync, ReceiptRepository receipts) {
        this.repository = repository;
        this.datasets = datasets;
        this.validator = validator;
        this.gatewaySync = gatewaySync;
        this.receipts = receipts;
    }

    List<QaTypes.Version> versions(String layer) {
        requireLayer(layer);
        return repository.versions(layer);
    }

    QaTypes.VersionDetails details(String layer, UUID id) {
        requireLayer(layer);
        QaTypes.Version version = getVersion(layer, id);
        return new QaTypes.VersionDetails(id, version.status(), version.createdAt(), version.featureCount(),
                version.warningCount(), repository.snapshot(id), repository.issues(id));
    }

    QaTypes.RepairPreview repairPreview(String layer, UUID id) {
        QaTypes.Layer target = requireLayer(layer);
        if (target.geometryKind() != QaTypes.GeometryKind.POLYGON) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "면 데이터만 자동으로 고칠 수 있습니다.");
        }
        getVersion(layer, id);
        return validator.previewTopologyRepair(id, repository.snapshot(id));
    }

    QaTypes.VersionDelta versionDelta(String layer, UUID targetVersionId, UUID requestedBaseVersionId) {
        requireLayer(layer);
        QaTypes.Version target = getVersion(layer, targetVersionId);
        UUID baseId = requestedBaseVersionId;
        if (baseId == null) {
            List<QaTypes.Version> all = repository.versions(layer);
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).versionId().equals(targetVersionId) && i + 1 < all.size()) {
                    baseId = all.get(i + 1).versionId();
                    break;
                }
            }
            if (baseId == null) {
                baseId = targetVersionId;
            }
        }
        QaTypes.Version base = baseId.equals(targetVersionId) ? target : getVersion(layer, baseId);
        List<QaTypes.Issue> targetIssues = repository.issues(targetVersionId);
        List<QaTypes.Issue> baseIssues = baseId.equals(targetVersionId) ? targetIssues : repository.issues(baseId);
        return computeIssueDelta(
                base.versionId(), base.featureCount(), baseIssues,
                target.versionId(), target.featureCount(), targetIssues
        );
    }

    static QaTypes.VersionDelta computeIssueDelta(
            UUID baseVersionId, int baseFeatureCount, List<QaTypes.Issue> baseIssues,
            UUID targetVersionId, int targetFeatureCount, List<QaTypes.Issue> targetIssues) {
        Map<String, Integer> remainingInTarget = new HashMap<>();
        for (QaTypes.Issue issue : targetIssues) {
            remainingInTarget.merge(issueSignature(issue), 1, Integer::sum);
        }
        Map<String, Integer> remainingInBase = new HashMap<>();
        for (QaTypes.Issue issue : baseIssues) {
            remainingInBase.merge(issueSignature(issue), 1, Integer::sum);
        }

        List<QaTypes.Issue> resolved = new ArrayList<>();
        int persistent = 0;
        for (QaTypes.Issue baseIssue : baseIssues) {
            String key = issueSignature(baseIssue);
            int count = remainingInTarget.getOrDefault(key, 0);
            if (count > 0) {
                remainingInTarget.put(key, count - 1);
                persistent++;
            } else {
                resolved.add(baseIssue);
            }
        }

        List<QaTypes.Issue> newlyIntroduced = new ArrayList<>();
        for (QaTypes.Issue targetIssue : targetIssues) {
            String key = issueSignature(targetIssue);
            int count = remainingInBase.getOrDefault(key, 0);
            if (count > 0) {
                remainingInBase.put(key, count - 1);
            } else {
                newlyIntroduced.add(targetIssue);
            }
        }

        return new QaTypes.VersionDelta(
                baseVersionId,
                targetVersionId,
                baseIssues.size(),
                targetIssues.size(),
                resolved.size(),
                newlyIntroduced.size(),
                persistent,
                targetFeatureCount - baseFeatureCount,
                resolved,
                newlyIntroduced
        );
    }

    private static String issueSignature(QaTypes.Issue issue) {
        String featureRef = (issue.featureId() != null && !issue.featureId().isBlank())
                ? "id:" + issue.featureId()
                : "idx:" + issue.featureIndex();
        return featureRef + "|" + issue.code();
    }

    QaTypes.Active active(String layer) {
        requireLayer(layer);
        QaTypes.Active current = repository.active(layer);
        if (current.versionId() == null) {
            throw QaException.notFound("배포된 버전이 없습니다.");
        }
        return current;
    }

    List<QaTypes.Publication> publications(String layer) {
        requireLayer(layer);
        return repository.publications(layer);
    }

    List<QaTypes.Receipt> receipts(String layer) {
        requireLayer(layer);
        return receipts.latest(layer);
    }

    List<QaTypes.SyncStatus> syncStatuses(String layer) {
        requireLayer(layer);
        return gatewaySync.listSyncStatuses(layer);
    }

    @Transactional
    QaTypes.VersionDetails upload(String layer, InputStream input) {
        UUID id = checkAndInsert(layer, input);
        receipts.recordUpload(layer, id);
        return details(layer, id);
    }

    /** Closes the run and stores its data together, or neither. */
    @Transactional
    void storeCollected(String layer, UUID receiptId, EquipmentApiClient.Result result) {
        boolean changed = !result.contentHash().equals(receipts.newestContentHash(layer));
        UUID id = changed ? checkAndInsert(layer, new java.io.ByteArrayInputStream(result.geojson())) : null;
        if (!receipts.finish(receiptId, changed ? QaTypes.ReceiptStatus.STORED : QaTypes.ReceiptStatus.UNCHANGED, result, id)) {
            throw new IllegalStateException("The run was closed before its data was stored");
        }
    }

    private UUID checkAndInsert(String layer, InputStream input) {
        QaTypes.Validation validation = validate(requireLayer(layer), input);
        UUID id = UUID.randomUUID();
        repository.insertVersion(layer, id, validation.status(), validation);
        return id;
    }

    @Transactional
    QaTypes.VersionDetails promoteRepaired(String layer, UUID sourceVersionId) {
        QaTypes.Layer target = requireLayer(layer);
        if (target.role() == QaTypes.Role.DERIVED) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "계산으로 만든 데이터는 직접 고치지 않습니다. 원본을 고친 뒤 다시 만드세요.");
        }
        QaTypes.RepairPreview preview = repairPreview(layer, sourceVersionId);
        if (preview.repairedCount() <= 0) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "ST_MakeValid로 자동 보정할 자기교차 도형이 없습니다.");
        }
        byte[] repairedBytes = preview.repairedGeojson().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        QaTypes.Validation validation = validate(target, new java.io.ByteArrayInputStream(repairedBytes));
        UUID promotedId = UUID.randomUUID();
        repository.insertVersion(layer, promotedId, validation.status(), validation);
        return details(layer, promotedId);
    }

    @Transactional
    QaTypes.Active publish(String layer, QaTypes.PublicationRequest request) {
        QaTypes.Layer published = requireLayer(layer);
        if (request.versionId() == null || request.expectedRevision() == null
                || request.expectedRevision() < 0 || request.action() == null) {
            throw QaException.badRequest("대상 버전, 현재 리비전, 작업 유형이 필요합니다.");
        }
        if (!published.classified()) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "분류가 정해지지 않은 데이터는 배포할 수 없습니다.");
        }
        QaTypes.Active current = repository.active(layer);
        if (current.revision() != request.expectedRevision()) {
            throw conflict();
        }
        QaTypes.Version target = getVersion(layer, request.versionId());
        if (target.status() != QaTypes.Status.PASSED) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "검증을 통과한 버전만 배포할 수 있습니다.");
        }
        if (request.action() == QaTypes.Action.ROLLBACK && !repository.wasPublished(layer, target.versionId())) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "이전에 배포한 버전만 복구할 수 있습니다.");
        }
        if (target.versionId().equals(current.versionId())) {
            return current;
        }
        if (!repository.advance(layer, target.versionId(), current.revision())) {
            throw conflict();
        }
        long nextRevision = current.revision() + 1;
        repository.recordPublication(layer, nextRevision, request.action(),
                current.versionId(), target.versionId());
        gatewaySync.enqueue(layer, nextRevision, target.versionId());
        return repository.active(layer);
    }

    @Transactional(rollbackFor = IOException.class)
    void seed(String layer, UUID versionId, String sample) throws IOException {
        if (repository.active(layer).versionId() != null) {
            return;
        }
        try (InputStream input = new ClassPathResource("samples/" + sample + ".geojson").getInputStream()) {
            QaTypes.Validation validation = validate(requireLayer(layer), input);
            if (validation.status() != QaTypes.Status.PASSED) {
                throw new IllegalStateException("Initial sample has validation errors: " + sample);
            }
            repository.insertVersion(layer, versionId, QaTypes.Status.PASSED, validation);
            if (repository.advance(layer, versionId, 0)) {
                receipts.recordUpload(layer, versionId);
                repository.recordPublication(layer, 1, QaTypes.Action.PUBLISH, null, versionId);
                gatewaySync.enqueue(layer, 1L, versionId);
            }
        }
    }

    private QaTypes.Validation validate(QaTypes.Layer layer, InputStream input) {
        CheckPolicy policy = new CheckPolicy(datasets.rules(layer.geometryKind(), layer.role()));
        return validator.read(input, layer.geometryKind(), policy);
    }

    private QaTypes.Version getVersion(String layer, UUID id) {
        return repository.version(layer, id).orElseThrow(() -> QaException.notFound("버전을 찾을 수 없습니다."));
    }

    QaTypes.Layer requireLayer(String layer) {
        return datasets.layer(layer).orElseThrow(() -> QaException.notFound("레이어를 찾을 수 없습니다."));
    }

    private static QaException conflict() {
        return new QaException(HttpStatus.CONFLICT, "다른 요청이 활성 버전을 변경했습니다. 새 상태를 확인하세요.");
    }
}
