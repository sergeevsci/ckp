package ru.ckp.aggregation;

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
import ru.ckp.aggregation.AggregationService.*;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class AggregationIT {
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
    @Autowired AggregationService aggregation;
    @Autowired ShipmentService shipments;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    TenantPrincipal actor;
    ShipmentService.ShipmentView shipment;
    @BeforeEach void setup() {
        UUID org=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Aggregation test','')").param(org).update();
        jdbc.sql("insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled) values (?,?,?,?,'unused','ADMIN',true)")
                .params(id,org,"aggregation-"+id,"Aggregation Test Admin").update();
        actor=new TenantPrincipal(id,org,"Aggregation test","","aggregation-"+id,"unused","ADMIN");
        shipment=shipments.create(actor,DemoFixtures.shipment("MULTI_BATCH"));
    }
    private ImportInput input() {
        return new ImportInput(List.of(new PackageInput("BOX","KITU",shipment.lines().getFirst().codes().stream()
                .map(c -> new ContentInput("CODE",c.raw())).toList())));
    }
    @Test void roundTripPartialAggregationAndCreateOnly() throws Exception {
        String url="/api/v1/shipments/"+shipment.id()+"/aggregation";
        mvc.perform(get(url).with(user(actor))).andExpect(status().isOk()).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(post(url).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(input())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.packages[0].children.length()").value(25))
                .andExpect(jsonPath("$.packages[0].source").value("MANUFACTURER_IMPORT"));
        assertThat(aggregation.get(actor.organizationId(),shipment.id()).packages()).hasSize(1);
        assertThat(aggregation.evaluate(actor.organizationId(),shipment,Instant.now())).allSatisfy(f -> assertThat(f.status()).isEqualTo("PASS"));
        var afterImport=shipments.get(actor.organizationId(),shipment.id());
        assertThat(afterImport).usingRecursiveComparison()
                .ignoringFields("inputVersion")
                .withComparatorForType(java.math.BigDecimal::compareTo,java.math.BigDecimal.class).isEqualTo(shipment);
        assertThat(afterImport.inputVersion()).isEqualTo(shipment.inputVersion()+1);
        mvc.perform(post(url).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(input())))
                .andExpect(status().isConflict());
    }
    @Test void duplicateAndUnknownEvidenceSurvivesPersistence() {
        var children=List.of(new ContentInput("CODE","FOREIGN"),new ContentInput("CODE","FOREIGN"),new ContentInput("PACKAGE","missing"));
        var pack=new PackageInput("same","KIGU",children);
        var result=aggregation.create(actor,shipment.id(),new ImportInput(List.of(pack,pack)));
        assertThat(result.packages()).hasSize(2).allSatisfy(p -> assertThat(p.children()).containsExactlyElementsOf(children));
        assertThat(aggregation.evaluate(actor.organizationId(),shipment,Instant.now())).anySatisfy(f -> assertThat(f.status()).isEqualTo("HOLD"));
    }
    @Test void tenantBoundaryAndCompositeForeignKeys() throws Exception {
        var saved=aggregation.create(actor,shipment.id(),input());
        var owner=actor; var ownedShipment=shipment;
        setup();
        String url="/api/v1/shipments/"+ownedShipment.id()+"/aggregation";
        mvc.perform(get(url).with(user(actor))).andExpect(status().isNotFound());
        mvc.perform(post(url).with(user(actor)).header("X-CKP-Request","true").contentType("application/json").content(json.writeValueAsBytes(input())))
                .andExpect(status().isNotFound());
        assertThatThrownBy(() -> jdbc.sql("insert into package_units(id,organization_id,shipment_id,code,type,source,received_at) values (?,?,?,'x','KITU','MANUFACTURER_IMPORT',current_timestamp)")
                .params(UUID.randomUUID(),actor.organizationId(),ownedShipment.id()).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("insert into package_contents(id,organization_id,package_id,kind,value,ordinal) values (?,?,?,'CODE','x',99)")
                .params(UUID.randomUUID(),actor.organizationId(),saved.packages().getFirst().id()).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(aggregation.get(owner.organizationId(),ownedShipment.id()).packages()).hasSize(1);
    }
    @Test void invalidTypeAndRawLengthReturn400() throws Exception {
        String url="/api/v1/shipments/"+shipment.id()+"/aggregation";
        for (var invalid:List.of(new PackageInput("box","OTHER",List.of()),new PackageInput("x".repeat(129),"KITU",List.of()),
                new PackageInput("box","KITU",List.of(new ContentInput("OTHER","x")))) )
            mvc.perform(post(url).with(user(actor)).header("X-CKP-Request","true").contentType("application/json")
                    .content(json.writeValueAsBytes(new ImportInput(List.of(invalid))))).andExpect(status().isBadRequest());
        assertThat(aggregation.get(actor.organizationId(),shipment.id()).packages()).isEmpty();
    }
    @Test void concurrentImportsHaveOneWinner() throws Exception {
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(2)) {
            Callable<Integer> attempt=() -> {
                start.await();
                try { aggregation.create(actor,shipment.id(),input()); return 200; }
                catch (ApiException e) { return e.status.value(); }
            };
            var first=executor.submit(attempt); var second=executor.submit(attempt); start.countDown();
            assertThat(List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(aggregation.get(actor.organizationId(),shipment.id()).packages()).hasSize(1);
    }
}
