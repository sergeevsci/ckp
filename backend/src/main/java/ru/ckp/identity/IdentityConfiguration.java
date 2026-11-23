package ru.ckp.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;

@Configuration
public class IdentityConfiguration {
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean UserDetailsService users(JdbcClient jdbc) {
        return username -> jdbc.sql("""
                select u.id,u.organization_id,o.name,o.inn,u.username,u.password_hash,u.role,u.credential_version
                from app_users u join organizations o on o.id=u.organization_id
                where u.username=:username and u.enabled=true and u.password_hash is not null
                """).param("username", username).query((rs, n) -> new TenantPrincipal(
                    rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getString(6), rs.getString(7), rs.getLong(8)))
                .optional().orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    @Bean SecurityFilterChain security(HttpSecurity http,
            @Value("${ckp.security.allowed-origins}") String origins) throws Exception {
        return http.csrf(csrf -> csrf.disable()) // Replaced by mandatory non-simple header + Origin guard below.
                .cors(cors -> cors.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers(HttpMethod.GET, "/api/health").permitAll()
                        .requestMatchers("/api/v1/users", "/api/v1/users/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/password-setup").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/me/change-password").authenticated()
                        .requestMatchers(HttpMethod.GET, "/**").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/catalog/import", "/api/v1/products/*/revisions", "/api/v1/demo/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST,
                                 "/api/v1/shipments/import", "/api/v1/shipments/*/verifications",
                                 "/api/v1/shipments/*/revisions", "/api/v1/shipments/*/archive",
                                 "/api/v1/shipments/*/upd/revisions",
                                "/api/v1/shipments/*/upd", "/api/v1/shipments/*/upd/xml",
                                "/api/v1/shipments/*/veterinary-documents", "/api/v1/shipments/*/aggregation",
                                "/api/v1/shipments/*/scan-sessions", "/api/v1/scan-sessions/*/events").hasAnyRole("ADMIN","OPERATOR")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.accessDeniedHandler((req,res,ex) -> {
                    res.setStatus(403); res.setContentType("application/json;charset=UTF-8");
                    res.getWriter().write("{\"code\":\"FORBIDDEN\",\"message\":\"Недостаточно прав\"}");
                }))
                .httpBasic(b -> b.authenticationEntryPoint((req,res,ex) -> {
                    res.setStatus(401); res.setContentType("application/json;charset=UTF-8");
                    res.getWriter().write("{\"code\":\"UNAUTHORIZED\",\"message\":\"Требуется вход\"}");
                }))
                .addFilterBefore(new RequestGuard(origins), BasicAuthenticationFilter.class)
                .build();
    }

    @Bean ApplicationRunner bootstrap(JdbcClient jdbc, PasswordEncoder encoder, TransactionTemplate transactions,
            @Value("${ckp.bootstrap.username}") String username,
            @Value("${ckp.bootstrap.password}") String password,
            @Value("${ckp.bootstrap.organization-name}") String name,
            @Value("${ckp.bootstrap.inn}") String inn) {
        return args -> {
            transactions.executeWithoutResult(tx -> {
                jdbc.sql("lock table app_users in share row exclusive mode").update();
                if (jdbc.sql("select count(*) from app_users").query(Long.class).single() > 0) return;
                PasswordPolicy.validate(password);
                if (username == null || !username.matches("[A-Za-z0-9._@-]{1,100}")) {
                    throw new IllegalStateException("Set a valid CKP_ADMIN_USER");
                }
                UUID org = UUID.randomUUID();
                jdbc.sql("insert into organizations(id,name,inn) values (?,?,?)").params(org,name,inn).update();
                jdbc.sql("""
                        insert into app_users(id,organization_id,username,display_name,password_hash,role,enabled,password_changed_at)
                        values (?,?,?,?,?,'ADMIN',true,current_timestamp)
                        """).params(UUID.randomUUID(), org, username, username, encoder.encode(password)).update();
            });
        };
    }
}
