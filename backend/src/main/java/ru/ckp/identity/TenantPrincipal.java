package ru.ckp.identity;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public record TenantPrincipal(UUID userId, UUID organizationId, String organizationName, String inn,
                              String username, String password, String role) implements UserDetails {
    public Collection<? extends GrantedAuthority> getAuthorities() { return List.of(new SimpleGrantedAuthority("ROLE_" + role)); }
    public String getPassword() { return password; }
    public String getUsername() { return username; }
}
