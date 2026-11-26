package io.github.duduri97.qa;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
class LayerService {
    private final LayerRepository repository;
    private final GeoJsonValidator validator;

    LayerService(LayerRepository repository, GeoJsonValidator validator) {
        this.repository = repository;
        this.validator = validator;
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
        repository.recordPublication(layer, current.revision() + 1, request.action(),
                current.versionId(), target.versionId());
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
            }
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
