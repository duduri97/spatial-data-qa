package io.github.duduri97.qa;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class CollectSettingsTest {
    @EnableConfigurationProperties(CollectSettings.class)
    static class OnlySettings {}

    /** Spring likes to print the value it could not use. */
    @ParameterizedTest
    @ValueSource(strings = {"http://api.example.test/no spaces?token=hidden-token", "ftp://api.example.test/?token=hidden-token",
            "//api.example.test/?token=hidden-token"})
    void aWrongAddressStopsTheStartWithoutShowingTheAddressOrTheKey(String url, CapturedOutput output) {
        assertThatThrownBy(() -> start("--qa.collect.url=" + url, "--qa.collect.api-key=hidden-key"))
                .hasStackTraceContaining("qa.collect.url must");
        assertThat(output).contains("qa.collect.url must").doesNotContain("hidden").doesNotContain("api.example.test");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "ten"})
    void aWrongPageSizeDoesNotShowTheKeyEither(String size, CapturedOutput output) {
        assertThatThrownBy(() -> start("--qa.collect.url=http://api.example.test/", "--qa.collect.api-key=hidden-key",
                "--qa.collect.page-size=" + size)).isInstanceOf(RuntimeException.class);
        assertThat(output).contains("page-size").doesNotContain("hidden").doesNotContain("api.example.test");
    }

    private static void start(String... settings) {
        new SpringApplicationBuilder(OnlySettings.class).web(WebApplicationType.NONE).run(settings).close();
    }
}
