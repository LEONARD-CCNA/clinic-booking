package io.github.leonardccna.clinic;

import java.util.UUID;

import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class Security {

    @Bean
    SecurityFilterChain rules(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/staff/**").hasRole("STAFF")
                        .requestMatchers("/api/**", "/", "/index.html", "/app.js", "/style.css", "/error").permitAll()
                        .anyRequest().denyAll())
                .httpBasic(Customizer.withDefaults())
                // Nothing here signs in with a cookie, so there's no session for another site to borrow.
                .csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(h -> h.contentSecurityPolicy(p -> p.policyDirectives("default-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'")))
                .build();
    }

    @Bean
    PasswordEncoder passwords() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService staff(ClinicSettings settings, PasswordEncoder encoder) {
        String password = settings.staff().password();
        if (password == null || password.isBlank()) {
            password = UUID.randomUUID().toString();
            LoggerFactory.getLogger(Security.class).warn("CLINIC_STAFF_PASSWORD isn't set. For this run, sign in as {} with {}",
                    settings.staff().username(), password);
        }
        return new InMemoryUserDetailsManager(User.withUsername(settings.staff().username()).password(encoder.encode(password)).roles("STAFF").build());
    }
}
