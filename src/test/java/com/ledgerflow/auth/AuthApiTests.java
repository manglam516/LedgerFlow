package com.ledgerflow.auth;

import com.ledgerflow.PostgresIntegrationTest;
import com.ledgerflow.wallet.WalletService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class AuthApiTests extends PostgresIntegrationTest {
    private static final String PASSWORD = "test-password";
    private final String email = UUID.randomUUID() + "@example.test";
    private final String otherEmail = UUID.randomUUID() + "@example.test";
    private final String submittedEmail = "  " + email.toUpperCase(Locale.ROOT) + "  ";
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtEncoder jwtEncoder;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @MockitoSpyBean
    private WalletService walletService;

    @AfterEach
    void removeTestUser() {
        jdbc.update("""
                DELETE FROM public.accounts a USING public.wallets w, public.users u
                WHERE a.wallet_id = w.id AND w.user_id = u.id AND u.email IN (?, ?)
                """, email, otherEmail);
        jdbc.update("""
                DELETE FROM public.wallets WHERE user_id IN (SELECT id FROM public.users WHERE email IN (?, ?))
                """, email, otherEmail);
        jdbc.update("DELETE FROM public.users WHERE email IN (?, ?)", email, otherEmail);
    }

    @Test
    void registersLogsInAndReturnsProfileForBothRoles() throws Exception {
        mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registration(PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());

        String hash = jdbc.queryForObject("SELECT password_hash FROM public.users WHERE email = ?",
                String.class, email);
        assertThat(hash != null && hash.startsWith("$2a$") && !hash.contains(PASSWORD)).isTrue();
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();

        String userToken = login();
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        mvc.perform(get("/api/v1/admin/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isForbidden());

        jdbc.update("UPDATE public.users SET role = 'ADMIN' WHERE email = ?", email);
        String adminToken = login();
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/api/v1/admin/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsMissingInvalidAndExpiredTokens() throws Exception {
        mvc.perform(get("/api/v1/users/me")).andExpect(status().isUnauthorized());

        var registration = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration(PASSWORD)))
                .andExpect(status().isCreated())
                .andReturn().getResponse();
        String userId = json.readTree(registration.getContentAsString()).get("id").asText();
        Instant now = Instant.now();
        String expired = token(userId, now.minusSeconds(300), now.minusSeconds(120));
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized());

        String valid = token(userId, now, now.plusSeconds(120));
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + valid))
                .andExpect(status().isOk());
        int signatureStart = valid.lastIndexOf('.') + 1;
        char replacement = valid.charAt(signatureStart) == 'A' ? 'B' : 'A';
        String tampered = valid.substring(0, signatureStart) + replacement + valid.substring(signatureStart + 1);
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tampered))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsInvalidInputAndCredentials() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration("é".repeat(37))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration("short")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/auth/login").header("X-LedgerFlow-Session", "1").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(PASSWORD)))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration(PASSWORD)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/auth/login").header("X-LedgerFlow-Session", "1").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("different-password")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsExactAndCaseVariantDuplicateEmails() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration(PASSWORD, email, "Alice")))
                .andExpect(status().isCreated());

        for (String duplicate : new String[] {email, submittedEmail}) {
            mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content(registration("different-password", duplicate, "Other")))
                    .andExpect(status().isConflict());
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.users WHERE email = ?",
                Integer.class, email)).isEqualTo(1);
        login();
    }

    @Test
    void rejectsInvalidRegistrationNameEmailAndMissingFields() throws Exception {
        for (String body : new String[] {
                registration(PASSWORD, "invalid-email", "Alice"),
                registration(PASSWORD, email, "   "),
                registration(PASSWORD, email, "a".repeat(101)),
                json.writeValueAsString(Map.of("name", "Alice", "email", email))
        }) {
            mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.users WHERE email = ?",
                Integer.class, email)).isZero();
    }

    @Test
    void handlesConcurrentRegistrationOfTheSameEmail() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> registerAtStart(ready, start));
            var second = executor.submit(() -> registerAtStart(ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(new Integer[] {first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM public.users WHERE email = ?",
                    Integer.class, email)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void registersWalletAndReadsOnlyTheAuthenticatedUsersWallet() throws Exception {
        mvc.perform(get("/api/v1/wallets/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/wallets/me/balance")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration(PASSWORD)))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration(PASSWORD, otherEmail, "Other user")))
                .andExpect(status().isCreated());
        UUID otherUserId = jdbc.queryForObject("SELECT id FROM public.users WHERE email = ?",
                UUID.class, otherEmail);
        jdbc.update("UPDATE public.wallets SET balance_paise = 123 WHERE user_id = ?", otherUserId);

        UUID ownerId = jdbc.queryForObject("SELECT id FROM public.users WHERE email = ?", UUID.class, email);
        UUID walletId = jdbc.queryForObject("SELECT id FROM public.wallets WHERE user_id = ?", UUID.class, ownerId);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.accounts
                WHERE wallet_id = ? AND account_type = 'WALLET' AND currency = 'INR'
                """, Integer.class, walletId)).isEqualTo(1);
        String authorization = "Bearer " + login();

        mvc.perform(get("/api/v1/wallets/me").header(HttpHeaders.AUTHORIZATION, authorization)
                        .param("userId", otherUserId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(walletId.toString()))
                .andExpect(jsonPath("$.balancePaise").value(0))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.createdAt").isString())
                .andExpect(jsonPath("$.updatedAt").isString());
        mvc.perform(get("/api/v1/wallets/me/balance").header(HttpHeaders.AUTHORIZATION, authorization)
                        .param("userId", otherUserId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(0))
                .andExpect(jsonPath("$.currency").value("INR"));
        mvc.perform(post("/api/v1/wallets/me/balance").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/ledger/entries").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isForbidden());
    }

    @Test
    void rollsBackTheUserWalletAndAccountWhenProvisioningFails() {
        var attemptedUserId = new AtomicReference<UUID>();
        var attemptedWalletId = new AtomicReference<UUID>();
        WalletService walletTarget = AopTestUtils.getUltimateTargetObject(walletService);
        doAnswer(invocation -> {
            attemptedUserId.set(invocation.getArgument(0, UUID.class));
            invocation.callRealMethod();
            UUID walletId = jdbc.queryForObject("SELECT id FROM public.wallets WHERE user_id = ?",
                    UUID.class, attemptedUserId.get());
            attemptedWalletId.set(walletId);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM public.accounts WHERE wallet_id = ?",
                    Integer.class, walletId)).isEqualTo(1);
            throw new IllegalStateException("Simulated provisioning failure");
        }).when(walletTarget).provision(any(UUID.class));

        assertThatThrownBy(() ->
                        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                                .content(registration(PASSWORD))))
                .hasRootCauseMessage("Simulated provisioning failure");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.users WHERE email = ?",
                Integer.class, email)).isZero();
        assertThat(attemptedUserId.get()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.wallets WHERE user_id = ?",
                Integer.class, attemptedUserId.get())).isZero();
        assertThat(attemptedWalletId.get()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.accounts WHERE wallet_id = ?",
                Integer.class, attemptedWalletId.get())).isZero();
    }

    @Test
    void rotatesHashedCredentialsAndRevokesTheFamilyOnReuse() throws Exception {
        var login = loginWithRefreshCookie();
        var original = refreshCookie(login);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(original.getValue().getBytes(StandardCharsets.US_ASCII));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.refresh_session_tokens WHERE token_hash = ?",
                Integer.class, hash)).isEqualTo(1);
        assertThat(login.getContentAsString().contains(original.getValue())).isFalse();

        var rotated = refreshCookie(refresh(original).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.email").value(email)).andReturn().getResponse());
        assertThat(rotated.getValue().equals(original.getValue())).isFalse();
        refresh(original).andExpect(status().isUnauthorized());
        refresh(rotated).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.refresh_session_families f JOIN public.users u ON u.id = f.user_id
                WHERE u.email = ? AND f.revoked_at IS NOT NULL
                """, Integer.class, email)).isEqualTo(1);
    }

    @Test
    void concurrentRefreshReuseRevokesTheWinningSuccessor() throws Exception {
        var original = refreshCookie(loginWithRefreshCookie());
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return refresh(original).andReturn().getResponse(); });
            var second = executor.submit(() -> { start.await(); return refresh(original).andReturn().getResponse(); });
            start.countDown();
            var a = first.get(5, TimeUnit.SECONDS);
            var b = second.get(5, TimeUnit.SECONDS);
            assertThat(java.util.List.of(a.getStatus(), b.getStatus())).containsExactlyInAnyOrder(200, 401);
            refresh(refreshCookie(a.getStatus() == 200 ? a : b)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void logoutClearsCookieAndRevokesRefreshWhileAccessRemainsStateless() throws Exception {
        var login = loginWithRefreshCookie();
        var original = refreshCookie(login);
        var current = refreshCookie(refresh(original).andExpect(status().isOk()).andReturn().getResponse());
        mvc.perform(post("/api/v1/auth/logout").header("X-LedgerFlow-Session", "1").cookie(current))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=0")));
        refresh(current).andExpect(status().isUnauthorized());
        var access = json.readTree(login.getContentAsString()).get("accessToken").asText();
        mvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk());
    }

    @Test
    void refreshPreservesTheAbsoluteExpiryAndDoesNotRevokeAnIndependentLogin() throws Exception {
        var original = refreshCookie(loginWithRefreshCookie());
        var expiresAt = jdbc.queryForObject("""
                SELECT f.expires_at FROM public.refresh_session_families f
                JOIN public.users u ON u.id = f.user_id WHERE u.email = ?
                """, java.time.OffsetDateTime.class, email);
        var rotated = refreshCookie(refresh(original).andExpect(status().isOk()).andReturn().getResponse());
        assertThat(jdbc.queryForObject("""
                SELECT f.expires_at FROM public.refresh_session_families f
                JOIN public.users u ON u.id = f.user_id WHERE u.email = ?
                """, java.time.OffsetDateTime.class, email)).isEqualTo(expiresAt);

        var independent = refreshCookie(mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).header("X-LedgerFlow-Session", "1")
                        .content(loginBody(PASSWORD)))
                .andExpect(status().isOk()).andReturn().getResponse());
        refresh(original).andExpect(status().isUnauthorized());
        refresh(rotated).andExpect(status().isUnauthorized());
        refresh(independent).andExpect(status().isOk());
    }

    @Test
    void rejectsExpiredRefreshFamilies() throws Exception {
        var cookie = refreshCookie(loginWithRefreshCookie());
        jdbc.update("""
                UPDATE public.refresh_session_families SET created_at = now() - interval '2 days',
                    expires_at = now() - interval '1 day'
                WHERE user_id = (SELECT id FROM public.users WHERE email = ?)
                """, email);
        refresh(cookie).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsMissingMalformedAndUnknownRefreshCredentials() throws Exception {
        mvc.perform(post("/api/v1/auth/refresh").header("X-LedgerFlow-Session", "1"))
                .andExpect(status().isUnauthorized());
        refresh(new Cookie("__Secure-ledgerflow-refresh", "malformed")).andExpect(status().isUnauthorized());
        refresh(new Cookie("__Secure-ledgerflow-refresh", "A".repeat(43)))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=0")));
    }

    @Test
    void restrictsBrowserOriginsAndRequiresTheSessionHeader() throws Exception {
        var cookie = refreshCookie(loginWithRefreshCookie());
        mvc.perform(post("/api/v1/auth/refresh").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/auth/logout").cookie(cookie).header("X-LedgerFlow-Session", "1")
                        .header(HttpHeaders.ORIGIN, "https://untrusted.example"))
                .andExpect(status().isForbidden());
        mvc.perform(options("/api/v1/auth/refresh").header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "X-LedgerFlow-Session"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
        refresh(cookie).andExpect(status().isOk());
    }

    private MockHttpServletResponse loginWithRefreshCookie() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration(PASSWORD)))
                .andExpect(status().isCreated());
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("X-LedgerFlow-Session", "1").content(loginBody(PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn().getResponse();
    }

    private static Cookie refreshCookie(MockHttpServletResponse response) {
        var cookie = response.getCookie("__Secure-ledgerflow-refresh");
        assertThat(cookie != null && cookie.isHttpOnly() && cookie.getSecure()).isTrue();
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Strict");
        return cookie;
    }

    private org.springframework.test.web.servlet.ResultActions refresh(Cookie cookie) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").header("X-LedgerFlow-Session", "1").cookie(cookie));
    }

    private int registerAtStart(CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Registration start timed out");
        }
        return mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration(PASSWORD)))
                .andReturn().getResponse().getStatus();
    }

    private String login() throws Exception {
        var response = mvc.perform(post("/api/v1/auth/login").header("X-LedgerFlow-Session", "1").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").isNumber())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andReturn().getResponse();
        return json.readTree(response.getContentAsString()).get("accessToken").asText();
    }

    private String registration(String password) {
        return registration(password, submittedEmail, "Alice");
    }

    private String registration(String password, String requestEmail, String name) {
        return json.writeValueAsString(Map.of("name", name, "email", requestEmail,
                "password", password, "role", "ADMIN"));
    }

    private String loginBody(String password) {
        return json.writeValueAsString(Map.of("email", submittedEmail, "password", password));
    }

    private String token(String userId, Instant issuedAt, Instant expiresAt) {
        var claims = JwtClaimsSet.builder().issuer(JwtService.ISSUER)
                .subject(userId).issuedAt(issuedAt).expiresAt(expiresAt)
                .claim(JwtService.ROLE_CLAIM, "USER").build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
