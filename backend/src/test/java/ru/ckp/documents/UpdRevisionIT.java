package ru.ckp.documents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.ckp.catalog.CatalogService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.RevisionService;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.VerificationService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class UpdRevisionIT {
    private static PostgreSQLContainer<?> container;
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        String external=System.getenv("CKP_TEST_DATABASE_URL");
        if (external==null || external.isBlank()) {
            container=new PostgreSQLContainer<>("postgres:17-alpine"); container.start();
            properties.add("spring.datasource.url",container::getJdbcUrl);
            properties.add("spring.datasource.username",container::getUsername);
            properties.add("spring.datasource.password",container::getPassword);
        } else {
            properties.add("spring.datasource.url",()->external);
            properties.add("spring.datasource.username",()->System.getenv().getOrDefault("CKP_TEST_DATABASE_USER","ckp_test"));
            properties.add("spring.datasource.password",()->System.getenv().getOrDefault("CKP_TEST_DATABASE_PASSWORD",""));
        }
    }
    @AfterAll static void stopContainer() { if (container!=null) container.stop(); }
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;
    @Autowired UpdService upd;
    @Autowired ShipmentService shipments;
    @Autowired CatalogService catalog;
    @Autowired RevisionService revisions;
    @Autowired VerificationService verification;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    TenantPrincipal actor;
    ShipmentService.ShipmentView shipment;

    @BeforeEach void setup() {
        UUID org=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'UPD revisions test','')").param(org).update();
        jdbc.sql("insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled) values (?,?,?,?,'unused','ADMIN',true)")
                .params(id,org,"upd-revision-"+id,"UPD Revision Admin").update();
        actor=new TenantPrincipal(id,org,"UPD revisions test","","upd-revision-"+id,"unused","ADMIN");
        catalog.create(actor,DemoFixtures.catalog());
        shipment=shipments.create(actor,DemoFixtures.shipment("GOOD"));
    }
    private String url() { return "/api/v1/shipments/"+shipment.id()+"/upd"; }
    private UpdService.Input input(String number) {
        var line=shipment.lines().getFirst();
        return new UpdService.Input(number,shipment.plannedShipDate(),List.of(new UpdService.Line("1",line.sku(),null,line.quantity(),line.unit(),
                List.of(new UpdService.Group(null,line.batchNumber(),false,line.codes().stream()
                        .map(c -> new UpdService.Identifier("CODE",c.raw())).toList())))));
    }
    private UpdService.RevisionInput revision(long expected,long expectedShipment,String number) {
        return new UpdService.RevisionInput(expected,expectedShipment,"Исправление "+number,input(number),null);
    }
    private UpdService.Document postRevision(String key,UpdService.RevisionInput input) throws Exception {
        String body=mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                        .header("Idempotency-Key",key).contentType("application/json").content(json.writeValueAsBytes(input)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readValue(body,UpdService.Document.class);
    }
    private String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test void appendOnlyHistoryReplaysAndCanonicalOriginals() throws Exception {
        var before=revisions.head(actor.organizationId(),shipment.id());
        var request=revision(0,1,"Первый");
        var first=postRevision("first",request);
        assertThat(postRevision("first",request)).isEqualTo(first);
        assertThat(first.revision()).isEqualTo(1);
        assertThat(first.shipmentRevision()).isEqualTo(1);
        assertThat(first.createdBy()).isEqualTo(actor.userId());
        assertThat(first.previousId()).isNull();
        assertThat(first.sha256()).isEqualTo(hash(json.writeValueAsBytes(request.document())));
        var second=postRevision("second",revision(1,1,"Второй"));
        assertThat(second.revision()).isEqualTo(2);
        assertThat(second.previousId()).isEqualTo(first.id());
        assertThat(upd.get(actor.organizationId(),shipment.id(),1)).isEqualTo(first);
        assertThat(upd.list(actor.organizationId(),shipment.id())).containsExactly(second);
        assertThat(revisions.head(actor.organizationId(),shipment.id()).inputVersion()).isEqualTo(before.inputVersion()+2);
        assertThat(revisions.head(actor.organizationId(),shipment.id()).revision()).isEqualTo(before.revision());
        mvc.perform(get(url()+"/revisions?page=0&size=1").with(user(actor))).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(1)).andExpect(jsonPath("$.items[0].revision").value(2));
        mvc.perform(get(url()+"/revisions?page=1&size=1").with(user(actor))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(first.id().toString()));
        mvc.perform(get(url()+"/revisions/1").with(user(actor))).andExpect(status().isOk())
                .andExpect(jsonPath("$.document.number").value("Первый"));
        mvc.perform(get(url()+"/revisions/1/original").with(user(actor))).andExpect(status().isOk())
                .andExpect(content().contentType("application/octet-stream"))
                .andExpect(header().string("X-Content-Type-Options","nosniff"))
                .andExpect(content().bytes(json.writeValueAsBytes(request.document())));
        mvc.perform(get(url()+"/"+first.id()+"/original").with(user(actor))).andExpect(status().isOk())
                .andExpect(content().bytes(json.writeValueAsBytes(request.document())));
        assertThat(jdbc.sql("select count(*) from audit_events where organization_id=? and action='UPD_REVISION_IMPORTED'")
                .param(actor.organizationId()).query(Integer.class).single()).isEqualTo(2);
        var metadata=json.readTree(jdbc.sql("""
                select metadata::text from audit_events
                where organization_id=? and entity_id=? and action='UPD_REVISION_IMPORTED'
                """).params(actor.organizationId(),second.id()).query(String.class).single());
        assertThat(metadata.path("previousRevision").asText()).isEqualTo("1");
        assertThat(metadata.path("newRevision").asText()).isEqualTo("2");
        assertThat(metadata.path("reason").asText()).isEqualTo(second.reason());
        assertThat(metadata.path("sha256").asText()).isEqualTo(second.sha256());
    }

    @Test void legacyCreateOnlyEndpointsSupportReplayButCannotReplaceExistingDocument() throws Exception {
        byte[] request=json.writeValueAsBytes(input("legacy"));
        String first=mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true")
                        .header("Idempotency-Key","legacy").contentType("application/json").content(request))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String replay=mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true")
                        .header("Idempotency-Key","legacy").contentType("application/json").content(request))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(replay)).isEqualTo(json.readTree(first));
        mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true")
                        .contentType("application/json").content(request))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("UPD_EXISTS"));
        mvc.perform(post(url()+"/xml").with(user(actor)).header("X-CKP-Request","true")
                        .contentType("application/json").content("{\"base64\":\"eA==\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("UPD_EXISTS"));
        assertThat(postRevision("revision",revision(1,1,"replacement")).revision()).isEqualTo(2);
    }

    @Test void xmlRevisionsPreserveBytesAndPreviousJson() throws Exception {
        var first=upd.create(actor,shipment.id(),input("json"));
        byte[] xml=UpdXmlParserTest.xml("<НомСредИдентТов><КИЗ>010460123456789321DEMO0001</КИЗ></НомСредИдентТов>")
                .getBytes(StandardCharsets.UTF_8);
        var request=new UpdService.RevisionInput(1L,1L,"XML correction",null,Base64.getEncoder().encodeToString(xml));
        var second=postRevision("xml",request);
        assertThat(second.format()).isEqualTo("FNS_5_03");
        assertThat(second.sha256()).isEqualTo(hash(xml));
        assertThat(second.previousId()).isEqualTo(first.id());
        mvc.perform(get(url()+"/revisions/2/original").with(user(actor))).andExpect(status().isOk())
                .andExpect(content().contentType("application/octet-stream")).andExpect(content().bytes(xml));
        assertThat(upd.originalById(actor.organizationId(),shipment.id(),first.id()))
                .isEqualTo(json.writeValueAsBytes(first.document()));
    }

    @Test void staleVersionsConflictingKeysAndInvalidFormatsHaveNoSideEffects() throws Exception {
        postRevision("first",revision(0,1,"first"));
        var before=revisions.head(actor.organizationId(),shipment.id());
        mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                        .header("Idempotency-Key","first").contentType("application/json").content(json.writeValueAsBytes(revision(1,1,"different"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        for (var stale:List.of(revision(0,1,"stale document"),revision(1,2,"stale shipment")))
            mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                            .header("Idempotency-Key",UUID.randomUUID()).contentType("application/json").content(json.writeValueAsBytes(stale)))
                    .andExpect(status().isConflict());
        var invalid=List.of(
                new UpdService.RevisionInput(1L,1L,null,null,null),
                new UpdService.RevisionInput(1L,1L,null,input("both"),"eA=="),
                new UpdService.RevisionInput(1L,1L,null,null,"not base64"),
                new UpdService.RevisionInput(1L,1L,null,null,"eA=="),
                new UpdService.RevisionInput(-1L,1L,null,input("negative"),null),
                new UpdService.RevisionInput(1L,1L,null,input("missing reason"),null),
                new UpdService.RevisionInput(1L,1L,"   ",input("blank reason"),null),
                new UpdService.RevisionInput(1L,1L,"x".repeat(1001),input("reason"),null));
        for (var request:invalid)
            mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                            .header("Idempotency-Key",UUID.randomUUID()).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(status().isBadRequest());
        mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                        .contentType("application/json").content(json.writeValueAsBytes(revision(1,1,"missing key"))))
                .andExpect(status().isBadRequest());
        mvc.perform(get(url()+"/revisions?size=101").with(user(actor))).andExpect(status().isBadRequest());
        mvc.perform(get(url()+"/revisions?page=-1").with(user(actor))).andExpect(status().isBadRequest());
        assertThat(upd.history(actor.organizationId(),shipment.id(),0,50).total()).isEqualTo(1);
        assertThat(revisions.head(actor.organizationId(),shipment.id())).isEqualTo(before);
        // A failed optimistic attempt does not consume its key.
        var request=revision(1,2,"retry");
        mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                        .header("Idempotency-Key","retry").contentType("application/json").content(json.writeValueAsBytes(request)))
                .andExpect(status().isConflict());
        assertThat(postRevision("retry",revision(1,1,"retry")).revision()).isEqualTo(2);
    }

    @Test void shipmentCorrectionKeepsLatestUpdAndReevaluatesItWithoutReupload() {
        var first=upd.create(actor,shipment.id(),input("unchanged UPD"));
        var before=verification.run(actor,shipment.id());
        assertThat(before.status()).isEqualTo("PASS");
        var corrected=new ShipmentService.ShipmentInput(shipment.reference(),shipment.manufacturer(),shipment.plannedShipDate(),
                shipment.lines().stream().map(line -> new ShipmentService.LineInput(line.sku(),line.batchNumber(),
                        line.productionDate(),line.expiryDate(),line.quantity().add(java.math.BigDecimal.ONE),line.unit(),
                        line.unitBarcode(),line.groupBarcode(),line.codes().stream()
                        .map(code -> new ShipmentService.CodeInput(code.raw())).toList())).toList());
        shipments.revise(actor,shipment.id(),1L,"Исправление количества",corrected);
        assertThat(upd.list(actor.organizationId(),shipment.id())).containsExactly(first);
        var after=verification.run(actor,shipment.id());
        assertThat(after.status()).isEqualTo("HOLD");
        assertThat(after.snapshot().path("updDocuments").get(0).path("id").asText()).isEqualTo(first.id().toString());
        assertThat(after.results()).noneMatch(f -> f.ruleId().equals("UPD_PRESENT") && f.status().equals("INCOMPLETE"));
        assertThat(verification.get(actor.organizationId(),before.id()).snapshot()).isEqualTo(before.snapshot());
        var second=upd.createRevision(actor,shipment.id(),revision(1,2,"still valid UPD"));
        assertThat(second.revision()).isEqualTo(2);
        assertThat(second.shipmentRevision()).isEqualTo(2);
    }

    @Test void concurrentRevisionsHaveOneWinnerAndNoGaps() throws Exception {
        upd.create(actor,shipment.id(),input("first"));
        var request=revision(1,1,"concurrent");
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(2)) {
            Callable<Integer> attempt=() -> {
                start.await();
                try { upd.createRevision(actor,shipment.id(),request); return 200; }
                catch (ApiException e) { return e.status.value(); }
            };
            var first=executor.submit(attempt); var second=executor.submit(attempt); start.countDown();
            assertThat(List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(upd.history(actor.organizationId(),shipment.id(),0,50).items())
                .extracting(UpdService.Document::revision).containsExactly(2L,1L);
    }

    @Test void archivedShipmentRejectsImportsButPreservesHistory() throws Exception {
        var first=upd.create(actor,shipment.id(),input("first"));
        jdbc.sql("update shipments set archived_at=current_timestamp where id=?").param(shipment.id()).update();
        mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                        .header("Idempotency-Key","archived").contentType("application/json").content(json.writeValueAsBytes(revision(1,1,"archived"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SHIPMENT_ARCHIVED"));
        mvc.perform(post(url()).with(user(actor)).header("X-CKP-Request","true")
                        .contentType("application/json").content(json.writeValueAsBytes(input("archived"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SHIPMENT_ARCHIVED"));
        assertThat(upd.list(actor.organizationId(),shipment.id())).containsExactly(first);
        mvc.perform(get(url()+"/revisions/1/original").with(user(actor))).andExpect(status().isOk());
    }

    @Test void databaseRejectsHistoryMutationAndUnknownShipmentRevision() {
        var first=upd.create(actor,shipment.id(),input("immutable first"));
        var second=upd.createRevision(actor,shipment.id(),revision(1,1,"immutable second"));
        assertThatThrownBy(()->jdbc.sql("update upd_documents set payload='{}' where id=?").param(first.id()).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("UPD revision history is immutable");
        assertThatThrownBy(()->jdbc.sql("delete from upd_documents where id=?").param(first.id()).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("UPD revision history is immutable");
        assertThatThrownBy(()->jdbc.sql("""
                insert into upd_documents(id,organization_id,shipment_id,source,format,received_at,imported_by,payload,sha256,
                                          revision,shipment_revision,previous_id)
                values (?,?,?,'MANUFACTURER_IMPORT','CKP_JSON',current_timestamp,?,'{}',?,3,999,?)
                """).params(UUID.randomUUID(),actor.organizationId(),shipment.id(),actor.userId(),second.sha256(),second.id()).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("upd_documents_shipment_revision_fk");
        assertThat(upd.get(actor.organizationId(),shipment.id(),1)).isEqualTo(first);
        assertThat(upd.history(actor.organizationId(),shipment.id(),0,50).items()).containsExactly(second,first);
    }

    @Test void migrationFromV5PreservesJsonAndXmlOriginalsAndBackfillsRevisionLinks() throws Exception {
        String schema="upd_migration_"+UUID.randomUUID().toString().replace("-","");
        UUID org=UUID.randomUUID(),author=UUID.randomUUID();
        UUID jsonShipment=UUID.randomUUID(),xmlShipment=UUID.randomUUID();
        UUID jsonDocument=UUID.randomUUID(),xmlDocument=UUID.randomUUID();
        String jsonPayload=json.writeValueAsString(input("Legacy JSON"));
        byte[] xml=UpdXmlParserTest.xml("<НомСредИдентТов><КИЗ>010460123456789321DEMO0001</КИЗ></НомСредИдентТов>")
                .getBytes(StandardCharsets.UTF_8);
        String xmlPayload=json.writeValueAsString(UpdXmlParser.parse(xml));
        String jsonHash=hash(jsonPayload.getBytes(StandardCharsets.UTF_8)),xmlHash=hash(xml);
        var receivedAt=Instant.parse("2026-11-17T12:34:56.123456Z");
        jdbc.sql("create schema "+schema).update();
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("5").load().migrate();
            jdbc.sql("insert into "+schema+".organizations(id,name,inn) values (?,'Legacy UPD','')").param(org).update();
            jdbc.sql("insert into "+schema+"""
                    .app_users(id,organization_id,username,display_name,password_hash,role,enabled)
                    values (?,?,'legacy-upd','Legacy author','unused','ADMIN',true)
                    """).params(author,org).update();
            for (UUID shipmentId:List.of(jsonShipment,xmlShipment))
                jdbc.sql("insert into "+schema+"""
                        .shipments(id,organization_id,reference,manufacturer,planned_ship_date,created_at,source)
                        values (?,?,'Legacy shipment','Manufacturer','2026-11-18',?,'MANUFACTURER_IMPORT')
                        """).params(shipmentId,org,Timestamp.from(receivedAt)).update();
            jdbc.sql("insert into "+schema+"""
                    .upd_documents(id,organization_id,shipment_id,source,format,received_at,imported_by,payload)
                    values (?,?,?,'MANUFACTURER_IMPORT','CKP_JSON',?,?,?)
                    """).params(jsonDocument,org,jsonShipment,Timestamp.from(receivedAt),author,jsonPayload).update();
            jdbc.sql("insert into "+schema+"""
                    .upd_documents(id,organization_id,shipment_id,source,format,received_at,imported_by,payload,raw_xml,sha256)
                    values (?,?,?,'MANUFACTURER_IMPORT','FNS_5_03',?,?,?,?,?)
                    """).params(xmlDocument,org,xmlShipment,Timestamp.from(receivedAt),author,xmlPayload,xml,xmlHash).update();

            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("9").load().migrate();
            for (UUID documentId:List.of(jsonDocument,xmlDocument)) {
                boolean isJson=documentId.equals(jsonDocument);
                jdbc.sql("select * from "+schema+".upd_documents where id=?").param(documentId).query((rs,n)-> {
                    assertThat(rs.getObject("organization_id",UUID.class)).isEqualTo(org);
                    assertThat(rs.getObject("shipment_id",UUID.class)).isEqualTo(isJson?jsonShipment:xmlShipment);
                    assertThat(rs.getObject("imported_by",UUID.class)).isEqualTo(author);
                    assertThat(rs.getString("source")).isEqualTo("MANUFACTURER_IMPORT");
                    assertThat(rs.getString("format")).isEqualTo(isJson?"CKP_JSON":"FNS_5_03");
                    assertThat(rs.getTimestamp("received_at").toInstant()).isEqualTo(receivedAt);
                    assertThat(rs.getString("payload")).isEqualTo(isJson?jsonPayload:xmlPayload);
                    assertThat(rs.getBytes("raw_xml")).isEqualTo(isJson?null:xml);
                    assertThat(rs.getString("sha256")).isEqualTo(isJson?jsonHash:xmlHash);
                    assertThat(rs.getLong("revision")).isEqualTo(1);
                    assertThat(rs.getLong("shipment_revision")).isEqualTo(1);
                    assertThat(rs.getObject("previous_id")).isNull();
                    assertThat(rs.getString("reason")).isNull();
                    return true;
                }).single();
            }
            assertThat(jdbc.sql("select count(*) from "+schema+"""
                    .upd_documents d join
                    """+schema+"""
                    .shipment_revisions r on r.organization_id=d.organization_id
                        and r.shipment_id=d.shipment_id and r.revision=d.shipment_revision
                    """).query(Integer.class).single()).isEqualTo(2);
            assertThatThrownBy(()->jdbc.sql("update "+schema+".upd_documents set sha256=sha256 where id=?").param(jsonDocument).update())
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("UPD revision history is immutable");
            assertThatThrownBy(()->jdbc.sql("delete from "+schema+".upd_documents where id=?").param(xmlDocument).update())
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("UPD revision history is immutable");
        } finally {
            jdbc.sql("drop schema "+schema+" cascade").update();
        }
    }

    @Test void tenantAndShipmentBoundariesApplyToHistoryOriginalsAndPreviousForeignKey() throws Exception {
        var first=upd.create(actor,shipment.id(),input("owner"));
        String ownerUrl=url();
        var owner=actor; var owned=shipment;
        setup();
        for (String suffix:List.of("","/revisions","/revisions/1","/revisions/1/original","/"+first.id()+"/original"))
            mvc.perform(get(ownerUrl+suffix).with(user(actor))).andExpect(status().isNotFound());
        mvc.perform(post(ownerUrl+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                        .header("Idempotency-Key","foreign").contentType("application/json").content(json.writeValueAsBytes(revision(1,1,"foreign"))))
                .andExpect(status().isNotFound());
        mvc.perform(get(url()+"/"+first.id()+"/original").with(user(actor))).andExpect(status().isNotFound());
        var other=upd.create(actor,shipment.id(),input("other"));
        assertThatThrownBy(()->jdbc.sql("""
                insert into upd_documents(id,organization_id,shipment_id,source,format,received_at,imported_by,payload,sha256,
                                          revision,shipment_revision,previous_id)
                values (?,?,?,'MANUFACTURER_IMPORT','CKP_JSON',current_timestamp,?,'{}',?,2,1,?)
                """).params(UUID.randomUUID(),actor.organizationId(),shipment.id(),actor.userId(),other.sha256(),first.id()).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(upd.get(owner.organizationId(),owned.id(),1)).isEqualTo(first);
        var viewer=new TenantPrincipal(actor.userId(),actor.organizationId(),"UPD test","",actor.username(),"unused","VIEWER");
        mvc.perform(post(url()+"/revisions").with(user(viewer)).header("X-CKP-Request","true")
                        .header("Idempotency-Key","viewer").contentType("application/json").content(json.writeValueAsBytes(revision(1,1,"viewer"))))
                .andExpect(status().isForbidden());
        mvc.perform(get(url()+"/revisions").with(user(viewer))).andExpect(status().isOk());
        mvc.perform(get(url()+"/revisions/1/original").with(user(viewer))).andExpect(status().isOk());
    }
}
