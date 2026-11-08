package ru.ckp.integration.chz;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/** Internal transport: fixed server endpoint, no redirects, bounded retries and per-request timeout. */
final class TrueApiTransport {
    static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private final URI baseUrl;
    private final HttpClient client;
    private final Duration requestTimeout;
    private final int maxRetries;
    private final int maxResponseBytes;

    TrueApiTransport(ChzProperties properties, boolean allowLoopbackHttpForTests) {
        this(properties, allowLoopbackHttpForTests, MAX_RESPONSE_BYTES);
    }

    /** Package-private override permits small boundary tests without large response fixtures. */
    TrueApiTransport(ChzProperties properties, boolean allowLoopbackHttpForTests, int maxResponseBytes) {
        if (maxResponseBytes <= 0 || maxResponseBytes > MAX_RESPONSE_BYTES) {
            throw new IllegalArgumentException("CHZ response limit must be between 1 and 8 MiB");
        }
        this.baseUrl = validateBase(properties.baseUrl(), allowLoopbackHttpForTests);
        this.requestTimeout = properties.requestTimeout();
        this.maxRetries = properties.maxRetries();
        this.maxResponseBytes = maxResponseBytes;
        this.client = HttpClient.newBuilder().connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    boolean configured() {
        return baseUrl != null;
    }

    HttpResponse<String> send(String path, String body, String token) throws IOException, InterruptedException {
        if (baseUrl == null) {
            throw new IOException("CHZ endpoint is not configured");
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(baseUrl.resolve(path)).timeout(requestTimeout)
                .header("Accept", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body == null) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        HttpRequest request = builder.build();
        for (int attempt = 0; ; attempt++) {
            HttpResponse<String> response = client.send(request,
                    responseInfo -> new BoundedBodySubscriber(maxResponseBytes));
            int status = response.statusCode();
            if (attempt >= maxRetries || !(status == 429 || status >= 500 && status <= 599)) {
                return response;
            }
            Thread.sleep(retryDelay(response, attempt));
        }
    }

    /** Counts actual received bytes, including chunked bodies, before forwarding them for decoding. */
    static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<String> {
        private final HttpResponse.BodySubscriber<String> delegate =
                HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        private final int limit;
        private int received;
        private Flow.Subscription subscription;
        private boolean terminated;

        BoundedBodySubscriber(int limit) {
            this.limit = limit;
        }

        @Override
        public CompletionStage<String> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            if (this.subscription != null) {
                subscription.cancel();
                return;
            }
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (terminated) {
                return;
            }
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > limit - received) {
                    terminated = true;
                    subscription.cancel();
                    delegate.onError(new IOException("CHZ_RESPONSE_TOO_LARGE"));
                    return;
                }
                received += buffer.remaining();
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable throwable) {
            if (!terminated) {
                terminated = true;
                delegate.onError(throwable);
            }
        }

        @Override
        public void onComplete() {
            if (!terminated) {
                terminated = true;
                delegate.onComplete();
            }
        }
    }

    private static long retryDelay(HttpResponse<?> response, int attempt) {
        long delay = 100L << attempt;
        try {
            long seconds = Long.parseLong(response.headers().firstValue("Retry-After").orElse("0"));
            return Math.max(delay, Math.min(2, Math.max(0, seconds)) * 1000);
        } catch (NumberFormatException ignored) {
            return delay;
        }
    }

    private static URI validateBase(URI uri, boolean allowLoopbackHttpForTests) {
        if (uri == null) {
            return null;
        }
        boolean loopback = "127.0.0.1".equals(uri.getHost()) || "[::1]".equals(uri.getHost())
                || "::1".equals(uri.getHost());
        boolean secure = "https".equalsIgnoreCase(uri.getScheme());
        boolean testHttp = allowLoopbackHttpForTests && loopback && "http".equalsIgnoreCase(uri.getScheme());
        String path = uri.getPath();
        if ((!secure && !testHttp) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || path == null
                || !uri.normalize().equals(uri) || path.contains("%")
                || !(path.endsWith("/api/v3/true-api") || path.endsWith("/api/v3/true-api/"))) {
            throw new IllegalArgumentException("CHZ baseUrl must be an HTTPS /api/v3/true-api/ endpoint");
        }
        return URI.create(uri.toString().replaceAll("/+$", "") + "/");
    }
}
