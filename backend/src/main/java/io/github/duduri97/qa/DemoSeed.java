package io.github.duduri97.qa;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.UUID;

@Component
class DemoSeed implements ApplicationRunner {
    private final LayerService service;

    DemoSeed(LayerService service) {
        this.service = service;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        service.seed(QaTypes.DEMO_LAYER, UUID.fromString("00000000-0000-4000-8000-000000000001"), "valid-v1");
        service.seed("equipment-points", UUID.fromString("00000000-0000-4000-8000-000000000002"), "equipment-v1");
        service.seed("underground-pipe-lines", UUID.fromString("00000000-0000-4000-8000-000000000003"), "pipes-v1");
    }
}
