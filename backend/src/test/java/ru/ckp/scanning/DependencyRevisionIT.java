package ru.ckp.scanning;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.ckp.aggregation.AggregationService;
import ru.ckp.catalog.CatalogService;
import ru.ckp.documents.VeterinaryService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.RevisionService;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.RuleProfiles;
import ru.ckp.verification.VerificationService;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class DependencyRevisionIT {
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
    @Autowired ShipmentService shipments;
    @Autowired CatalogService catalog;
    @Autowired AggregationService aggregation;
    @Autowired VeterinaryService veterinary;
    @Autowired ScanService scanning;
    @Autowired VerificationService verification;
    @Autowired RevisionService revisions;
    @Autowired RuleProfiles profiles;
    @Autowired TransactionTemplate transactions;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    TenantPrincipal actor;
    ShipmentService.ShipmentView shipment;

    @BeforeEach void setup() {
        UUID org=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Dependency revisions','')").param(org).update();
        jdbc.sql("insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled) values (?,?,?,'Dependency Admin','unused','ADMIN',true)")
                .params(id,org,"deps-"+id).update();
        actor=new TenantPrincipal(id,org,"Dependency revisions","","deps-"+id,"unused","ADMIN");
        catalog.create(actor,DemoFixtures.catalog());
        shipment=shipments.create(actor,DemoFixtures.shipment("GOOD"));
    }

    @Test void importsStayBoundToRevisionAndSameNumbersMayBeImportedAgain() {
        var oldDocuments=veterinary.create(actor,shipment.id(),documents("VSD"));
        var oldPackages=aggregation.create(actor,shipment.id(),packages());
        assertThat(head().inputVersion()).isEqualTo(shipment.inputVersion()+2);
        shipment=shipments.revise(actor,shipment.id(),1L,"Исправление",DemoFixtures.shipment("GOOD"));
        assertThat(veterinary.list(actor.organizationId(),shipment.id())).isEmpty();
        assertThat(aggregation.get(actor.organizationId(),shipment.id()).packages()).isEmpty();
        assertThat(veterinary.list(actor.organizationId(),shipment.id(),1)).isEqualTo(oldDocuments);
        assertThat(aggregation.get(actor.organizationId(),shipment.id(),1)).isEqualTo(oldPackages);
        assertThat(veterinary.create(actor,shipment.id(),documents("VSD")).getFirst().documentId())
                .isNotEqualTo(oldDocuments.getFirst().documentId());
        assertThat(aggregation.create(actor,shipment.id(),packages()).packages().getFirst().id())
                .isNotEqualTo(oldPackages.packages().getFirst().id());
        assertThatThrownBy(() -> aggregation.get(UUID.randomUUID(),shipment.id(),1))
                .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(404));
        assertThatThrownBy(() -> veterinary.list(UUID.randomUUID(),shipment.id(),1))
                .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(404));
    }

    @Test void failedVeterinaryImportRollsBackEarlierLinesAuditAndVersion() {
        veterinary.create(actor,shipment.id(),documents("EXISTING"));
        var before=head(); long audit=count("audit_events");
        var input=new VeterinaryService.ImportInput(List.of(document("NEW"),document("EXISTING")));
        assertThatThrownBy(() -> veterinary.create(actor,shipment.id(),input)).isInstanceOf(ApiException.class);
        assertThat(head()).isEqualTo(before);
        assertThat(count("audit_events")).isEqualTo(audit);
        assertThat(veterinary.list(actor.organizationId(),shipment.id())).extracting(VeterinaryService.DocumentView::number)
                .containsExactly("EXISTING");
    }

    @Test void staleRevisionSessionRemainsReadableButCannotAppendOrAffectCurrentSamples() {
        var session=verifiedSession();
        var event=event("GROUP",DemoFixtures.GROUP);
        var old=scanning.append(actor,session.id(),event);
        shipment=shipments.revise(actor,shipment.id(),1L,"Исправление",DemoFixtures.shipment("GOOD"));
        var before=head();
        conflict(() -> scanning.append(actor,session.id(),event));
        conflict(() -> scanning.create(actor,shipment.id()));
        assertThat(head()).isEqualTo(before);
        assertThat(scanning.list(actor.organizationId(),shipment.id())).isEmpty();
        assertThat(scanning.list(actor.organizationId(),shipment.id(),1)).hasSize(1);
        assertThat(scanning.get(actor.organizationId(),session.id()).events()).isEqualTo(old.events());
        assertThat(scanning.get(actor.organizationId(),session.id()).digitalStatus()).isEqualTo("STALE");
        var next=verifiedSession();
        assertThat(next.shipmentRevision()).isEqualTo(2);
        assertThat(scanning.get(actor.organizationId(),session.id()).digitalStatus()).isEqualTo("STALE");
        assertThatThrownBy(() -> scanning.get(UUID.randomUUID(),session.id()))
                .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(404));
    }

    @Test void catalogChangeInvalidatesSessionsAndExcludesOldSamples() {
        var session=verifiedSession();
        var product=catalog.list(actor.organizationId()).getFirst();
        var input=new CatalogService.ProductInput(product.sku(),product.name()+" corrected",product.gtin(),product.unit(),
                product.productGroup(),product.veterinaryRequired(),product.barcodes());
        catalog.revise(actor,product.id(),new CatalogService.RevisionInput(product.currentRevision(),"Исправление",false,input));
        conflict(() -> scanning.append(actor,session.id(),event("GROUP",DemoFixtures.GROUP)));
        conflict(() -> scanning.create(actor,shipment.id()));
        assertThat(scanning.list(actor.organizationId(),shipment.id())).isEmpty();
        assertThat(scanning.list(actor.organizationId(),shipment.id(),1)).hasSize(1);
        assertThat(scanning.get(actor.organizationId(),session.id()).digitalStatus()).isEqualTo("STALE");
        var report=verification.run(actor,shipment.id());
        assertThat(report.snapshot().path("physicalSamples").size()).isZero();
        assertThat(scanning.create(actor,shipment.id()).catalogVersion()).isEqualTo(head().catalogVersion());
    }

    @Test void changedRulesWithoutVersionBumpInvalidateScanPrerequisite() {
        verification.run(actor,shipment.id());
        var override=new RuleProfiles.Profile();
        override.setDatesRequired(false);
        profiles.getOrganizations().put(actor.organizationId().toString(),Map.of("milk",override));
        try {
            conflict(() -> scanning.create(actor,shipment.id()));
            verification.run(actor,shipment.id());
            assertThat(scanning.create(actor,shipment.id()).shipmentRevision()).isEqualTo(1);
        } finally {
            profiles.getOrganizations().remove(actor.organizationId().toString());
        }
    }

    @Test void technicalReplayDoesNotDuplicateScanButRealRepeatedMarkingIsEvidence() throws Exception {
        verification.run(actor,shipment.id());
        String create="/api/v1/shipments/"+shipment.id()+"/scan-sessions";
        var first=json.readTree(mvc.perform(post(create).with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","create")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var afterCreate=head();
        var replay=json.readTree(mvc.perform(post(create).with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","create")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(replay).isEqualTo(first);
        assertThat(head()).isEqualTo(afterCreate);
        UUID id=UUID.fromString(first.path("id").asText());
        String events="/api/v1/scan-sessions/"+id+"/events";
        var group=event("GROUP",DemoFixtures.GROUP);
        var added=json.readTree(mvc.perform(post(events).with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","group").contentType("application/json").content(json.writeValueAsBytes(group)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var afterAppend=head(); long audit=count("audit_events");
        var repeated=json.readTree(mvc.perform(post(events).with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","group").contentType("application/json").content(json.writeValueAsBytes(group)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(repeated).isEqualTo(added);
        var persisted=json.valueToTree(scanning.get(actor.organizationId(),id));
        assertThat(persisted.path("id")).isEqualTo(added.path("id"));
        assertThat(persisted.path("shipmentId")).isEqualTo(added.path("shipmentId"));
        assertThat(persisted.path("events").size()).isEqualTo(1);
        assertThat(persisted.path("events").get(0).path("id")).isEqualTo(added.path("events").get(0).path("id"));
        assertThat(head()).isEqualTo(afterAppend);
        assertThat(count("audit_events")).isEqualTo(audit);
        mvc.perform(post(events).with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","group").contentType("application/json")
                .content(json.writeValueAsBytes(event("GROUP","different")))).andExpect(status().isConflict());
        assertThat(head()).isEqualTo(afterAppend);
        assertThat(scanning.get(actor.organizationId(),id).events()).hasSize(1);
        scanning.append(actor,id,event("UNIT",DemoFixtures.UNIT));
        var marking=event("MARKING",shipment.lines().getFirst().codes().getFirst().raw());
        scanning.append(actor,id,marking);
        scanning.append(actor,id,group);
        scanning.append(actor,id,event("UNIT",DemoFixtures.UNIT));
        var duplicate=scanning.append(actor,id,marking);
        assertThat(duplicate.events()).hasSize(6);
        assertThat(duplicate.events().getLast().status()).isEqualTo("HOLD");
        assertThat(duplicate.events().getLast().reason()).contains("уже сканировался");
    }

    @Test void rollbackAndArchivePreserveDependencyState() {
        var session=verifiedSession();
        var before=head(); long audit=count("audit_events");
        transactions.executeWithoutResult(tx -> {
            scanning.append(actor,session.id(),event("GROUP",DemoFixtures.GROUP));
            aggregation.create(actor,shipment.id(),packages());
            veterinary.create(actor,shipment.id(),documents("ROLLED-BACK"));
            tx.setRollbackOnly();
        });
        assertThat(head()).isEqualTo(before);
        assertThat(count("audit_events")).isEqualTo(audit);
        assertThat(scanning.get(actor.organizationId(),session.id()).events()).isEmpty();
        assertThat(aggregation.get(actor.organizationId(),shipment.id()).packages()).isEmpty();
        assertThat(veterinary.list(actor.organizationId(),shipment.id())).isEmpty();
        shipments.archive(actor,shipment.id(),1L);
        var archived=head();
        conflict(() -> scanning.append(actor,session.id(),event("GROUP",DemoFixtures.GROUP)));
        conflict(() -> scanning.create(actor,shipment.id()));
        conflict(() -> aggregation.create(actor,shipment.id(),packages()));
        conflict(() -> veterinary.create(actor,shipment.id(),documents("ARCHIVED")));
        assertThat(head()).isEqualTo(archived);
        assertThat(scanning.get(actor.organizationId(),session.id()).digitalStatus()).isEqualTo("STALE");
    }

    @Test void historicalDependencyEndpointsAreRevisionAndTenantScoped() throws Exception {
        veterinary.create(actor,shipment.id(),documents("HISTORY"));
        aggregation.create(actor,shipment.id(),packages());
        verifiedSession();
        shipment=shipments.revise(actor,shipment.id(),1L,"Следующая версия",DemoFixtures.shipment("GOOD"));
        var foreign=new TenantPrincipal(UUID.randomUUID(),UUID.randomUUID(),"Foreign","","foreign","unused","VIEWER");
        for (String endpoint:List.of("veterinary-documents","aggregation","scan-sessions")) {
            String path="/api/v1/shipments/"+shipment.id()+"/"+endpoint;
            var result=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                    .param("revision","1").with(user(actor))).andExpect(status().isOk()).andReturn();
            var payload=json.readTree(result.getResponse().getContentAsString());
            assertThat(endpoint.equals("aggregation")?payload.path("packages").size():payload.size()).isEqualTo(1);
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                    .param("revision","999").with(user(actor))).andExpect(status().isNotFound());
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                    .param("revision","1").with(user(foreign))).andExpect(status().isNotFound());
        }
    }

    private ScanService.SessionView verifiedSession() {
        verification.run(actor,shipment.id());
        return scanning.create(actor,shipment.id());
    }
    private RevisionService.Head head() { return revisions.head(actor.organizationId(),shipment.id()); }
    private ScanService.EventInput event(String step,String raw) {
        return new ScanService.EventInput(shipment.lines().getFirst().id(),step,raw);
    }
    private VeterinaryService.ImportInput documents(String number) {
        return new VeterinaryService.ImportInput(List.of(document(number)));
    }
    private VeterinaryService.DocumentInput document(String number) {
        var line=shipment.lines().getFirst();
        return new VeterinaryService.DocumentInput(number,line.batchNumber(),line.sku(),BigDecimal.ONE,line.unit(),
                line.productionDate(),line.expiryDate(),"Sender","Recipient","Sender site","Recipient site","ACTIVE");
    }
    private AggregationService.ImportInput packages() {
        return new AggregationService.ImportInput(List.of(new AggregationService.PackageInput("BOX","KITU",
                shipment.lines().getFirst().codes().stream().map(c -> new AggregationService.ContentInput("CODE",c.raw())).toList())));
    }
    private long count(String table) {
        return jdbc.sql("select count(*) from "+table+" where organization_id=?").param(actor.organizationId()).query(Long.class).single();
    }
    private void conflict(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(409));
    }
}
