package ru.ckp.catalog;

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
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.VerificationService;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class ProductRevisionIT {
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
    @Autowired CatalogService catalog;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ShipmentService shipments;
    @Autowired VerificationService verification;
    @Autowired DataSource dataSource;
    TenantPrincipal actor;

    @BeforeEach void setup() {
        UUID org=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Catalog test','')").param(org).update();
        jdbc.sql("insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled) values (?,?,?,?,'unused','ADMIN',true)")
                .params(id,org,"catalog-"+id,"Catalog Admin").update();
        actor=new TenantPrincipal(id,org,"Catalog test","","catalog-"+id,"unused","ADMIN");
    }
    private CatalogService.ProductInput input(String sku,String gtin,String barcode) {
        return new CatalogService.ProductInput(sku,"Name",gtin,"PCS","milk",false,
                List.of(new CatalogService.BarcodeInput("UNIT",barcode,"EXACT")));
    }
    private CatalogService.ProductView create(String sku,String barcode) {
        return catalog.create(actor,new CatalogService.CatalogInput(List.of(input(sku,"04607012345677",barcode)))).getFirst();
    }
    private CatalogService.RevisionInput correction(CatalogService.ProductView product,long expected) {
        return new CatalogService.RevisionInput(expected,"Исправление карточки",false,
                new CatalogService.ProductInput(product.sku(),"Corrected",product.gtin(),"KG","dairy",true,product.barcodes()));
    }
    private String url(UUID id) { return "/api/v1/products/"+id+"/revisions"; }
    private long version() {
        return jdbc.sql("select catalog_version from organizations where id=?").param(actor.organizationId()).query(Long.class).single();
    }
    private long count(String table) {
        return jdbc.sql("select count(*) from "+table+" where organization_id=?").param(actor.organizationId()).query(Long.class).single();
    }

    @Test void everyImportedCardHasIndependentSnapshotAndCorrectionRetainsIdentityAndBarcodes() {
        var first=create("A","BAR-A");
        var second=create("B","BAR-B");
        var before=catalog.revision(actor.organizationId(),first.id(),1);
        assertThat(before.data()).isEqualTo(first);
        assertThat(before.createdBy()).isEqualTo(actor.userId());
        assertThat(before.reason()).isEqualTo("MANUFACTURER_IMPORT");
        assertThat(version()).isEqualTo(3);
        var changed=catalog.revise(actor,first.id(),correction(first,1));
        assertThat(changed.revision()).isEqualTo(2);
        assertThat(changed.data().id()).isEqualTo(first.id());
        assertThat(changed.data().sku()).isEqualTo(first.sku());
        assertThat(changed.data().barcodes()).isEqualTo(first.barcodes());
        assertThat(changed.data().unit()).isEqualTo("KG");
        assertThat(changed.data().productGroup()).isEqualTo("dairy");
        assertThat(changed.data().veterinaryRequired()).isTrue();
        assertThat(changed.data().currentRevision()).isEqualTo(2);
        assertThat(catalog.revision(actor.organizationId(),first.id(),1)).isEqualTo(before);
        assertThat(catalog.revision(actor.organizationId(),first.id(),2)).isEqualTo(changed);
        assertThat(catalog.revisions(actor.organizationId(),second.id(),0,50)).hasSize(1);
        assertThat(catalog.list(actor.organizationId())).contains(changed.data(),second);
        assertThat(count("product_revisions")).isEqualTo(3);
        assertThat(version()).isEqualTo(4);
        assertThat(jdbc.sql("select count(*) from audit_events where organization_id=? and action='PRODUCT_REVISION_CREATED'")
                .param(actor.organizationId()).query(Long.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("""
                select count(*) from audit_events where organization_id=? and entity_id=? and action='PRODUCT_REVISION_CREATED'
                and metadata->>'previousRevision'='1' and metadata->>'newRevision'='2' and metadata->>'reason'='Исправление карточки'
                """).params(actor.organizationId(),first.id()).query(Long.class).single()).isEqualTo(1);
    }

    @Test void rejectedCorrectionsAndFailedImportsRollBackVersionsSnapshotsAuditAndBarcodes() {
        var first=create("A","BAR-A");
        create("B","BAR-B");
        long version=version(),audits=count("audit_events");
        assertThatThrownBy(() -> catalog.revise(actor,first.id(),new CatalogService.RevisionInput(1L,"rename",false,
                input("OTHER",first.gtin(),"BAR-A")))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> catalog.revise(actor,first.id(),new CatalogService.RevisionInput(1L,"gtin",false,
                input("A","04607012345684","BAR-A")))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> catalog.revise(actor,first.id(),new CatalogService.RevisionInput(1L,"duplicate barcode",false,
                input("A",first.gtin(),"BAR-B")))).isInstanceOf(DataIntegrityViolationException.class);
        var batch=new CatalogService.CatalogInput(List.of(input("C",first.gtin(),"BAR-C"),input("D",first.gtin(),"BAR-B")));
        assertThatThrownBy(() -> catalog.create(actor,batch)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(version()).isEqualTo(version);
        assertThat(count("audit_events")).isEqualTo(audits);
        assertThat(count("products")).isEqualTo(2);
        assertThat(count("product_barcodes")).isEqualTo(2);
        assertThat(count("product_revisions")).isEqualTo(2);
        assertThat(catalog.list(actor.organizationId())).contains(first);
        var changed=catalog.revise(actor,first.id(),new CatalogService.RevisionInput(1L,"GTIN typo confirmed",true,
                input("A","04607012345684","BAR-NEW")));
        assertThat(changed.data().gtin()).isEqualTo("04607012345684");
        assertThat(catalog.revision(actor.organizationId(),first.id(),1).data()).isEqualTo(first);
        // Released current barcode may be assigned elsewhere; its historical occurrence remains intact.
        create("C","BAR-A");
    }

    @Test void tenantBoundariesAuthorForeignKeysAndImmutableDatabaseHistory() throws Exception {
        var product=create("A","BAR-A");
        var owner=actor;
        setup();
        mvc.perform(get(url(product.id())).with(user(actor))).andExpect(status().isNotFound());
        mvc.perform(get(url(product.id())+"/1").with(user(actor))).andExpect(status().isNotFound());
        mvc.perform(post(url(product.id())).with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                .content(json.writeValueAsBytes(correction(product,1)))).andExpect(status().isNotFound());
        assertThatThrownBy(() -> jdbc.sql("""
                insert into product_revisions(organization_id,product_id,revision,snapshot,created_at,created_by,reason)
                values (?,?,2,'{}',current_timestamp,?,'foreign author')
                """).params(owner.organizationId(),product.id(),actor.userId()).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("""
                insert into product_revisions(organization_id,product_id,revision,snapshot,created_at,created_by,reason)
                values (?,?,2,'{}',current_timestamp,?,'foreign product')
                """).params(actor.organizationId(),product.id(),actor.userId()).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("update product_revisions set reason='changed' where product_id=?")
                .param(product.id()).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("delete from product_revisions where product_id=?")
                .param(product.id()).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(catalog.revision(owner.organizationId(),product.id(),1).data()).isEqualTo(product);
    }

    @Test void apiRequiresExplicitVersionReasonAndGtinIntentAndOnlyAdminCanCorrect() throws Exception {
        var product=create("A","BAR-A");
        for (String role:List.of("VIEWER","OPERATOR")) {
            var reader=new TenantPrincipal(actor.userId(),actor.organizationId(),actor.organizationName(),"",actor.username(),"unused",role);
            mvc.perform(post(url(product.id())).with(user(reader)).header("X-CKP-Request","true").contentType("application/json")
                    .content(json.writeValueAsBytes(correction(product,1)))).andExpect(status().isForbidden());
            mvc.perform(get(url(product.id())).with(user(reader))).andExpect(status().isOk());
            assertThatThrownBy(() -> catalog.revise(reader,product.id(),correction(product,1)))
                    .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(403));
        }
        for (String field:List.of("expectedRevision","reason","gtinCorrection")) {
            var invalid=json.valueToTree(correction(product,1));
            ((com.fasterxml.jackson.databind.node.ObjectNode)invalid).remove(field);
            mvc.perform(post(url(product.id())).with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                    .content(json.writeValueAsBytes(invalid))).andExpect(status().isBadRequest());
        }
        var fractional=json.valueToTree(correction(product,1));
        ((com.fasterxml.jackson.databind.node.ObjectNode)fractional).put("expectedRevision",1.5);
        mvc.perform(post(url(product.id())).with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                .content(json.writeValueAsBytes(fractional))).andExpect(status().isBadRequest());
        mvc.perform(post(url(product.id())).with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                .content(json.writeValueAsBytes(correction(product,1)))).andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2)).andExpect(jsonPath("$.data.currentRevision").value(2));
        mvc.perform(post(url(product.id())).with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                .content(json.writeValueAsBytes(correction(product,1)))).andExpect(status().isConflict());
        mvc.perform(get(url(product.id())+"?page=0&size=1").with(user(actor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].revision").value(2)).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(url(product.id())+"?page=1&size=1").with(user(actor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].revision").value(1));
        mvc.perform(get(url(product.id())+"/99").with(user(actor))).andExpect(status().isNotFound());
        for (String query:List.of("?page=-1","?size=0","?size=101")) {
            mvc.perform(get(url(product.id())+query).with(user(actor))).andExpect(status().isBadRequest());
        }
    }

    @Test void concurrentCorrectionsHaveOneWinnerAndOneVersionBump() throws Exception {
        var product=create("A","BAR-A");
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(2)) {
            Callable<Integer> attempt=() -> {
                start.await();
                try { catalog.revise(actor,product.id(),correction(product,1)); return 200; }
                catch (ApiException e) { return e.status.value(); }
            };
            var first=executor.submit(attempt); var second=executor.submit(attempt); start.countDown();
            assertThat(List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(version()).isEqualTo(3);
        assertThat(count("product_revisions")).isEqualTo(2);
    }

    @Test void correctionsDoNotRewriteExistingVerificationReport() {
        var products=catalog.create(actor,DemoFixtures.catalog());
        var shipment=shipments.create(actor,DemoFixtures.shipment("GOOD"));
        var before=verification.run(actor,shipment.id());
        String stored=jdbc.sql("select snapshot from verification_runs where id=?").param(before.id()).query(String.class).single();
        var product=products.getFirst();
        catalog.revise(actor,product.id(),correction(product,1));
        assertThat(jdbc.sql("select snapshot from verification_runs where id=?").param(before.id()).query(String.class).single()).isEqualTo(stored);
        assertThat(verification.get(actor.organizationId(),before.id()).snapshot()).isEqualTo(before.snapshot());
    }

    @Test void migrationBackfillsLegacyCardsWithBarcodesAndNoInventedAuthor() throws Exception {
        String schema="catalog_migration_"+UUID.randomUUID().toString().replace("-","");
        UUID org=UUID.randomUUID(),product=UUID.randomUUID();
        jdbc.sql("create schema "+schema).update();
        try {
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("5").load().migrate();
            jdbc.sql("insert into "+schema+".organizations(id,name,inn) values (?,'Legacy','')").param(org).update();
            jdbc.sql("insert into "+schema+"""
                    .products(id,organization_id,sku,name,gtin,unit,product_group,veterinary_required,source,received_at)
                    values (?,?,'OLD','Legacy card','04607012345677','PCS','milk',false,'MANUFACTURER_IMPORT',current_timestamp)
                    """).params(product,org).update();
            jdbc.sql("insert into "+schema+"""
                    .product_barcodes(id,organization_id,product_id,kind,value,format) values (?,?,?,'UNIT','OLD-BAR','EXACT')
                    """).params(UUID.randomUUID(),org,product).update();
            Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target("8").load().migrate();
            var snapshot=jdbc.sql("select snapshot from "+schema+".product_revisions where product_id=?")
                    .param(product).query(String.class).single();
            var view=json.readValue(snapshot,CatalogService.ProductView.class);
            assertThat(view.id()).isEqualTo(product);
            assertThat(view.currentRevision()).isEqualTo(1);
            assertThat(view.barcodes()).containsExactly(new CatalogService.BarcodeInput("UNIT","OLD-BAR","EXACT"));
            assertThat(jdbc.sql("select count(*) from "+schema+".product_revisions where created_by is null and reason='LEGACY_BACKFILL'")
                    .query(Long.class).single()).isEqualTo(1);
        } finally {
            jdbc.sql("drop schema "+schema+" cascade").update();
        }
    }
}
