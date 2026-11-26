package io.github.duduri97.qa;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
class DemoSeed implements ApplicationRunner {
    private final LayerService service;

    DemoSeed(LayerService service) {
        this.service = service;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        service.seed();
    }
}
