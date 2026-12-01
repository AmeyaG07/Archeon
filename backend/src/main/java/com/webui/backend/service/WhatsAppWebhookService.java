package com.webui.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.webui.backend.dto.whatsapp.WhatsAppWebhookPayload;
import com.webui.backend.model.AuditEventEntity;
import com.webui.backend.model.AutomationSettingsEntity;
import com.webui.backend.repository.AuditEventRepository;
import com.webui.backend.repository.AutomationSettingsRepository;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@Slf4j
@Service
public class WhatsAppWebhookService {

    @Value("${app.whatsapp.webhook-verify-token:}")
    private String configuredVerifyToken;

    @Value("${app.whatsapp.app-secret:}")
    private String configuredAppSecret;

    @Autowired(required = false)
    private AutomationSettingsRepository automationSettingsRepository;

    @Autowired(required = false)
    private AuditEventRepository auditEventRepository;

    @Autowired(required = false)
    private com.webui.backend.repository.WhatsAppWebhookEventRepository webhookEventRepository;

    @Autowired(required = false)
    private WhatsAppNotificationService whatsAppNotificationService;

    @Autowired(required = false)
    private WhatsAppAutomationService whatsAppAutomationService;

    @Autowired
    private ObjectMapper objectMapper;

    // Bounded thread-safe in-memory LRU cache for deduplication (retaining up to 5000 recent event IDs)
    private final Map<String, Long> deduplicationCache = Collections.synchronizedMap(
            new LinkedHashMap<>(1000, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > 5000;
                }
            }
    );

    @Data
    @Builder
    public static class HandshakeResult {
        public enum Status {
            SUCCESS,
            MISSING_PARAMETERS,
            INVALID_MODE,
            TOKEN_MISMATCH
        }

        private Status status;
        private String challenge;
        private String errorMessage;
    }

    @Data
    @Builder
    public static class ProcessResult {
        private int messagesProcessed;
        private int statusesProcessed;
        private int duplicatesIgnored;
        private boolean legacyReconciled;
        private String details;
    }

    /**
     * Requirement A: Verify Meta Webhook Handshake (GET).
     */
    public HandshakeResult verifyHandshake(String mode, String verifyToken, String challenge) {
        if (mode == null || mode.isBlank() || verifyToken == null || verifyToken.isBlank() || challenge == null || challenge.isBlank()) {
            return HandshakeResult.builder()
                    .status(HandshakeResult.Status.MISSING_PARAMETERS)
                    .errorMessage("Missing required verification parameters: hub.mode, hub.verify_token and hub.challenge are mandatory.")
                    .build();
        }

        if (!"subscribe".equals(mode.trim())) {
            return HandshakeResult.builder()
                    .status(HandshakeResult.Status.INVALID_MODE)
                    .errorMessage("Invalid hub.mode parameter; expected 'subscribe'.")
                    .build();
        }

        String effectiveToken = getEffectiveVerifyToken();
        if (effectiveToken == null || effectiveToken.isBlank()) {
            log.warn("WhatsApp Webhook verify token is not configured on the server. Rejecting handshake.");
            return HandshakeResult.builder()
                    .status(HandshakeResult.Status.TOKEN_MISMATCH)
                    .errorMessage("Webhook verification token is not configured on the server.")
                    .build();
        }

        // Constant-time comparison to prevent timing attacks
        boolean isMatch = MessageDigest.isEqual(
                verifyToken.trim().getBytes(StandardCharsets.UTF_8),
                effectiveToken.trim().getBytes(StandardCharsets.UTF_8)
        );

        if (!isMatch) {
            log.warn("WhatsApp Webhook verification token mismatch.");
            return HandshakeResult.builder()
                    .status(HandshakeResult.Status.TOKEN_MISMATCH)
                    .errorMessage("Verification token mismatch.")
                    .build();
        }

        log.info("WhatsApp Webhook verification handshake succeeded.");
        return HandshakeResult.builder()
                .status(HandshakeResult.Status.SUCCESS)
                .challenge(challenge)
                .build();
    }

    /**
     * Requirement C: Verify Meta webhook signature using X-Hub-Signature-256 and app secret.
     */
    public boolean verifySignature(String signatureHeader, byte[] rawPayload) {
        String effectiveSecret = getEffectiveAppSecret();
        if (effectiveSecret == null || effectiveSecret.isBlank()) {
            // App secret is not configured; signature verification is skipped
            return true;
        }

        if (signatureHeader == null || !signatureHeader.startsWith("sha256=")) {
            log.warn("Missing or malformed X-Hub-Signature-256 header when app secret is configured.");
            return false;
        }

        try {
            String expectedHash = signatureHeader.substring("sha256=".length()).trim();
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKey = new SecretKeySpec(effectiveSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKey);
            byte[] hmacBytes = mac.doFinal(rawPayload != null ? rawPayload : new byte[0]);
            String calculatedHash = HexFormat.of().formatHex(hmacBytes);

            return MessageDigest.isEqual(
                    expectedHash.toLowerCase().getBytes(StandardCharsets.UTF_8),
                    calculatedHash.toLowerCase().getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            log.error("Error computing HMAC-SHA256 signature for webhook payload: {}", e.getMessage());
            return false;
        }
    }

    public static final int MAX_RETRY_ATTEMPTS = 5;
    public static final long STALE_PROCESSING_TIMEOUT_MINUTES = 5;

    private long retryBackoffBaseSeconds = 0;

    public void setRetryBackoffBaseSeconds(long retryBackoffBaseSeconds) {
        this.retryBackoffBaseSeconds = Math.max(0, retryBackoffBaseSeconds);
    }

    public enum AcquisitionStatus {
        ACQUIRED,
        DUPLICATE,
        LOCKED_IN_PROGRESS,
        BACKOFF_ACTIVE,
        MAX_RETRIES_EXCEEDED
    }

    private static final Map<String, Integer> STATUS_ORDER = Map.of(
            "sent", 1,
            "delivered", 2,
            "read", 3
    );

    private static final List<String> TERMINAL_COMPLETED_STATUSES = List.of("COMPLETED", "PROCESSED");

    // Bounded in-memory map tracking latest status rank for outbound message IDs
    private final Map<String, Integer> messageStatusMap = Collections.synchronizedMap(
            new LinkedHashMap<>(500, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
                    return size() > 5000;
                }
            }
    );

    /**
     * Requirement 1 & 4: Deduplicate event processing using database-backed idempotency with L1 in-memory cache.
     */
    public boolean isDuplicate(String eventKey) {
        if (eventKey == null || eventKey.isBlank()) {
            return false;
        }

        // 1. Check L1 in-memory LRU cache
        synchronized (deduplicationCache) {
            if (deduplicationCache.containsKey(eventKey)) {
                return true;
            }
        }

        // 2. Check L2 persistent database table
        if (webhookEventRepository != null) {
            try {
                Optional<com.webui.backend.model.WhatsAppWebhookEventEntity> entityOpt = webhookEventRepository.findByEventKey(eventKey);
                if (entityOpt.isPresent()) {
                    com.webui.backend.model.WhatsAppWebhookEventEntity entity = entityOpt.get();
                    String status = entity.getStatus();
                    if ("COMPLETED".equalsIgnoreCase(status) || "PROCESSED".equalsIgnoreCase(status)) {
                        deduplicationCache.put(eventKey, System.currentTimeMillis());
                        return true;
                    }
                    if ("PROCESSING".equalsIgnoreCase(status)) {
                        java.time.LocalDateTime lastActivity = entity.getUpdatedAt() != null ? entity.getUpdatedAt() : entity.getProcessedAt();
                        if (lastActivity == null || !lastActivity.isBefore(java.time.LocalDateTime.now().minusMinutes(STALE_PROCESSING_TIMEOUT_MINUTES))) {
                            return true;
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Database idempotency check error for event key {}: {}", eventKey, e.getMessage());
            }
        }

        return false;
    }

    /**
     * Attempts to acquire processing ownership for an incoming event.
     * Manages explicit states (PROCESSING, COMPLETED, FAILED, PERMANENTLY_FAILED), atomic concurrent ownership,
     * configurable backoff cooldown, and atomic stale PROCESSING recovery.
     */
    public AcquisitionStatus tryAcquireEvent(String eventKey, String eventType, String eventId, String senderOrRecipient) {
        if (eventKey == null || eventKey.isBlank()) {
            return AcquisitionStatus.ACQUIRED;
        }

        synchronized (deduplicationCache) {
            if (deduplicationCache.containsKey(eventKey)) {
                return AcquisitionStatus.DUPLICATE;
            }
        }

        if (webhookEventRepository != null) {
            try {
                java.time.LocalDateTime now = java.time.LocalDateTime.now();
                Optional<com.webui.backend.model.WhatsAppWebhookEventEntity> existingOpt = webhookEventRepository.findByEventKey(eventKey);
                if (existingOpt.isPresent()) {
                    com.webui.backend.model.WhatsAppWebhookEventEntity existing = existingOpt.get();
                    String status = existing.getStatus();
                    int retries = existing.getRetryCount() != null ? existing.getRetryCount() : 0;

                    if ("COMPLETED".equalsIgnoreCase(status) || "PROCESSED".equalsIgnoreCase(status)) {
                        synchronized (deduplicationCache) {
                            deduplicationCache.put(eventKey, System.currentTimeMillis());
                        }
                        return AcquisitionStatus.DUPLICATE;
                    }

                    if ("PERMANENTLY_FAILED".equalsIgnoreCase(status)) {
                        return AcquisitionStatus.MAX_RETRIES_EXCEEDED;
                    }

                    if ("PROCESSING".equalsIgnoreCase(status)) {
                        java.time.LocalDateTime lastActivity = existing.getUpdatedAt() != null ? existing.getUpdatedAt() : existing.getProcessedAt();
                        java.time.LocalDateTime staleCutoff = now.minusMinutes(STALE_PROCESSING_TIMEOUT_MINUTES);
                        if (lastActivity != null && lastActivity.isBefore(staleCutoff)) {
                            if (retries >= MAX_RETRY_ATTEMPTS) {
                                webhookEventRepository.markPermanentlyFailedAtomically(eventKey, now);
                                log.warn("Stale event key {} exceeded max retry attempts ({}), marked PERMANENTLY_FAILED.", eventKey, MAX_RETRY_ATTEMPTS);
                                return AcquisitionStatus.MAX_RETRIES_EXCEEDED;
                            }
                            log.warn("Recovering stale PROCESSING event for key: {}", eventKey);
                            int updated = webhookEventRepository.recoverStaleProcessingAtomically(eventKey, staleCutoff, MAX_RETRY_ATTEMPTS, now);
                            return updated > 0 ? AcquisitionStatus.ACQUIRED : AcquisitionStatus.LOCKED_IN_PROGRESS;
                        }
                        return AcquisitionStatus.LOCKED_IN_PROGRESS;
                    }

                    if ("FAILED".equalsIgnoreCase(status)) {
                        if (retries >= MAX_RETRY_ATTEMPTS) {
                            webhookEventRepository.markPermanentlyFailedAtomically(eventKey, now);
                            log.warn("Event key {} reached maximum retry attempts ({}), marked PERMANENTLY_FAILED.", eventKey, MAX_RETRY_ATTEMPTS);
                            return AcquisitionStatus.MAX_RETRIES_EXCEEDED;
                        }
                        if (retryBackoffBaseSeconds > 0) {
                            java.time.LocalDateTime lastActivity = existing.getUpdatedAt() != null ? existing.getUpdatedAt() : existing.getProcessedAt();
                            long backoffSeconds = Math.min(300L, retryBackoffBaseSeconds * (1L << Math.min(10, Math.max(0, retries))));
                            if (lastActivity != null && lastActivity.plusSeconds(backoffSeconds).isAfter(now)) {
                                log.info("Retry backoff active for key {} ({}s window)", eventKey, backoffSeconds);
                                return AcquisitionStatus.BACKOFF_ACTIVE;
                            }
                        }
                        // Atomic transition ensures only ONE concurrent delivery acquires retry ownership
                        int updated = webhookEventRepository.transitionStatusAtomically(eventKey, "FAILED", "PROCESSING", now);
                        return updated > 0 ? AcquisitionStatus.ACQUIRED : AcquisitionStatus.LOCKED_IN_PROGRESS;
                    }
                } else {
                    try {
                        com.webui.backend.model.WhatsAppWebhookEventEntity newEntity = com.webui.backend.model.WhatsAppWebhookEventEntity.builder()
                                .eventKey(eventKey)
                                .eventType(eventType)
                                .eventId(eventId)
                                .senderOrRecipient(senderOrRecipient)
                                .status("PROCESSING")
                                .retryCount(0)
                                .processedAt(now)
                                .updatedAt(now)
                                .build();
                        webhookEventRepository.save(newEntity);
                        return AcquisitionStatus.ACQUIRED;
                    } catch (org.springframework.dao.DataIntegrityViolationException e) {
                        log.info("Concurrent race on new event key: {}, locked by another thread", eventKey);
                        return AcquisitionStatus.LOCKED_IN_PROGRESS;
                    }
                }
            } catch (Exception e) {
                log.warn("Database error acquiring event key {}: {}; failing closed as LOCKED_IN_PROGRESS", eventKey, e.getMessage());
                return AcquisitionStatus.LOCKED_IN_PROGRESS;
            }
        }

        return AcquisitionStatus.ACQUIRED;
    }

    public void markEventCompleted(String eventKey) {
        synchronized (deduplicationCache) {
            deduplicationCache.put(eventKey, System.currentTimeMillis());
        }
        if (webhookEventRepository != null) {
            try {
                webhookEventRepository.findByEventKey(eventKey).ifPresent(entity -> {
                    entity.setStatus("COMPLETED");
                    entity.setErrorMessage(null);
                    entity.setUpdatedAt(java.time.LocalDateTime.now());
                    webhookEventRepository.save(entity);
                });
            } catch (Exception e) {
                log.warn("Failed to mark event completed for key {}: {}", eventKey, e.getMessage());
            }
        }
    }

    public void markEventFailed(String eventKey, String errorMessage) {
        synchronized (deduplicationCache) {
            deduplicationCache.remove(eventKey);
        }
        if (webhookEventRepository != null) {
            try {
                webhookEventRepository.findByEventKey(eventKey).ifPresent(entity -> {
                    int retries = entity.getRetryCount() != null ? entity.getRetryCount() : 0;
                    entity.setStatus(retries >= MAX_RETRY_ATTEMPTS ? "PERMANENTLY_FAILED" : "FAILED");
                    entity.setErrorMessage(errorMessage != null && errorMessage.length() > 500 ? errorMessage.substring(0, 500) : errorMessage);
                    entity.setUpdatedAt(java.time.LocalDateTime.now());
                    webhookEventRepository.save(entity);
                });
            } catch (Exception e) {
                log.warn("Failed to mark event failed for key {}: {}", eventKey, e.getMessage());
            }
        }
    }

    public boolean isStatusOutOfOrder(String statusId, String statusVal) {
        if (statusId == null || statusVal == null) return false;
        String normalized = statusVal.toLowerCase().trim();
        // 'failed' is a terminal delivery error event handled independently of sent -> delivered -> read ordering
        if ("failed".equals(normalized)) {
            return false;
        }
        Integer incomingRank = STATUS_ORDER.get(normalized);
        if (incomingRank == null) return false;

        synchronized (messageStatusMap) {
            Integer currentRank = messageStatusMap.get(statusId);
            if (currentRank != null && incomingRank < currentRank) {
                return true;
            }
        }

        // Durable fallback: check persisted DB status events across restarts / cache evictions
        if (webhookEventRepository != null) {
            try {
                int persistedMaxRank = 0;
                if (webhookEventRepository.existsByEventKeyAndStatusIn("status:" + statusId + ":read", TERMINAL_COMPLETED_STATUSES)) {
                    persistedMaxRank = 3;
                } else if (webhookEventRepository.existsByEventKeyAndStatusIn("status:" + statusId + ":delivered", TERMINAL_COMPLETED_STATUSES)) {
                    persistedMaxRank = 2;
                } else if (webhookEventRepository.existsByEventKeyAndStatusIn("status:" + statusId + ":sent", TERMINAL_COMPLETED_STATUSES)) {
                    persistedMaxRank = 1;
                }
                if (persistedMaxRank > 0) {
                    synchronized (messageStatusMap) {
                        Integer current = messageStatusMap.get(statusId);
                        if (current == null || persistedMaxRank > current) {
                            messageStatusMap.put(statusId, persistedMaxRank);
                        }
                    }
                    if (incomingRank < persistedMaxRank) {
                        return true;
                    }
                }
            } catch (Exception e) {
                log.warn("Failed durable status order check for id {}: {}", statusId, e.getMessage());
            }
        }

        return false;
    }

    private void recordCompletedStatusRank(String statusId, String statusVal) {
        if (statusId == null || statusVal == null) return;
        Integer incomingRank = STATUS_ORDER.get(statusVal.toLowerCase().trim());
        if (incomingRank == null) return;
        synchronized (messageStatusMap) {
            Integer currentRank = messageStatusMap.get(statusId);
            if (currentRank == null || incomingRank > currentRank) {
                messageStatusMap.put(statusId, incomingRank);
            }
        }
    }

    /**
     * Persist processed event key to L1 in-memory cache and L2 database table.
     * Preserved for backward compatibility.
     */
    public boolean recordProcessedEvent(String eventKey, String eventType, String eventId, String senderOrRecipient) {
        AcquisitionStatus status = tryAcquireEvent(eventKey, eventType, eventId, senderOrRecipient);
        if (status == AcquisitionStatus.ACQUIRED) {
            markEventCompleted(eventKey);
            return true;
        }
        return false;
    }

    /**
     * Clear deduplication cache and repository (useful for testing).
     */
    public void clearDeduplicationCache() {
        clearInMemoryCaches();
        if (webhookEventRepository != null) {
            try {
                webhookEventRepository.deleteAll();
            } catch (Exception ignored) {}
        }
    }

    /**
     * Clears only in-memory L1 caches (simulates node restart / cache eviction while preserving DB state).
     */
    public void clearInMemoryCaches() {
        synchronized (deduplicationCache) {
            deduplicationCache.clear();
        }
        synchronized (messageStatusMap) {
            messageStatusMap.clear();
        }
    }

    public void setWebhookEventRepository(com.webui.backend.repository.WhatsAppWebhookEventRepository repository) {
        this.webhookEventRepository = repository;
    }

    /**
     * Requirement B: Parse and process incoming WhatsApp webhook payload.
     */
    public ProcessResult processIncomingWebhook(byte[] rawPayload) throws Exception {
        if (rawPayload == null || rawPayload.length == 0) {
            throw new IllegalArgumentException("Payload body cannot be null or empty.");
        }

        WhatsAppWebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawPayload, WhatsAppWebhookPayload.class);
        } catch (Exception e) {
            log.warn("Failed to parse incoming webhook as JSON: {}", e.getMessage());
            throw new IllegalArgumentException("Malformed JSON payload: " + e.getMessage(), e);
        }

        // 1. Backwards compatibility check for legacy synthetic payload
        if (payload.getObject() == null && (payload.getEntry() == null || payload.getEntry().isEmpty())) {
            if (payload.getBillId() != null && !payload.getBillId().isBlank() &&
                payload.getScreenshotUrl() != null && !payload.getScreenshotUrl().isBlank()) {
                if (whatsAppAutomationService != null) {
                    whatsAppAutomationService.reconcilePaymentScreenshot(payload.getBillId(), payload.getScreenshotUrl());
                }
                return ProcessResult.builder()
                        .legacyReconciled(true)
                        .details("Legacy payment proof reconciled for bill: " + payload.getBillId())
                        .build();
            }
            throw new IllegalArgumentException("Malformed or unsupported WhatsApp webhook payload.");
        }

        // 2. Validate official Meta payload envelope
        if (!"whatsapp_business_account".equalsIgnoreCase(payload.getObject()) && payload.getEntry() == null) {
            throw new IllegalArgumentException("Invalid webhook object type; expected 'whatsapp_business_account'.");
        }

        int messagesProcessed = 0;
        int statusesProcessed = 0;
        int duplicatesIgnored = 0;

        if (payload.getEntry() != null) {
            for (WhatsAppWebhookPayload.Entry entry : payload.getEntry()) {
                if (entry.getChanges() == null) continue;

                for (WhatsAppWebhookPayload.Change change : entry.getChanges()) {
                    WhatsAppWebhookPayload.Value value = change.getValue();
                    if (value == null) continue;

                    // A. Handle incoming messages
                    if (value.getMessages() != null) {
                        for (WhatsAppWebhookPayload.Message msg : value.getMessages()) {
                            String messageId = msg.getId();
                            String dedupKey = "msg:" + (messageId != null ? messageId : UUID.randomUUID().toString());

                            String maskedPhone = maskPhoneNumber(msg.getFrom());
                            AcquisitionStatus acq = tryAcquireEvent(dedupKey, "MESSAGE", messageId, maskedPhone);
                            if (acq != AcquisitionStatus.ACQUIRED) {
                                log.info("Duplicate or locked WhatsApp message event ignored: id={}, acqStatus={}", messageId, acq);
                                duplicatesIgnored++;
                                continue;
                            }

                            try {
                                log.info("Received WhatsApp inbound message: id={}, from={}, type={}",
                                        messageId, maskedPhone, msg.getType());

                                // Attach inbound media evidence if image or document
                                if (whatsAppNotificationService != null) {
                                    String mediaId = null;
                                    String caption = null;
                                    if ("image".equalsIgnoreCase(msg.getType()) && msg.getImage() != null) {
                                        mediaId = msg.getImage().getId();
                                        caption = msg.getImage().getCaption();
                                    } else if ("document".equalsIgnoreCase(msg.getType()) && msg.getDocument() != null) {
                                        mediaId = msg.getDocument().getId();
                                        caption = msg.getDocument().getCaption();
                                    }

                                    if (mediaId != null) {
                                        boolean mediaOk = whatsAppNotificationService.processInboundEvidenceWebhook(
                                                msg.getFrom(), messageId, mediaId, caption
                                        );
                                        if (!mediaOk) {
                                            throw new IllegalStateException("Inbound WhatsApp media processing failed for mediaId=" + mediaId);
                                        }
                                    }
                                }

                                recordAudit("SYSTEM_WEBHOOK", "WHATSAPP_MESSAGE_RECEIVED", messageId,
                                        String.format("{\"from\": \"%s\", \"type\": \"%s\"}", maskedPhone, msg.getType()));

                                markEventCompleted(dedupKey);
                                messagesProcessed++;
                            } catch (Exception e) {
                                markEventFailed(dedupKey, e.getMessage());
                                throw e;
                            }
                        }
                    }

                    // B. Handle message status updates
                    if (value.getStatuses() != null) {
                        for (WhatsAppWebhookPayload.Status status : value.getStatuses()) {
                            String statusId = status.getId();
                            String statusVal = status.getStatus();
                            String dedupKey = "status:" + statusId + ":" + statusVal;

                            if (isStatusOutOfOrder(statusId, statusVal)) {
                                log.info("Ignoring delayed/superseded WhatsApp status update: id={}, status={}", statusId, statusVal);
                                duplicatesIgnored++;
                                continue;
                            }

                            String maskedRecipient = maskPhoneNumber(status.getRecipientId());
                            AcquisitionStatus acq = tryAcquireEvent(dedupKey, "STATUS_UPDATE", statusId, maskedRecipient);
                            if (acq != AcquisitionStatus.ACQUIRED) {
                                log.info("Duplicate or locked WhatsApp status event ignored: id={}, status={}, acqStatus={}", statusId, statusVal, acq);
                                duplicatesIgnored++;
                                continue;
                            }

                            try {
                                log.info("Received WhatsApp message status update: id={}, status={}, recipient={}",
                                        statusId, statusVal, maskedRecipient);

                                recordAudit("SYSTEM_WEBHOOK", "WHATSAPP_STATUS_UPDATE", statusId,
                                        String.format("{\"status\": \"%s\", \"recipient\": \"%s\", \"timestamp\": \"%s\"}",
                                                statusVal, maskedRecipient, status.getTimestamp()));

                                markEventCompleted(dedupKey);
                                recordCompletedStatusRank(statusId, statusVal);
                                statusesProcessed++;
                            } catch (Exception e) {
                                markEventFailed(dedupKey, e.getMessage());
                                throw e;
                            }
                        }
                    }
                }
            }
        }

        return ProcessResult.builder()
                .messagesProcessed(messagesProcessed)
                .statusesProcessed(statusesProcessed)
                .duplicatesIgnored(duplicatesIgnored)
                .details(String.format("Messages: %d, Statuses: %d, Duplicates ignored: %d",
                        messagesProcessed, statusesProcessed, duplicatesIgnored))
                .build();
    }

    private void recordAudit(String actor, String action, String entityId, String details) {
        if (auditEventRepository == null) return;
        try {
            auditEventRepository.save(AuditEventEntity.builder()
                    .actorId(actor)
                    .actorRole("SYSTEM_WHATSAPP")
                    .action(action)
                    .entityName("WhatsAppWebhook")
                    .entityId(entityId)
                    .detailsJson(details)
                    .build());
        } catch (Exception e) {
            log.warn("Failed to record audit event for WhatsApp webhook: {}", e.getMessage());
        }
    }

    public void setConfiguredVerifyToken(String configuredVerifyToken) {
        this.configuredVerifyToken = configuredVerifyToken;
    }

    public void setConfiguredAppSecret(String configuredAppSecret) {
        this.configuredAppSecret = configuredAppSecret;
    }

    public void setObjectMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void setWhatsAppNotificationService(WhatsAppNotificationService whatsAppNotificationService) {
        this.whatsAppNotificationService = whatsAppNotificationService;
    }

    public void setWhatsAppAutomationService(WhatsAppAutomationService whatsAppAutomationService) {
        this.whatsAppAutomationService = whatsAppAutomationService;
    }

    public void setAuditEventRepository(AuditEventRepository auditEventRepository) {
        this.auditEventRepository = auditEventRepository;
    }

    public void setAutomationSettingsRepository(AutomationSettingsRepository automationSettingsRepository) {
        this.automationSettingsRepository = automationSettingsRepository;
    }

    public String getEffectiveVerifyToken() {
        if (configuredVerifyToken != null && !configuredVerifyToken.isBlank()) {
            return configuredVerifyToken;
        }
        if (automationSettingsRepository != null) {
            return automationSettingsRepository.findFirstByOrderByIdAsc()
                    .map(AutomationSettingsEntity::getWhatsappWebhookVerifyToken)
                    .filter(t -> !t.isBlank())
                    .orElse(null);
        }
        return null;
    }

    public String getEffectiveAppSecret() {
        if (configuredAppSecret != null && !configuredAppSecret.isBlank()) {
            return configuredAppSecret;
        }
        return null;
    }

    public static String maskPhoneNumber(String phone) {
        if (phone == null || phone.isBlank()) return "***";
        String clean = phone.trim();
        if (clean.length() <= 4) return "****";
        return clean.substring(0, Math.min(2, clean.length())) + "****" + clean.substring(clean.length() - 2);
    }
}
