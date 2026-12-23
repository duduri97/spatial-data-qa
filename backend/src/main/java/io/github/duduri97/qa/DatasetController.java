package io.github.duduri97.qa;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/datasets")
class DatasetController {
    private final DatasetRepository repository;

    DatasetController(DatasetRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    List<QaTypes.Dataset> datasets() {
        return repository.datasets();
    }
}
