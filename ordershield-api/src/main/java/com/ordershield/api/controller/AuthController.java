package com.ordershield.api.controller;

import com.ordershield.api.security.JwtService;
import com.ordershield.saga.domain.UserAccount;
import com.ordershield.saga.domain.UserRole;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthController(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request) {
        List<UserAccount> users = jdbcTemplate.query(
                "SELECT id, email, password_hash, full_name, role FROM users WHERE LOWER(email) = LOWER(?)",
                (rs, rowNum) -> new UserAccount(
                        rs.getString("id"),
                        rs.getString("email"),
                        rs.getString("password_hash"),
                        rs.getString("full_name"),
                        UserRole.valueOf(rs.getString("role"))
                ),
                request.email().trim()
        );

        if (users.isEmpty() || !passwordEncoder.matches(request.password(), users.getFirst().passwordHash())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid email or password."));
        }

        UserAccount user = users.getFirst();
        String token = jwtService.issueToken(user.id(), user.email(), user.fullName(), user.role());
        return ResponseEntity.ok(new LoginResponse(
                token, "Bearer", user.id(), user.email(), user.fullName(), user.role().name()
        ));
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(Authentication authentication) {
        if (authentication != null && authentication.getDetails() instanceof JwtService.JwtPrincipal p) {
            return ResponseEntity.ok(Map.of(
                    "userId", p.userId(),
                    "email", p.email(),
                    "fullName", p.fullName(),
                    "role", p.role().name()
            ));
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Not authenticated"));
    }

    public record LoginRequest(@Email @NotBlank String email, @NotBlank String password) {}
    public record LoginResponse(String token, String tokenType, String userId, String email, String fullName, String role) {}
}
