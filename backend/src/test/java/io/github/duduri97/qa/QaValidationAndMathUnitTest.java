package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QaValidationAndMathUnitTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void validatesPolygonRingClosureBoundsAndNullBytesWithoutDatabase() throws Exception {
        var unclosed = mapper.readTree("""
                {"type":"Polygon","coordinates":[[[126.97,37.56],[126.98,37.56],[126.98,37.57],[126.97,37.57]]]}
                """);
        assertThat(GeoJsonValidator.geometryIssue(unclosed)).contains("시작점과 끝점");

        var outOfRange = mapper.readTree("""
                {"type":"Polygon","coordinates":[[[181.0,37.56],[126.98,37.56],[126.98,37.57],[181.0,37.56]]]}
                """);
        assertThat(GeoJsonValidator.geometryIssue(outOfRange)).contains("유효한 범위");

        var valid = mapper.readTree("""
                {"type":"Polygon","coordinates":[[[126.975,37.566],[126.977,37.566],[126.977,37.568],[126.975,37.568],[126.975,37.566]]]}
                """);
        assertThat(GeoJsonValidator.geometryIssue(valid)).isNull();

        assertThat(GeoJsonValidator.cleanText("zone-01\u0000")).isNull();
        assertThat(GeoJsonValidator.cleanText("  North safety zone  ")).isEqualTo("North safety zone");
    }

    @Test
    void calculatesWebMercatorAreaDistortionAtSeoulLatitudeAndValidatesGatewayUrlScheme() {
        // At 37.5665N, sec^2(lat) ≈ 1.591 -> ~59.1% Web Mercator area inflation over EPSG:5186
        double distortion = GeoJsonValidator.computeAreaDistortionPercent(39_420.0, 62_718.0);
        assertThat(distortion).isBetween(58.0, 60.0);
        assertThat(GeoJsonValidator.computeAreaDistortionPercent(0.0, 100.0)).isZero();

        GatewaySyncService sync = new GatewaySyncService(null, new org.springframework.transaction.PlatformTransactionManager() {
            @Override
            public org.springframework.transaction.TransactionStatus getTransaction(org.springframework.transaction.TransactionDefinition definition) {
                throw new UnsupportedOperationException();
            }
            @Override public void commit(org.springframework.transaction.TransactionStatus status) {}
            @Override public void rollback(org.springframework.transaction.TransactionStatus status) {}
        }, "");
        assertThatThrownBy(() -> sync.setGatewayBaseUrl("file:///etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void computesVersionRoundDeltaResolvedNewAndPersistentCountsAccurately() {
        java.util.UUID baseId = java.util.UUID.randomUUID();
        java.util.UUID targetId = java.util.UUID.randomUUID();
        var baseIssues = java.util.List.of(
                new QaTypes.Issue(0, "zone-01", "DUPLICATE_ID", "dup", java.util.List.of(126.97, 37.56)),
                new QaTypes.Issue(1, null, "REQUIRED_NAME", "missing", java.util.List.of(126.98, 37.57)),
                new QaTypes.Issue(2, "zone-03", "INVALID_GEOMETRY", "self-intersect", java.util.List.of(126.98, 37.56))
        );
        var targetIssues = java.util.List.of(
                new QaTypes.Issue(2, "zone-03", "INVALID_GEOMETRY", "self-intersect", java.util.List.of(126.98, 37.56)),
                new QaTypes.Issue(3, "zone-04", "POLYGON_OVERLAP", "overlap", java.util.List.of(126.99, 37.56))
        );

        QaTypes.VersionDelta delta = LayerService.computeIssueDelta(baseId, 3, baseIssues, targetId, 4, targetIssues);
        assertThat(delta.resolvedCount()).isEqualTo(2);
        assertThat(delta.persistentCount()).isEqualTo(1);
        assertThat(delta.newIssueCount()).isEqualTo(1);
        assertThat(delta.featureCountDelta()).isEqualTo(1);
    }
}
