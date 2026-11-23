package ru.ckp.shared;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import ru.ckp.identity.TenantPrincipal;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"ckp.bootstrap.password=integration-only-not-a-deployed-secret","ckp.chz.mode=MOCK"})
class IdempotencyIT {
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
    @Autowired IdempotencyService idempotency;
    @Autowired Audit audit;
    @Autowired PlatformTransactionManager transactions;
    TenantPrincipal actor;
    UUID objectId;
    public record Result(UUID id,String value,Instant at,List<String> items) {}
    public static class BrokenResponse {
        public String getValue() { throw new IllegalStateException("response-secret-must-not-escape"); }
    }

    @BeforeEach void setup() {
        UUID org=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Idempotency test','')").param(org).update();
        actor=actor(org);
        objectId=UUID.randomUUID();
    }

    @Test void replaysStoredResponseAndCanonicalRequestWithoutAnotherEffect() {
        var request=new LinkedHashMap<String,Object>();
        request.put("b",Map.of("nested",List.of("one","two")));
        request.put("a","request-secret-not-stored");
        Result first=execute("key",request);
        // Change the business state after the first commit: replay still returns the saved value.
        jdbc.sql("update organizations set name='Changed' where id=?").param(actor.organizationId()).update();
        var reordered=new LinkedHashMap<String,Object>();
        reordered.put("a","request-secret-not-stored");
        reordered.put("b",Map.of("nested",List.of("one","two")));
        Result replay=idempotency.execute(actor,"key","test.update",objectId,reordered,Result.class,
                () -> { throw new AssertionError("Replay executed action"); });
        assertThat(replay).isEqualTo(first);
        assertThat(effects()).isEqualTo(1);
        assertThat(rows()).isEqualTo(1);
        String hash=jdbc.sql("select request_hash from idempotency_results where organization_id=?")
                .param(actor.organizationId()).query(String.class).single();
        assertThat(hash).matches("[0-9a-f]{64}");
        String row=jdbc.sql("select row_to_json(r)::text from idempotency_results r where organization_id=?")
                .param(actor.organizationId()).query(String.class).single();
        assertThat(row).doesNotContain("request-secret-not-stored","unused-password");
        assertThat(jdbc.sql("""
                select extract(epoch from (expires_at-created_at)) from idempotency_results where organization_id=?
                """).param(actor.organizationId()).query(Double.class).single()).isBetween(86400d,86401d);
    }

