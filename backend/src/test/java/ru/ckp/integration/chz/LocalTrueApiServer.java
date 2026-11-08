package ru.ckp.integration.chz;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** All integration tests use a bound numeric loopback address and never contact True API. */
final class LocalTrueApiServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    final List<Request> requests = new CopyOnWriteArrayList<>();
    volatile Function<Request, Reply> handler = request -> new Reply(500, "{}");

    LocalTrueApiServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try (exchange) {
                Request request = new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                        exchange.getRequestHeaders().getFirst("Authorization"));
                requests.add(request);
                Reply reply = handler.apply(request);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                reply.headers().forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                boolean chunked = "chunked".equalsIgnoreCase(reply.headers().get("Transfer-Encoding"));
                exchange.sendResponseHeaders(reply.status(), chunked ? 0 : bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
    }

    URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v3/true-api/");
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    record Request(String method, String path, String body, String authorization) {
    }

    record Reply(int status, String body, Map<String, String> headers) {
        Reply(int status, String body) {
            this(status, body, Map.of());
        }
    }
}
