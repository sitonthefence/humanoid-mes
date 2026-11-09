package com.robot.mes;

import java.nio.charset.StandardCharsets;
import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean PasswordEncoder passwords() { return new BCryptPasswordEncoder(); }
    @Bean JwtDecoder decoder(@Value("${mes.jwt-secret}") String secret) {
        if (secret.getBytes(StandardCharsets.UTF_8).length < 32) throw new IllegalArgumentException("JWT_SECRET 至少 32 字节");
        var decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
            .macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("humanoid-mes"));
        return decoder;
    }
    @Bean JwtEncoder encoder(@Value("${mes.jwt-secret}") String secret) {
        return new NimbusJwtEncoder(new com.nimbusds.jose.jwk.source.ImmutableSecret<>(secret.getBytes(StandardCharsets.UTF_8)));
    }
    @Bean SecurityFilterChain security(HttpSecurity http, BitableStore db,ObjectMapper json) throws Exception {
        return http.csrf(c -> c.disable())
            .addFilterBefore(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(jakarta.servlet.http.HttpServletRequest request,
                    jakarta.servlet.http.HttpServletResponse response,jakarta.servlet.FilterChain chain) throws jakarta.servlet.ServletException,java.io.IOException {
                    try { chain.doFilter(request,response); }
                    catch(ApiError e) {
                        if(response.isCommitted()) throw e;
                        response.setStatus(e.status.value()); response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
                        json.writeValue(response.getWriter(),java.util.Map.of("message",e.getMessage()));
                    }
                }
            },BearerTokenAuthenticationFilter.class)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a.requestMatchers("/api/auth/login", "/actuator/health").permitAll().anyRequest().authenticated())
            .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(jwt -> {
                var users = db.read(()->db.rows("app_user","username",jwt.getSubject()));
                if (users.isEmpty() || !Boolean.TRUE.equals(users.getFirst().get("enabled"))
                    || !(jwt.getClaim("ver") instanceof Number version)
                    || ((Number) users.getFirst().get("auth_version")).longValue() != version.longValue())
                    throw new BadCredentialsException("账号或令牌已失效");
                return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_" + users.getFirst().get("role"))), jwt.getSubject());
            })))
            .build();
    }
}
