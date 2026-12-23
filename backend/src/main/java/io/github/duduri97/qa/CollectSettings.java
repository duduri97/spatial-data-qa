package io.github.duduri97.qa;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;

/**
 * Where to collect the equipment points from. Collecting is off while the URL is empty.
 * The key must be the decoded one: it is encoded once when the address is built.
 */
@ConfigurationProperties("qa.collect")
record CollectSettings(@DefaultValue("") String url,
                       @DefaultValue("") String apiKey,
                       @DefaultValue("50") int pageSize,
                       @DefaultValue("10s") Duration pageTimeout,
                       @DefaultValue("90s") Duration timeLimit,
                       @DefaultValue("1s") Duration retryWait) {
    /** The only layer with a source for now. */
    static final String LAYER = "equipment-points";

    CollectSettings {
        url = url.trim();
        if (!url.isEmpty()) {
            URI parsed = URI.create(url);
            if ((!"http".equalsIgnoreCase(parsed.getScheme()) && !"https".equalsIgnoreCase(parsed.getScheme()))
                    || parsed.getHost() == null) {
                throw new IllegalArgumentException("qa.collect.url must use http or https with a valid host");
            }
        }
        if (pageSize < 1) {
            throw new IllegalArgumentException("qa.collect.page-size must be at least 1");
        }
    }

    boolean covers(String layer) {
        return !url.isEmpty() && LAYER.equals(layer);
    }

    /** After this long a run that never finished must have died with its server. */
    Duration abandonedAfter() {
        return timeLimit.plusSeconds(30);
    }

    /** Records print every field by default, and one of them is the key. */
    @Override
    public String toString() {
        return "CollectSettings[" + (url.isEmpty() ? "off" : "on") + "]";
    }
}
