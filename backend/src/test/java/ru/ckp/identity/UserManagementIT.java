package ru.ckp.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.ckp.shipment.DemoFixtures;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Identity/API integration coverage on a real PostgreSQL schema. */
@SpringBootTest(properties = {
        "ckp.bootstrap.username=integration-bootstrap",
        "ckp.bootstrap.password=integration-only-bootstrap-password",
        "ckp.chz.mode=MOCK"
})
@AutoConfigureMockMvc
class UserManagementIT {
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

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired PasswordEncoder passwords;

    private UUID organizationId;
    private UUID adminId;
    private String adminUsername;
    private static final String ADMIN_PASSWORD = "integration-admin-password";
    private static final String ALLOWED_ORIGIN = "http://localhost:5173";

    @BeforeEach
    void createAdmin() {
        organizationId = UUID.randomUUID();
        adminId = UUID.randomUUID();
        adminUsername = "admin-" + organizationId;
        jdbc.sql("insert into organizations(id,name,inn) values (?,?,?)")
                .params(organizationId, "Identity test organization", "").update();
        jdbc.sql("""
                insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled)
                values (?,?,?,?,?,'ADMIN',true)
                """).params(adminId, organizationId, adminUsername, "Identity Test Admin",
                passwords.encode(ADMIN_PASSWORD)).update();
    }

