package ru.ckp.identity;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies that an existing V1-V4 database upgrades to V5 without losing identity/audit data. */
class UserMigrationIT {
    private static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        postgres.start();
    }

    @AfterAll
    static void stopPostgres() {
        postgres.stop();
    }

    @Test
    void upgradesV1ThroughV4PreservingRowsAndChecksums() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .target("4")
                .load();
        flyway.migrate();

        UUID org = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        UUID audit = UUID.randomUUID();
        String hash = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGaty.uR4z5d3M7xQe";
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("insert into organizations(id,name,inn) values ('" + org
                    + "','Migration org','1234567890')");
            statement.executeUpdate("insert into app_users(id,organization_id,username,password_hash,role,enabled) values "
                    + "('" + admin + "','" + org + "','legacy-admin','" + hash + "','ADMIN',true),"
                    + "('" + viewer + "','" + org + "','legacy-viewer','" + hash + "','VIEWER',false)");
            statement.executeUpdate("insert into audit_events(id,organization_id,actor_id,action,entity_id,occurred_at) "
                    + "values ('" + audit + "','" + org + "','" + admin
                    + "','USER_CREATED','" + viewer + "',timestamp with time zone '2025-01-02 03:04:05+00')");
        }

        Map<Integer, Integer> oldChecksums = checksums();
        flyway = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .load();
        flyway.migrate();
        flyway.validate();

        assertThat(checksums()).containsAllEntriesOf(oldChecksums);
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            try (ResultSet rows = statement.executeQuery("""
                    select u.id, u.organization_id, u.username, u.password_hash, u.role, u.enabled,
                           u.display_name, u.created_at, u.updated_at
                    from app_users u order by u.username
                    """)) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject("id", UUID.class)).isEqualTo(admin);
                assertThat(rows.getObject("organization_id", UUID.class)).isEqualTo(org);
                assertThat(rows.getString("username")).isEqualTo("legacy-admin");
                assertThat(rows.getString("password_hash")).isEqualTo(hash);
                assertThat(rows.getString("role")).isEqualTo("ADMIN");
                assertThat(rows.getBoolean("enabled")).isTrue();
                assertThat(rows.getString("display_name")).isEqualTo("legacy-admin");
                assertThat(rows.getTimestamp("created_at")).isNotNull();
                assertThat(rows.getTimestamp("updated_at")).isNotNull();
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject("id", UUID.class)).isEqualTo(viewer);
                assertThat(rows.getString("username")).isEqualTo("legacy-viewer");
                assertThat(rows.getString("password_hash")).isEqualTo(hash);
                assertThat(rows.getString("role")).isEqualTo("VIEWER");
                assertThat(rows.getBoolean("enabled")).isFalse();
                assertThat(rows.getString("display_name")).isEqualTo("legacy-viewer");
                assertThat(rows.getTimestamp("created_at")).isNotNull();
                assertThat(rows.getTimestamp("updated_at")).isNotNull();
                assertThat(rows.next()).isFalse();
            }
            try (ResultSet rows = statement.executeQuery(
                    "select organization_id,actor_id,action,entity_id,occurred_at,result,metadata from audit_events where id='"
                            + audit + "'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject("organization_id", UUID.class)).isEqualTo(org);
                assertThat(rows.getObject("actor_id", UUID.class)).isEqualTo(admin);
                assertThat(rows.getString("action")).isEqualTo("USER_CREATED");
                assertThat(rows.getObject("entity_id", UUID.class)).isEqualTo(viewer);
                assertThat(rows.getTimestamp("occurred_at").toInstant())
                        .isEqualTo(java.time.Instant.parse("2025-01-02T03:04:05Z"));
                assertThat(rows.getString("result")).isNull();
                assertThat(rows.getString("metadata")).isNull();
            }
            UUID operator = UUID.randomUUID();
            statement.executeUpdate("insert into app_users(id,organization_id,username,password_hash,role,enabled,display_name) "
                    + "values ('" + operator + "','" + org + "','new-operator','" + hash + "','OPERATOR',true,'New Operator')");
            try (ResultSet rows = statement.executeQuery("select role from app_users where id='" + operator + "'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("OPERATOR");
            }
        }
    }

    private static Connection connection() throws Exception {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static Map<Integer, Integer> checksums() throws Exception {
        var result = new java.util.HashMap<Integer, Integer>();
        try (Connection connection = connection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(
                     "select version::integer, checksum from flyway_schema_history where success order by installed_rank")) {
            while (rows.next()) result.put(rows.getInt(1), rows.getInt(2));
        }
        return result;
    }
}
