package ru.ckp.identity;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/** Regression for RequestGuard responses through the real embedded Tomcat ERROR dispatch path. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ckp.bootstrap.username=request-guard-admin",
        "ckp.bootstrap.password=request-guard-bootstrap-password",
        "ckp.security.allowed-origins=https://allowed.example",
        "ckp.chz.mode=MOCK",
        "server.address=127.0.0.1"
})
class TomcatRequestGuardIT {
    private static PostgreSQLContainer<?> container;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String external = System.getenv("CKP_TEST_DATABASE_URL");
        if (external == null || external.isBlank()) {
            container = new PostgreSQLContainer<>("postgres:17-alpine");
            container.start();
            properties.add("spring.datasource.url", container::getJdbcUrl);
            properties.add("spring.datasource.username", container::getUsername);
            properties.add("spring.datasource.password", container::getPassword);
        } else {
            properties.add("spring.datasource.url", () -> external);
            properties.add("spring.datasource.username",
                    () -> System.getenv().getOrDefault("CKP_TEST_DATABASE_USER", "ckp_test"));
            properties.add("spring.datasource.password",
                    () -> System.getenv().getOrDefault("CKP_TEST_DATABASE_PASSWORD", ""));
        }
    }

    @AfterAll
    static void stopContainer() {
        if (container != null) container.stop();
    }

    @LocalServerPort int port;
    @Value("${ckp.bootstrap.password}") String bootstrapPassword;
    private final HttpClient client = HttpClient.newHttpClient();
    private static final String ALLOWED_ORIGIN = "https://allowed.example";
    private static final String SETUP_BODY =
            "{\"token\":\"secret-invalid-setup-token\",\"newPassword\":\"request-guard-new-password\"}";

    @Test
    void guardErrorsStay403413And415InsteadOfBeingRedispatchedToSecurity() throws Exception {
        HttpResponse<String> noMarker = send("/api/v1/auth/password-setup",
                request -> request.header("Origin", ALLOWED_ORIGIN)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(SETUP_BODY)));
        assertStatusAndSafe(noMarker, 403);

        HttpResponse<String> hostileOrigin = send("/api/v1/auth/password-setup",
                request -> request.header("Origin", "https://attacker.example")
                        .header("X-CKP-Request", "true")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(SETUP_BODY)));
        assertStatusAndSafe(hostileOrigin, 403);

        HttpResponse<String> invalidToken = send("/api/v1/auth/password-setup",
                request -> request.header("Origin", ALLOWED_ORIGIN)
                        .header("X-CKP-Request", "true")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(SETUP_BODY)));
        assertStatusAndSafe(invalidToken, 400);

        HttpResponse<String> nonJson = send("/api/v1/auth/password-setup",
                request -> request.header("Origin", ALLOWED_ORIGIN)
                        .header("X-CKP-Request", "true")
                        .header("Content-Type", "text/plain")
                        .POST(HttpRequest.BodyPublishers.ofString("non-json-secret")));
        assertStatusAndSafe(nonJson, 415);

        byte[] oversized = "x".repeat(5 * 1024 * 1024 + 1).getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> tooLarge = send("/api/v1/auth/password-setup",
                request -> request.header("Origin", ALLOWED_ORIGIN)
                        .header("X-CKP-Request", "true")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(oversized)));
        assertStatusAndSafe(tooLarge, 413);
    }

    @Test
    void authenticatedWriteWithoutRequestMarkerIsRejectedBeforeController() throws Exception {
        String body = "{\"currentPassword\":\"" + bootstrapPassword
                + "\",\"newPassword\":\"request-guard-changed-password\"}";
        String credentials = Base64.getEncoder().encodeToString(
                ("request-guard-admin:" + bootstrapPassword).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> response = send("/api/v1/me/change-password",
                request -> request.header("Origin", ALLOWED_ORIGIN)
                        .header("Authorization", "Basic " + credentials)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)));
        assertStatusAndSafe(response, 403);
        assertThat(response.body()).doesNotContain(bootstrapPassword, "request-guard-changed-password");
    }

    private HttpResponse<String> send(String path, RequestMutation mutation) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        mutation.apply(builder);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void assertStatusAndSafe(HttpResponse<String> response, int expected) {
        assertThat(response.statusCode()).isEqualTo(expected);
        assertThat(response.body()).doesNotContain("secret-invalid-setup-token",
                "request-guard-new-password", "non-json-secret");
    }

    @FunctionalInterface
    private interface RequestMutation {
        void apply(HttpRequest.Builder request);
    }
}
