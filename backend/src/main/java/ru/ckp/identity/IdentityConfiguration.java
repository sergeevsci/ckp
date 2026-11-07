package ru.ckp.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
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
                select u.id,u.organization_id,o.name,o.inn,u.username,u.password_hash,u.role
                from app_users u join organizations o on o.id=u.organization_id
                where u.username=:username and u.enabled=true
                """).param("username", username).query((rs, n) -> new TenantPrincipal(
                    rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getString(6), rs.getString(7)))
                .optional().orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    @Bean SecurityFilterChain security(HttpSecurity http,
            @Value("${ckp.security.allowed-origins}") String origins) throws Exception {
        return http.csrf(csrf -> csrf.disable()) // Replaced by mandatory non-simple header + Origin guard below.
                .cors(cors -> cors.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers("/api/health").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/**").authenticated()
                        .anyRequest().hasRole("ADMIN"))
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
            if (jdbc.sql("select count(*) from app_users").query(Long.class).single() > 0) return;
            if (password.length() < 12) throw new IllegalStateException("Set CKP_ADMIN_PASSWORD to at least 12 characters for first startup");
            transactions.executeWithoutResult(tx -> {
                UUID org = UUID.randomUUID();
                jdbc.sql("insert into organizations(id,name,inn) values (?,?,?)").params(org,name,inn).update();
                jdbc.sql("insert into app_users(id,organization_id,username,password_hash,role,enabled) values (?,?,?,?, 'ADMIN',true)")
                        .params(UUID.randomUUID(), org, username, encoder.encode(password)).update();
            });
        };
    }
}
