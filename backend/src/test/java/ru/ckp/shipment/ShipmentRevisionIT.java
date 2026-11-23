package ru.ckp.shipment;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.RevisionService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
@AutoConfigureMockMvc
class ShipmentRevisionIT {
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
    @Autowired RevisionService revisions;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;
    TenantPrincipal actor;
    ShipmentService.ShipmentView shipment;
    @BeforeEach void setup() {
        UUID org=UUID.randomUUID(),id=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Revision test','')").param(org).update();
        jdbc.sql("""
                insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled)
                values (?,?,?,?,'unused','ADMIN',true)
                """).params(id,org,"revision-"+id,"Revision Admin").update();
        actor=new TenantPrincipal(id,org,"Revision test","","revision-"+id,"unused","ADMIN");
        shipment=shipments.create(actor,DemoFixtures.shipment("GOOD"));
    }
    private String url() { return "/api/v1/shipments/"+shipment.id(); }
    private ShipmentService.ShipmentInput correction() {
        var input=DemoFixtures.shipment("GOOD");
        return new ShipmentService.ShipmentInput("Corrected",input.manufacturer(),input.plannedShipDate(),input.lines());
    }
    private String snapshot(long revision) {
        return jdbc.sql("select snapshot from shipment_revisions where organization_id=? and shipment_id=? and revision=?")
                .params(actor.organizationId(),shipment.id(),revision).query(String.class).single();
    }

    @Test void correctionAppendsRowsAndKeepsOldScansAndSnapshots() {
        UUID session=UUID.randomUUID();
        jdbc.sql("""
                insert into scan_sessions(id,organization_id,shipment_id,created_by,created_at,status)
                values (?,?,?,?,current_timestamp,'INCOMPLETE')
                """).params(session,actor.organizationId(),shipment.id(),actor.userId()).update();
        insertScan(session,shipment.lines().getFirst().id(),1,1);
        String original=snapshot(1);
        var updated=shipments.revise(actor,shipment.id(),1L,"Исправлена поставка",correction());
        assertThat(updated.id()).isEqualTo(shipment.id());
        assertThat(updated.currentRevision()).isEqualTo(2);
        assertThat(updated.inputVersion()).isEqualTo(2);
        assertThat(updated.lines()).hasSize(1);
        assertThat(updated.lines().getFirst().id()).isNotEqualTo(shipment.lines().getFirst().id());
        assertThat(updated.lines().getFirst().codes().getFirst().id()).isNotEqualTo(shipment.lines().getFirst().codes().getFirst().id());
        assertThat(shipments.get(actor.organizationId(),shipment.id())).usingRecursiveComparison()
                .withComparatorForType(java.math.BigDecimal::compareTo,java.math.BigDecimal.class).isEqualTo(updated);
        assertThat(shipments.list(actor.organizationId(),0).getFirst().lineCount()).isEqualTo(1);
        assertThat(shipments.revision(actor.organizationId(),shipment.id(),1)).isEqualTo(shipment);
        assertThat(snapshot(1)).isEqualTo(original);
        assertThat(jdbc.sql("select count(*) from shipment_items where organization_id=? and shipment_id=?")
                .params(actor.organizationId(),shipment.id()).query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("select count(distinct batch_id) from shipment_items where organization_id=? and shipment_id=?")
                .params(actor.organizationId(),shipment.id()).query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("select line_id from scan_events where session_id=?").param(session).query(UUID.class).single())
                .isEqualTo(shipment.lines().getFirst().id());
        assertThatThrownBy(() -> insertScan(session,updated.lines().getFirst().id(),1,2)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertScan(session,updated.lines().getFirst().id(),2,2)).isInstanceOf(DataIntegrityViolationException.class);
        var history=shipments.history(actor.organizationId(),shipment.id(),0,1);
        assertThat(history).hasSize(1);
        assertThat(history.getFirst().revision()).isEqualTo(2);
        assertThat(history.getFirst().createdBy()).isEqualTo(actor.userId());
        assertThat(history.getFirst().reason()).isEqualTo("Исправлена поставка");
        assertThat(jdbc.sql("""
                select metadata->>'previousRevision',metadata->>'newRevision',metadata->>'reason'
                from audit_events where organization_id=? and entity_id=? and action='SHIPMENT_REVISION_CREATED'
                """).params(actor.organizationId(),shipment.id()).query((rs,n) -> List.of(rs.getString(1),rs.getString(2),rs.getString(3))).single())
                .containsExactly("1","2","Исправлена поставка");
        assertThat(shipments.history(actor.organizationId(),shipment.id(),1,1).getFirst().revision()).isEqualTo(1);
    }

    private void insertScan(UUID session,UUID line,long revision,int ordinal) {
        jdbc.sql("""
                insert into scan_events(id,organization_id,session_id,shipment_id,ordinal,operator_id,operator_name,
                    occurred_at,line_id,step,raw,status,reason,shipment_revision)
                values (?,?,?,?,?,?,'test',current_timestamp,?,'MARKING','raw','HOLD','test',?)
                """).params(UUID.randomUUID(),actor.organizationId(),session,shipment.id(),ordinal,actor.userId(),line,revision).update();
    }