    @Test void changedPayloadConflictsAndPreservesOriginalResponse() {
        Result first=execute("key",Map.of("quantity",1));
        assertThatThrownBy(() -> execute("key",Map.of("quantity",2)))
                .isInstanceOfSatisfying(ApiException.class,ex -> {
                    assertThat(ex.status).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.code).isEqualTo("IDEMPOTENCY_CONFLICT");
                });
        assertThat(execute("key",Map.of("quantity",1))).isEqualTo(first);
        assertThat(effects()).isEqualTo(1);
    }

    @Test void scopeSeparatesOrganizationActorOperationObjectAndKeyIncludingCreate() {
        Result first=execute("key",Map.of());
        var sameOrgActor=actor(actor.organizationId());
        idempotency.execute(sameOrgActor,"key","test.update",objectId,Map.of(),Result.class,()->effect(sameOrgActor));
        idempotency.execute(actor,"key","test.other",objectId,Map.of(),Result.class,()->effect(actor));
        idempotency.execute(actor,"key","test.update",UUID.randomUUID(),Map.of(),Result.class,()->effect(actor));
        execute("other-key",Map.of());
        Result create=idempotency.execute(actor,"key","test.update",null,Map.of(),Result.class,()->effect(actor));
        assertThat(idempotency.execute(actor,"key","test.update",null,Map.of(),Result.class,
                () -> { throw new AssertionError("Create replay executed action"); })).isEqualTo(create);
        assertThat(execute("key",Map.of())).isEqualTo(first);
        assertThat(rows()).isEqualTo(6);
        assertThat(effects()).isEqualTo(6);
        UUID otherOrg=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Other tenant','')").param(otherOrg).update();
        var other=actor(otherOrg);
        Result otherResult=idempotency.execute(other,"key","test.update",objectId,Map.of(),Result.class,()->effect(other));
        assertThat(otherResult.id()).isNotEqualTo(first.id());
        assertThat(rows()).isEqualTo(6);
    }

    @Test void actorMustBelongToTenantAndFailureRollsBackAction() {
        UUID otherOrg=UUID.randomUUID();
        jdbc.sql("insert into organizations(id,name,inn) values (?,'Other tenant','')").param(otherOrg).update();
        var forged=new TenantPrincipal(actor.userId(),otherOrg,"Other tenant","","forged","unused","ADMIN");
        assertThatThrownBy(() -> idempotency.execute(forged,"key","test.update",objectId,Map.of(),Result.class,
                () -> effect(actor))).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(effects()).isZero();
        assertThat(jdbc.sql("select count(*) from idempotency_results where organization_id in (?,?)")
                .params(actor.organizationId(),otherOrg).query(Integer.class).single()).isZero();
    }

    @Test void databaseRejectsDuplicateCollectionScopeWithNullObject() {
        idempotency.execute(actor,"key","test.create",null,Map.of(),Result.class,()->effect(actor));
        assertThatThrownBy(() -> jdbc.sql("""
                insert into idempotency_results select * from idempotency_results where organization_id=?
                """).param(actor.organizationId()).update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(rows()).isEqualTo(1);
    }

    @Test void requestSerializationFailureDoesNotRunActionOrExposePayload() {
        assertThatThrownBy(() -> execute("key",new BrokenResponse()))
                .isInstanceOfSatisfying(ApiException.class,ex -> assertThat(ex.status).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessage("Не удалось сериализовать запрос для идемпотентности").hasNoCause();
        assertThat(effects()).isZero();
        assertThat(rows()).isZero();
    }

    @Test void actionFailureRollsBackAndAllowsRetry() {
        assertThatThrownBy(() -> idempotency.execute(actor,"key","test.update",objectId,Map.of(),Result.class,() -> {
            effect(actor);
            throw new IllegalStateException("Action failed");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Action failed");
        assertThat(effects()).isZero();
        assertThat(rows()).isZero();
        execute("key",Map.of());
        assertThat(effects()).isEqualTo(1);
    }

    @Test void responseSerializationFailureRollsBackWithoutLeakingResponse() {
        assertThatThrownBy(() -> idempotency.execute(actor,"key","test.update",objectId,Map.of(),BrokenResponse.class,() -> {
            effect(actor);
            return new BrokenResponse();
        })).isInstanceOf(IllegalStateException.class).hasMessage("Cannot serialize idempotency response").hasNoCause();
        assertThat(effects()).isZero();
        assertThat(rows()).isZero();
        execute("key",Map.of());
        assertThat(effects()).isEqualTo(1);
    }

    @Test void enclosingRollbackAlsoRollsBackResponseAndAction() {
        var tx=new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            execute("key",Map.of());
            status.setRollbackOnly();
        });
        assertThat(rows()).isZero();
        assertThat(effects()).isZero();
        execute("key",Map.of());
        assertThat(effects()).isEqualTo(1);
    }

    @Test void rejectsInheritedSnapshotIsolationBeforeAction() {
        var tx=new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThatThrownBy(() -> tx.execute(status -> execute("key",Map.of())))
                .isInstanceOf(IllegalStateException.class).hasMessage("Idempotency requires READ COMMITTED isolation");
        assertThat(rows()).isZero();
        assertThat(effects()).isZero();
    }

    @Test void expiryAllowsNewPayloadAndEffectThenReplaysNewResponse() {
        Result first=execute("key",Map.of("version",1));
        jdbc.sql("""
                update idempotency_results set created_at=clock_timestamp()-interval '25 hours',
                expires_at=clock_timestamp()-interval '1 hour' where organization_id=?
                """).param(actor.organizationId()).update();
        Result second=execute("key",Map.of("version",2));
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(execute("key",Map.of("version",2))).isEqualTo(second);
        assertThat(rows()).isEqualTo(1);
        assertThat(effects()).isEqualTo(2);
    }

    @Test void nullKeyIsLegacyAndNullResponseCanBeReplayed() {
        execute(null,Map.of());
        execute(null,Map.of());
        assertThat(rows()).isZero();
        assertThat(effects()).isEqualTo(2);
        assertThat(idempotency.execute(actor,"null-response","test.update",objectId,null,Result.class,() -> {
            effect(actor);
            return null;
        })).isNull();
        assertThat(idempotency.execute(actor,"null-response","test.update",objectId,null,Result.class,
                () -> { throw new AssertionError("Null response replay executed action"); })).isNull();
        assertThat(effects()).isEqualTo(3);
    }

    @Test void rejectsInvalidKeysBeforeMutationAndAccepts128Characters() {
        for (String key:List.of(""," ","has space","\t","\n","\u0000","\u007f","ключ","x".repeat(129))) {
            assertThatThrownBy(() -> execute(key,Map.of())).isInstanceOfSatisfying(ApiException.class,
                    ex -> assertThat(ex.status).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThat(rows()).isZero();
        assertThat(effects()).isZero();
        Result result=execute("x".repeat(128),Map.of());
        assertThat(execute("x".repeat(128),Map.of())).isEqualTo(result);
        assertThat(effects()).isEqualTo(1);
    }

    @Test void concurrentSameKeyRequestsReplayOneCommittedEffect() throws Exception {
        concurrentRequests(false,false);
    }

    @Test void concurrentCreateRequestsWithNullObjectReplayOneCommittedEffect() throws Exception {
        objectId=null;
        concurrentRequests(false,false);
    }

    @Test void concurrentDifferentPayloadConflictsAfterFirstCommit() throws Exception {
        concurrentRequests(true,false);
    }

    @Test void concurrentWaiterCanExecuteAfterFirstActionRollsBack() throws Exception {
        concurrentRequests(false,true);
    }

    private void concurrentRequests(boolean differentPayload,boolean failFirst) throws Exception {
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var secondStarted=new CountDownLatch(1);
        var attempts=new AtomicInteger();
        try (var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(() -> idempotency.execute(actor,"concurrent","test.update",objectId,
                    Map.of("value",1),Result.class,() -> {
                        attempts.incrementAndGet();
                        Result result=effect(actor);
                        entered.countDown();
                        await(release);
                        if (failFirst) throw new IllegalStateException("First action failed");
                        return result;
                    }));
            try {
                assertThat(entered.await(15,TimeUnit.SECONDS)).isTrue();
                var second=executor.submit(() -> {
                    secondStarted.countDown();
                    return idempotency.execute(actor,"concurrent","test.update",objectId,
                            Map.of("value",differentPayload ? 2 : 1),Result.class,() -> {
                                attempts.incrementAndGet();
                                return effect(actor);
                            });
                });
                assertThat(secondStarted.await(15,TimeUnit.SECONDS)).isTrue();
                // The first action holds the advisory lock: a waiter cannot return or mutate.
                assertThatThrownBy(() -> second.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                assertThat(attempts).hasValue(1);
                release.countDown();
                if (failFirst) {
                    assertThatThrownBy(() -> first.get(15,TimeUnit.SECONDS))
                            .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
                    assertThat(second.get(15,TimeUnit.SECONDS)).isNotNull();
                    assertThat(attempts).hasValue(2);
                } else {
                    Result result=first.get(15,TimeUnit.SECONDS);
                    if (differentPayload) {
                        assertThatThrownBy(() -> second.get(15,TimeUnit.SECONDS))
                                .isInstanceOf(ExecutionException.class).satisfies(ex -> {
                                    assertThat(ex.getCause()).isInstanceOfSatisfying(ApiException.class,
                                            conflict -> assertThat(conflict.status).isEqualTo(HttpStatus.CONFLICT));
                                });
                    } else {
                        assertThat(second.get(15,TimeUnit.SECONDS)).isEqualTo(result);
                    }
                    assertThat(attempts).hasValue(1);
                }
            } finally {
                release.countDown();
            }
        }
        assertThat(effects()).isEqualTo(1);
        assertThat(rows()).isEqualTo(1);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(15,TimeUnit.SECONDS)) throw new IllegalStateException("Timed out awaiting action release");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted awaiting action release");
        }
    }

    private TenantPrincipal actor(UUID org) {
        UUID id=UUID.randomUUID();
        jdbc.sql("""
                insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled)
                values (?,?,?,'Idempotency Admin','unused-password','ADMIN',true)
                """).params(id,org,"idempotency-"+id).update();
        return new TenantPrincipal(id,org,"Idempotency test","","idempotency-"+id,"unused-password","ADMIN");
    }

    private Result execute(String key,Object request) {
        return idempotency.execute(actor,key,"test.update",objectId,request,Result.class,()->effect(actor));
    }

    private Result effect(TenantPrincipal principal) {
        UUID id=UUID.randomUUID();
        audit.record(principal,"IDEMPOTENCY_TEST",id);
        return new Result(id,"saved",Instant.parse("2026-11-17T12:00:00Z"),List.of("one","two"));
    }

    private int effects() {
        return jdbc.sql("select count(*) from audit_events where organization_id=? and action='IDEMPOTENCY_TEST'")
                .param(actor.organizationId()).query(Integer.class).single();
    }

    private int rows() {
        return jdbc.sql("select count(*) from idempotency_results where organization_id=?")
                .param(actor.organizationId()).query(Integer.class).single();
    }
}
