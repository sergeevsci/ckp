package ru.ckp.documents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.ckp.catalog.CatalogService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.VerificationService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class UpdIT {
    private static PostgreSQLContainer<?> container;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        String external=System.getenv("CKP_TEST_DATABASE_URL");
        if (external==null || external.isBlank()) {
            container=new PostgreSQLContainer<>("postgres:17-alpine"); container.start();
            properties.add("spring.datasource.url",container::getJdbcUrl); properties.add("spring.datasource.username",container::getUsername);
            properties.add("spring.datasource.password",container::getPassword);
        } else {
            properties.add("spring.datasource.url",()->external);
            properties.add("spring.datasource.username",()->System.getenv().getOrDefault("CKP_TEST_DATABASE_USER","ckp_test"));
            properties.add("spring.datasource.password",()->System.getenv().getOrDefault("CKP_TEST_DATABASE_PASSWORD",""));
        }
    }
    @AfterAll static void stopContainer() { if (container!=null) container.stop(); }
    @Autowired JdbcClient jdbc;
    @Autowired UpdService upd;
    @Autowired ShipmentService shipments;
    @Autowired CatalogService catalog;
    @Autowired VerificationService verification;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    TenantPrincipal actor;
    ShipmentService.ShipmentView shipment;
    @BeforeEach void setup() {
        UUID org=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'UPD test','')").param(org).update();
        jdbc.sql("insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled) values (?,?,?,?,'unused','ADMIN',true)")
                .params(id,org,"upd-"+id,"UPD Test Admin").update();
        actor=new TenantPrincipal(id,org,"UPD test","","upd-"+id,"unused","ADMIN");
        catalog.create(actor,DemoFixtures.catalog());
        shipment=shipments.create(actor,DemoFixtures.shipment("GOOD"));
    }
    private String url() { return "/api/v1/shipments/"+shipment.id()+"/upd"; }
    private UpdService.Input input() {
        var line=shipment.lines().getFirst();
        return new UpdService.Input("Тест-УПД",shipment.plannedShipDate(),List.of(new UpdService.Line("1",line.sku(),null,line.quantity(),line.unit(),
                List.of(new UpdService.Group(null,line.batchNumber(),false,line.codes().stream().map(c -> new UpdService.Identifier("CODE",c.raw())).toList())))));
    }
    @Test void importAndNewReportDoNotRewriteOldSnapshot() throws Exception {
        var before=verification.run(actor,shipment.id());
        assertThat(before.status()).isEqualTo("INCOMPLETE");
        assertThat(before.snapshot().path("updDocuments")).isEmpty();
        var imported=mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(input())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.source").value("MANUFACTURER_IMPORT"))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readValue(imported,UpdService.Document.class)).isEqualTo(upd.list(actor.organizationId(),shipment.id()).getFirst());
        mvc.perform(get(url()).with(user(actor))).andExpect(status().isOk()).andExpect(jsonPath("$[0].document.lines[0].groups[0].identifiers.length()").value(2));
        var after=verification.run(actor,shipment.id());
        assertThat(after.status()).isEqualTo("PASS");
        assertThat(after.realReadiness()).isEqualTo("INCOMPLETE");
        assertThat(after.snapshot().path("updDocuments")).hasSize(1);
        assertThat(verification.get(actor.organizationId(),before.id())).isEqualTo(before);
        assertThat(verification.get(actor.organizationId(),after.id())).isEqualTo(after);
        assertThat(jdbc.sql("select count(*) from audit_events where organization_id=? and action='UPD_IMPORT'").param(actor.organizationId()).query(Integer.class).single()).isEqualTo(1);
        mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(input()))).andExpect(status().isConflict());
    }
    @Test void xmlIsPersistedByteForByteAndIncludedInVerificationAsParsedEvidence() throws Exception {
        byte[] xml=UpdXmlParserTest.xml("<НомСредИдентТов><КИЗ>010460123456789321DEMO0001</КИЗ><КИЗ>010460123456789321DEMO0002</КИЗ></НомСредИдентТов>")
                .replace("КодТов=\"MILK\"","КодТов=\"DEMO-MILK\"").getBytes(StandardCharsets.UTF_8);
        mvc.perform(post(url()+"/xml").with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                        .content(json.writeValueAsBytes(new UpdService.XmlInput(Base64.getEncoder().encodeToString(xml)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.format").value("FNS_5_03"));
        assertThat(jdbc.sql("select raw_xml from upd_documents where shipment_id=?").param(shipment.id()).query((rs,n)->rs.getBytes(1)).single()).isEqualTo(xml);
        assertThat(upd.list(actor.organizationId(),shipment.id()).getFirst().sha256()).hasSize(64);
        assertThat(verification.run(actor,shipment.id()).status()).isEqualTo("PASS");
    }
    @Test void tenantBoundariesAndDatabaseForeignKeys() throws Exception {
        var owner=actor; var owned=shipment; var path=url();
        upd.create(actor,shipment.id(),input());
        setup();
        mvc.perform(get(path).with(user(actor))).andExpect(status().isNotFound());
        mvc.perform(post(path).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(input()))).andExpect(status().isNotFound());
        mvc.perform(post(path+"/xml").with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content("{\"base64\":\"invalid\"}")).andExpect(status().isNotFound());
        assertThatThrownBy(() -> jdbc.sql("""
                insert into upd_documents(id,organization_id,shipment_id,source,format,received_at,imported_by,payload)
                values (?,?,?,'MANUFACTURER_IMPORT','CKP_JSON',current_timestamp,?,'{}')
                """).params(UUID.randomUUID(),actor.organizationId(),owned.id(),actor.userId()).update())
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(upd.list(owner.organizationId(),owned.id())).hasSize(1);
    }
    @Test void roleOriginAndUnknownAuthorityFieldsAreRejected() throws Exception {
        var viewer=new TenantPrincipal(actor.userId(),actor.organizationId(),"UPD test","",actor.username(),"unused","VIEWER");
        mvc.perform(post(url()).with(user(viewer)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(input()))).andExpect(status().isForbidden());
        mvc.perform(get(url()).with(user(viewer))).andExpect(status().isOk());
        mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true").header("Origin","https://foreign.invalid").contentType("application/json").content(json.writeValueAsBytes(input()))).andExpect(status().isForbidden());
        var node=json.valueToTree(input()); ((com.fasterxml.jackson.databind.node.ObjectNode)node).put("source","TRUE_API");
        mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(node))).andExpect(status().isBadRequest());
        assertThat(upd.list(actor.organizationId(),shipment.id())).isEmpty();
    }
    @Test void malformedXmlAndDtdDoNotPersistAnything() throws Exception {
        for (String xml:List.of("not xml",UpdXmlParserTest.xml("").replace("<Файл","<!DOCTYPE Файл SYSTEM 'http://127.0.0.1:9/no'><Файл")))
            mvc.perform(post(url()+"/xml").with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                    .content(json.writeValueAsBytes(new UpdService.XmlInput(Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8)))))).andExpect(status().isBadRequest());
        assertThat(upd.list(actor.organizationId(),shipment.id())).isEmpty();
    }
    @Test void duplicateEvidenceIsSavedButStructuralLimitsAreRejected() throws Exception {
        var line=input().lines().getFirst(); var duplicate=new UpdService.Identifier("CODE",line.groups().getFirst().identifiers().getFirst().raw());
        var changed=new UpdService.Line("1",line.sku(),null,line.quantity(),line.unit(),List.of(new UpdService.Group(null,null,false,List.of(duplicate,duplicate))));
        var badStructure=new UpdService.Input("test",input().date(),List.of(changed,changed));
        mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(badStructure))).andExpect(status().isBadRequest());
        assertThat(upd.list(actor.organizationId(),shipment.id())).isEmpty();
        upd.create(actor,shipment.id(),new UpdService.Input("test",input().date(),List.of(changed)));
        assertThat(upd.list(actor.organizationId(),shipment.id()).getFirst().document().lines().getFirst().groups().getFirst().identifiers()).hasSize(2);
        assertThat(verification.run(actor,shipment.id()).status()).isEqualTo("HOLD");
    }
    @Test void concurrentImportsHaveOneWinner() throws Exception {
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(2)) {
            Callable<Integer> attempt=() -> {
                start.await();
                try { upd.create(actor,shipment.id(),input()); return 200; }
                catch (ApiException e) { return e.status.value(); }
            };
            var first=executor.submit(attempt); var second=executor.submit(attempt); start.countDown();
            assertThat(List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(upd.list(actor.organizationId(),shipment.id())).hasSize(1);
    }
}
