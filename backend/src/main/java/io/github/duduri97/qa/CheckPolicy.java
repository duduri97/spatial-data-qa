package io.github.duduri97.qa;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides whether the problems found in a file block it or are only warnings.
 * A problem code without a rule always blocks: those are the format, ID and coordinate checks.
 */
final class CheckPolicy {
    private final Map<String, Integer> allowedPercentByCode;

    CheckPolicy(List<QaTypes.CheckRule> rules) {
        Map<String, Integer> allowed = new HashMap<>();
        rules.forEach(rule -> allowed.put(rule.code(), rule.allowedPercent()));
        this.allowedPercentByCode = Map.copyOf(allowed);
    }

    boolean runs(String code) {
        return allowedPercentByCode.containsKey(code);
    }

    /** The share counts features, not problems: one feature with two overlaps counts once. */
    List<QaTypes.Issue> grade(List<QaTypes.Issue> issues, int featureCount) {
        Map<String, Set<Integer>> featuresByCode = new HashMap<>();
        for (QaTypes.Issue issue : issues) {
            featuresByCode.computeIfAbsent(issue.code(), code -> new HashSet<>()).add(issue.featureIndex());
        }
        return issues.stream().map(issue -> {
            int allowed = allowedPercentByCode.getOrDefault(issue.code(), 0);
            boolean within = featuresByCode.get(issue.code()).size() * 100L <= (long) allowed * featureCount;
            return issue.withSeverity(within ? QaTypes.Severity.WARN : QaTypes.Severity.BLOCK);
        }).toList();
    }
}
