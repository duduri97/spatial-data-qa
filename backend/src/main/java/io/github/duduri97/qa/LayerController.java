package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/layers/{layer}")
class LayerController {
    private final LayerService service;
    private final GatewaySyncService gatewaySync;
    private final CollectorService collector;
    private final ObjectMapper mapper;

    LayerController(LayerService service, GatewaySyncService gatewaySync, CollectorService collector, ObjectMapper mapper) {
        this.service = service;
        this.gatewaySync = gatewaySync;
        this.collector = collector;
        this.mapper = mapper;
    }

    @GetMapping("/versions")
    List<QaTypes.Version> versions(@PathVariable String layer) {
        return service.versions(layer);
    }

    @GetMapping("/versions/{versionId}")
    QaTypes.VersionDetails details(@PathVariable String layer, @PathVariable UUID versionId) {
        return service.details(layer, versionId);
    }

    @GetMapping("/versions/{versionId}/repair-preview")
    QaTypes.RepairPreview repairPreview(@PathVariable String layer, @PathVariable UUID versionId) {
        return service.repairPreview(layer, versionId);
    }

    @PostMapping("/versions/{versionId}/promote-repaired")
    @ResponseStatus(HttpStatus.CREATED)
    QaTypes.VersionDetails promoteRepaired(
            @PathVariable String layer,
            @PathVariable UUID versionId,
            @RequestHeader(name = "X-QA-Client", required = false) String client) {
        requireDashboard(client);
        return service.promoteRepaired(layer, versionId);
    }

    @GetMapping("/versions/{versionId}/delta")
    QaTypes.VersionDelta versionDelta(
            @PathVariable String layer,
            @PathVariable UUID versionId,
            @RequestParam(name = "baseVersionId", required = false) UUID baseVersionId) {
        return service.versionDelta(layer, versionId, baseVersionId);
    }

    @GetMapping("/versions/{versionId}/export")
    ResponseEntity<StreamingResponseBody> exportVersion(
            @PathVariable String layer,
            @PathVariable UUID versionId,
            @RequestParam(name = "format", defaultValue = "geojson") String format) {
        QaTypes.VersionDetails detail = service.details(layer, versionId);
        boolean ndjson = "ndjson".equalsIgnoreCase(format);
        String safeLayer = layer.replaceAll("[^a-zA-Z0-9_-]", "_");
        String ext = ndjson ? "ndjson" : "geojson";
        String filename = safeLayer + "-" + versionId.toString().substring(0, 8) + "." + ext;
        JsonNode features = detail.geojson() != null ? detail.geojson().path("features") : mapper.createArrayNode();
        int count = features.isArray() ? features.size() : 0;

        StreamingResponseBody body = outputStream -> {
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8))) {
                if (ndjson) {
                    if (features.isArray()) {
                        for (JsonNode feat : features) {
                            writer.write(mapper.writeValueAsString(feat));
                            writer.newLine();
                        }
                    }
                } else {
                    writer.write(mapper.writeValueAsString(detail.geojson()));
                }
                writer.flush();
            }
        };

        MediaType mediaType = ndjson
                ? MediaType.parseMediaType("application/x-ndjson;charset=UTF-8")
                : MediaType.parseMediaType("application/geo+json;charset=UTF-8");

        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Export-Format", ndjson ? "NDJSON" : "GEOJSON")
                .header("X-Feature-Count", String.valueOf(count))
                .body(body);
    }

    @PostMapping(path = "/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    QaTypes.VersionDetails upload(@PathVariable String layer, @RequestPart("file") MultipartFile file,
                                  @RequestHeader(name = "X-QA-Client", required = false) String client) throws IOException {
        requireDashboard(client);
        try (InputStream input = file.getInputStream()) {
            return service.upload(layer, input);
        }
    }

    @GetMapping("/active")
    ResponseEntity<QaTypes.Active> active(@PathVariable String layer) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.active(layer));
    }

    @GetMapping("/publications")
    List<QaTypes.Publication> publications(@PathVariable String layer) {
        return service.publications(layer);
    }

    @PostMapping("/publications")
    QaTypes.Active publish(@PathVariable String layer, @RequestBody QaTypes.PublicationRequest request,
                           @RequestHeader(name = "X-QA-Client", required = false) String client) {
        requireDashboard(client);
        return service.publish(layer, request);
    }

    @GetMapping("/receipts")
    List<QaTypes.Receipt> receipts(@PathVariable String layer) {
        return service.receipts(layer);
    }

    @PostMapping("/collections")
    @ResponseStatus(HttpStatus.ACCEPTED)
    QaTypes.Receipt collect(@PathVariable String layer,
                            @RequestHeader(name = "X-QA-Client", required = false) String client) {
        requireDashboard(client);
        return collector.start(layer);
    }

    @GetMapping("/sync-status")
    List<QaTypes.SyncStatus> syncStatus(@PathVariable String layer) {
        return service.syncStatuses(layer);
    }

    @PostMapping("/sync-retry")
    QaTypes.SyncStatus retryGatewaySync(@PathVariable String layer,
                                        @RequestHeader(name = "X-QA-Client", required = false) String client) {
        requireDashboard(client);
        // Called from here, not from LayerService, so that no transaction is open while the gateway answers.
        QaTypes.Active current = service.active(layer);
        return gatewaySync.send(layer, current.revision(), current.versionId());
    }

    private static void requireDashboard(String client) {
        if (!"dashboard".equals(client)) {
            throw new QaException(HttpStatus.FORBIDDEN, "대시보드 요청 헤더가 필요합니다.");
        }
    }
}

@RestControllerAdvice
class QaErrors {
    @ExceptionHandler(QaException.class)
    ResponseEntity<Map<String, String>> rejected(QaException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of("message", ex.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String, String>> uploadLimit() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("message", "파일 크기는 2 MiB까지 허용됩니다."));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestPartException.class, MissingServletRequestParameterException.class})
    ResponseEntity<Map<String, String>> invalidRequest() {
        return ResponseEntity.badRequest().body(Map.of("message", "요청 형식이 올바르지 않습니다."));
    }
}
