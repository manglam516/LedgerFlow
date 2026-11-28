package com.ledgerflow.auth;

import com.ledgerflow.user.UserResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(SessionCookiePolicy.AUTH_PATH)
class AuthController {
    private final AuthService auth;
    private final RefreshSessionService sessions;
    private final SessionCookiePolicy cookies;

    AuthController(AuthService auth, RefreshSessionService sessions, SessionCookiePolicy cookies) {
        this.auth = auth;
        this.sessions = sessions;
        this.cookies = cookies;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return auth.register(request);
    }

    @PostMapping("/login")
    ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        cookies.requireSessionRequest(http);
        return issued(auth.login(request, cookies.read(http)));
    }

    @PostMapping("/refresh")
    ResponseEntity<TokenResponse> refresh(HttpServletRequest http) {
        cookies.requireSessionRequest(http);
        var result = sessions.rotate(cookies.read(http));
        return result == null
                ? ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore())
                        .header(HttpHeaders.SET_COOKIE, cookies.clear().toString()).build()
                : issued(result);
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(HttpServletRequest http) {
        cookies.requireSessionRequest(http);
        sessions.revoke(cookies.read(http));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString()).build();
    }

    private ResponseEntity<TokenResponse> issued(RefreshSessionService.Issued session) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookies.set(session).toString()).body(session.access());
    }
}
