package com.robot.mes;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@Transactional(readOnly=true)
public class AuthController {
    private final BitableStore db;
    private final PasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    record Attempt(long start, int count) {}
    public AuthController(BitableStore db, PasswordEncoder passwords, JwtEncoder encoder) {
        this.db=db; this.passwords=passwords; this.encoder=encoder;
    }
    record Login(@NotBlank @Size(max=60) String username, @NotBlank @Size(max=72) String password) {}
    @PostMapping("/auth/login")
    public Map<String,Object> login(@Valid @RequestBody Login input, HttpServletRequest request) {
        long now = System.currentTimeMillis();
        attempts.entrySet().removeIf(e -> now - e.getValue().start > 600_000);
        String key = request.getRemoteAddr()+":"+input.username();
        if (attempts.size() >= 10000 && !attempts.containsKey(key)) throw new ApiError(HttpStatus.TOO_MANY_REQUESTS, "请稍后登录");
        Attempt attempt = attempts.compute(key, (k,v) -> v == null ? new Attempt(now,1) : new Attempt(v.start,v.count+1));
        if (attempt.count > 30) throw new ApiError(HttpStatus.TOO_MANY_REQUESTS, "登录尝试过多，10分钟后重试");
        var users=db.rows("app_user","username",input.username());
        if (users.isEmpty() || !Boolean.TRUE.equals(users.getFirst().get("enabled")) ||
            !passwords.matches(input.password(), (String) users.getFirst().get("password_hash")))
            throw new ApiError(HttpStatus.UNAUTHORIZED,"账号或密码错误");
        var user=users.getFirst();
        attempts.remove(key);
        var claims=JwtClaimsSet.builder().issuer("humanoid-mes").subject(input.username())
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(28800))
            .claim("ver", user.get("auth_version")).build();
        String token=encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
        return Map.of("token",token,"username",user.get("username"),"display_name",user.get("display_name"),"role",user.get("role"));
    }
    @GetMapping("/auth/me")
    public Map<String,Object> me(Authentication a) {
        var user=db.find("app_user","username",a.getName());
        return Map.of("username",user.get("username"),"display_name",user.get("display_name"),"role",user.get("role"));
    }
    record PasswordChange(@NotBlank @Size(max=72) String oldPassword, @NotBlank @Size(min=12,max=72) String newPassword) {}
    @PostMapping("/auth/password") @Transactional
    public Map<String,Boolean> password(@Valid @RequestBody PasswordChange input, Authentication a) {
        validatePassword(input.newPassword());
        var user=db.find("app_user","username",a.getName());
        String hash=(String)user.get("password_hash");
        if (!passwords.matches(input.oldPassword(),hash)) throw ApiError.bad("原密码不正确");
        db.update("app_user",((Number)user.get("id")).longValue(),"password_hash",passwords.encode(input.newPassword()),"auth_version",((Number)user.get("auth_version")).longValue()+1);
        db.insert("audit_log","actor",a.getName(),"action","PASSWORD_CHANGE","entity",a.getName(),"details","密码已更新，旧令牌失效");
        return Map.of("ok",true);
    }
    @GetMapping("/users") @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String,Object>> users() {
        var users=db.rows("app_user"); users.forEach(user->{ user.remove("password_hash"); user.remove("auth_version"); }); return users;
    }
    record NewUser(@NotBlank @Pattern(regexp="[a-zA-Z0-9_.-]{3,60}") String username,
        @NotBlank @Size(min=12,max=72) String password, @NotBlank @Size(max=80) String displayName,
        @Pattern(regexp="ADMIN|ENGINEER|OPERATOR|QUALITY|VIEWER") @NotNull String role) {}
    @PostMapping("/users") @PreAuthorize("hasRole('ADMIN')") @Transactional
    public Map<String,Boolean> user(@Valid @RequestBody NewUser input, Authentication a) {
        validatePassword(input.password());
        db.insert("app_user","username",input.username(),"password_hash",passwords.encode(input.password()),"display_name",input.displayName(),"role",input.role());
        db.insert("audit_log","actor",a.getName(),"action","CREATE_USER","entity",input.username(),"details",input.role());
        return Map.of("ok",true);
    }
    private void validatePassword(String password) {
        if(password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72) throw ApiError.bad("密码不能超过72字节");
    }
}
