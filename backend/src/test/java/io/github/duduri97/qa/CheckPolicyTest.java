package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CheckPolicyTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void sameShareBlocksWithZeroTolerancePassesWithinLimitAndBlocksAboveIt() {
        List<QaTypes.Issue> twoOfTen = List.of(issue(1, "REQUIRED_NAME"), issue(4, "REQUIRED_NAME"));

        assertThat(status(rule(0), twoOfTen, 10)).isEqualTo(QaTypes.Status.FAILED);
        assertThat(status(rule(20), twoOfTen, 10)).isEqualTo(QaTypes.Status.PASSED);
        assertThat(status(rule(19), twoOfTen, 10)).isEqualTo(QaTypes.Status.FAILED);
    }

    @Test
    void countsFeaturesNotProblemsAndBlocksCodesWithoutARule() {
        CheckPolicy policy = new CheckPolicy(List.of(new QaTypes.CheckRule("POLYGON_OVERLAP", 10)));
        List<QaTypes.Issue> graded = policy.grade(List.of(
                issue(3, "POLYGON_OVERLAP"), issue(3, "POLYGON_OVERLAP"), issue(5, "DUPLICATE_ID")), 10);

        assertThat(graded).extracting(QaTypes.Issue::severity)
                .containsExactly(QaTypes.Severity.WARN, QaTypes.Severity.WARN, QaTypes.Severity.BLOCK);
        assertThat(policy.runs("ZERO_LENGTH_LINE")).isFalse();
    }

    @Test
    void readsPointsAndLinesButOnlyOfTheExpectedKind() throws Exception {
        JsonNode point = geometry("Point", "[126.97,37.56]");
        JsonNode line = geometry("LineString", "[[126.97,37.56],[126.98,37.56]]");
        assertThat(GeoJsonValidator.geometryIssue(point, QaTypes.GeometryKind.POINT)).isNull();
        assertThat(GeoJsonValidator.geometryIssue(line, QaTypes.GeometryKind.LINE)).isNull();
        assertThat(GeoJsonValidator.geometryIssue(point, QaTypes.GeometryKind.LINE)).contains("선 도형만");
        assertThat(GeoJsonValidator.geometryIssue(geometry("LineString", "[[126.97,37.56]]"), QaTypes.GeometryKind.LINE))
                .contains("2개 이상");
        assertThat(GeoJsonValidator.geometryIssue(geometry("Point", "[190,37.56]"), QaTypes.GeometryKind.POINT))
                .contains("유효한 범위");
        assertThat(GeoJsonValidator.geometryIssue(geometry("GeometryCollection", "[]"), QaTypes.GeometryKind.POINT))
                .contains("점 도형만");
    }

    @Test
    void rejectsAFileMeantForAnotherLayerButKeepsAMixedOne() throws Exception {
        JsonNode points = mapper.readTree("[{\"geometry\":{\"type\":\"Point\"}}]");
        assertThatThrownBy(() -> GeoJsonValidator.rejectOtherKind(points, QaTypes.GeometryKind.POLYGON))
                .isInstanceOfSatisfying(QaException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY))
                .hasMessage("이 레이어는 면 데이터를 받습니다. 올린 파일은 점 데이터입니다.");

        GeoJsonValidator.rejectOtherKind(mapper.readTree(
                "[{\"geometry\":{\"type\":\"Point\"}},{\"geometry\":{\"type\":\"Polygon\"}}]"), QaTypes.GeometryKind.POLYGON);
        GeoJsonValidator.rejectOtherKind(mapper.readTree("[{\"geometry\":null}]"), QaTypes.GeometryKind.POLYGON);
    }

    private JsonNode geometry(String type, String coordinates) throws Exception {
        return mapper.readTree("{\"type\":\"" + type + "\",\"coordinates\":" + coordinates + "}");
    }

    private static CheckPolicy rule(int allowedPercent) {
        return new CheckPolicy(List.of(new QaTypes.CheckRule("REQUIRED_NAME", allowedPercent)));
    }

    private static QaTypes.Status status(CheckPolicy policy, List<QaTypes.Issue> issues, int features) {
        return new QaTypes.Validation(features, null, policy.grade(issues, features)).status();
    }

    private static QaTypes.Issue issue(int feature, String code) {
        return new QaTypes.Issue(feature, null, code, code, null);
    }
}
