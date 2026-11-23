package ru.ckp.verification;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.ckp.catalog.CatalogService;
import ru.ckp.documents.UpdService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.integration.chz.*;
import ru.ckp.shared.RevisionService;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** PostgreSQL revision contracts, with real synthetic evidence except while explicitly blocking a remote call. */
@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class VerificationRevisionIT {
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
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @Autowired ShipmentService shipments;
    @Autowired CatalogService catalog;
    @Autowired UpdService upd;
    @Autowired RevisionService revisions;
    @Autowired VerificationService verification;
    @Autowired ShipmentIssues issues;
    @Autowired RuleProfiles profiles;
    @MockitoBean ChzGateway chz;
    private final MockChzGateway synthetic=new MockChzGateway();
    TenantPrincipal actor;
    ShipmentService.ShipmentView shipment;

    @BeforeEach void setup() {
        when(chz.mode()).thenReturn(synthetic.mode());
        when(chz.check(any(AccessContext.class),anyList())).thenAnswer(invocation ->
                synthetic.check(invocation.getArgument(0),invocation.getArgument(1)));
        actor=newActor();
        catalog.create(actor,DemoFixtures.catalog());
        shipment=shipments.create(actor,DemoFixtures.shipment("GOOD"));
        upd.create(actor,shipment.id(),document("Initial UPD"));
    }
    private TenantPrincipal newActor() {
        UUID org=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Verification revision test','')").param(org).update();
        jdbc.sql("""
                insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled)
                values (?,?,?,'Verification Admin','unused','ADMIN',true)
                """).params(id,org,"verification-revision-"+id).update();
        return new TenantPrincipal(id,org,"Verification revision test","","verification-revision-"+id,"unused","ADMIN");
    }
    private String url() { return "/api/v1/shipments/"+shipment.id(); }
    private UpdService.Input document(String number) {
        var line=shipment.lines().getFirst();
        return new UpdService.Input(number,shipment.plannedShipDate(),List.of(
                new UpdService.Line("1",line.sku(),null,BigDecimal.valueOf(line.codes().size()),line.unit(),
                        List.of(new UpdService.Group(null,line.batchNumber(),false,line.codes().stream()
                                .map(c -> new UpdService.Identifier("CODE",c.raw())).toList())))));
    }
    private ShipmentService.ShipmentInput correction() {
        var good=DemoFixtures.shipment("GOOD");
        return new ShipmentService.ShipmentInput(shipment.reference(),shipment.manufacturer(),shipment.plannedShipDate(),good.lines());
    }
    private String storedSnapshot(UUID report) {
        return jdbc.sql("select snapshot from verification_runs where organization_id=? and id=?")
                .params(actor.organizationId(),report).query(String.class).single();
    }
    private byte[] reportBytes(UUID report,String suffix) throws Exception {
        return mvc.perform(get("/api/v1/verifications/"+report+suffix).with(user(actor)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    }
    private void assertFreshness(String expected,UUID report) {
        var state=verification.state(actor.organizationId(),shipment.id());
        assertThat(state.freshness()).isEqualTo(expected);
        assertThat(state.lastVerificationId()).isEqualTo(report);
        assertThat(state.lifecycle()).isEqualTo("CURRENT".equals(expected)?"CHECKED":"DRAFT");
        assertThat(verification.states(actor.organizationId(),shipment.id()))
                .filteredOn(s -> s.id().equals(report)).singleElement()
                .satisfies(s -> assertThat(s.freshness()).isEqualTo(expected));
    }

    @Test void snapshotAndStoredRunReferenceExactlyTheInputsThatWereChecked() throws Exception {
        var head=revisions.head(actor.organizationId(),shipment.id());
        var report=verification.run(actor,shipment.id());
        assertThat(report.status()).isEqualTo("PASS");
        assertThat(report.mode()).isEqualTo("MOCK");
        var inputs=report.snapshot().path("inputs");
        assertThat(inputs.path("shipmentRevision").longValue()).isEqualTo(head.revision());
        assertThat(inputs.path("inputVersion").longValue()).isEqualTo(head.inputVersion());
        assertThat(inputs.path("catalogVersion").longValue()).isEqualTo(head.catalogVersion());
        assertThat(inputs.path("fingerprint").asText()).matches("[0-9a-f]{64}");
        assertThat(jdbc.sql("""
                select shipment_revision,input_version,catalog_version,input_fingerprint
                from verification_runs where organization_id=? and id=?
                """).params(actor.organizationId(),report.id())
                .query((rs,n) -> List.<Object>of(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4))).single())
                .containsExactly(head.revision(),head.inputVersion(),head.catalogVersion(),inputs.path("fingerprint").asText());
        assertThat(json.treeToValue(report.snapshot().path("shipment"),ShipmentService.ShipmentView.class))
                .usingRecursiveComparison().ignoringFields("inputVersion")
                .withComparatorForType(BigDecimal::compareTo,BigDecimal.class)
                .isEqualTo(shipments.revision(actor.organizationId(),shipment.id(),head.revision()));
        // UPD import advances inputVersion without rewriting the original shipment revision.
        assertThat(report.snapshot().path("shipment").path("inputVersion").longValue()).isEqualTo(head.inputVersion());
        var products=json.readerForListOf(CatalogService.ProductView.class)
                .<List<CatalogService.ProductView>>readValue(report.snapshot().path("catalog"));
        assertThat(products).containsExactlyInAnyOrderElementsOf(catalog.list(actor.organizationId()));
        assertThat(report.snapshot().path("updDocuments").get(0).path("id").asText())
                .isEqualTo(upd.get(actor.organizationId(),shipment.id(),1).id().toString());
        assertThat(report.snapshot().path("updDocuments").get(0).path("revision").longValue()).isEqualTo(1);
        assertThat(report.snapshot().path("chzEvidence").size()).isEqualTo(2);
        var line=shipment.lines().getFirst();
        assertThat(report.results()).anySatisfy(f -> {
            assertThat(f.ruleId()).isEqualTo("QUANTITY");
            assertThat(f.objectId()).isEqualTo(line.id().toString());
            assertThat(f.status()).isEqualTo("PASS");
        });
        assertThat(verification.get(actor.organizationId(),report.id())).isEqualTo(report);
        assertFreshness("CURRENT",report.id());
        assertThat(revisions.head(actor.organizationId(),shipment.id())).isEqualTo(head);
    }

    @Test void fixingQuantityMakesOldReportStaleAndRetainsItsHoldAndExactBytes() throws Exception {
        shipment=shipments.create(actor,DemoFixtures.shipment("BAD_QUANTITY"));
        upd.create(actor,shipment.id(),document("Correct code quantities"));
        var before=verification.run(actor,shipment.id());
        assertThat(before.status()).isEqualTo("HOLD");
        assertThat(before.results()).anyMatch(f -> f.ruleId().equals("QUANTITY") && f.status().equals("HOLD"));
        var oldIssues=issues.list(actor.organizationId(),shipment.id(),0,100,"HOLD","","","QUANTITY");
        assertThat(oldIssues).singleElement().satisfies(issue -> {
            assertThat(issue.shipmentRevision()).isEqualTo(1);
            assertThat(issue.lineId()).isEqualTo(shipment.lines().getFirst().id().toString());
            assertThat(issue.expected()).isEqualTo(2);
        });
        String stored=storedSnapshot(before.id());
        byte[] report=reportBytes(before.id(),"/report"),csv=reportBytes(before.id(),"/report.csv");
        shipments.revise(actor,shipment.id(),1L,"Correct quantity from 3 to 2",correction());
        assertFreshness("STALE",before.id());
        assertThat(verification.latestStatus(actor.organizationId(),shipment.id())).isEqualTo("STALE");
        assertThat(issues.list(actor.organizationId(),shipment.id(),0,100,"HOLD","","","QUANTITY")).isEqualTo(oldIssues);
        var after=verification.run(actor,shipment.id());
        assertThat(after.status()).isEqualTo("PASS");
        assertThat(after.results()).anyMatch(f -> f.ruleId().equals("QUANTITY") && f.status().equals("PASS"));
        assertThat(after.results()).noneMatch(f -> f.status().equals("HOLD"));
        assertThat(after.snapshot().path("inputs").path("shipmentRevision").longValue()).isEqualTo(2);
        assertThat(after.snapshot().path("shipment").path("lines").get(0).path("id").asText())
                .isNotEqualTo(shipment.lines().getFirst().id().toString());
        assertThat(issues.list(actor.organizationId(),shipment.id(),0,100,"","","","QUANTITY")).isEmpty();
        assertThat(verification.state(actor.organizationId(),shipment.id()).issueCount()).isZero();
        assertFreshness("CURRENT",after.id());
        assertThat(verification.states(actor.organizationId(),shipment.id())).contains(
                new VerificationService.RunState(before.id(),1L,"STALE"),
                new VerificationService.RunState(after.id(),2L,"CURRENT"));
        assertThat(verification.get(actor.organizationId(),before.id())).isEqualTo(before);
        assertThat(storedSnapshot(before.id())).isEqualTo(stored);
        assertThat(reportBytes(before.id(),"/report")).isEqualTo(report);
        assertThat(reportBytes(before.id(),"/report.csv")).isEqualTo(csv);
    }

    @Test void repeatedChecksOfSameInputsAreAllCurrent() {
        var head=revisions.head(actor.organizationId(),shipment.id());
        var first=verification.run(actor,shipment.id());
        var second=verification.run(actor,shipment.id());
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.snapshot().path("inputs")).isEqualTo(first.snapshot().path("inputs"));
        assertThat(verification.states(actor.organizationId(),shipment.id())).containsExactlyInAnyOrder(
                new VerificationService.RunState(first.id(),head.revision(),"CURRENT"),
                new VerificationService.RunState(second.id(),head.revision(),"CURRENT"));
        assertFreshness("CURRENT",second.id());
        assertThat(verification.get(actor.organizationId(),first.id())).isEqualTo(first);
        assertThat(revisions.head(actor.organizationId(),shipment.id())).isEqualTo(head);
    }

    @Test void catalogCorrectionInvalidatesReportAndNextRunCapturesNewProductRevision() {
        var before=verification.run(actor,shipment.id());
        var head=revisions.head(actor.organizationId(),shipment.id());
        String stored=storedSnapshot(before.id());
        var product=catalog.list(actor.organizationId()).stream().filter(p -> p.sku().equals("DEMO-MILK")).findFirst().orElseThrow();
        catalog.revise(actor,product.id(),new CatalogService.RevisionInput(product.currentRevision(),"Correct unit",false,
                new CatalogService.ProductInput(product.sku(),product.name(),product.gtin(),"KG",product.productGroup(),
                        product.veterinaryRequired(),product.barcodes())));
        assertFreshness("STALE",before.id());
        var changed=revisions.head(actor.organizationId(),shipment.id());
        assertThat(changed.revision()).isEqualTo(head.revision());
        assertThat(changed.catalogVersion()).isEqualTo(head.catalogVersion()+1);
        var after=verification.run(actor,shipment.id());
        assertThat(after.results()).anyMatch(f -> f.ruleId().equals("UNIT") && f.status().equals("HOLD"));
        assertThat(after.snapshot().path("inputs").path("catalogVersion").longValue()).isEqualTo(changed.catalogVersion());
        var updated=after.snapshot().path("catalog");
        assertThat(updated.findValues("currentRevision")).anyMatch(v -> v.longValue()==2);
        assertFreshness("CURRENT",after.id());
        assertThat(verification.get(actor.organizationId(),before.id())).isEqualTo(before);
        assertThat(storedSnapshot(before.id())).isEqualTo(stored);
    }

    @Test void updCorrectionInvalidatesReportWithoutChangingShipmentRevision() {
        var before=verification.run(actor,shipment.id());
        var head=revisions.head(actor.organizationId(),shipment.id());
        var oldDocument=upd.get(actor.organizationId(),shipment.id(),1);
        var replacement=upd.createRevision(actor,shipment.id(),
                new UpdService.RevisionInput(1L,1L,"Correct UPD number",document("Corrected UPD"),null));
        assertFreshness("STALE",before.id());
        var changed=revisions.head(actor.organizationId(),shipment.id());
        assertThat(changed.revision()).isEqualTo(head.revision());
        assertThat(changed.inputVersion()).isEqualTo(head.inputVersion()+1);
        var after=verification.run(actor,shipment.id());
        assertThat(after.snapshot().path("updDocuments").get(0).path("id").asText()).isEqualTo(replacement.id().toString());
        assertThat(after.snapshot().path("updDocuments").get(0).path("revision").longValue()).isEqualTo(2);
        assertThat(before.snapshot().path("updDocuments").get(0).path("id").asText()).isEqualTo(oldDocument.id().toString());
        assertThat(verification.get(actor.organizationId(),before.id())).isEqualTo(before);
        assertFreshness("CURRENT",after.id());
    }

    @Test void configurationChangeInvalidatesFingerprintEvenWithUnchangedVersionCounters() {
        var before=verification.run(actor,shipment.id());
        var head=revisions.head(actor.organizationId(),shipment.id());
        var override=new RuleProfiles.Profile();
        override.setAllowedStatuses(Set.of());
        override.setBlockedStatuses(Set.of("INTRODUCED"));
        profiles.getOrganizations().put(actor.organizationId().toString(),Map.of("milk",override));
        try {
            assertThat(revisions.head(actor.organizationId(),shipment.id())).isEqualTo(head);
            assertFreshness("STALE",before.id());
            var after=verification.run(actor,shipment.id());
            assertThat(after.ruleVersion()).isEqualTo(before.ruleVersion());
            assertThat(after.snapshot().path("inputs").path("fingerprint"))
                    .isNotEqualTo(before.snapshot().path("inputs").path("fingerprint"));
            assertThat(after.results()).anyMatch(f -> f.ruleId().equals("CHZ_STATUS") && f.status().equals("HOLD"));
            assertThat(after.snapshot().path("ruleProfiles").path("groups").path("milk").path("allowedStatuses")).isEmpty();
            assertThat(verification.get(actor.organizationId(),before.id())).isEqualTo(before);
            assertFreshness("CURRENT",after.id());
        } finally {
            profiles.getOrganizations().remove(actor.organizationId().toString());
        }
    }

    @Test void editWhileRemoteCheckIsBlockedReturns409AndDoesNotPersistMixedReport() throws Exception {
        var before=verification.run(actor,shipment.id());
        String stored=storedSnapshot(before.id());
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        when(chz.check(any(AccessContext.class),anyList())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(20,TimeUnit.SECONDS)) throw new IllegalStateException("Test did not release gateway");
            return synthetic.check(invocation.getArgument(0),invocation.getArgument(1));
        });
        var executor=Executors.newFixedThreadPool(2);
        try {
            var checking=executor.submit(() -> mvc.perform(post(url()+"/verifications").with(user(actor))
                    .header("X-CKP-Request","true")).andReturn().getResponse());
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var edited=executor.submit(() -> shipments.revise(actor,shipment.id(),1L,"Edit during remote check",correction()));
            assertThat(edited.get(10,TimeUnit.SECONDS).currentRevision()).isEqualTo(2);
            release.countDown();
            var response=checking.get(10,TimeUnit.SECONDS);
            assertThat(response.getStatus()).isEqualTo(409);
            assertThat(json.readTree(response.getContentAsByteArray()).path("code").asText()).isEqualTo("INPUTS_CHANGED");
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(verification.list(actor.organizationId(),shipment.id())).containsExactly(before);
        assertThat(jdbc.sql("select count(*) from verification_runs where organization_id=? and shipment_id=?")
                .params(actor.organizationId(),shipment.id()).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from verification_results where organization_id=?")
                .param(actor.organizationId()).query(Long.class).single()).isEqualTo(before.results().size());
        assertThat(jdbc.sql("""
                select count(*) from audit_events where organization_id=? and action in ('VERIFICATION_RUN','VERIFICATION_RESTARTED')
                """).param(actor.organizationId()).query(Long.class).single()).isEqualTo(1);
        assertThat(storedSnapshot(before.id())).isEqualTo(stored);
        assertFreshness("STALE",before.id());
        var retry=verification.run(actor,shipment.id());
        assertThat(retry.snapshot().path("inputs").path("shipmentRevision").longValue()).isEqualTo(2);
        assertFreshness("CURRENT",retry.id());
    }

    @Test void stateIssuesHistoryAndReportsAreTenantScoped() throws Exception {
        shipments.revise(actor,shipment.id(),1L,"Quantity discrepancy",DemoFixtures.shipment("BAD_QUANTITY"));
        var report=verification.run(actor,shipment.id());
        assertThat(issues.list(actor.organizationId(),shipment.id(),0,100,"","","","")).isNotEmpty();
        var foreign=newActor();
        for (String path:List.of(url()+"/state",url()+"/verification-state",url()+"/issues",url()+"/verifications",
                "/api/v1/verifications/"+report.id(),"/api/v1/verifications/"+report.id()+"/report",
                "/api/v1/verifications/"+report.id()+"/report.csv")) {
            mvc.perform(get(path).with(user(actor))).andExpect(status().isOk());
            mvc.perform(get(path).with(user(foreign))).andExpect(status().isNotFound());
        }
        mvc.perform(post(url()+"/verifications").with(user(foreign)).header("X-CKP-Request","true"))
                .andExpect(status().isNotFound());
        assertThat(verification.get(actor.organizationId(),report.id())).isEqualTo(report);
    }

    @Test void archivedShipmentCannotBeCheckedAndRetainsReadableReport() throws Exception {
        var report=verification.run(actor,shipment.id());
        shipments.archive(actor,shipment.id(),1L);
        clearInvocations(chz);
        mvc.perform(post(url()+"/verifications").with(user(actor)).header("X-CKP-Request","true"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SHIPMENT_ARCHIVED"));
        verify(chz,never()).check(any(),anyList());
        assertThat(verification.state(actor.organizationId(),shipment.id()).lifecycle()).isEqualTo("ARCHIVED");
        assertThat(verification.latestStatus(actor.organizationId(),shipment.id())).isEqualTo("ARCHIVED");
        assertThat(verification.list(actor.organizationId(),shipment.id())).containsExactly(report);
        assertThat(verification.get(actor.organizationId(),report.id())).isEqualTo(report);
    }
}
