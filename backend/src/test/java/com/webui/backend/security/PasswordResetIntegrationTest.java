package com.webui.backend.security;

import com.webui.backend.model.RefreshTokenEntity;
import com.webui.backend.model.UserEntity;
import com.webui.backend.repository.PasswordResetTokenRepository;
import com.webui.backend.repository.RefreshTokenRepository;
import com.webui.backend.repository.UserRepository;
import com.webui.backend.service.email.MockEmailDeliveryService;
import com.webui.backend.service.email.PasswordResetEmailPayload;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {
        "app.mail.enabled=true",
        "app.mail.provider=mock",
        "app.portal.base-url=https://www.archeonds.com"
})
class PasswordResetIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordResetTokenRepository tokenRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MockEmailDeliveryService mockEmailDeliveryService;

    private UserEntity testAdmin;

    @BeforeEach
    void setUp() {
        mockEmailDeliveryService.clear();
        String uname = "reset_admin_" + UUID.randomUUID().toString().substring(0, 6);
        testAdmin = userRepository.save(UserEntity.builder()
                .username(uname)
                .email(uname + "@archeonds.com")
                .fullName("Ar. Mandar Bhalekar")
                .password(passwordEncoder.encode("OldSecret#123"))
                .role("ROLE_ADMIN")
                .enabled(true)
                .status("ACTIVE")
                .tokenVersion(0L)
                .build());
    }

    @Test
    void fullForgotPasswordAndResetFlowWorksAndRevokesOldSessions() throws Exception {
        // Seed an active refresh session to verify revocation upon reset
        refreshTokenRepository.save(RefreshTokenEntity.builder()
                .tokenHash("hash-" + UUID.randomUUID())
                .username(testAdmin.getUsername())
                .familyId("fam-" + UUID.randomUUID())
                .used(false)
                .revoked(false)
                .createdAt(LocalDateTime.now())
                .expiresAt(LocalDateTime.now().plusDays(7))
                .build());

        // 1. Unknown identifier still returns generic 200 OK (no user enumeration)
        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"nobody@unknown.test\"}"))
                .andExpect(status().isOk());
        assertNull(mockEmailDeliveryService.getLastDispatchedResetPayload());

        // 2. Request reset via recovery email
        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"identifier\":\"" + testAdmin.getEmail() + "\"}"))
                .andExpect(status().isOk());

        PasswordResetEmailPayload payload = mockEmailDeliveryService.getLastDispatchedResetPayload();
        assertNotNull(payload);
        assertEquals(testAdmin.getEmail(), payload.getRecipientEmail());
        assertEquals(testAdmin.getUsername(), payload.getUsername());
        assertTrue(payload.getResetUrl().startsWith("https://www.archeonds.com/reset-password?token="));

        String rawToken = payload.getResetUrl().substring(payload.getResetUrl().indexOf("token=") + 6);

        // 3. Validate token endpoint
        mockMvc.perform(get("/api/auth/reset-password/validate").param("token", rawToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.username").value(testAdmin.getUsername()));

        // 4. Reject weak password (< 8 chars)
        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\",\"newPassword\":\"short\"}"))
                .andExpect(status().isBadRequest());

        // 5. Complete password reset
        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\",\"newPassword\":\"NewStrongPass!99\"}"))
                .andExpect(status().isOk());

        UserEntity updated = userRepository.findById(testAdmin.getId()).orElseThrow();
        assertEquals(1L, updated.getTokenVersion());
        assertTrue(refreshTokenRepository.findByUsername(testAdmin.getUsername())
                .stream().allMatch(RefreshTokenEntity::isRevoked));

        // 6. Reusing single-use token is rejected
        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\",\"newPassword\":\"AnotherPass!99\"}"))
                .andExpect(status().isBadRequest());

        // 7. Old password fails, new password succeeds
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + testAdmin.getUsername() + "\",\"password\":\"OldSecret#123\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + testAdmin.getUsername() + "\",\"password\":\"NewStrongPass!99\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty());
    }
}
