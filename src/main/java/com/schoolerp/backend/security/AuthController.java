package com.schoolerp.backend.security;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    record Login(@NotBlank @Size(max = 80) String username, @NotBlank @Size(max = 64) String password, Boolean phone) { }
    record ChangePassword(@NotBlank @Size(max = 64) String currentPassword, @NotBlank @Size(min = 8, max = 64) String newPassword) { }

    record Phone(@Pattern(regexp = "Expo(nent)?PushToken\\[[\\w-]{1,150}]") String address) { }

    private final AuthService auth;

    AuthController(AuthService auth) { this.auth = auth; }

    @PostMapping("/login")
    Map<String, Object> login(@Valid @RequestBody Login b) { return auth.login(b.username(), b.password(), Boolean.TRUE.equals(b.phone())); }

    @GetMapping("/usernames")
    List<Map<String, Object>> usernames() { return auth.usernames(); }

    @GetMapping("/me")
    Me me(@AuthenticationPrincipal AuthUser user) { return new Me(user, auth.children(user), auth.logo(user)); }

    /** The signed-in person, the students a parent looks after, and which logo the school has now. */
    record Me(@JsonUnwrapped AuthUser user, List<String> children, String logo) { }

    @PostMapping("/logout")
    void logout(HttpServletRequest req) { auth.logout(TokenAuthFilter.token(req)); }

    /** The app on a phone says where its notifications go, or null when the person switches them off. */
    @PutMapping("/phone")
    void phone(@Valid @RequestBody Phone b, HttpServletRequest req) { auth.phone(TokenAuthFilter.token(req), b.address()); }

    @PostMapping("/change-password")
    void changePassword(@AuthenticationPrincipal AuthUser user, @Valid @RequestBody ChangePassword b, HttpServletRequest req) {
        auth.changePassword(user, TokenAuthFilter.token(req), b.currentPassword(), b.newPassword());
    }
}
