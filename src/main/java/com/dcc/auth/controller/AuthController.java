package com.dcc.auth.controller;

import com.dcc.auth.security.AuthContext;
import com.dcc.auth.service.AuthService;
import com.dcc.auth.service.AuthService.AuthResult;
import com.dcc.auth.service.AuthService.UserDto;
import com.dcc.common.api.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/v1/auth", "/api/auth"})
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<AuthResult>> register(@RequestBody RegisterRequest request) {
        AuthResult result = authService.register(
                request == null ? null : request.username(),
                request == null ? null : request.password(),
                request == null ? null : request.email()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(result));
    }

    @PostMapping("/login")
    public ApiResponse<AuthResult> login(@RequestBody LoginRequest request) {
        return ApiResponse.ok(authService.login(
                request == null ? null : request.username(),
                request == null ? null : request.password()
        ));
    }

    @GetMapping("/me")
    public ApiResponse<UserDto> me() {
        return ApiResponse.ok(authService.getUser(AuthContext.requireUserId()));
    }

    public record RegisterRequest(String username, String password, String email) {
    }

    public record LoginRequest(String username, String password) {
    }
}
