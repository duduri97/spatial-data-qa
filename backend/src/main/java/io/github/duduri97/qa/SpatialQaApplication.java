package io.github.duduri97.qa;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SpatialQaApplication {
    public static void main(String[] args) {
        SpringApplication.run(SpatialQaApplication.class, args);
    }
}
