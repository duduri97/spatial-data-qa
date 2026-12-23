package io.github.duduri97.qa;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Collects a layer from its API and stores it as a new version. People publish it, as with an uploaded file.
 * Reading runs on its own thread: scheduled jobs share one, and a slow API would delay the gateway notices.
 */
@Service
class CollectorService {
    private static final Logger LOG = LoggerFactory.getLogger(CollectorService.class);

    private final CollectSettings settings;
    private final EquipmentApiClient api;
    private final ReceiptRepository receipts;
    private final LayerService layers;
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();

    CollectorService(CollectSettings settings, EquipmentApiClient api, ReceiptRepository receipts, LayerService layers) {
        this.settings = settings;
        this.api = api;
        this.receipts = receipts;
        this.layers = layers;
    }

    @Scheduled(initialDelayString = "${qa.collect.check-every:PT1M}", fixedDelayString = "${qa.collect.check-every:PT1M}")
    void collectIfDue() {
        if (!settings.covers(CollectSettings.LAYER)) {
            return;
        }
        receipts.closeAbandoned(settings.abandonedAfter());
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime dayStart = CollectSchedule.dayStart(now);
        if (CollectSchedule.due(now, receipts.collectedSince(CollectSettings.LAYER, dayStart))) {
            receipts.claim(CollectSettings.LAYER, dayStart).ifPresent(id -> runs.execute(() -> collect(id)));
        }
    }

    /** Returns at once. The receipt tells how the run ended. */
    QaTypes.Receipt start(String layer) {
        layers.requireLayer(layer);
        if (!settings.covers(layer)) {
            throw new QaException(HttpStatus.UNPROCESSABLE_ENTITY, "받아 올 주소가 설정되지 않은 데이터입니다.");
        }
        receipts.closeAbandoned(settings.abandonedAfter());
        UUID id = receipts.claim(layer, null)
                .orElseThrow(() -> new QaException(HttpStatus.CONFLICT, "이미 받는 중입니다."));
        QaTypes.Receipt started = receipts.find(id);
        runs.execute(() -> collect(id));
        return started;
    }

    void collect(UUID receiptId) {
        int retries = 0;
        try {
            EquipmentApiClient.Result result = api.readAll();
            retries = result.retries();
            layers.storeCollected(CollectSettings.LAYER, receiptId, result);
        } catch (CollectException ex) {
            receipts.fail(receiptId, ex.failure(), ex.getMessage(), ex.retries());
        } catch (QaException ex) {
            receipts.fail(receiptId, QaTypes.Failure.BAD_DATA, ex.getMessage(), retries);
        } catch (RuntimeException ex) {
            LOG.error("Could not store the collected data", ex);
            receipts.fail(receiptId, QaTypes.Failure.TEMPORARY, "받은 데이터를 저장하지 못했습니다.", retries);
        }
    }

    @PreDestroy
    void stop() throws InterruptedException {
        runs.shutdownNow();
        runs.awaitTermination(3, TimeUnit.SECONDS);
    }
}
