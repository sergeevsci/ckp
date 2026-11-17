package ru.ckp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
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
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real PostgreSQL via Testcontainers, or explicitly supplied isolated external test database. Never H2. */
@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class CoreFlowIT {
    private static PostgreSQLContainer<?> container;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        String external=System.getenv("CKP_TEST_DATABASE_URL");
        if (external==null || external.isBlank()) {
            container=new PostgreSQLContainer<>("postgres:17-alpine"); container.start();
            properties.add("spring.datasource.url",container::getJdbcUrl); properties.add("spring.datasource.username",container::getUsername); properties.add("spring.datasource.password",container::getPassword);
        } else {
            properties.add("spring.datasource.url",()->external);
            properties.add("spring.datasource.username",()->System.getenv().getOrDefault("CKP_TEST_DATABASE_USER","ckp_test"));
            properties.add("spring.datasource.password",()->System.getenv().getOrDefault("CKP_TEST_DATABASE_PASSWORD",""));
        }
    }
    @AfterAll static void stopContainer() { if(container!=null) container.stop(); }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired PasswordEncoder passwords;
    String username;
    UUID org;
    private static final String PASSWORD="test-only-user-password";
    @BeforeEach void user() {
        org=UUID.randomUUID(); username="test-"+org;
        jdbc.sql("insert into organizations(id,name,inn) values (?,?,'')").params(org,"Test organization").update();
        jdbc.sql("insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled) values (?,?,?,?,?, 'ADMIN',true)")
                .params(UUID.randomUUID(),org,username,"Core Flow Admin",passwords.encode(PASSWORD)).update();
    }
    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder request) { return request.with(httpBasic(username,PASSWORD)).header("X-CKP-Request","true"); }
    private JsonNode call(MockHttpServletRequestBuilder request,int expected) throws Exception {
        String response=mvc.perform(auth(request)).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return json.readTree(response);
    }
    private JsonNode demo(String scenario) throws Exception { return call(post("/api/v1/demo/"+scenario),201); }
    @Test void completeFlowPersistsReportAndBlocksTenantAccess() throws Exception {
        var shipment=demo("GOOD"); String shipmentId=shipment.get("id").asText();
        var report=call(post("/api/v1/shipments/"+shipmentId+"/verifications"),201);
        assertThat(report.path("status").asText()).isEqualTo("PASS");
        assertThat(report.path("realReadiness").asText()).isEqualTo("INCOMPLETE");
        assertThat(report.path("mode").asText()).isEqualTo("MOCK");
        assertThat(report.path("snapshot").path("shipment").path("lines").size()).isEqualTo(1);
        String reportId=report.get("id").asText();
        assertThat(call(get("/api/v1/verifications/"+reportId+"/report"),200)).isEqualTo(report);
        assertThat(jdbc.sql("select count(*) from verification_results where organization_id=?").param(org).query(Long.class).single()).isGreaterThan(0);
        mvc.perform(auth(get("/api/v1/verifications/"+reportId+"/report.csv"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("text/csv"));
        String owner=username; user();
        call(get("/api/v1/shipments/"+shipmentId),404);
        call(post("/api/v1/shipments/"+shipmentId+"/verifications"),404);
        call(get("/api/v1/verifications/"+reportId),404);
        assertThat(call(get("/api/v1/shipments"),200)).isEmpty();
        assertThat(username).isNotEqualTo(owner);
    }
    @Test void errorAndUnavailableScenariosRemainDistinct() throws Exception {
        for (var expected:new String[][]{{"BAD_STATUS","HOLD"},{"DUPLICATE","HOLD"},{"UNAVAILABLE","INCOMPLETE"},{"MISSING_VSD","HOLD"}}) {
            String id=demo(expected[0]).get("id").asText();
            assertThat(call(post("/api/v1/shipments/"+id+"/verifications"),201).path("status").asText()).isEqualTo(expected[1]);
        }
    }
    @Test void unknownCatalogAndUnknownAuthorityFieldsCannotPass() throws Exception {
        var input=DemoFixtures.shipment("GOOD");
        var shipment=call(post("/api/v1/shipments/import").contentType("application/json").content(json.writeValueAsBytes(input)),201);
        assertThat(call(post("/api/v1/shipments/"+shipment.get("id").asText()+"/verifications"),201).path("status").asText()).isEqualTo("INCOMPLETE");
        var injected=json.valueToTree(input); ((com.fasterxml.jackson.databind.node.ObjectNode)injected).put("organizationId",UUID.randomUUID().toString());
        call(post("/api/v1/shipments/import").contentType("application/json").content(json.writeValueAsBytes(injected)),400);
    }
    @Test void authOriginRoleAndBodyLimitsAreEnforced() throws Exception {
        mvc.perform(get("/api/v1/shipments")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/demo/GOOD").with(httpBasic(username,PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(auth(post("/api/v1/demo/GOOD")).header("Origin","https://untrusted.example")).andExpect(status().isForbidden());
        mvc.perform(auth(post("/api/v1/shipments/import")).contentType("application/json").content(new byte[5*1024*1024+1])).andExpect(status().isPayloadTooLarge());
        jdbc.sql("update app_users set role='VIEWER' where username=?").param(username).update();
        mvc.perform(auth(post("/api/v1/demo/GOOD"))).andExpect(status().isForbidden());
        mvc.perform(auth(get("/api/v1/shipments"))).andExpect(status().isOk());
    }
    @Test void databaseRejectsCrossTenantParentEvenWithValidIds() throws Exception {
        var s=demo("GOOD"); UUID shipmentId=UUID.fromString(s.path("id").asText()); UUID foreignOrg=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Other','')").param(foreignOrg).update();
        assertThatThrownBy(() -> jdbc.sql("""
                insert into verification_runs(id,organization_id,shipment_id,mode,status,real_readiness,execution_state,rule_version,checked_at,snapshot,limitations)
                values (?,?,?,'MOCK','PASS','INCOMPLETE','COMPLETED','test',current_timestamp,'{}','[]')
                """).params(UUID.randomUUID(),foreignOrg,shipmentId).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    @Test void multiBatchPersistedWithoutOverwritingDates() throws Exception {
        var s=demo("MULTI_BATCH"); var loaded=call(get("/api/v1/shipments/"+s.path("id").asText()),200);
        assertThat(loaded.path("lines").get(0).path("productionDate").asText()).isEqualTo("2026-10-12");
        assertThat(loaded.path("lines").get(1).path("productionDate").asText()).isEqualTo("2026-10-15");
        assertThat(loaded.path("lines").get(0).path("codes").size()).isEqualTo(25);
        assertThat(loaded.path("lines").get(1).path("codes").size()).isEqualTo(40);
    }
    @Test void twoPhysicalSamplesAndFailedScanArePersistedAndTenantScoped() throws Exception {
        var shipment=demo("GOOD"); String id=shipment.path("id").asText();
        call(post("/api/v1/shipments/"+id+"/scan-sessions"),400);
        call(post("/api/v1/shipments/"+id+"/verifications"),201);
        var session=call(post("/api/v1/shipments/"+id+"/scan-sessions"),200);
        String sessionId=session.path("id").asText(); String lineId=shipment.path("lines").get(0).path("id").asText();
        JsonNode result=null;
        for (int i=1;i<=2;i++) for(var scan:new String[][]{{"GROUP",DemoFixtures.GROUP},{"UNIT",DemoFixtures.UNIT},{"MARKING",DemoFixtures.code("DEMO000"+i).raw()}}) {
            result=call(post("/api/v1/scan-sessions/"+sessionId+"/events").contentType("application/json")
                    .content(json.writeValueAsBytes(java.util.Map.of("lineId",lineId,"step",scan[0],"raw",scan[1]))),200);
        }
        assertThat(result.path("status").asText()).isEqualTo("PASS");
        assertThat(result.path("events").size()).isEqualTo(6);
        assertThat(result.path("scope").asText()).isEqualTo("SAMPLE_ONLY");
        result=call(post("/api/v1/scan-sessions/"+sessionId+"/events").contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("lineId",lineId,"step","GROUP","raw","WRONG-BOX"))),200);
        assertThat(result.path("status").asText()).isEqualTo("HOLD");
        assertThat(call(get("/api/v1/scan-sessions/"+sessionId),200).path("events").size()).isEqualTo(7);
        var combined=call(post("/api/v1/shipments/"+id+"/verifications"),201);
        assertThat(combined.path("digitalStatus").asText()).isEqualTo("PASS");
        assertThat(combined.path("sampleStatus").asText()).isEqualTo("HOLD");
        assertThat(combined.path("status").asText()).isEqualTo("HOLD");
        assertThat(combined.path("snapshot").path("physicalSamples").get(0).path("events").size()).isEqualTo(7);
        user(); call(get("/api/v1/scan-sessions/"+sessionId),404);
        call(post("/api/v1/scan-sessions/"+sessionId+"/events").contentType("application/json")
                .content(json.writeValueAsBytes(java.util.Map.of("lineId",lineId,"step","GROUP","raw","x"))),404);
    }
    @Test void veterinaryImportIsUntrustedAndBatchMismatchBlocks() throws Exception {
        var s=demo("VSD_BATCH_MISMATCH"); String id=s.path("id").asText();
        var docs=call(get("/api/v1/shipments/"+id+"/veterinary-documents"),200);
        assertThat(docs.size()).isEqualTo(1);
        assertThat(docs.get(0).path("source").asText()).isEqualTo("MANUFACTURER_IMPORT");
        assertThat(docs.get(0).path("authoritativeStatus").asText()).isEqualTo("UNKNOWN");
        var report=call(post("/api/v1/shipments/"+id+"/verifications"),201);
        assertThat(report.path("status").asText()).isEqualTo("HOLD");
        user(); call(get("/api/v1/shipments/"+id+"/veterinary-documents"),404);
    }
    @Test void optionalAggregationIsIncludedInImmutableReport() throws Exception {
        for (var scenario:new String[]{"MULTI_BATCH","INVALID_AGGREGATION"}) {
            var shipment=demo(scenario); String id=shipment.path("id").asText();
            var report=call(post("/api/v1/shipments/"+id+"/verifications"),201);
            assertThat(report.path("status").asText()).isEqualTo(scenario.equals("MULTI_BATCH")?"PASS":"HOLD");
            assertThat(report.path("snapshot").path("aggregation").path("packages").size()).isEqualTo(1);
            assertThat(report.path("snapshot").path("aggregation").path("packages").get(0).path("children").size()).isEqualTo(scenario.equals("MULTI_BATCH")?25:26);
        }
    }
}
