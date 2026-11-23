package ru.ckp.shipment;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class ShipmentRevisionMigrationIT {
    @Test void v6BackfillsCompleteSnapshotWithoutRewritingReports() throws Exception {
        PostgreSQLContainer<?> container=null;
        String url=System.getenv("CKP_TEST_DATABASE_URL");
        String username=System.getenv().getOrDefault("CKP_TEST_DATABASE_USER","ckp_test");
        String password=System.getenv().getOrDefault("CKP_TEST_DATABASE_PASSWORD","");
        if (url==null || url.isBlank()) {
            container=new PostgreSQLContainer<>("postgres:17-alpine"); container.start();
            url=container.getJdbcUrl(); username=container.getUsername(); password=container.getPassword();
        }
        String schema="revision_migration_"+UUID.randomUUID().toString().replace("-","");
        try (Connection connection=DriverManager.getConnection(url,username,password)) {
            try {
                Flyway.configure().dataSource(url,username,password).schemas(schema).defaultSchema(schema).target("5").load().migrate();
                connection.setSchema(schema);
                var org=UUID.randomUUID(); var actor=UUID.randomUUID(); var shipment=UUID.randomUUID();
                var batch=UUID.randomUUID(); var item=UUID.randomUUID(); var code=UUID.randomUUID(); var report=UUID.randomUUID();
                execute(connection,"insert into organizations(id,name) values (?,'Legacy')",org);
                execute(connection,"""
                        insert into app_users(id,organization_id,username,display_name,role,enabled)
                        values (?,?,'legacy-revision','Legacy','ADMIN',true)
                        """,actor,org);
                execute(connection,"""
                        insert into shipments(id,organization_id,reference,manufacturer,planned_ship_date,created_at,source)
                        values (?,?,'Legacy shipment','Manufacturer','2026-11-17',current_timestamp,'MANUFACTURER_IMPORT')
                        """,shipment,org);
                execute(connection,"""
                        insert into production_batches(id,organization_id,sku,batch_number,production_date,expiry_date,source,received_at)
                        values (?,?,'SKU','BATCH','2026-11-01','2026-12-01','MANUFACTURER_IMPORT',current_timestamp)
                        """,batch,org);
                execute(connection,"""
                        insert into shipment_items(id,organization_id,shipment_id,line_number,sku,batch_id,quantity,unit,unit_barcode,group_barcode)
                        values (?,?,?,1,'SKU',?,2.000,'pcs','UNIT','GROUP')
                        """,item,org,shipment,batch);
                String raw="010460123456789321SERIAL\u001d93signature";
                execute(connection,"""
                        insert into marking_codes(id,organization_id,item_id,ordinal,raw,identity,gtin)
                        values (?,?,?,1,?,'010460123456789321SERIAL','04601234567893')
                        """,code,org,item,raw);
                execute(connection,"""
                        insert into audit_events(id,organization_id,actor_id,action,entity_id,occurred_at)
                        values (?,?,?,'SHIPMENT_IMPORT',?,current_timestamp)
                        """,UUID.randomUUID(),org,actor,shipment);
                String reportSnapshot="{ \"legacy\": true, \"shipment\": { \"id\": \""+shipment+"\" } }";
                execute(connection,"""
                        insert into verification_runs(id,organization_id,shipment_id,mode,status,real_readiness,execution_state,
                            rule_version,checked_at,snapshot,limitations)
                        values (?,?,?,'MOCK','PASS','INCOMPLETE','COMPLETED','legacy',current_timestamp,?,'[]')
                        """,report,org,shipment,reportSnapshot);
                Flyway.configure().dataSource(url,username,password).schemas(schema).defaultSchema(schema).target("6").load().migrate();
                var json=new ObjectMapper().findAndRegisterModules();
                try (var statement=connection.createStatement(); var rows=statement.executeQuery("select * from shipment_revisions")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getObject("created_by",UUID.class)).isEqualTo(actor);
                    assertThat(rows.getLong("revision")).isEqualTo(1);
                    var restored=json.readValue(rows.getString("snapshot"),ShipmentService.ShipmentView.class);
                    assertThat(restored.id()).isEqualTo(shipment);
                    assertThat(restored.reference()).isEqualTo("Legacy shipment");
                    assertThat(restored.currentRevision()).isEqualTo(1);
                    assertThat(restored.inputVersion()).isEqualTo(1);
                    assertThat(restored.lines()).hasSize(1);
                    var line=restored.lines().getFirst();
                    assertThat(line.id()).isEqualTo(item);
                    assertThat(line.sku()).isEqualTo("SKU");
                    assertThat(line.batchNumber()).isEqualTo("BATCH");
                    assertThat(line.productionDate()).hasToString("2026-11-01");
                    assertThat(line.expiryDate()).hasToString("2026-12-01");
                    assertThat(line.quantity()).isEqualByComparingTo("2.000");
                    assertThat(line.unit()).isEqualTo("pcs");
                    assertThat(line.unitBarcode()).isEqualTo("UNIT");
                    assertThat(line.groupBarcode()).isEqualTo("GROUP");
                    assertThat(line.codes()).containsExactly(new ShipmentService.CodeView(code,raw,"010460123456789321SERIAL","04601234567893"));
                    assertThat(rows.next()).isFalse();
                }
                try (var statement=connection.createStatement(); var rows=statement.executeQuery("select * from verification_runs")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString("snapshot")).isEqualTo(reportSnapshot);
                    assertThat(rows.getObject("shipment_revision")).isNull();
                    assertThat(rows.getObject("input_version")).isNull();
                    assertThat(rows.getObject("catalog_version")).isNull();
                    assertThat(rows.getString("input_fingerprint")).isNull();
                }
            } finally {
                try (var statement=connection.createStatement()) { statement.execute("drop schema if exists "+schema+" cascade"); }
            }
        } finally {
            if (container!=null) container.stop();
        }
    }

    private static void execute(Connection connection,String sql,Object... values) throws Exception {
        try (var statement=connection.prepareStatement(sql)) {
            for (int i=0;i<values.length;i++) statement.setObject(i+1,values[i]);
            statement.executeUpdate();
        }
    }
}
