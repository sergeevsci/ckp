package ru.ckp.shared;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.identity.TenantPrincipal;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Types;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Transactional idempotency for local database mutations, invoked through the Spring bean.
 * Scope is authenticated organization/user + server-defined operation + objectId + key.
 * A null objectId denotes a collection/create operation; a null key executes without deduplication.
 * Keys contain 1..128 visible ASCII characters (U+0021..U+007E), without trimming.
 *
 * Successful responses are retained for 24 hours from persistence. After expiry, the same key,
 * including a changed payload, may produce a new effect. Expired rows are replaced lazily under
 * the scope lock; this is not permanent exactly-once delivery. Request object fields are sorted
 * recursively before SHA-256 hashing; array order and scalar values remain significant.
 *
 * The action must join this READ COMMITTED transaction (no REQUIRES_NEW), perform only local
 * database work, and return a JSON-round-trippable value of responseType. External calls and
 * verification do not belong here. Authorization remains the caller/action's responsibility,
 * including before replay when access can change. Never pass a client-supplied organization,
 * credentials, or secrets as request/response data. Only the request hash is stored.
 */
@Service
public class IdempotencyService {
    private static final String SCOPE = """
            organization_id=:org and actor_id=:actor and operation=:operation
            and object_id is not distinct from cast(:objectId as uuid) and idempotency_key=:key
            """;
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public IdempotencyService(JdbcClient jdbc,ObjectMapper json) {
        this.jdbc=jdbc;
        this.json=json;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public <T> T execute(TenantPrincipal actor,String key,String operation,UUID objectId,
                         Object request,Class<T> responseType,Supplier<T> action) {
        Objects.requireNonNull(actor,"actor");
        Objects.requireNonNull(actor.organizationId(),"actor.organizationId");
        Objects.requireNonNull(actor.userId(),"actor.userId");
        Objects.requireNonNull(action,"action");
        if (key==null) return action.get();
        if (key.isEmpty() || key.length()>128 || key.chars().anyMatch(c -> c<0x21 || c>0x7e))
            throw ApiException.invalid("Idempotency-Key должен содержать от 1 до 128 видимых ASCII-символов");
        if (operation==null || operation.isBlank() || operation.length()>128)
            throw new IllegalArgumentException("Invalid idempotency operation");
        Objects.requireNonNull(responseType,"responseType");

        // REQUIRED can inherit an outer isolation level despite the annotation. Reject it before
        // action: a waiter must see the preceding commit in its next statement's fresh snapshot.
        if (!"read committed".equals(jdbc.sql("select current_setting('transaction_isolation')")
                .query(String.class).single()))
            throw new IllegalStateException("Idempotency requires READ COMMITTED isolation");

        final String requestHash;
        final long lockId;
        try {
            requestHash=HexFormat.of().formatHex(sha256(json.writeValueAsBytes(canonical(json.valueToTree(request)))));
            // Structured encoding avoids delimiter collisions. Hash collisions only serialize
            // unrelated scopes; full scope columns below still determine identity.
            lockId=ByteBuffer.wrap(sha256(json.writeValueAsBytes(Arrays.asList(
                    "ckp.idempotency",actor.organizationId(),actor.userId(),operation,objectId,key)))).getLong();
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw ApiException.invalid("Не удалось сериализовать запрос для идемпотентности");
        }
        jdbc.sql("select pg_advisory_xact_lock(?)").param(lockId).query((rs,n) -> true).single();

        // clock_timestamp(), unlike current_timestamp, advances while waiting for the lock.
        scoped("delete from idempotency_results where "+SCOPE+" and expires_at<=clock_timestamp()",
                actor,key,operation,objectId).update();
        var saved=scoped("select request_hash,response_json::text from idempotency_results where "+SCOPE,
                actor,key,operation,objectId)
                .query((rs,n) -> new Saved(rs.getString("request_hash"),rs.getString("response_json"))).optional();
        if (saved.isPresent()) {
            if (!saved.get().requestHash().equals(requestHash))
                throw new ApiException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT",
                        "Idempotency-Key уже использован с другим запросом");
            return response(saved.get().responseJson(),responseType);
        }

        T result=action.get();
        final String serialized;
        try {
            serialized=json.writeValueAsString(result);
        } catch (JsonProcessingException ex) {
            // Do not include serializer exception details: they can contain response data.
            throw new IllegalStateException("Cannot serialize idempotency response");
        }
        response(serialized,responseType); // An unusable replay must roll back the original action.
        scoped("""
                insert into idempotency_results
                (organization_id,actor_id,operation,object_id,idempotency_key,request_hash,response_json,created_at,expires_at)
                values (:org,:actor,:operation,:objectId,:key,:hash,cast(:response as jsonb),
                        clock_timestamp(),clock_timestamp()+interval '24 hours')
                """,actor,key,operation,objectId).param("hash",requestHash).param("response",serialized).update();
        return result;
    }

    private JdbcClient.StatementSpec scoped(String sql,TenantPrincipal actor,String key,String operation,UUID objectId) {
        return jdbc.sql(sql).param("org",actor.organizationId()).param("actor",actor.userId())
                .param("operation",operation).param("objectId",objectId,Types.OTHER).param("key",key);
    }

    private <T> T response(String serialized,Class<T> type) {
        try {
            return json.readValue(serialized,type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot deserialize idempotency response");
        }
    }

    private JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            var fields=new TreeMap<String,JsonNode>();
            node.fields().forEachRemaining(field -> fields.put(field.getKey(),canonical(field.getValue())));
            var sorted=json.createObjectNode();
            fields.forEach(sorted::set);
            return sorted;
        }
        if (node.isArray()) {
            var sorted=json.createArrayNode();
            node.forEach(value -> sorted.add(canonical(value)));
            return sorted;
        }
        return node;
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable");
        }
    }

    private record Saved(String requestHash,String responseJson) {}
}
