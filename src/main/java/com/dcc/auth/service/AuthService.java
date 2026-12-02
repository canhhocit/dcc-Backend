package com.dcc.auth.service;

import com.dcc.auth.entity.UserEntity;
import com.dcc.auth.repository.UserRepository;
import com.dcc.auth.security.JwtTokenService;
import com.dcc.auth.security.UserPrincipal;
import com.dcc.common.exception.DccException;
import com.dcc.common.exception.ValidationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class AuthService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{3,50}$");
    private final UserRepository userRepository;
    private final JwtTokenService jwtTokenService;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(UserRepository userRepository, JwtTokenService jwtTokenService) {
        this.userRepository = userRepository;
        this.jwtTokenService = jwtTokenService;
    }

    @Transactional
    public AuthResult register(String rawUsername, String rawPassword, String rawEmail) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new ValidationException("Username must be 3-50 characters (letters, numbers, ., _, -)");
        }
        if (rawPassword == null || rawPassword.length() < 6) {
            throw new ValidationException("Password must be at least 6 characters");
        }
        if (userRepository.existsByUsernameIgnoreCase(username)) {
            throw new ValidationException("Username '" + username + "' is already taken");
        }
        String email = rawEmail == null || rawEmail.isBlank() ? null : rawEmail.trim().toLowerCase(Locale.ROOT);
        if (email != null && userRepository.existsByEmailIgnoreCase(email)) {
            throw new ValidationException("Email '" + email + "' is already registered");
        }

        // First registered user on the instance becomes ADMIN; all subsequent users are USER
        String role = userRepository.count() == 0 ? "ADMIN" : "USER";
        String now = Instant.now().toString();
        UserEntity entity = new UserEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setUsername(username);
        entity.setEmail(email);
        entity.setPasswordHash(passwordEncoder.encode(rawPassword));
        entity.setRole(role);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        UserEntity saved = userRepository.save(entity);

        UserPrincipal principal = new UserPrincipal(saved.getId(), saved.getUsername(), saved.getRole());
        return new AuthResult(jwtTokenService.issueToken(principal), toUserDto(saved));
    }

    @Transactional(readOnly = true)
    public AuthResult login(String rawUsername, String rawPassword) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (username.isEmpty() || rawPassword == null || rawPassword.isEmpty()) {
            throw new ValidationException("Username and password are required");
        }
        UserEntity user = userRepository.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> new DccException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                        "Invalid username or password"));
        if (!passwordEncoder.matches(rawPassword, user.getPasswordHash())) {
            throw new DccException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                    "Invalid username or password");
        }
        UserPrincipal principal = new UserPrincipal(user.getId(), user.getUsername(), user.getRole());
        return new AuthResult(jwtTokenService.issueToken(principal), toUserDto(user));
    }

    @Transactional(readOnly = true)
    public UserDto getUser(String userId) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new DccException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "User not found"));
        return toUserDto(user);
    }

    private static UserDto toUserDto(UserEntity entity) {
        return new UserDto(entity.getId(), entity.getUsername(), entity.getEmail(), entity.getRole(), entity.getCreatedAt());
    }

    public record UserDto(String id, String username, String email, String role, String createdAt) {
    }

    public record AuthResult(String token, UserDto user) {
    }
}
