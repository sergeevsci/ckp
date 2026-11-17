package ru.ckp.shared;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ru.ckp.identity.TenantPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;

@Component
public class Audit {
    private final JdbcClient jdbc;
    private final ObjectMapper json = new ObjectMapper();
    public Audit(JdbcClient jdbc) { this.jdbc = jdbc; }
    public void record(TenantPrincipal actor, String action, UUID entityId) {
        record(actor, action, entityId, "SUCCESS", Map.of());
    }
    public void record(TenantPrincipal actor, String action, UUID entityId, String result, Map<String,String> metadata) {
        final String serialized;
        try { serialized = json.writeValueAsString(metadata); }
        catch (JsonProcessingException ex) { throw new IllegalArgumentException("Invalid audit metadata"); }
        jdbc.sql("""
                insert into audit_events(id,organization_id,actor_id,action,entity_id,occurred_at,result,metadata)
                values (?,?,?,?,?,current_timestamp,?,cast(? as jsonb))
                """).params(UUID.randomUUID(),actor.organizationId(),actor.userId(),action,entityId,result,serialized).update();
    }
}
