package ru.ckp.integration.chz;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Server-only settings. baseUrl must be an HTTPS v3 base, e.g. https://host/api/v3/true-api/.
 * An absent baseUrl deliberately leaves LIVE unavailable. maxRetries excludes the initial attempt.
 */
@ConfigurationProperties("ckp.chz")
public record ChzProperties(Mode mode, URI baseUrl, Duration connectTimeout,
                            Duration requestTimeout, Integer maxRetries) {
    public enum Mode { MOCK, LIVE }

    public ChzProperties {
        mode = mode == null ? Mode.MOCK : mode;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(3) : connectTimeout;
        requestTimeout = requestTimeout == null ? Duration.ofSeconds(10) : requestTimeout;
        maxRetries = maxRetries == null ? 2 : maxRetries;
        if (connectTimeout.isNegative() || connectTimeout.isZero()
                || requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new IllegalArgumentException("CHZ timeouts must be positive");
        }
        if (maxRetries < 0 || maxRetries > 3) {
            throw new IllegalArgumentException("CHZ maxRetries must be between 0 and 3");
        }
    }
}
