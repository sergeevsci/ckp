package ru.ckp.shared;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ru.ckp.identity.TenantPrincipal;
import java.util.UUID;

@Component
public class Audit {
    private final JdbcClient jdbc;
    public Audit(JdbcClient jdbc) { this.jdbc = jdbc; }
    public void record(TenantPrincipal actor, String action, UUID entityId) {
        jdbc.sql("insert into audit_events(id,organization_id,actor_id,action,entity_id,occurred_at) values (?,?,?,?,?,current_timestamp)")
                .params(UUID.randomUUID(),actor.organizationId(),actor.userId(),action,entityId).update();
    }
}
