package com.dedicatedcode.reitti.config.security;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.devices.Device;
import com.dedicatedcode.reitti.model.security.ApiToken;
import com.dedicatedcode.reitti.model.security.DeviceTokenUser;
import com.dedicatedcode.reitti.model.security.MagicLinkAccessLevel;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.service.ApiTokenService;
import com.dedicatedcode.reitti.service.MagicLinkTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class TokenAuthenticationFilterTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ApiTokenService apiTokenService;

    @Autowired
    private MagicLinkTokenService magicLinkTokenService;

    @Autowired
    private TestingService  testingService;

    private User user;
    private Device device;
    private ApiToken token;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();

        user = this.testingService.randomUser();
        device = this.testingService.findDefaultDevice(user);
        token = this.apiTokenService.getTokensForUser(user).stream().findFirst().orElseThrow();
    }

    @Test
    void whenValidXApiTokenProvided_thenRequestPassesAndContextIsSet() throws Exception {

        mockMvc.perform(get("/api/test-endpoint")
                                .header("X-API-Token", token.getToken()))
                .andExpect(status().isOk())
                .andExpect(content().string("Success " + user.getId() + " " + device.id()));
    }

 @Test
    void whenValidXApiTokenProvided_In_Url() throws Exception {

        mockMvc.perform(get("/api/test-endpoint").param("token", token.getToken()))
                .andExpect(status().isOk())
                .andExpect(content().string("Success " + user.getId() + " " + device.id()));
    }

    @Test
    void whenValidBearerTokenProvided_thenRequestPassesAndContextIsSet() throws Exception {

        mockMvc.perform(get("/api/test-endpoint")
                                .header("Authorization", "Bearer " + token.getToken()))
                .andExpect(status().isOk())
                .andExpect(content().string("Success " + user.getId() + " " + device.id()));
    }

    @Test
    void whenTokenUsed_thenRealDatabaseRoleGrantsAccessToRoleProtectedEndpoints() throws Exception {
        // /api/v1/visits/** requires ADMIN or USER. Token users must carry their
        // real database role instead of a restricted one.
        mockMvc.perform(get("/api/v1/visits")
                                .param("date", "2026-01-01")
                                .header("X-API-Token", token.getToken()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/visits")
                                .param("date", "2026-01-01")
                                .header("Authorization", "Bearer " + token.getToken()))
                .andExpect(status().isOk());
    }

    @Test
    void whenInvalidTokenProvided_thenReturns401Unauthorized() throws Exception {
        String invalidToken = "invalid-token";
        mockMvc.perform(get("/api/test-endpoint")
                                .header("X-API-Token", invalidToken))
                .andExpect(status().isUnauthorized());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void whenNoTokenProvided_thenReturns302Forbidden() throws Exception {
        mockMvc.perform(get("/api/test-endpoint"))
                .andExpect(status().isUnauthorized());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void whenTokenUsedOutsideTheApi_thenItDoesNotAuthenticate() throws Exception {
        // device tokens must not unlock the web UI (settings, token management, user management, data deletion)
        mockMvc.perform(get("/settings/api-tokens").header("X-API-Token", token.getToken()))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/settings/api-tokens").param("token", token.getToken()))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/settings/user-management").header("Authorization", "Bearer " + token.getToken()))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void whenApiTokenUsedWithExistingUserSession_thenSessionAuthenticationIsNotOverwritten() throws Exception {
        User bob = this.testingService.randomUser();
        User admin = this.testingService.randomAdmin();
        ApiToken adminToken = this.apiTokenService.getTokensForUser(admin).stream().findFirst().orElseThrow();

        MockHttpSession bobSession = sessionFor(bob);

        // Using another user's token via X-API-Token, Bearer, or ?token= must authenticate only the API request
        mockMvc.perform(get("/api/test-endpoint")
                                .session(bobSession)
                                .header("X-API-Token", token.getToken()))
                .andExpect(status().isOk())
                .andExpect(content().string("Success " + user.getId() + " " + device.id()));

        mockMvc.perform(get("/api/v1/reitti-integration/info").session(bobSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userInfo.username").value(bob.getUsername()));

        mockMvc.perform(get("/settings/user-management").session(bobSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(bob.getUsername())))
                .andExpect(content().string(not(containsString(user.getUsername()))));

        mockMvc.perform(get("/api/test-endpoint")
                                .session(bobSession)
                                .header("Authorization", "Bearer " + adminToken.getToken()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/test-endpoint")
                                .session(bobSession)
                                .param("token", adminToken.getToken()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/settings/logging").session(bobSession))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/reitti-integration/info").session(bobSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userInfo.username").value(bob.getUsername()));
    }

    @Test
    void whenApiTokenUsedWithMagicLinkSession_thenSessionIsNotElevated() throws Exception {
        String rawMagicLink = magicLinkTokenService.createMapShareToken(
                user, "last-loc", MagicLinkAccessLevel.ONLY_LAST_LOCATION, Instant.now().plus(1, ChronoUnit.DAYS));
        MvcResult accessResult = mockMvc.perform(get("/access").param("mt", rawMagicLink))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        MockHttpSession magicLinkSession = (MockHttpSession) accessResult.getRequest().getSession(false);

        mockMvc.perform(get("/settings/user-management").session(magicLinkSession))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/test-endpoint")
                                .session(magicLinkSession)
                                .param("token", token.getToken()))
                .andExpect(status().isOk())
                .andExpect(content().string("Success " + user.getId() + " " + device.id()));

        mockMvc.perform(get("/api/test-endpoint")
                                .session(magicLinkSession)
                                .header("X-API-Token", token.getToken()))
                .andExpect(status().isOk());

        // Magic link session must still be restricted and must not gain web UI access
        mockMvc.perform(get("/settings/user-management").session(magicLinkSession))
                .andExpect(status().isForbidden());
    }

    private MockHttpSession sessionFor(User authenticatedUser) {
        MockHttpSession session = new MockHttpSession();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(
                authenticatedUser, null, authenticatedUser.getAuthorities()));
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        return session;
    }

    /**
     * Test Configuration to mirror your "all endpoints authenticated" setup
     * and provide a dummy controller.
     */
    @TestConfiguration
    static class SecurityTestConfig {

        @RestController
        static class DummyController {
            @GetMapping("/api/test-endpoint")
            public String testEndpoint(@AuthenticationPrincipal DeviceTokenUser user) {
                return "Success " + user.getId() + " " + user.getDevice().orElseThrow().id();
            }
        }
    }
}