package io.github.duduri97.qa;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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

    LayerService(LayerRepository repository, GeoJsonValidator validator, GatewaySyncService gatewaySync) {
        this.repository = repository;
        this.validator = validator;
        this.gatewaySync = gatewaySync;
    }

    List<QaTypes.Version> versions(String layer) {
        requireLayer(layer);
        return repository.versions(layer);
    }

    QaTypes.VersionDetails details(String layer, UUID id) {
        requireLayer(layer);
        QaTypes.Version version = getVersion(layer, id);
        return new QaTypes.VersionDetails(id, version.status(), version.createdAt(), version.featureCount(),
                repository.snapshot(id), repository.issues(id));
    }

    QaTypes.RepairPreview repairPreview(String layer, UUID id) {
        requireLayer(layer);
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

    List<QaTypes.SyncStatus> syncStatuses(String layer) {
        requireLayer(layer);
        return gatewaySync.listSyncStatuses(layer);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    QaTypes.SyncStatus retryGatewaySync(String layer) {
        QaTypes.Active current = active(layer);
        return gatewaySync.retryLatest(layer, current.revision(), current.versionId());
    }

    @Transactional
    QaTypes.VersionDetails upload(String layer, InputStream input) {
        requireLayer(layer);
        QaTypes.Validation validation = validator.read(input);
        UUID id = UUID.randomUUID();
        QaTypes.Status status = validation.issues().isEmpty() ? QaTypes.Status.PASSED : QaTypes.Status.FAILED;
        repository.insertVersion(layer, id, status, validation);
        return details(layer, id);
    }

    @Transactional
    QaTypes.VersionDetails promoteRepaired(String layer, UUID sourceVersionId) {
        requireLayer(layer);
        QaTypes.RepairPreview preview = repairPreview(layer, sourceVersionId);
        if (preview.repairedCount() <= 0) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "ST_MakeValid로 자동 보정할 자기교차 도형이 없습니다.");
        }
        byte[] repairedBytes = preview.repairedGeojson().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        QaTypes.Validation validation = validator.read(new java.io.ByteArrayInputStream(repairedBytes));
        UUID promotedId = UUID.randomUUID();
        QaTypes.Status status = validation.issues().isEmpty() ? QaTypes.Status.PASSED : QaTypes.Status.FAILED;
        repository.insertVersion(layer, promotedId, status, validation);
        return details(layer, promotedId);
    }

    @Transactional
    QaTypes.Active publish(String layer, QaTypes.PublicationRequest request) {
        requireLayer(layer);
        if (request.versionId() == null || request.expectedRevision() == null
                || request.expectedRevision() < 0 || request.action() == null) {
            throw QaException.badRequest("대상 버전, 현재 리비전, 작업 유형이 필요합니다.");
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

        UUID committedTarget = target.versionId();
        registerAfterCommitSync(layer, nextRevision, committedTarget);
        return repository.active(layer);
    }

    @Transactional(rollbackFor = IOException.class)
    void seed() throws IOException {
        if (repository.active(QaTypes.DEMO_LAYER).versionId() != null) {
            return;
        }
        try (InputStream sample = new ClassPathResource("samples/valid-v1.geojson").getInputStream()) {
            QaTypes.Validation validation = validator.read(sample);
            if (!validation.issues().isEmpty()) {
                throw new IllegalStateException("Initial sample has validation errors");
            }
            repository.insertVersion(QaTypes.DEMO_LAYER, QaTypes.INITIAL_VERSION, QaTypes.Status.PASSED, validation);
            if (repository.advance(QaTypes.DEMO_LAYER, QaTypes.INITIAL_VERSION, 0)) {
                repository.recordPublication(QaTypes.DEMO_LAYER, 1, QaTypes.Action.PUBLISH, null, QaTypes.INITIAL_VERSION);
                registerAfterCommitSync(QaTypes.DEMO_LAYER, 1L, QaTypes.INITIAL_VERSION);
            }
        }
    }

    private void registerAfterCommitSync(String layer, long revision, UUID versionId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    gatewaySync.syncAfterCommit(layer, revision, versionId);
                }
            });
        } else {
            gatewaySync.syncAfterCommit(layer, revision, versionId);
        }
    }

    private QaTypes.Version getVersion(String layer, UUID id) {
        return repository.version(layer, id).orElseThrow(() -> QaException.notFound("버전을 찾을 수 없습니다."));
    }

    private static void requireLayer(String layer) {
        if (!QaTypes.DEMO_LAYER.equals(layer)) {
            throw QaException.notFound("레이어를 찾을 수 없습니다.");
        }
    }

    private static QaException conflict() {
        return new QaException(HttpStatus.CONFLICT, "다른 요청이 활성 버전을 변경했습니다. 새 상태를 확인하세요.");
    }
}
