package ru.ckp.shared;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

/** Mutations lock organization before shipment, including implicit FK locks during child inserts. */
@Service
public class RevisionService {
    public record Head(long revision,long inputVersion,long catalogVersion,boolean archived) {}
    private final JdbcClient jdbc;
    public RevisionService(JdbcClient jdbc) { this.jdbc=jdbc; }

    @Transactional(propagation=Propagation.MANDATORY)
    public Head lock(UUID org,UUID id) {
        jdbc.sql("select id from organizations where id=? for share")
                .param(org).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        jdbc.sql("select id from shipments where organization_id=? and id=? for update")
                .params(org,id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        return head(org,id);
    }

    public Head head(UUID org,UUID id) {
        return jdbc.sql("""
                select s.current_revision,s.input_version,o.catalog_version,s.archived_at is not null as archived
                from shipments s join organizations o on o.id=s.organization_id
                where s.organization_id=? and s.id=?
                """)
                .params(org,id).query((rs,n) -> new Head(rs.getLong("current_revision"),rs.getLong("input_version"),
                        rs.getLong("catalog_version"),rs.getBoolean("archived"))).optional().orElseThrow(ApiException::notFound);
    }

    /** Caller must hold the shipment lock. Returns the new input version. */
    @Transactional(propagation=Propagation.MANDATORY)
    public long changed(UUID org,UUID id) {
        return jdbc.sql("""
                update shipments set input_version=input_version+1 where organization_id=? and id=?
                returning input_version
                """).params(org,id).query(Long.class).optional().orElseThrow(ApiException::notFound);
    }

    public void assertEditable(Head head) {
        if (head.archived()) throw new ApiException(HttpStatus.CONFLICT,"SHIPMENT_ARCHIVED","Поставка архивирована");
    }

    public void expect(Head head,Long expectedRevision) {
        if (expectedRevision==null || expectedRevision<1) throw ApiException.invalid("Укажите expectedRevision");
        if (head.revision()!=expectedRevision)
            throw new ApiException(HttpStatus.CONFLICT,"REVISION_CONFLICT","Ревизия поставки изменилась");
    }
}
