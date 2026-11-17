package ru.ckp.identity;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import static ru.ckp.identity.IdentityDtos.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class IdentityService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String,String> SORTS = Map.of(
            "username", "username", "displayName", "display_name", "role", "role",
            "enabled", "enabled", "createdAt", "created_at");
    private static final RowMapper<UserRow> ROW = (rs, n) -> new UserRow(
            new UserView(rs.getObject("id", UUID.class), rs.getString("username"), rs.getString("display_name"),
                    Role.valueOf(rs.getString("role")), rs.getBoolean("enabled"), instant(rs,"created_at"),
                    instant(rs,"updated_at"), instant(rs,"password_changed_at"), rs.getString("password_hash") != null),
            rs.getObject("organization_id", UUID.class), rs.getString("password_hash"), rs.getLong("credential_version"));
    private final JdbcClient jdbc;
    private final PasswordEncoder passwords;
    private final Audit audit;

    public IdentityService(JdbcClient jdbc, PasswordEncoder passwords, Audit audit) {
        this.jdbc = jdbc; this.passwords = passwords; this.audit = audit;
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public UserPage list(TenantPrincipal actor, int page, int size, String sort, String direction) {
        requireAdmin(actor);
        String column = SORTS.get(sort);
        if (page < 0 || size < 1 || size > 100 || column == null
                || !("asc".equalsIgnoreCase(direction) || "desc".equalsIgnoreCase(direction))) {
            throw ApiException.invalid("Некорректные параметры страницы или сортировки");
        }
        var items = jdbc.sql("select * from app_users where organization_id=:org order by " + column
                        + " " + direction.toLowerCase(java.util.Locale.ROOT) + ", id asc limit :size offset :offset")
                .param("org",actor.organizationId()).param("size",size).param("offset",(long)page * size)
                .query(ROW).list().stream().map(UserRow::view).toList();
        long total = jdbc.sql("select count(*) from app_users where organization_id=?")
                .param(actor.organizationId()).query(Long.class).single();
        return new UserPage(items,page,size,total);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public UserView get(TenantPrincipal actor, UUID id) {
        requireAdmin(actor);
        return target(actor.organizationId(),id).view();
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public MeView me(TenantPrincipal actor) {
        UserView user = target(actor.organizationId(),actor.userId()).view();
        return new MeView(user.id(),user.username(),user.displayName(),actor.organizationId(),
                actor.organizationName(),user.role(),user.passwordChangedAt());
    }

    public SetupResult create(TenantPrincipal actor, CreateUser input) {
        lockActor(actor,true);
        UUID id = UUID.randomUUID();
        Token token = newToken();
        int inserted = jdbc.sql("""
                insert into app_users(id,organization_id,username,display_name,role,enabled,created_by,setup_token_hash,setup_expires_at)
                values (:id,:org,:username,:displayName,:role,true,:actor,:token,:expires)
                on conflict (username) do nothing
                """).param("id",id).param("org",actor.organizationId()).param("username",input.username())
                .param("displayName",input.displayName()).param("role",input.role().name()).param("actor",actor.userId())
                .param("token",token.hash()).param("expires",java.sql.Timestamp.from(token.expiresAt())).update();
        if (inserted == 0) throw new ApiException(HttpStatus.CONFLICT,"USERNAME_TAKEN","Имя пользователя уже занято");
        audit.record(actor,"USER_CREATED",id,"SUCCESS",Map.of("role",input.role().name()));
        audit.record(actor,"PASSWORD_RESET_REQUESTED",id,"SUCCESS",Map.of("reason","INITIAL_SETUP"));
        return new SetupResult(target(actor.organizationId(),id).view(),token.value(),token.expiresAt());
    }

    public UserView update(TenantPrincipal actor, UUID id, UpdateUser input) {
        lockActor(actor,true);
        target(actor.organizationId(),id);
        jdbc.sql("update app_users set display_name=?,updated_at=clock_timestamp() where id=? and organization_id=?")
                .params(input.displayName(),id,actor.organizationId()).update();
        audit.record(actor,"USER_UPDATED",id);
        return target(actor.organizationId(),id).view();
    }

    public UserView changeRole(TenantPrincipal actor, UUID id, ChangeRole input) {
        lockActor(actor,true);
        UserRow row = target(actor.organizationId(),id);
        if (row.view().role() == input.role()) return row.view();
        if (input.role() != Role.ADMIN) protectLastAdmin(row);
        jdbc.sql("update app_users set role=?,updated_at=clock_timestamp() where id=? and organization_id=?")
                .params(input.role().name(),id,actor.organizationId()).update();
        audit.record(actor,"USER_ROLE_CHANGED",id,"SUCCESS",
                Map.of("previousRole",row.view().role().name(),"role",input.role().name()));
        return target(actor.organizationId(),id).view();
    }

    public UserView setEnabled(TenantPrincipal actor, UUID id, boolean enabled) {
        lockActor(actor,true);
        UserRow row = target(actor.organizationId(),id);
        if (row.view().enabled() == enabled) return row.view();
        if (!enabled) protectLastAdmin(row);
        jdbc.sql("""
                update app_users set enabled=?,updated_at=clock_timestamp(),credential_version=credential_version+1,
                setup_token_hash=null,setup_expires_at=null where id=? and organization_id=?
                """).params(enabled,id,actor.organizationId()).update();
        audit.record(actor,enabled ? "USER_ENABLED" : "USER_DISABLED",id);
        return target(actor.organizationId(),id).view();
    }

    public SetupResult resetPassword(TenantPrincipal actor, UUID id) {
        lockActor(actor,true);
        UserRow row = target(actor.organizationId(),id);
        protectLastAdmin(row);
        if (!row.view().enabled()) throw new ApiException(HttpStatus.CONFLICT,"USER_DISABLED","Пользователь отключён");
        Token token = newToken();
        jdbc.sql("""
                update app_users set password_hash=null,credential_version=credential_version+1,
                setup_token_hash=?,setup_expires_at=?,updated_at=clock_timestamp() where id=? and organization_id=?
                """).params(token.hash(),java.sql.Timestamp.from(token.expiresAt()),id,actor.organizationId()).update();
        audit.record(actor,"PASSWORD_RESET_REQUESTED",id);
        return new SetupResult(target(actor.organizationId(),id).view(),token.value(),token.expiresAt());
    }

    public void changePassword(TenantPrincipal actor, ChangePassword input) {
        UserRow row = lockActor(actor,false);
        PasswordPolicy.validate(input.newPassword());
        if (!matches(input.currentPassword(),row.passwordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_CURRENT_PASSWORD","Текущий пароль неверен");
        }
        if (matches(input.newPassword(),row.passwordHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST,"PASSWORD_REUSED","Новый пароль должен отличаться от текущего");
        }
        jdbc.sql("""
                update app_users set password_hash=?,credential_version=credential_version+1,
                password_changed_at=clock_timestamp(),updated_at=clock_timestamp(),setup_token_hash=null,setup_expires_at=null
                where id=? and organization_id=?
                """).params(passwords.encode(input.newPassword()),actor.userId(),actor.organizationId()).update();
        audit.record(actor,"PASSWORD_CHANGED",actor.userId());
    }

    public void setupPassword(PasswordSetup input) {
        if (input.token() == null || !input.token().matches("[A-Za-z0-9_-]{43}")) throw invalidToken();
        String hash = hash(input.token());
        // Find the candidate first; after locking, use a new READ COMMITTED statement to recheck it.
        UserRow candidate = jdbc.sql("select * from app_users where setup_token_hash=?").param(hash)
                .query(ROW).optional().orElseThrow(IdentityService::invalidToken);
        lockOrganization(candidate.organizationId());
        UserRow row = jdbc.sql("""
                select * from app_users where setup_token_hash=? and organization_id=? and enabled=true
                and setup_expires_at>clock_timestamp()
                """).params(hash,candidate.organizationId()).query(ROW).optional().orElseThrow(IdentityService::invalidToken);
        PasswordPolicy.validate(input.newPassword());
        int consumed = jdbc.sql("""
                update app_users set password_hash=?,credential_version=credential_version+1,
                password_changed_at=clock_timestamp(),updated_at=clock_timestamp(),setup_token_hash=null,setup_expires_at=null
                where id=? and organization_id=? and setup_token_hash=? and enabled=true and setup_expires_at>clock_timestamp()
                """).params(passwords.encode(input.newPassword()),row.view().id(),row.organizationId(),hash).update();
        if (consumed != 1) throw invalidToken();
        TenantPrincipal actor = new TenantPrincipal(row.view().id(),row.organizationId(),"","",
                row.view().username(),null,row.view().role().name(),row.credentialVersion()+1);
        audit.record(actor,"PASSWORD_RESET_COMPLETED",row.view().id());
    }

    private UserRow lockActor(TenantPrincipal actor, boolean admin) {
        lockOrganization(actor.organizationId());
        UserRow current = jdbc.sql("select * from app_users where id=? and organization_id=?")
                .params(actor.userId(),actor.organizationId()).query(ROW).optional().orElseThrow(IdentityService::unauthorized);
        if (!current.view().enabled() || current.passwordHash() == null
                || current.credentialVersion() != actor.credentialVersion()
                || !Objects.equals(current.passwordHash(),actor.password())) throw unauthorized();
        if (!current.view().role().name().equals(actor.role()) || (admin && current.view().role() != Role.ADMIN)) {
            throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Недостаточно прав");
        }
        return current;
    }

    private void lockOrganization(UUID organizationId) {
        jdbc.sql("select id from organizations where id=? for update").param(organizationId)
                .query(UUID.class).optional().orElseThrow(IdentityService::unauthorized);
    }

    private UserRow target(UUID organizationId, UUID id) {
        return jdbc.sql("select * from app_users where id=? and organization_id=?").params(id,organizationId)
                .query(ROW).optional().orElseThrow(ApiException::notFound);
    }

    private void protectLastAdmin(UserRow target) {
        if (!target.view().enabled() || target.view().role() != Role.ADMIN || target.passwordHash() == null) return;
        long admins = jdbc.sql("""
                select count(*) from app_users where organization_id=? and enabled=true and role='ADMIN' and password_hash is not null
                """).param(target.organizationId()).query(Long.class).single();
        if (admins <= 1) throw new ApiException(HttpStatus.CONFLICT,"LAST_ADMIN","Нельзя отключить последнего действующего администратора");
    }

    private static void requireAdmin(TenantPrincipal actor) {
        if (!"ADMIN".equals(actor.role())) throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Недостаточно прав");
    }

    private boolean matches(String password, String encoded) {
        if (password == null || encoded == null || password.getBytes(StandardCharsets.UTF_8).length > 72) return false;
        try { return passwords.matches(password,encoded); }
        catch (IllegalArgumentException ex) { return false; }
    }

    private static Token newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new Token(value,hash(value),Instant.now().plus(30,ChronoUnit.MINUTES));
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 unavailable"); }
    }

    private static Instant instant(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name);
        return value == null ? null : value.toInstant();
    }
    private static ApiException invalidToken() { return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_SETUP_TOKEN","Ссылка недействительна или истекла"); }
    private static ApiException unauthorized() { return new ApiException(HttpStatus.UNAUTHORIZED,"UNAUTHORIZED","Требуется повторный вход"); }
    private record UserRow(UserView view, UUID organizationId, String passwordHash, long credentialVersion) {
        @Override public String toString() { return "UserRow[id=" + view.id() + "]"; }
    }
    private record Token(String value, String hash, Instant expiresAt) {
        @Override public String toString() { return "Token[REDACTED]"; }
    }
}
