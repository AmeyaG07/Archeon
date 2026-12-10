package com.webui.backend.service;

import com.webui.backend.model.AuditEventEntity;
import com.webui.backend.model.PasswordResetTokenEntity;
import com.webui.backend.model.UserEntity;
import com.webui.backend.repository.AuditEventRepository;
import com.webui.backend.repository.PasswordResetTokenRepository;
import com.webui.backend.repository.RefreshTokenRepository;
import com.webui.backend.repository.UserRepository;
import com.webui.backend.security.TokenHashUtil;
import com.webui.backend.service.email.EmailDeliveryService;
import com.webui.backend.service.email.EmailDispatchResult;
import com.webui.backend.service.email.PasswordResetEmailPayload;
import jakarta.annotation.PostConstruct;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
public class PasswordResetService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int TOKEN_TTL_MINUTES = 30;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordResetTokenRepository tokenRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private TokenRevocationService tokenRevocationService;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private EmailDeliveryService emailDeliveryService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transactionTemplate;

    @Value("${app.portal.base-url:http://localhost:3000}")
    private String portalBaseUrl;

    @PostConstruct
    public void init() {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Getter
    @AllArgsConstructor
    private static class PersistedResetRequest {
        private final String recipientEmail;
        private final String recipientName;
        private final String username;
        private final String resetUrl;
        private final LocalDateTime expiresAt;
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private Optional<UserEntity> findActiveAccountByIdentifier(String identifier) {
        String trimmed = identifier.trim();
        Optional<UserEntity> byUsername = userRepository.findByUsername(trimmed);
        if (byUsername.isPresent()) {
            return byUsername;
        }
        return userRepository.findByEmailIgnoreCase(trimmed);
    }

    /**
     * Initiates password reset using either username or recovery email.
     * Commits the single-use hashed token before sending SMTP mail so DB connections are not held during I/O.
     */
    public void requestPasswordReset(String identifier) {
        if (!StringUtils.hasText(identifier)) {
            throw new IllegalArgumentException("Username or recovery email is required");
        }

        PersistedResetRequest prepared = transactionTemplate.execute(status -> {
            Optional<UserEntity> userOpt = findActiveAccountByIdentifier(identifier);
            if (userOpt.isEmpty()) {
                return null;
            }
            UserEntity user = userOpt.get();
            if (!user.isEnabled() || !StringUtils.hasText(user.getEmail())) {
                return null;
            }

            LocalDateTime now = LocalDateTime.now();
            tokenRepository.invalidateActiveTokensForUser(user.getId(), now);

            String rawToken = generateSecureToken();
            String tokenHash = TokenHashUtil.hashToken(rawToken);
            LocalDateTime expiresAt = now.plusMinutes(TOKEN_TTL_MINUTES);

            tokenRepository.save(PasswordResetTokenEntity.builder()
                    .userId(user.getId())
                    .tokenHash(tokenHash)
                    .expiresAt(expiresAt)
                    .used(false)
                    .createdAt(now)
                    .build());

            auditEventRepository.save(AuditEventEntity.builder()
                    .actorId(user.getUsername())
                    .actorRole(user.getRole())
                    .action("PASSWORD_RESET_REQUESTED")
                    .entityName("User")
                    .entityId(String.valueOf(user.getId()))
                    .detailsJson("{\"channel\":\"EMAIL\"}")
                    .build());

            String baseUrl = StringUtils.hasText(portalBaseUrl)
                    ? portalBaseUrl.trim().replaceAll("/+$", "")
                    : "http://localhost:3000";
            String resetUrl = baseUrl + "/reset-password?token=" + rawToken;

            return new PersistedResetRequest(
                    user.getEmail().trim(),
                    StringUtils.hasText(user.getFullName()) ? user.getFullName().trim() : user.getUsername(),
                    user.getUsername(),
                    resetUrl,
                    expiresAt
            );
        });

        if (prepared == null) {
            return;
        }

        EmailDispatchResult result = emailDeliveryService.sendPasswordResetEmail(
                PasswordResetEmailPayload.builder()
                        .recipientEmail(prepared.getRecipientEmail())
                        .recipientName(prepared.getRecipientName())
                        .username(prepared.getUsername())
                        .resetUrl(prepared.getResetUrl())
                        .expiresAt(prepared.getExpiresAt())
                        .build()
        );

        if (!result.isSuccess()) {
            log.warn("Password reset email dispatch failed for user '{}': {}",
                    prepared.getUsername(), result.getErrorMessage());
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> validateResetToken(String rawToken) {
        if (!StringUtils.hasText(rawToken)) {
            return Map.of("valid", false, "message", "Reset token is missing.");
        }

        Optional<PasswordResetTokenEntity> tokenOpt = tokenRepository.findByTokenHash(TokenHashUtil.hashToken(rawToken.trim()));
        if (tokenOpt.isEmpty()) {
            return Map.of("valid", false, "message", "This password reset link is invalid.");
        }

        PasswordResetTokenEntity entity = tokenOpt.get();
        if (entity.isUsed()) {
            return Map.of("valid", false, "message", "This password reset link has already been used.");
        }
        if (entity.getExpiresAt().isBefore(LocalDateTime.now())) {
            return Map.of("valid", false, "message", "This password reset link has expired.");
        }

        Optional<UserEntity> userOpt = userRepository.findById(entity.getUserId());
        if (userOpt.isEmpty() || !userOpt.get().isEnabled()) {
            return Map.of("valid", false, "message", "Account is unavailable.");
        }

        return Map.of(
                "valid", true,
                "username", userOpt.get().getUsername(),
                "expiresAt", entity.getExpiresAt().toString()
        );
    }

    @Transactional
    public void resetPassword(String rawToken, String newPassword) {
        if (!StringUtils.hasText(rawToken)) {
            throw new IllegalArgumentException("Reset token is required");
        }
        if (!StringUtils.hasText(newPassword) || newPassword.length() < 8) {
            throw new IllegalArgumentException("New password must be at least 8 characters long");
        }

        PasswordResetTokenEntity tokenEntity = tokenRepository.findByTokenHash(TokenHashUtil.hashToken(rawToken.trim()))
                .orElseThrow(() -> new IllegalArgumentException("This password reset link is invalid or has expired."));

        LocalDateTime now = LocalDateTime.now();
        if (tokenEntity.isUsed() || tokenEntity.getExpiresAt().isBefore(now)) {
            throw new IllegalArgumentException("This password reset link is invalid or has expired.");
        }

        UserEntity user = userRepository.findById(tokenEntity.getUserId())
                .filter(UserEntity::isEnabled)
                .orElseThrow(() -> new IllegalArgumentException("Account is disabled or no longer exists."));

        tokenEntity.setUsed(true);
        tokenEntity.setUsedAt(now);
        tokenRepository.save(tokenEntity);
        tokenRepository.invalidateActiveTokensForUser(user.getId(), now);

        user.setPassword(passwordEncoder.encode(newPassword));
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.save(user);

        refreshTokenRepository.revokeAllForUser(user.getUsername());
        tokenRevocationService.revokeAllForUser(user.getUsername());

        auditEventRepository.save(AuditEventEntity.builder()
                .actorId(user.getUsername())
                .actorRole(user.getRole())
                .action("USER_PASSWORD_RESET_COMPLETED")
                .entityName("User")
                .entityId(String.valueOf(user.getId()))
                .detailsJson("{\"sessionsRevoked\":true}")
                .build());
    }
}