    @Test void staleCorrectionAndArchiveLeaveNoPartialRows() {
        shipments.revise(actor,shipment.id(),1L,"Correction",correction());
        assertThatThrownBy(() -> shipments.revise(actor,shipment.id(),1L,"Stale",correction()))
                .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(409));
        assertThatThrownBy(() -> shipments.archive(actor,shipment.id(),1L))
                .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(409));
        String old=snapshot(2);
        var archived=shipments.archive(actor,shipment.id(),2L);
        assertThat(archived.archivedAt()).isNotNull();
        assertThat(archived.currentRevision()).isEqualTo(2);
        assertThat(archived.inputVersion()).isEqualTo(3);
        assertThat(revisions.head(actor.organizationId(),shipment.id()).archived()).isTrue();
        assertThatThrownBy(() -> shipments.revise(actor,shipment.id(),2L,"After archive",correction()))
                .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.code).isEqualTo("SHIPMENT_ARCHIVED"));
        assertThat(snapshot(2)).isEqualTo(old);
        assertThat(shipments.history(actor.organizationId(),shipment.id(),0,100)).hasSize(2);
    }

    @Test void concurrentCorrectionsHaveOneWinner() throws Exception {
        var start=new CountDownLatch(1);
        try (var executor=Executors.newFixedThreadPool(2)) {
            Callable<Integer> attempt=() -> {
                start.await();
                try { shipments.revise(actor,shipment.id(),1L,"Concurrent correction",correction()); return 201; }
                catch (ApiException e) { return e.status.value(); }
            };
            var first=executor.submit(attempt); var second=executor.submit(attempt); start.countDown();
            assertThat(List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(201,409);
        }
        assertThat(shipments.history(actor.organizationId(),shipment.id(),0,100)).hasSize(2);
        assertThat(revisions.head(actor.organizationId(),shipment.id()).inputVersion()).isEqualTo(2);
    }

    @Test void jpaFlushDoesNotOverwriteJdbcInputVersionFromTheSameTransaction() {
        var updated=new TransactionTemplate(transactions).execute(status -> {
            revisions.lock(actor.organizationId(),shipment.id());
            shipments.get(actor.organizationId(),shipment.id()); // Keep the earlier version in the persistence context.
            revisions.changed(actor.organizationId(),shipment.id());
            return shipments.revise(actor,shipment.id(),1L,"Correction after input change",correction());
        });
        assertThat(updated.inputVersion()).isEqualTo(3);
        assertThat(revisions.head(actor.organizationId(),shipment.id()).inputVersion()).isEqualTo(3);
    }

    @Test void historyIsImmutableAndTenantScoped() throws Exception {
        assertThatThrownBy(() -> jdbc.sql("update shipment_revisions set reason='rewritten' where shipment_id=?")
                .param(shipment.id()).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("delete from shipment_revisions where shipment_id=?")
                .param(shipment.id()).update()).isInstanceOf(DataIntegrityViolationException.class);
        mvc.perform(get(url()+"/revisions?size=101").with(user(actor))).andExpect(status().isBadRequest());
        mvc.perform(get(url()+"/revisions?page=-1").with(user(actor))).andExpect(status().isBadRequest());
        String owned=url();
        setup();
        mvc.perform(get(owned+"/revisions").with(user(actor))).andExpect(status().isNotFound());
        mvc.perform(get(owned+"/revisions/1").with(user(actor))).andExpect(status().isNotFound());
        mvc.perform(post(owned+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","foreign").contentType("application/json")
                .content(json.writeValueAsBytes(new ShipmentRevisionController.RevisionInput(1L,"Foreign",correction()))))
                .andExpect(status().isNotFound());
    }

    @Test void requiredExpectedRevisionAndIdempotencyReplay() throws Exception {
        var input=new ShipmentRevisionController.RevisionInput(1L,"Correction",correction());
        byte[] body=json.writeValueAsBytes(input);
        mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                .contentType("application/json").content(body)).andExpect(status().isBadRequest());
        mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","missing-revision").contentType("application/json")
                .content(json.writeValueAsBytes(new ShipmentRevisionController.RevisionInput(null,"Correction",correction()))))
                .andExpect(status().isBadRequest());
        String first=mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","correction").contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.currentRevision").value(2))
                .andReturn().getResponse().getContentAsString();
        String replay=mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","correction").contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(replay)).isEqualTo(json.readTree(first));
        mvc.perform(post(url()+"/revisions").with(user(actor)).header("X-CKP-Request","true")
                .header("Idempotency-Key","correction").contentType("application/json")
                .content(json.writeValueAsBytes(new ShipmentRevisionController.RevisionInput(2L,"Changed payload",correction()))))
                .andExpect(status().isConflict());
        for (int i=0;i<2;i++)
            mvc.perform(post(url()+"/archive").with(user(actor)).header("X-CKP-Request","true")
                    .header("Idempotency-Key","archive").contentType("application/json").content("{\"expectedRevision\":2}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.archivedAt").isNotEmpty());
        assertThat(shipments.history(actor.organizationId(),shipment.id(),0,100)).hasSize(2);
        assertThat(revisions.head(actor.organizationId(),shipment.id()).inputVersion()).isEqualTo(3);
    }
}
