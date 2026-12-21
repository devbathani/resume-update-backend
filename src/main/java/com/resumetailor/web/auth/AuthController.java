package com.resumetailor.web.auth;

import com.resumetailor.service.AuthService;
import com.resumetailor.web.dto.ApiResponse;
import com.resumetailor.web.dto.AuthDtos.LoginRequest;
import com.resumetailor.web.dto.AuthDtos.RefreshRequest;
import com.resumetailor.web.dto.AuthDtos.SignupRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AuthService.Tokens> signup(@Valid @RequestBody SignupRequest request) {
        return ApiResponse.ok(auth.signup(request.email(), request.password(), request.name()));
    }

    @PostMapping("/login")
    public ApiResponse<AuthService.Tokens> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.ok(auth.login(request.email(), request.password()));
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthService.Tokens> refresh(@Valid @RequestBody RefreshRequest request) {
        return ApiResponse.ok(auth.refresh(request.refreshToken()));
    }

    /** Ends this device's session: its refresh token stops working and its access token is rejected. */
    @PostMapping("/logout")
    public ApiResponse<Void> logout() {
        auth.logout(Principal.current().sessionId());
        return ApiResponse.ok(null);
    }

    @GetMapping("/session")
    public ApiResponse<AuthService.Account> session() {
        return ApiResponse.ok(auth.account(Principal.current().email()));
    }
}
