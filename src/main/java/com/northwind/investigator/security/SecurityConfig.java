package com.northwind.investigator.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * HTTP Basic authentication with two roles. The API is stateless: credentials are sent
 * with every request, no session is created, so CSRF protection is not needed.
 */
@Configuration
@EnableConfigurationProperties(SecurityUsersProperties.class)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            AuditingAuthenticationEntryPoint entryPoint,
                                            AuditingAccessDeniedHandler accessDeniedHandler) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.authenticationEntryPoint(entryPoint))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                // The H2 console renders in frames; allow same-origin framing only.
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/**").hasRole(Role.HR.name())
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/h2-console/**").hasRole(Role.HR.name())
                        .requestMatchers("/api/security-events/**").hasRole(Role.HR.name())
                        .requestMatchers("/api/eval/**").hasRole(Role.HR.name())
                        .anyRequest().authenticated());
        return http.build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * Demo users from configuration, with passwords hashed at startup.
     */
    @Bean
    UserDetailsService userDetailsService(SecurityUsersProperties properties, PasswordEncoder encoder) {
        Set<String> seen = new HashSet<>();
        List<UserDetails> users = properties.users().stream().map(account -> {
            if (!seen.add(account.username())) {
                throw new IllegalStateException("Duplicate username in configuration: " + account.username());
            }
            return User.withUsername(account.username())
                    .password(encoder.encode(account.password()))
                    .roles(account.role().name())
                    .build();
        }).toList();
        return new InMemoryUserDetailsManager(users);
    }
}