    private MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder request) {
        return request.with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true");
    }

    private MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder request) {
        return request.header("X-CKP-Request", "true");
    }

    private JsonNode response(MockHttpServletRequestBuilder request, int expected) throws Exception {
        String body = mvc.perform(request).andExpect(status().is(expected))
                .andReturn().getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    private JsonNode createUser(String username, String displayName, String role) throws Exception {
        return response(admin(post("/api/v1/users").contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of(
                        "username", username, "displayName", displayName, "role", role)))), 201);
    }

    private JsonNode setupPassword(JsonNode created, String password) throws Exception {
        return response(write(post("/api/v1/auth/password-setup")
                .contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of(
                        "token", created.path("setupToken").asText(), "newPassword", password)))), 204);
    }

    @Test
    void createOperatorSetUpPasswordAndAuthenticate() throws Exception {
        JsonNode created = createUser("operator-" + UUID.randomUUID(), "Test Operator", "OPERATOR");
        assertThat(created.path("user").path("passwordConfigured").asBoolean()).isFalse();
        assertThat(created.path("setupToken").asText()).hasSize(43);
        assertThat(created.path("expiresAt").asText()).isNotBlank();
        setupPassword(created, "operator-test-password");

        String username = created.path("user").path("username").asText();
        mvc.perform(get("/api/v1/me").with(httpBasic(username, "operator-test-password")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/shipments").with(httpBasic(username, "operator-test-password")))
                .andExpect(status().isOk());
        String shipment = mvc.perform(post("/api/v1/shipments/import")
                        .with(httpBasic(username, "operator-test-password"))
                        .header("X-CKP-Request", "true").contentType("application/json")
                        .content(json.writeValueAsBytes(DemoFixtures.shipment("GOOD"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String shipmentId = json.readTree(shipment).path("id").asText();
        mvc.perform(post("/api/v1/shipments/" + shipmentId + "/verifications")
                        .with(httpBasic(username, "operator-test-password")).header("X-CKP-Request", "true"))
                .andExpect(status().isCreated());
    }

    @Test
    void operatorCanUseBusinessImportVerificationScanningAggregationAndDocumentRoutes() throws Exception {
        JsonNode created = createUser("operator-paths-" + UUID.randomUUID(), "Path Operator", "OPERATOR");
        setupPassword(created, "operator-path-password");
        String username = created.path("user").path("username").asText();
        String shipment = mvc.perform(post("/api/v1/shipments/import")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content(json.writeValueAsBytes(DemoFixtures.shipment("GOOD"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode shipmentJson = json.readTree(shipment);
        String shipmentId = shipmentJson.path("id").asText();

        mvc.perform(post("/api/v1/catalog/import")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content(json.writeValueAsBytes(DemoFixtures.catalog())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/shipments/" + shipmentId)
                        .with(httpBasic(username, "operator-path-password")))
                .andExpect(status().isOk());
        String reportBody = mvc.perform(post("/api/v1/shipments/" + shipmentId + "/verifications")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String reportId = json.readTree(reportBody).path("id").asText();
        mvc.perform(get("/api/v1/verifications/" + reportId + "/report.csv")
                        .with(httpBasic(username, "operator-path-password")))
                .andExpect(status().isOk());

        String sessionBody = mvc.perform(post("/api/v1/shipments/" + shipmentId + "/scan-sessions")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String lineId = shipmentJson.path("lines").get(0).path("id").asText();
        String sessionId = json.readTree(sessionBody).path("id").asText();
        mvc.perform(post("/api/v1/scan-sessions/" + sessionId + "/events")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content(json.writeValueAsBytes(java.util.Map.of(
                                "lineId", lineId, "step", "GROUP", "raw", DemoFixtures.GROUP))))
                .andExpect(status().isOk());

        var upd = java.util.Map.of("number", "UPD-" + UUID.randomUUID(), "date", "2026-11-10",
                "lines", java.util.List.of(java.util.Map.of("number", "1", "sku", "DEMO-MILK",
                        "quantity", 2, "unit", "PCS", "groups", java.util.List.of(java.util.Map.of(
                        "batchNumber", "B-12", "quantityOnly", false, "identifiers", java.util.List.of(
                                java.util.Map.of("kind", "CODE", "raw", DemoFixtures.code("DEMO0001").raw())))))));
        mvc.perform(post("/api/v1/shipments/" + shipmentId + "/upd")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content(json.writeValueAsBytes(upd)))
                .andExpect(status().isOk());

        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <Файл ВерсФорм="5.03"><Документ Функция="СЧФДОП">
                  <СвСчФакт НомерДок="XML-UPD" ДатаДок="08.11.2026"/>
                  <ТаблСчФакт><СведТов НомСтр="1" КолТов="2" ОКЕИ_Тов="796">
                    <ДопСведТов КодТов="MILK" ГТИН="04601234567893"><НомСредИдентТов КолВедМарк="2"/></ДопСведТов>
                  </СведТов></ТаблСчФакт>
                </Документ></Файл>
                """;
        String secondShipment = mvc.perform(post("/api/v1/shipments/import")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content(json.writeValueAsBytes(DemoFixtures.shipment("GOOD"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String secondShipmentId = json.readTree(secondShipment).path("id").asText();
        mvc.perform(post("/api/v1/shipments/" + secondShipmentId + "/upd/xml")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content(json.writeValueAsBytes(java.util.Map.of(
                                "base64", java.util.Base64.getEncoder().encodeToString(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8))))))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/shipments/" + shipmentId + "/veterinary-documents")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content("""
                                {"documents":[{"number":"VSD-1","batchNumber":"B-12","sku":"DEMO-MILK",
                                "quantity":2,"unit":"PCS","status":"CONFIRMED"}]}
                                """))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/shipments/" + shipmentId + "/aggregation")
                        .with(httpBasic(username, "operator-path-password")).header("X-CKP-Request", "true")
                        .contentType("application/json").content(json.writeValueAsBytes(java.util.Map.of(
                                "packages", java.util.List.of(java.util.Map.of("code", "OPERATOR-BOX",
                                        "type", "KITU", "children", java.util.List.of(java.util.Map.of(
                                                "kind", "CODE", "value", DemoFixtures.code("DEMO0001").raw()))))))))
                .andExpect(status().isOk());
    }

    @Test
    void viewerCanReadAndExportReportsButCannotPerformWrites() throws Exception {
        JsonNode created = createUser("viewer-export-" + UUID.randomUUID(), "Export Viewer", "VIEWER");
        setupPassword(created, "viewer-export-password");
        String username = created.path("user").path("username").asText();
        String shipmentBody = mvc.perform(post("/api/v1/demo/GOOD")
                        .with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String shipmentId = json.readTree(shipmentBody).path("id").asText();
        String reportBody = mvc.perform(post("/api/v1/shipments/" + shipmentId + "/verifications")
                        .with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String reportId = json.readTree(reportBody).path("id").asText();

        mvc.perform(get("/api/v1/shipments").with(httpBasic(username, "viewer-export-password")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/verifications/" + reportId)
                        .with(httpBasic(username, "viewer-export-password")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/verifications/" + reportId + "/report.csv")
                        .with(httpBasic(username, "viewer-export-password")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/shipments/import").with(httpBasic(username, "viewer-export-password"))
                        .header("X-CKP-Request", "true").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void userListingHasSafeSortsAndBoundedPagination() throws Exception {
        createUser("sort-a-" + UUID.randomUUID(), "A", "OPERATOR");
        JsonNode listing = response(admin(get("/api/v1/users?page=0&size=20&sort=username&direction=asc")), 200);
        assertThat(listing.path("items").isArray()).isTrue();
        assertThat(listing.path("page").asInt()).isZero();
        assertThat(listing.path("size").asInt()).isEqualTo(20);
        assertThat(listing.path("total").asLong()).isGreaterThanOrEqualTo(2);

        for (String sort : new String[]{"username", "displayName", "role", "enabled", "createdAt"}) {
            response(admin(get("/api/v1/users?page=0&size=5&sort=" + sort + "&direction=desc")), 200);
        }
        for (String sort : new String[]{"organizationId", "username desc; drop table app_users"}) {
            mvc.perform(admin(get("/api/v1/users?sort=" + sort))).andExpect(status().isBadRequest());
        }
        mvc.perform(admin(get("/api/v1/users?page=0&size=100000"))).andExpect(status().isBadRequest());
    }

    @Test
    void userManagementRequiresAdminAndWriteRequestGuard() throws Exception {
        JsonNode created = createUser("viewer-" + UUID.randomUUID(), "Viewer", "VIEWER");
        setupPassword(created, "viewer-test-password");
        String username = created.path("user").path("username").asText();

        for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[]{
                get("/api/v1/users"), get("/api/v1/users/" + adminId),
                patch("/api/v1/users/" + adminId).contentType("application/json").content("{\"displayName\":\"Changed\"}"),
                patch("/api/v1/users/" + adminId + "/role"),
                post("/api/v1/users/" + adminId + "/disable"),
                post("/api/v1/users/" + adminId + "/enable"),
                post("/api/v1/users/" + adminId + "/reset-password")
        }) {
            mvc.perform(request.with(httpBasic(username, "viewer-test-password"))
                            .header("X-CKP-Request", "true"))
                    .andExpect(status().isForbidden());
        }

        mvc.perform(get("/api/v1/users")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/users").with(httpBasic(adminUsername, ADMIN_PASSWORD)))
                .andExpect(status().isForbidden());
        mvc.perform(admin(get("/api/v1/users").header("Origin", "https://untrusted.example")))
                .andExpect(status().isOk());
        mvc.perform(admin(post("/api/v1/users/invalid/disable").header("Origin", "https://untrusted.example")))
                .andExpect(status().isForbidden());
    }

    @Test
    void userOperationsAreTenantScopedAndMissingIsIndistinguishable() throws Exception {
        UUID foreignOrganization = UUID.randomUUID();
        UUID foreignUser = UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,?,?)")
                .params(foreignOrganization, "Other organization", "").update();
        jdbc.sql("""
                insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled)
                values (?,?,?,?,?,'OPERATOR',true)
                """).params(foreignUser, foreignOrganization, "foreign-" + foreignUser,
                "Foreign Test User", passwords.encode("foreign-test-password")).update();

        mvc.perform(admin(get("/api/v1/users/" + foreignUser))).andExpect(status().isNotFound());
        for (String path : new String[]{
                "/api/v1/users/" + foreignUser,
                "/api/v1/users/" + foreignUser + "/role",
                "/api/v1/users/" + foreignUser + "/disable",
                "/api/v1/users/" + foreignUser + "/enable",
                "/api/v1/users/" + foreignUser + "/reset-password"}) {
            MockHttpServletRequestBuilder request = path.equals("/api/v1/users/" + foreignUser)
                    ? patch(path).contentType("application/json").content("{\"displayName\":\"Attacker\"}")
                    : path.endsWith("/role")
                    ? patch(path).contentType("application/json").content("{\"role\":\"VIEWER\"}")
                    : path.endsWith("/disable") || path.endsWith("/enable") || path.endsWith("/reset-password")
                    ? post(path) : get(path);
            mvc.perform(admin(request)).andExpect(status().isNotFound());
        }
        mvc.perform(admin(get("/api/v1/users/" + UUID.randomUUID()))).andExpect(status().isNotFound());
    }

    @Test
    void disableBlocksAuthenticationAndEnableRestoresIt() throws Exception {
        JsonNode created = createUser("toggle-" + UUID.randomUUID(), "Toggle User", "OPERATOR");
        setupPassword(created, "toggle-user-password");
        String username = created.path("user").path("username").asText();
        String id = created.path("user").path("id").asText();

        response(admin(post("/api/v1/users/" + id + "/disable")), 200);
        mvc.perform(get("/api/v1/me").with(httpBasic(username, "toggle-user-password")))
                .andExpect(status().isUnauthorized());
        response(admin(post("/api/v1/users/" + id + "/enable")), 200);
        mvc.perform(get("/api/v1/me").with(httpBasic(username, "toggle-user-password")))
                .andExpect(status().isOk());
    }

    @Test
    void onlyPasswordConfiguredEnabledAdminIsCountedAndCannotRemoveLastOne() throws Exception {
        // Pending ADMIN invitation is not an active administrative credential.
        JsonNode pendingAdmin = createUser("pending-" + UUID.randomUUID(), "Pending", "ADMIN");
        mvc.perform(post("/api/v1/users/" + adminId + "/disable")
                        .with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true"))
                .andExpect(status().isConflict());
        mvc.perform(patch("/api/v1/users/" + adminId + "/role")
                        .with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true")
                        .contentType("application/json").content("{\"role\":\"OPERATOR\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/users/" + adminId + "/reset-password")
                        .with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true"))
                .andExpect(status().isConflict());
        assertThat(pendingAdmin.path("user").path("passwordConfigured").asBoolean()).isFalse();
    }

    @Test
    void resetRevokesOldPasswordAndSetupTokenIsSingleUse() throws Exception {
        JsonNode created = createUser("reset-" + UUID.randomUUID(), "Reset User", "OPERATOR");
        setupPassword(created, "first-user-password");
        String username = created.path("user").path("username").asText();
        String id = created.path("user").path("id").asText();
        JsonNode reset = response(admin(post("/api/v1/users/" + id + "/reset-password")), 200);

        mvc.perform(get("/api/v1/me").with(httpBasic(username, "first-user-password")))
                .andExpect(status().isUnauthorized());
        setupPassword(reset, "second-user-password");
        mvc.perform(get("/api/v1/me").with(httpBasic(username, "second-user-password")))
                .andExpect(status().isOk());
        mvc.perform(write(post("/api/v1/auth/password-setup").contentType("application/json")
                        .content(json.writeValueAsBytes(java.util.Map.of(
                                "token", reset.path("setupToken").asText(),
                                "newPassword", "third-user-password")))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void expiredTokenIsRejectedWithoutWaiting() throws Exception {
        JsonNode created = createUser("expired-" + UUID.randomUUID(), "Expired Setup", "OPERATOR");
        String token = created.path("setupToken").asText();
        jdbc.sql("update app_users set setup_expires_at=clock_timestamp()-interval '1 second' where id=?")
                .param(UUID.fromString(created.path("user").path("id").asText())).update();
        mvc.perform(write(post("/api/v1/auth/password-setup").contentType("application/json")
                        .content(json.writeValueAsBytes(java.util.Map.of(
                                "token", token, "newPassword", "expired-test-password")))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void disableThenReenableDoesNotRestorePreviouslyIssuedSetupToken() throws Exception {
        JsonNode created = createUser("disabled-token-" + UUID.randomUUID(), "Disabled Token", "OPERATOR");
        String token = created.path("setupToken").asText();
        String id = created.path("user").path("id").asText();
        response(admin(post("/api/v1/users/" + id + "/disable")), 200);
        response(admin(post("/api/v1/users/" + id + "/enable")), 200);
        mvc.perform(write(post("/api/v1/auth/password-setup").contentType("application/json")
                        .content(json.writeValueAsBytes(java.util.Map.of(
                                "token", token, "newPassword", "disabled-test-password")))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void resetReplacesPreviousOutstandingSetupToken() throws Exception {
        JsonNode created = createUser("replace-token-" + UUID.randomUUID(), "Replace Token", "OPERATOR");
        String id = created.path("user").path("id").asText();
        JsonNode firstReset = response(admin(post("/api/v1/users/" + id + "/reset-password")), 200);
        JsonNode secondReset = response(admin(post("/api/v1/users/" + id + "/reset-password")), 200);
        mvc.perform(write(post("/api/v1/auth/password-setup").contentType("application/json")
                        .content(json.writeValueAsBytes(java.util.Map.of(
                                "token", firstReset.path("setupToken").asText(),
                                "newPassword", "replaced-test-password")))))
                .andExpect(status().isBadRequest());
        setupPassword(secondReset, "replacement-test-password");
    }

    @Test
    void roleChangeBeforeSetupCompletionIsReflectedInNewAuthentication() throws Exception {
        JsonNode created = createUser("role-before-setup-" + UUID.randomUUID(), "Role Before Setup", "OPERATOR");
        String id = created.path("user").path("id").asText();
        String username = created.path("user").path("username").asText();
        response(admin(patch("/api/v1/users/" + id + "/role").contentType("application/json")
                .content("{\"role\":\"ADMIN\"}")), 200);
        setupPassword(created, "role-current-password");
        mvc.perform(get("/api/v1/users").with(httpBasic(username, "role-current-password")))
                .andExpect(status().isOk());
    }

    @Test
    void concurrentResetAndSetupCannotResurrectOldCredentialOrToken() throws Exception {
        JsonNode created = createUser("reset-race-" + UUID.randomUUID(), "Reset Race", "OPERATOR");
        String oldToken = created.path("setupToken").asText();
        String userId = created.path("user").path("id").asText();
        String username = created.path("user").path("username").asText();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> completion = pool.submit(() -> {
                start.await();
                return mvc.perform(write(post("/api/v1/auth/password-setup").contentType("application/json")
                                .content(json.writeValueAsBytes(java.util.Map.of(
                                        "token", oldToken, "newPassword", "race-old-password")))))
                        .andReturn().getResponse().getStatus();
            });
            Future<JsonNode> reset = pool.submit(() -> {
                start.await();
                String body = mvc.perform(admin(post("/api/v1/users/" + userId + "/reset-password")))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                return json.readTree(body);
            });
            start.countDown();
            int completionStatus = completion.get();
            JsonNode resetResult = reset.get();
            assertThat(completionStatus).isIn(204, 400);

            String resetToken = resetResult.path("setupToken").asText();
            String expectedHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(resetToken.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            var row = jdbc.sql("select password_hash,setup_token_hash from app_users where id=?")
                    .param(UUID.fromString(userId))
                    .query((rs, index) -> java.util.Map.of(
                            "passwordHash", rs.getString("password_hash") == null ? "" : rs.getString("password_hash"),
                            "tokenHash", rs.getString("setup_token_hash") == null ? "" : rs.getString("setup_token_hash")))
                    .single();
            assertThat(row.get("passwordHash")).isEmpty();
            assertThat(row.get("tokenHash")).isEqualTo(expectedHash);

            setupPassword(resetResult, "race-reset-password");
            mvc.perform(get("/api/v1/me").with(httpBasic(username, "race-reset-password")))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/v1/me").with(httpBasic(username, "race-old-password")))
                    .andExpect(status().isUnauthorized());
            mvc.perform(write(post("/api/v1/auth/password-setup").contentType("application/json")
                            .content(json.writeValueAsBytes(java.util.Map.of(
                                    "token", oldToken, "newPassword", "race-resurrect-password")))))
                    .andExpect(status().isBadRequest());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void setupTokenCanOnlyBeConsumedOnceUnderConcurrentRequests() throws Exception {
        JsonNode created = createUser("double-token-" + UUID.randomUUID(), "Double Token", "OPERATOR");
        String token = created.path("setupToken").asText();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> one = pool.submit(() -> consumeAfter(start, token, "first-token-password"));
            Future<Integer> two = pool.submit(() -> consumeAfter(start, token, "second-token-password"));
            start.countDown();
            int a = one.get();
            int b = two.get();
            assertThat(java.util.List.of(a, b)).containsExactlyInAnyOrder(204, 400);
        } finally {
            pool.shutdownNow();
        }
    }

    private int consumeAfter(CountDownLatch start, String token, String password) throws Exception {
        start.await();
        return mvc.perform(write(post("/api/v1/auth/password-setup").contentType("application/json")
                        .content(json.writeValueAsBytes(java.util.Map.of("token", token, "newPassword", password)))))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void concurrentAdminsCannotDisableEachOtherAndBothRetainAdminAccess() throws Exception {
        JsonNode invited = createUser("second-admin-" + UUID.randomUUID(), "Second Admin", "ADMIN");
        setupPassword(invited, "second-admin-password");
        String secondName = invited.path("user").path("username").asText();
        String secondId = invited.path("user").path("id").asText();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> disableSecond = pool.submit(() -> {
                start.await();
                return mvc.perform(post("/api/v1/users/" + secondId + "/disable")
                                .with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true"))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> disableFirst = pool.submit(() -> {
                start.await();
                return mvc.perform(post("/api/v1/users/" + adminId + "/disable")
                                .with(httpBasic(secondName, "second-admin-password")).header("X-CKP-Request", "true"))
                        .andReturn().getResponse().getStatus();
            });
            start.countDown();
            int first = disableSecond.get();
            int second = disableFirst.get();
            assertThat(java.util.List.of(first, second)).contains(200);
            assertThat(java.util.List.of(first, second)).allMatch(code ->
                    code == 200 || code == 401 || code == 403 || code == 409);
            assertThat(java.util.List.of(first, second).stream().filter(code -> code == 200).count())
                    .isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentAdminsCannotDemoteEachOtherAfterPostLockRoleRecheck() throws Exception {
        JsonNode invited = createUser("second-admin-role-" + UUID.randomUUID(), "Second Role Admin", "ADMIN");
        setupPassword(invited, "second-role-admin-password");
        String secondName = invited.path("user").path("username").asText();
        String secondId = invited.path("user").path("id").asText();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> demoteSecond = pool.submit(() -> {
                start.await();
                return mvc.perform(patch("/api/v1/users/" + secondId + "/role")
                                .with(httpBasic(adminUsername, ADMIN_PASSWORD)).header("X-CKP-Request", "true")
                                .contentType("application/json").content("{\"role\":\"VIEWER\"}"))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> demoteFirst = pool.submit(() -> {
                start.await();
                return mvc.perform(patch("/api/v1/users/" + adminId + "/role")
                                .with(httpBasic(secondName, "second-role-admin-password")).header("X-CKP-Request", "true")
                                .contentType("application/json").content("{\"role\":\"VIEWER\"}"))
                        .andReturn().getResponse().getStatus();
            });
            start.countDown();
            int first = demoteSecond.get();
            int second = demoteFirst.get();
            assertThat(java.util.List.of(first, second)).contains(200);
            assertThat(java.util.List.of(first, second)).allMatch(code ->
                    code == 200 || code == 401 || code == 403 || code == 409);
            assertThat(java.util.List.of(first, second).stream().filter(code -> code == 200).count())
                    .isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void auditRecordsActorTargetAndOrganizationWithoutCredentialSecrets() throws Exception {
        JsonNode created = createUser("audit-" + UUID.randomUUID(), "Audit Target", "OPERATOR");
        String targetId = created.path("user").path("id").asText();
        String setupToken = created.path("setupToken").asText();
        setupPassword(created, "audit-target-password");
        response(admin(patch("/api/v1/users/" + targetId).contentType("application/json")
                .content("{\"displayName\":\"Audit Renamed\"}")), 200);
        response(admin(post("/api/v1/users/" + targetId + "/reset-password")), 200);

        var rows = jdbc.sql("""
                select organization_id,actor_id,entity_id,action,metadata::text as metadata
                from audit_events where organization_id=? and entity_id=? order by occurred_at
                """).params(organizationId, UUID.fromString(targetId)).query((rs, row) ->
                java.util.Map.of("organizationId", rs.getObject("organization_id", UUID.class).toString(),
                        "actorId", rs.getObject("actor_id", UUID.class).toString(),
                        "entityId", rs.getObject("entity_id", UUID.class).toString(),
                        "action", rs.getString("action"), "metadata", rs.getString("metadata"))).list();
        assertThat(rows).isNotEmpty();
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("organizationId")).isEqualTo(organizationId.toString());
            if ("PASSWORD_RESET_COMPLETED".equals(row.get("action"))) {
                assertThat(row.get("actorId")).isEqualTo(targetId);
            } else {
                assertThat(row.get("actorId")).isEqualTo(adminId.toString());
            }
            assertThat(row.get("entityId")).isEqualTo(targetId);
            assertThat(row.get("metadata")).doesNotContain(setupToken, "audit-target-password", "setupToken",
                    "password_hash", "token");
        });
        assertThat(rows).extracting(row -> row.get("action"))
                .contains("USER_CREATED", "PASSWORD_RESET_REQUESTED", "USER_UPDATED");
    }

    @Test
    void selfRoleEscalationAndDuplicateUsernameAreRejectedGenerically() throws Exception {
        JsonNode self = createUser("self-escalation-" + UUID.randomUUID(), "Self Escalation", "VIEWER");
        setupPassword(self, "self-escalation-password");
        String selfId = self.path("user").path("id").asText();
        String selfUsername = self.path("user").path("username").asText();
        mvc.perform(patch("/api/v1/users/" + selfId + "/role")
                        .with(httpBasic(selfUsername, "self-escalation-password"))
                        .header("X-CKP-Request", "true")
                        .contentType("application/json").content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden());
        createUser("global-" + UUID.randomUUID(), "First", "VIEWER");
        String duplicate = "global-" + UUID.randomUUID();
        createUser(duplicate, "First organization", "VIEWER");
        UUID otherOrg = UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,?,?)").params(otherOrg, "Other", "").update();
        mvc.perform(post("/api/v1/users").with(httpBasic(adminUsername, ADMIN_PASSWORD))
                        .header("X-CKP-Request", "true").contentType("application/json")
                        .content(json.writeValueAsBytes(java.util.Map.of(
                                "username", duplicate, "displayName", "Second organization", "role", "VIEWER"))))
                .andExpect(status().isConflict());
    }

    @Test
    void passwordChangeRequiresCurrentPasswordAndInvalidatesPreviousCredential() throws Exception {
        JsonNode created = createUser("change-" + UUID.randomUUID(), "Change User", "OPERATOR");
        setupPassword(created, "initial-user-password");
        String username = created.path("user").path("username").asText();
        mvc.perform(post("/api/v1/me/change-password").with(httpBasic(username, "wrong-current-password"))
                        .header("X-CKP-Request", "true").contentType("application/json")
                        .content("{\"currentPassword\":\"wrong-current-password\",\"newPassword\":\"changed-user-password\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/me/change-password").with(httpBasic(username, "initial-user-password"))
                        .header("X-CKP-Request", "true").contentType("application/json")
                        .content("{\"currentPassword\":\"initial-user-password\",\"newPassword\":\"changed-user-password\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/me").with(httpBasic(username, "initial-user-password")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me").with(httpBasic(username, "changed-user-password")))
                .andExpect(status().isOk());
    }

    @Test
    void requestGuardAllowsConfiguredOriginWithRequiredHeaderForAnonymousSetup() throws Exception {
        mvc.perform(post("/api/v1/auth/password-setup").header("Origin", ALLOWED_ORIGIN)
                        .contentType("application/json").content("{\"token\":\"invalid\",\"newPassword\":\"long-enough-password\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/auth/password-setup").header("X-CKP-Request", "true")
                        .header("Origin", "https://untrusted.example").contentType("application/json")
                        .content("{\"token\":\"invalid\",\"newPassword\":\"long-enough-password\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/auth/password-setup").header("X-CKP-Request", "true")
                        .header("Origin", ALLOWED_ORIGIN).contentType("application/json")
                        .content("{\"token\":\"invalid\",\"newPassword\":\"long-enough-password\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createdUsersCannotBeAssignedInjectedOrganization() throws Exception {
        String username = "injection-" + UUID.randomUUID();
        String body = json.writeValueAsString(java.util.Map.of(
                "username", username, "displayName", "Injected", "role", "VIEWER",
                "organizationId", UUID.randomUUID().toString()));
        mvc.perform(admin(post("/api/v1/users").contentType("application/json").content(body)))
                .andExpect(status().isBadRequest());
        body = json.writeValueAsString(java.util.Map.of(
                "username", username, "displayName", "Injected", "role", "VIEWER",
                "organization_id", UUID.randomUUID().toString()));
        mvc.perform(admin(post("/api/v1/users").contentType("application/json").content(body)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void openApiDocumentsIdentityRoutesSecurityAndSafeUserSchema() throws Exception {
        JsonNode api = response(admin(get("/v3/api-docs")), 200);
        JsonNode paths = api.path("paths");
        assertThat(paths.has("/api/v1/users")).isTrue();
        assertThat(paths.has("/api/v1/users/{id}")).isTrue();
        assertThat(paths.has("/api/v1/me")).isTrue();
        assertThat(paths.has("/api/v1/me/change-password")).isTrue();
        assertThat(paths.has("/api/v1/auth/password-setup")).isTrue();

        JsonNode basicAuth = api.path("components").path("securitySchemes").path("basicAuth");
        assertThat(basicAuth.path("type").asText()).isEqualTo("http");
        assertThat(basicAuth.path("scheme").asText()).isEqualTo("basic");

        JsonNode passwordSetup = paths.path("/api/v1/auth/password-setup").path("post");
        assertThat(paths.path("/api/v1/users").path("post").path("responses").has("201")).isTrue();
        assertThat(paths.path("/api/v1/me/change-password").path("post").path("responses").has("204")).isTrue();
        assertThat(passwordSetup.path("responses").has("204")).isTrue();
        assertThat(passwordSetup.path("security").isArray()).isTrue();
        assertThat(passwordSetup.path("security")).isEmpty();
        boolean guardedHeaderRequired = false;
        for (JsonNode parameter : passwordSetup.path("parameters")) {
            if ("X-CKP-Request".equals(parameter.path("name").asText())
                    && "header".equals(parameter.path("in").asText())
                    && parameter.path("required").asBoolean()) {
                guardedHeaderRequired = true;
            }
        }
        assertThat(guardedHeaderRequired).isTrue();

        JsonNode schemas = api.path("components").path("schemas");
        JsonNode userView = schemas.path("UserView");
        if (userView.isMissingNode()) {
            for (var fields = schemas.fields(); fields.hasNext();) {
                var entry = fields.next();
                if (entry.getKey().endsWith("UserView")) {
                    userView = entry.getValue();
                    break;
                }
            }
        }
        assertThat(userView.isMissingNode()).isFalse();
        JsonNode userProperties = userView.path("properties");
        assertThat(userProperties.has("password_hash")).isFalse();
        assertThat(userProperties.has("setupToken")).isFalse();
        assertThat(userProperties.has("token")).isFalse();
        assertThat(userProperties.has("credentialVersion")).isFalse();
    }
}
