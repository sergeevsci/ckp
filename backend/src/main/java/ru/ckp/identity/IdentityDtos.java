package ru.ckp.identity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class IdentityDtos {
    private IdentityDtos() {}

    public enum Role { ADMIN, OPERATOR, VIEWER }
    public record UserView(UUID id, String username, String displayName, Role role, boolean enabled,
                           Instant createdAt, Instant updatedAt, Instant passwordChangedAt, boolean passwordConfigured) {}
    public record UserPage(List<UserView> items, int page, int size, long total) {}
    public record MeView(UUID id, String username, String displayName, UUID organizationId,
                         String organizationName, Role role, Instant passwordChangedAt) {}
    public record CreateUser(@NotNull @Size(min=1,max=100) @Pattern(regexp="[A-Za-z0-9._@-]+") String username,
                             @NotBlank @Size(max=200) String displayName, @NotNull Role role) {}
    public record UpdateUser(@NotBlank @Size(max=200) String displayName) {}
    public record ChangeRole(@NotNull Role role) {}
    public record ChangePassword(
            @NotNull @Schema(accessMode=Schema.AccessMode.WRITE_ONLY,format="password") String currentPassword,
            @NotNull @Schema(accessMode=Schema.AccessMode.WRITE_ONLY,format="password") String newPassword) {
        @Override public String toString() { return "ChangePassword[REDACTED]"; }
    }
    public record PasswordSetup(
            @NotNull @Schema(accessMode=Schema.AccessMode.WRITE_ONLY,format="password") String token,
            @NotNull @Schema(accessMode=Schema.AccessMode.WRITE_ONLY,format="password") String newPassword) {
        @Override public String toString() { return "PasswordSetup[REDACTED]"; }
    }
    public record SetupResult(UserView user, String setupToken, Instant expiresAt) {
        @Override public String toString() { return "SetupResult[userId=" + user.id() + ", expiresAt=" + expiresAt + "]"; }
    }
}
