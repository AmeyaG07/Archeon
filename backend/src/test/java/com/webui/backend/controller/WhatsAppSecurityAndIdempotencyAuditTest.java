package com.webui.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.webui.backend.model.WhatsAppWebhookEventEntity;
import com.webui.backend.repository.WhatsAppWebhookEventRepository;
import com.webui.backend.service.WhatsAppCloudApiAdapter;
import com.webui.backend.service.WhatsAppMediaService;
import com.webui.backend.service.WhatsAppWebhookService;
import com.webui.backend.storage.DocumentStorageService;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextBeforeModesTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLSession;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Security and Reliability Audit Test Suite for ARCHÉON WhatsApp Cloud API Webhook.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestExecutionListeners(
        listeners = {
                DirtiesContextBeforeModesTestExecutionListener.class,
                DependencyInjectionTestExecutionListener.class,
                DirtiesContextTestExecutionListener.class,
                TransactionalTestExecutionListener.class
        },
        mergeMode = TestExecutionListeners.MergeMode.REPLACE_DEFAULTS
)
public class WhatsAppSecurityAndIdempotencyAuditTest {

    @Autowired
    private WhatsAppWebhookEventRepository realEventRepository;

    @Autowired(required = false)
    private Flyway flyway;

    @Value("${app.whatsapp.enabled:true}")
    private boolean whatsappEnabled;

    private WhatsAppWebhookService whatsAppWebhookService;
    private WhatsAppMediaService whatsAppMediaService;
    private MockWhatsAppWebhookEventRepository mockEventRepository;
    private MockDocumentStorageService mockStorageService;
    private ObjectMapper objectMapper;

    private static final String TEST_SECRET = "audit_test_meta_app_secret_789";
    private static final String TEST_VERIFY_TOKEN = "audit_test_verify_token_456";

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        mockEventRepository = new MockWhatsAppWebhookEventRepository();
        mockStorageService = new MockDocumentStorageService();
        realEventRepository.deleteAll();

        whatsAppWebhookService = new WhatsAppWebhookService();
        whatsAppWebhookService.setConfiguredVerifyToken(TEST_VERIFY_TOKEN);
        whatsAppWebhookService.setConfiguredAppSecret(TEST_SECRET);
        whatsAppWebhookService.setObjectMapper(objectMapper);
        whatsAppWebhookService.setWebhookEventRepository(mockEventRepository);
        whatsAppWebhookService.clearDeduplicationCache();

        whatsAppMediaService = new WhatsAppMediaService(mockStorageService, objectMapper, null) {
            @Override
            protected java.net.InetAddress[] resolveHostAddresses(String host) throws java.net.UnknownHostException {
                if (isTrustedMetaHost(host)) {
                    return new java.net.InetAddress[]{ java.net.InetAddress.getByAddress(host, new byte[]{(byte) 157, (byte) 240, 22, 35}) };
                }
                return super.resolveHostAddresses(host);
            }
        };
    }

    // =========================================================================
    // 1. Database-Backed Idempotency Survives In-Memory Cache Loss
    // =========================================================================
    @Test
    @DisplayName("Audit 1: Database-backed idempotency blocks duplicates even after in-memory cache is wiped")
    void test_databaseBackedIdempotency_survivesCacheWipe() throws Exception {
        String messageId = "wamid.AUDIT_DURABLE_TEST_001";
        String eventKey = "msg:" + messageId;

        // Verify initial state: not a duplicate
        assertFalse(whatsAppWebhookService.isDuplicate(eventKey));

        // Record the event as processed in the database
        boolean recorded = whatsAppWebhookService.recordProcessedEvent(eventKey, "MESSAGE", messageId, "91****10");
        assertTrue(recorded);
        assertTrue(mockEventRepository.existsByEventKey(eventKey));

        // Simulate application restart or container scaling: wipe in-memory L1 cache
        // Note: we clear ONLY the in-memory cache, not the DB repository
        synchronized (whatsAppWebhookService) {
            // Re-instantiate service pointing to the same persistent DB repository
            WhatsAppWebhookService freshInstanceAfterRestart = new WhatsAppWebhookService();
            freshInstanceAfterRestart.setWebhookEventRepository(mockEventRepository);
            freshInstanceAfterRestart.setObjectMapper(objectMapper);

            // Verify: The new instance discovers the event in the DB table and rejects duplicate!
            assertTrue(freshInstanceAfterRestart.isDuplicate(eventKey));
        }
    }

    // =========================================================================
    // 2. Database Unique Constraint Handles Concurrent Race Conditions
    // =========================================================================
    @Test
    @DisplayName("Audit 2: Database unique constraint handles concurrent race conditions safely")
    void test_databaseUniqueConstraint_handlesConcurrentRace() {
        String eventKey = "msg:wamid.CONCURRENT_RACE_001";

        // First thread records successfully
        assertTrue(whatsAppWebhookService.recordProcessedEvent(eventKey, "MESSAGE", "wamid.CONCURRENT_RACE_001", "91****10"));

        // Second simultaneous thread hits DB unique constraint:
        mockEventRepository.setSimulateUniqueConstraintViolation(true);
        boolean secondAttempt = whatsAppWebhookService.recordProcessedEvent(eventKey, "MESSAGE", "wamid.CONCURRENT_RACE_001", "91****10");

        // Must return false without crashing, signaling concurrent duplicate rejected
        assertFalse(secondAttempt);
    }

    // =========================================================================
    // 3. Exact Raw Bytes HMAC-SHA256 Verification
    // =========================================================================
    @Test
    @DisplayName("Audit 3: HMAC-SHA256 verifies against exact raw binary request bytes")
    void test_rawBytesHmacSha256Verification_exactMatch() throws Exception {
        // Multi-byte Unicode payload with emojis and spacing
        String rawJson = "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\"123\",\"changes\":[{\"value\":{\"messages\":[{\"id\":\"wamid.001\",\"text\":{\"body\":\"Namaste \uD83D\uDC4F Architectural review\"}}]}}]}]}";
        byte[] rawBytes = rawJson.getBytes(StandardCharsets.UTF_8);

        // Compute valid signature
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String validHex = HexFormat.of().formatHex(mac.doFinal(rawBytes));
        String validHeader = "sha256=" + validHex;

        assertTrue(whatsAppWebhookService.verifySignature(validHeader, rawBytes));

        // Tampered byte (single character changed in raw bytes)
        byte[] tamperedBytes = rawJson.replace("wamid.001", "wamid.002").getBytes(StandardCharsets.UTF_8);
        assertFalse(whatsAppWebhookService.verifySignature(validHeader, tamperedBytes));

        // Missing or invalid header formats
        assertFalse(whatsAppWebhookService.verifySignature(null, rawBytes));
        assertFalse(whatsAppWebhookService.verifySignature("invalid_prefix_" + validHex, rawBytes));
        assertFalse(whatsAppWebhookService.verifySignature("sha256=wronghash", rawBytes));
    }

    // =========================================================================
    // 4. SSRF Prevention on Media Download URLs
    // =========================================================================
    @Test
    @DisplayName("Audit 4: Strict SSRF guard blocks untrusted media download hosts")
    void test_mediaValidation_ssrfGuardBlocksUntrustedHosts() {
        // Trusted Meta domains: must pass
        assertDoesNotThrow(() -> whatsAppMediaService.validateMetaDownloadUrl("https://lookaside.fbsbx.com/whatsapp_business/attachments/123"));
        assertDoesNotThrow(() -> whatsAppMediaService.validateMetaDownloadUrl("https://graph.facebook.com/v21.0/media/123"));
        assertDoesNotThrow(() -> whatsAppMediaService.validateMetaDownloadUrl("https://scontent.xx.fbcdn.net/v/t39.123/attachment.jpg"));

        // Insecure scheme (HTTP): must be blocked
        assertThrows(SecurityException.class, () ->
                whatsAppMediaService.validateMetaDownloadUrl("http://lookaside.fbsbx.com/insecure"));

        // Malicious SSRF destinations: AWS metadata IP, local intranet, external attacker domains
        assertThrows(SecurityException.class, () ->
                whatsAppMediaService.validateMetaDownloadUrl("https://169.254.169.254/latest/meta-data"));
        assertThrows(SecurityException.class, () ->
                whatsAppMediaService.validateMetaDownloadUrl("https://localhost:8080/api/admin"));
        assertThrows(SecurityException.class, () ->
                whatsAppMediaService.validateMetaDownloadUrl("https://attacker-c2.com/payload.jpg"));
        assertThrows(SecurityException.class, () ->
                whatsAppMediaService.validateMetaDownloadUrl("https://fakefacebook.com/evidence"));
    }

    // =========================================================================
    // 5. Media MIME Type Validation
    // =========================================================================
    @Test
    @DisplayName("Audit 5: Media validator permits only safe evidence MIME types")
    void test_mediaValidation_mimeTypeSecurity() {
        // Permitted evidence types: images and documents
        assertTrue(whatsAppMediaService.isPermittedMimeType("image/jpeg"));
        assertTrue(whatsAppMediaService.isPermittedMimeType("image/png"));
        assertTrue(whatsAppMediaService.isPermittedMimeType("image/webp"));
        assertTrue(whatsAppMediaService.isPermittedMimeType("application/pdf"));
        assertTrue(whatsAppMediaService.isPermittedMimeType("image/jpeg; charset=utf-8"));

        // Prohibited executable or script types: must be rejected
        assertFalse(whatsAppMediaService.isPermittedMimeType("application/x-msdownload"));
        assertFalse(whatsAppMediaService.isPermittedMimeType("text/javascript"));
        assertFalse(whatsAppMediaService.isPermittedMimeType("text/html"));
        assertFalse(whatsAppMediaService.isPermittedMimeType("application/x-sh"));
        assertFalse(whatsAppMediaService.isPermittedMimeType(null));
    }

    // =========================================================================
    // 6. Media Storage Idempotency Prevents Duplicate Files
    // =========================================================================
    @Test
    @DisplayName("Audit 6: Media storage idempotency prevents duplicate file writes")
    void test_mediaStorage_idempotency_preventsDuplicateFileWrites() {
        String mediaId = "MEDIA_ID_987654";
        String expectedStorageKey = "whatsapp-evidence/" + mediaId + ".jpg";

        // Pre-populate storage indicating media was already stored
        mockStorageService.addExistingFile(expectedStorageKey);
        assertTrue(mockStorageService.fileExists(expectedStorageKey));

        int storeCallsBefore = mockStorageService.getStoreCount();

        // Call downloadAndStoreMedia: should recognize existing file and return key without re-downloading
        String returnedKey = whatsAppMediaService.downloadAndStoreMedia(mediaId, "image/jpeg", "Receipt");
        assertEquals(expectedStorageKey, returnedKey);
        assertEquals(storeCallsBefore, mockStorageService.getStoreCount(), "Must NOT execute storeFile when file already exists");
    }

    // =========================================================================
    // 7. Safe Logging Masking
    // =========================================================================
    @Test
    @DisplayName("Audit 7: Mask phone number utility conceals customer PII")
    void test_privacySanitization_phoneNumbersMasked() {
        assertEquals("91****10", WhatsAppWebhookService.maskPhoneNumber("919876543210"));
        assertEquals("+9****89", WhatsAppWebhookService.maskPhoneNumber("+919123456789"));
        assertEquals("****", WhatsAppWebhookService.maskPhoneNumber("1234"));
        assertEquals("****", WhatsAppWebhookService.maskPhoneNumber("12"));
        assertEquals("***", WhatsAppWebhookService.maskPhoneNumber(null));
    }

    // =========================================================================
    // 8. Inbound Webhook Reception Works When Outbound Automation Is Disabled
    // =========================================================================
    @Test
    @DisplayName("Audit 8: Inbound webhook verification & event processing work when outbound automation is disabled")
    void test_inboundReceptionUnaffectedByOutboundDisabled() throws Exception {
        // 1. Verify GET handshake works
        WhatsAppWebhookService.HandshakeResult handshake = whatsAppWebhookService.verifyHandshake(
                "subscribe", TEST_VERIFY_TOKEN, "challenge_xyz_999"
        );
        assertEquals(WhatsAppWebhookService.HandshakeResult.Status.SUCCESS, handshake.getStatus());
        assertEquals("challenge_xyz_999", handshake.getChallenge());

        // 2. Verify POST payload processing works
        String payload = """
                {
                  "object": "whatsapp_business_account",
                  "entry": [{
                    "id": "WABA_001",
                    "changes": [{
                      "value": {
                        "messaging_product": "whatsapp",
                        "metadata": { "display_phone_number": "15550001", "phone_number_id": "PN_001" },
                        "statuses": [{
                          "id": "wamid.DELIVERY_001",
                          "status": "read",
                          "timestamp": "1700000000",
                          "recipient_id": "919876543210"
                        }]
                      },
                      "field": "messages"
                    }]
                  }]
                }
                """;

        WhatsAppWebhookService.ProcessResult result = whatsAppWebhookService.processIncomingWebhook(
                payload.getBytes(StandardCharsets.UTF_8)
        );

        assertEquals(1, result.getStatusesProcessed());
        assertEquals(0, result.getDuplicatesIgnored());
    }

    // =========================================================================
    // 9. Scenario 1: Concurrent Deliveries of the Same FAILED Event
    // =========================================================================
    @Test
    @DisplayName("Audit 9: Only one concurrent retry can acquire processing ownership of a FAILED event")
    void test_concurrentRetry_onlyOneAcquiresOwnership() {
        String eventKey = "msg:wamid.CONCURRENT_RETRY_001";

        // Seed a previously failed event in the DB repository
        mockEventRepository.save(WhatsAppWebhookEventEntity.builder()
                .eventKey(eventKey)
                .eventType("MESSAGE")
                .eventId("wamid.CONCURRENT_RETRY_001")
                .status("FAILED")
                .retryCount(1)
                .processedAt(java.time.LocalDateTime.now())
                .updatedAt(java.time.LocalDateTime.now())
                .build());

        // Thread 1 attempts acquisition: must succeed
        WhatsAppWebhookService.AcquisitionStatus firstAttempt = whatsAppWebhookService.tryAcquireEvent(
                eventKey, "MESSAGE", "wamid.CONCURRENT_RETRY_001", "91****10"
        );
        assertEquals(WhatsAppWebhookService.AcquisitionStatus.ACQUIRED, firstAttempt);

        // Thread 2 simultaneously attempts acquisition: must be locked/rejected
        WhatsAppWebhookService.AcquisitionStatus secondAttempt = whatsAppWebhookService.tryAcquireEvent(
                eventKey, "MESSAGE", "wamid.CONCURRENT_RETRY_001", "91****10"
        );
        assertEquals(WhatsAppWebhookService.AcquisitionStatus.LOCKED_IN_PROGRESS, secondAttempt);
    }

    // =========================================================================
    // 10. Scenario 2: Stuck PROCESSING Recovery
    // =========================================================================
    @Test
    @DisplayName("Audit 10: Stale PROCESSING events are safely recovered after timeout while fresh ones remain locked")
    void test_staleProcessingRecovery_recoversAfterTimeout() {
        String staleKey = "msg:wamid.STALE_PROCESSING_001";
        String freshKey = "msg:wamid.FRESH_PROCESSING_002";

        // 1. Stale event: stuck in PROCESSING 10 minutes ago (> 5 min timeout)
        mockEventRepository.save(WhatsAppWebhookEventEntity.builder()
                .eventKey(staleKey)
                .eventType("MESSAGE")
                .eventId("wamid.STALE_PROCESSING_001")
                .status("PROCESSING")
                .retryCount(1)
                .processedAt(java.time.LocalDateTime.now().minusMinutes(10))
                .updatedAt(java.time.LocalDateTime.now().minusMinutes(10))
                .build());

        // Stale event should be recovered and acquired
        WhatsAppWebhookService.AcquisitionStatus staleAcquisition = whatsAppWebhookService.tryAcquireEvent(
                staleKey, "MESSAGE", "wamid.STALE_PROCESSING_001", "91****10"
        );
        assertEquals(WhatsAppWebhookService.AcquisitionStatus.ACQUIRED, staleAcquisition);

        // 2. Fresh event: entered PROCESSING 1 minute ago (< 5 min timeout)
        mockEventRepository.save(WhatsAppWebhookEventEntity.builder()
                .eventKey(freshKey)
                .eventType("MESSAGE")
                .eventId("wamid.FRESH_PROCESSING_002")
                .status("PROCESSING")
                .retryCount(0)
                .processedAt(java.time.LocalDateTime.now().minusMinutes(1))
                .updatedAt(java.time.LocalDateTime.now().minusMinutes(1))
                .build());

        // Fresh event must NOT be interrupted; remains locked
        WhatsAppWebhookService.AcquisitionStatus freshAcquisition = whatsAppWebhookService.tryAcquireEvent(
                freshKey, "MESSAGE", "wamid.FRESH_PROCESSING_002", "91****10"
        );
        assertEquals(WhatsAppWebhookService.AcquisitionStatus.LOCKED_IN_PROGRESS, freshAcquisition);
    }

    // =========================================================================
    // 11. Scenario 4: Media Magic Bytes File Signature Validation
    // =========================================================================
    @Test
    @DisplayName("Audit 11: Magic bytes validation recognizes valid formats and rejects executables/scripts")
    void test_mediaValidation_magicBytesSignatures() {
        // Valid JPEG: FF D8 FF
        byte[] jpegHeader = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x00, 0x00, 0x00, 0x00};
        assertEquals("image/jpeg", whatsAppMediaService.detectMimeTypeFromMagicBytes(jpegHeader, jpegHeader.length));

        // Valid PNG: 89 50 4E 47 0D 0A 1A 0A
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        assertEquals("image/png", whatsAppMediaService.detectMimeTypeFromMagicBytes(pngHeader, pngHeader.length));

        // Valid PDF: %PDF-
        byte[] pdfHeader = "%PDF-1.4 sample content".getBytes(StandardCharsets.US_ASCII);
        assertEquals("application/pdf", whatsAppMediaService.detectMimeTypeFromMagicBytes(pdfHeader, pdfHeader.length));

        // Malicious Windows Executable (MZ): 4D 5A
        byte[] exeHeader = new byte[]{0x4D, 0x5A, 0x00, 0x00, 0x00, 0x00};
        assertNull(whatsAppMediaService.detectMimeTypeFromMagicBytes(exeHeader, exeHeader.length),
                "Windows PE executable must be rejected");

        // Malicious Script / HTML (<script):
        byte[] scriptHeader = "<script>alert(1)</script>".getBytes(StandardCharsets.US_ASCII);
        assertNull(whatsAppMediaService.detectMimeTypeFromMagicBytes(scriptHeader, scriptHeader.length),
                "HTML/JavaScript script files must be rejected");
    }

    // =========================================================================
    // 12. Scenario 5: Retry Count, Max Attempts & Permanent Failure
    // =========================================================================
    @Test
    @DisplayName("Audit 12: Max retry attempts limit prevents infinite retry loops on permanently failing events")
    void test_retryBehavior_maxAttemptsLimit() {
        String deadKey = "msg:wamid.MAX_RETRIES_EXCEEDED_001";

        // Seed an event that has reached max retry attempts (5)
        mockEventRepository.save(WhatsAppWebhookEventEntity.builder()
                .eventKey(deadKey)
                .eventType("MESSAGE")
                .eventId("wamid.MAX_RETRIES_EXCEEDED_001")
                .status("FAILED")
                .retryCount(WhatsAppWebhookService.MAX_RETRY_ATTEMPTS)
                .processedAt(java.time.LocalDateTime.now())
                .updatedAt(java.time.LocalDateTime.now())
                .build());

        // Attempt acquisition: must be rejected with MAX_RETRIES_EXCEEDED
        WhatsAppWebhookService.AcquisitionStatus acq = whatsAppWebhookService.tryAcquireEvent(
                deadKey, "MESSAGE", "wamid.MAX_RETRIES_EXCEEDED_001", "91****10"
        );
        assertEquals(WhatsAppWebhookService.AcquisitionStatus.MAX_RETRIES_EXCEEDED, acq);
    }

    // =========================================================================
    // 13. Scenario 6: Status Ordering — Delayed Sent Does Not Downgrade Read
    // =========================================================================
    @Test
    @DisplayName("Audit 13: Status ordering guarantees sent -> delivered -> read; delayed sent does not downgrade read")
    void test_statusOrdering_delayedSentDoesNotDowngradeRead() throws Exception {
        String msgId = "wamid.ORDER_TEST_001";

        // Step 1: Deliver 'sent'
        String payloadSent = buildStatusPayload(msgId, "sent");
        WhatsAppWebhookService.ProcessResult r1 = whatsAppWebhookService.processIncomingWebhook(payloadSent.getBytes(StandardCharsets.UTF_8));
        assertEquals(1, r1.getStatusesProcessed());
        assertEquals(0, r1.getDuplicatesIgnored());

        // Step 2: Deliver 'delivered'
        String payloadDelivered = buildStatusPayload(msgId, "delivered");
        WhatsAppWebhookService.ProcessResult r2 = whatsAppWebhookService.processIncomingWebhook(payloadDelivered.getBytes(StandardCharsets.UTF_8));
        assertEquals(1, r2.getStatusesProcessed());
        assertEquals(0, r2.getDuplicatesIgnored());

        // Step 3: Deliver 'read'
        String payloadRead = buildStatusPayload(msgId, "read");
        WhatsAppWebhookService.ProcessResult r3 = whatsAppWebhookService.processIncomingWebhook(payloadRead.getBytes(StandardCharsets.UTF_8));
        assertEquals(1, r3.getStatusesProcessed());
        assertEquals(0, r3.getDuplicatesIgnored());

        // Step 4: Deliver delayed/out-of-order 'sent'
        WhatsAppWebhookService.ProcessResult r4 = whatsAppWebhookService.processIncomingWebhook(payloadSent.getBytes(StandardCharsets.UTF_8));
        assertEquals(0, r4.getStatusesProcessed(), "Delayed 'sent' must NOT be processed after 'read'");
        assertEquals(1, r4.getDuplicatesIgnored(), "Delayed 'sent' must be ignored as duplicate/superseded");

        // Verify status ordering check
        assertTrue(whatsAppWebhookService.isStatusOutOfOrder(msgId, "sent"), "sent is out of order when message is read");
        assertTrue(whatsAppWebhookService.isStatusOutOfOrder(msgId, "delivered"), "delivered is out of order when message is read");
        assertFalse(whatsAppWebhookService.isStatusOutOfOrder(msgId, "read"), "read matches current rank");
    }

    // =========================================================================
    // 14. Scenario 6: Failed Status Handling Separately
    // =========================================================================
    @Test
    @DisplayName("Audit 14: Failed message status updates are processed and recorded without breaking state")
    void test_statusFailed_handledSeparately() throws Exception {
        String msgId = "wamid.FAILED_STATUS_001";
        String payloadFailed = buildStatusPayload(msgId, "failed");

        WhatsAppWebhookService.ProcessResult res = whatsAppWebhookService.processIncomingWebhook(payloadFailed.getBytes(StandardCharsets.UTF_8));
        assertEquals(1, res.getStatusesProcessed());
        assertEquals(0, res.getDuplicatesIgnored());

        // Duplicate failed status should be ignored
        WhatsAppWebhookService.ProcessResult resDup = whatsAppWebhookService.processIncomingWebhook(payloadFailed.getBytes(StandardCharsets.UTF_8));
        assertEquals(0, resDup.getStatusesProcessed());
        assertEquals(1, resDup.getDuplicatesIgnored());
    }

    // =========================================================================
    // 15. Scenario 1: Real DB Concurrent Retry Ownership Across Two App Instances
    // =========================================================================
    @Test
    @DisplayName("Audit 15: Two concurrent deliveries of FAILED event across two instances — only one acquires ownership on real DB")
    void test_realDb_concurrentFailedRetry_acrossInstances_onlyOneAcquires() throws Exception {
        String eventKey = "msg:wamid.REAL_CONCURRENT_RETRY_001";
        realEventRepository.saveAndFlush(WhatsAppWebhookEventEntity.builder()
                .eventKey(eventKey)
                .eventType("MESSAGE")
                .eventId("wamid.REAL_CONCURRENT_RETRY_001")
                .status("FAILED")
                .retryCount(1)
                .processedAt(LocalDateTime.now().minusMinutes(1))
                .updatedAt(LocalDateTime.now().minusMinutes(1))
                .build());

        WhatsAppWebhookService instanceA = createRealDbService();
        WhatsAppWebhookService instanceB = createRealDbService();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Callable<WhatsAppWebhookService.AcquisitionStatus> taskA = () -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return instanceA.tryAcquireEvent(eventKey, "MESSAGE", "wamid.REAL_CONCURRENT_RETRY_001", "91****10");
        };
        Callable<WhatsAppWebhookService.AcquisitionStatus> taskB = () -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return instanceB.tryAcquireEvent(eventKey, "MESSAGE", "wamid.REAL_CONCURRENT_RETRY_001", "91****10");
        };

        Future<WhatsAppWebhookService.AcquisitionStatus> futA = pool.submit(taskA);
        Future<WhatsAppWebhookService.AcquisitionStatus> futB = pool.submit(taskB);
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();

        WhatsAppWebhookService.AcquisitionStatus resA = futA.get(10, TimeUnit.SECONDS);
        WhatsAppWebhookService.AcquisitionStatus resB = futB.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        long acquiredCount = Stream.of(resA, resB).filter(s -> s == WhatsAppWebhookService.AcquisitionStatus.ACQUIRED).count();
        long lockedCount = Stream.of(resA, resB).filter(s -> s == WhatsAppWebhookService.AcquisitionStatus.LOCKED_IN_PROGRESS).count();
        assertEquals(1, acquiredCount, "Strictly ONE concurrent retry across instances may acquire ownership");
        assertEquals(1, lockedCount, "Second concurrent retry must be blocked as LOCKED_IN_PROGRESS");

        WhatsAppWebhookEventEntity reloaded = realEventRepository.findByEventKey(eventKey).orElseThrow();
        assertEquals("PROCESSING", reloaded.getStatus());
        assertEquals(2, reloaded.getRetryCount(), "Retry count must increment exactly once");
    }

    // =========================================================================
    // 16. Scenario 2: Real DB Concurrent Stale PROCESSING Recovery
    // =========================================================================
    @Test
    @DisplayName("Audit 16: Stale PROCESSING event recovery is atomic across concurrent instances on real DB")
    void test_realDb_staleProcessingRecovery_atomicAcrossInstances() throws Exception {
        String staleKey = "msg:wamid.REAL_STALE_001";
        LocalDateTime tenMinsAgo = LocalDateTime.now().minusMinutes(10);
        realEventRepository.saveAndFlush(WhatsAppWebhookEventEntity.builder()
                .eventKey(staleKey)
                .eventType("MESSAGE")
                .eventId("wamid.REAL_STALE_001")
                .status("PROCESSING")
                .retryCount(0)
                .processedAt(tenMinsAgo)
                .updatedAt(tenMinsAgo)
                .build());

        WhatsAppWebhookService instanceA = createRealDbService();
        WhatsAppWebhookService instanceB = createRealDbService();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Future<WhatsAppWebhookService.AcquisitionStatus> futA = pool.submit(() -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return instanceA.tryAcquireEvent(staleKey, "MESSAGE", "wamid.REAL_STALE_001", "91****10");
        });
        Future<WhatsAppWebhookService.AcquisitionStatus> futB = pool.submit(() -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return instanceB.tryAcquireEvent(staleKey, "MESSAGE", "wamid.REAL_STALE_001", "91****10");
        });

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();

        WhatsAppWebhookService.AcquisitionStatus resA = futA.get(10, TimeUnit.SECONDS);
        WhatsAppWebhookService.AcquisitionStatus resB = futB.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertEquals(1, Stream.of(resA, resB).filter(s -> s == WhatsAppWebhookService.AcquisitionStatus.ACQUIRED).count(),
                "Strictly ONE instance may recover a stale PROCESSING event");
        assertEquals(1, Stream.of(resA, resB).filter(s -> s == WhatsAppWebhookService.AcquisitionStatus.LOCKED_IN_PROGRESS).count());
    }

    // =========================================================================
    // 17. Scenario 3: Redirect Validation Per Hop, Hop Cap, & Auth Header Guard
    // =========================================================================
    @Test
    @DisplayName("Audit 17: Redirect hops validated individually; untrusted redirects blocked before Authorization header leaks")
    void test_redirectAndSsrf_perHopValidationAndAuthHeaderProtection() {
        byte[] validJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46};

        // 1. Untrusted redirect (graph.facebook.com -> evil-attacker.com): blocked BEFORE sending request to evil host
        List<HttpRequest> capturedRequests = new ArrayList<>();
        WhatsAppMediaService untrustedRedirectService = new StubbedHttpWhatsAppMediaService(mockStorageService, objectMapper, "secret_meta_token") {
            @Override
            protected HttpResponse<String> handleString(HttpRequest req) {
                capturedRequests.add(req);
                if (req.uri().toString().contains("graph.facebook.com")) {
                    return mockStringResponse(req.uri(), 302, "", Map.of("Location", List.of("https://evil-attacker.com/steal-token")));
                }
                fail("Request must NEVER be sent to untrusted redirect destination: " + req.uri());
                return null;
            }
        };
        assertThrows(SecurityException.class, () ->
                untrustedRedirectService.downloadAndStoreMedia("MEDIA_REDIR_01", "image/jpeg", null));
        assertTrue(capturedRequests.stream().noneMatch(r -> r.uri().getHost().contains("evil-attacker.com")),
                "Authorization header and request must never reach untrusted redirect destination");

        // 2. Trusted Meta redirect (graph.facebook.com -> lookaside.fbsbx.com) succeeds & validates each hop
        WhatsAppMediaService trustedRedirectService = new StubbedHttpWhatsAppMediaService(mockStorageService, objectMapper, "secret_meta_token") {
            @Override
            protected HttpResponse<String> handleString(HttpRequest req) {
                if (req.uri().getHost().equals("graph.facebook.com")) {
                    return mockStringResponse(req.uri(), 302, "", Map.of("Location", List.of("https://lookaside.fbsbx.com/meta-hop-1")));
                }
                return mockStringResponse(req.uri(), 200,
                        "{\"url\":\"https://scontent.xx.fbcdn.net/v/media.jpg\",\"mime_type\":\"image/jpeg\"}", Map.of());
            }

            @Override
            protected HttpResponse<InputStream> handleStream(HttpRequest req) {
                return mockStreamResponse(req.uri(), 200, new ByteArrayInputStream(validJpeg), Map.of());
            }
        };
        String storedKey = trustedRedirectService.downloadAndStoreMedia("MEDIA_REDIR_02", "image/jpeg", null);
        assertEquals("whatsapp-evidence/MEDIA_REDIR_02.jpg", storedKey);

        // 3. Exceeding max redirect hops (> 3) throws SecurityException
        WhatsAppMediaService loopRedirectService = new StubbedHttpWhatsAppMediaService(mockStorageService, objectMapper, "secret_meta_token") {
            @Override
            protected HttpResponse<String> handleString(HttpRequest req) {
                return mockStringResponse(req.uri(), 302, "", Map.of("Location", List.of("https://graph.facebook.com/v21.0/loop")));
            }
        };
        assertThrows(SecurityException.class, () ->
                loopRedirectService.downloadAndStoreMedia("MEDIA_REDIR_03", "image/jpeg", null));

        // 4. UserInfo spoof & non-443 port blocked
        assertThrows(SecurityException.class, () ->
                whatsAppMediaService.validateMetaDownloadUrl("https://attacker@lookaside.fbsbx.com/x"));
        assertThrows(SecurityException.class, () ->
                whatsAppMediaService.validateMetaDownloadUrl("https://lookaside.fbsbx.com:8443/x"));
    }

    // =========================================================================
    // 18. Scenario 4: Media Validation Failures & Temp File Cleanup
    // =========================================================================
    @Test
    @DisplayName("Audit 18: Media validation rejects MIME mismatch, malformed/truncated files, oversized streams, checksum mismatch & cleans temp files")
    void test_mediaValidation_allFailureModesAndTempFileCleanup() throws Exception {
        byte[] validJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46};
        byte[] validPdf = "%PDF-1.4\n%ValidPDFContent".getBytes(StandardCharsets.US_ASCII);
        byte[] truncatedPng = new byte[]{(byte) 0x89, 0x50, 0x4E}; // incomplete 3-byte PNG signature

        // (a) Incorrect/prohibited MIME type (text/html)
        WhatsAppMediaService badMimeSvc = mediaServiceReturning("text/html", null, () -> new ByteArrayInputStream(validJpeg));
        assertThrows(SecurityException.class, () -> badMimeSvc.downloadAndStoreMedia("MEDIA_BAD_MIME", "image/jpeg", null));
        assertNoTempFilesRemain("MEDIA_BAD_MIME");

        // (b) MIME type mismatch vs magic bytes (Meta claims image/jpeg, bytes are %PDF)
        WhatsAppMediaService mismatchSvc = mediaServiceReturning("image/jpeg", null, () -> new ByteArrayInputStream(validPdf));
        assertThrows(SecurityException.class, () -> mismatchSvc.downloadAndStoreMedia("MEDIA_MISMATCH", "image/jpeg", null));
        assertNoTempFilesRemain("MEDIA_MISMATCH");

        // (c) Truncated / malformed file signature
        WhatsAppMediaService truncatedSigSvc = mediaServiceReturning("image/png", null, () -> new ByteArrayInputStream(truncatedPng));
        assertThrows(SecurityException.class, () -> truncatedSigSvc.downloadAndStoreMedia("MEDIA_TRUNC_SIG", "image/png", null));
        assertNoTempFilesRemain("MEDIA_TRUNC_SIG");

        // (d) Stream IO interruption mid-download (truncated network response)
        WhatsAppMediaService brokenStreamSvc = mediaServiceReturning("image/jpeg", null, () -> new InputStream() {
            int pos = 0;
            @Override
            public int read() throws IOException {
                if (pos < 4) return validJpeg[pos++] & 0xFF;
                throw new IOException("Simulated mid-stream connection reset");
            }
        });
        assertNull(brokenStreamSvc.downloadAndStoreMedia("MEDIA_IO_ERR", "image/jpeg", null));
        assertNoTempFilesRemain("MEDIA_IO_ERR");

        // (e) Oversized streaming response (> 100 byte limit)
        byte[] oversized = new byte[512];
        System.arraycopy(validJpeg, 0, oversized, 0, validJpeg.length);
        WhatsAppMediaService oversizedSvc = mediaServiceReturning("image/jpeg", null, () -> new ByteArrayInputStream(oversized));
        oversizedSvc.setMaxFileSizeBytesOverride(100L);
        assertThrows(IllegalArgumentException.class, () -> oversizedSvc.downloadAndStoreMedia("MEDIA_OVERSIZED", "image/jpeg", null));
        assertNoTempFilesRemain("MEDIA_OVERSIZED");

        // (f) SHA-256 checksum mismatch
        String wrongSha = "0000000000000000000000000000000000000000000000000000000000000000";
        WhatsAppMediaService badShaSvc = mediaServiceReturning("image/jpeg", wrongSha, () -> new ByteArrayInputStream(validJpeg));
        assertThrows(SecurityException.class, () -> badShaSvc.downloadAndStoreMedia("MEDIA_BAD_SHA", "image/jpeg", null));
        assertNoTempFilesRemain("MEDIA_BAD_SHA");

        // (g) Path-traversal mediaId rejected
        assertThrows(SecurityException.class, () -> badShaSvc.downloadAndStoreMedia("../etc/passwd", "image/jpeg", null));

        // (h) Valid JPEG matching real SHA-256 succeeds and cleans temp file
        String goodSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(validJpeg));
        WhatsAppMediaService validSvc = mediaServiceReturning("image/jpeg", goodSha, () -> new ByteArrayInputStream(validJpeg));
        String storedKey = validSvc.downloadAndStoreMedia("MEDIA_VALID_SHA", "image/jpeg", null);
        assertEquals("whatsapp-evidence/MEDIA_VALID_SHA.jpg", storedKey);
        assertNoTempFilesRemain("MEDIA_VALID_SHA");
    }

    // =========================================================================
    // 19. Scenario 5: End-to-End Media Retry, Backoff, Duplicate-Free & Permanent Failure
    // =========================================================================
    @Test
    @DisplayName("Audit 19: Failed media marks event FAILED, enforces backoff, succeeds on retry without duplicate evidence, caps max retries")
    void test_retryBehavior_mediaFailureToSuccessAndPermanentFailure() throws Exception {
        byte[] validJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x4A, 0x46};
        AtomicInteger httpStatus = new AtomicInteger(500);

        WhatsAppMediaService flakyMediaSvc = new StubbedHttpWhatsAppMediaService(mockStorageService, objectMapper, "secret_meta_token") {
            @Override
            protected HttpResponse<String> handleString(HttpRequest req) {
                if (httpStatus.get() != 200) {
                    return mockStringResponse(req.uri(), httpStatus.get(), "Upstream Error", Map.of());
                }
                return mockStringResponse(req.uri(), 200,
                        "{\"url\":\"https://scontent.xx.fbcdn.net/v/ok.jpg\",\"mime_type\":\"image/jpeg\"}", Map.of());
            }

            @Override
            protected HttpResponse<InputStream> handleStream(HttpRequest req) {
                return mockStreamResponse(req.uri(), 200, new ByteArrayInputStream(validJpeg), Map.of());
            }
        };

        WhatsAppCloudApiAdapter adapter = new WhatsAppCloudApiAdapter();
        ReflectionTestUtils.setField(adapter, "whatsAppMediaService", flakyMediaSvc);

        WhatsAppWebhookService service = createRealDbService();
        service.setWhatsAppNotificationService(adapter);
        service.setRetryBackoffBaseSeconds(10);

        String imageMsgId = "wamid.RETRY_E2E_001";
        String imagePayload = String.format("""
                {
                  "object": "whatsapp_business_account",
                  "entry": [{ "id": "W1", "changes": [{ "value": {
                    "messages": [{
                      "from": "919876543210",
                      "id": "%s",
                      "timestamp": "1700000000",
                      "type": "image",
                      "image": { "id": "MEDIA_RETRY_E2E", "mime_type": "image/jpeg" }
                    }]
                  }, "field": "messages" }] }]
                }
                """, imageMsgId);
        byte[] payloadBytes = imagePayload.getBytes(StandardCharsets.UTF_8);

        // 1. Initial delivery fails due to upstream 500 -> throws and persists FAILED (not COMPLETED)
        assertThrows(IllegalStateException.class, () -> service.processIncomingWebhook(payloadBytes));
        WhatsAppWebhookEventEntity failedRow = realEventRepository.findByEventKey("msg:" + imageMsgId).orElseThrow();
        assertEquals("FAILED", failedRow.getStatus());
        assertEquals(0, mockStorageService.getStoreCount());

        // 2. Immediate replay within 10s backoff window is blocked cleanly (BACKOFF_ACTIVE)
        assertEquals(WhatsAppWebhookService.AcquisitionStatus.BACKOFF_ACTIVE,
                service.tryAcquireEvent("msg:" + imageMsgId, "MESSAGE", imageMsgId, "91****10"));

        // 3. Age updatedAt past backoff window & restore Meta 200 OK -> retry succeeds & stores evidence ONCE
        failedRow.setUpdatedAt(LocalDateTime.now().minusSeconds(60));
        realEventRepository.saveAndFlush(failedRow);
        httpStatus.set(200);

        WhatsAppWebhookService.ProcessResult retryRes = service.processIncomingWebhook(payloadBytes);
        assertEquals(1, retryRes.getMessagesProcessed());
        assertEquals(1, mockStorageService.getStoreCount());
        WhatsAppWebhookEventEntity completedRow = realEventRepository.findByEventKey("msg:" + imageMsgId).orElseThrow();
        assertEquals("COMPLETED", completedRow.getStatus());
        assertEquals(1, completedRow.getRetryCount());

        // 4. Duplicate delivery after completion cannot create duplicate evidence
        WhatsAppWebhookService.ProcessResult dupRes = service.processIncomingWebhook(payloadBytes);
        assertEquals(0, dupRes.getMessagesProcessed());
        assertEquals(1, dupRes.getDuplicatesIgnored());
        assertEquals(1, mockStorageService.getStoreCount());

        // 5. Event exhausting MAX_RETRY_ATTEMPTS transitions permanently to PERMANENTLY_FAILED
        String deadKey = "msg:wamid.PERM_FAIL_001";
        realEventRepository.saveAndFlush(WhatsAppWebhookEventEntity.builder()
                .eventKey(deadKey)
                .eventType("MESSAGE")
                .eventId("wamid.PERM_FAIL_001")
                .status("FAILED")
                .retryCount(WhatsAppWebhookService.MAX_RETRY_ATTEMPTS)
                .processedAt(LocalDateTime.now().minusMinutes(5))
                .updatedAt(LocalDateTime.now().minusMinutes(5))
                .build());
        assertEquals(WhatsAppWebhookService.AcquisitionStatus.MAX_RETRIES_EXCEEDED,
                service.tryAcquireEvent(deadKey, "MESSAGE", "wamid.PERM_FAIL_001", "91****10"));
        assertEquals("PERMANENTLY_FAILED", realEventRepository.findByEventKey(deadKey).orElseThrow().getStatus());
    }

    // =========================================================================
    // 20. Scenario 6: Durable Status Ordering Across Restarts + Failed After Sent
    // =========================================================================
    @Test
    @DisplayName("Audit 20: Durable status ordering survives restarts; failed status is processed even after sent")
    void test_statusOrdering_survivesRestartAndFailedAfterSent() throws Exception {
        WhatsAppWebhookService service = createRealDbService();
        String msgId = "wamid.DURABLE_ORDER_001";

        // Progress to 'read'
        assertEquals(1, service.processIncomingWebhook(buildStatusPayload(msgId, "sent").getBytes(StandardCharsets.UTF_8)).getStatusesProcessed());
        assertEquals(1, service.processIncomingWebhook(buildStatusPayload(msgId, "delivered").getBytes(StandardCharsets.UTF_8)).getStatusesProcessed());
        assertEquals(1, service.processIncomingWebhook(buildStatusPayload(msgId, "read").getBytes(StandardCharsets.UTF_8)).getStatusesProcessed());

        // Simulate app restart / fresh service instance sharing DB (all in-memory caches empty)
        WhatsAppWebhookService restartedService = createRealDbService();
        WhatsAppWebhookService.ProcessResult delayedSentRes = restartedService.processIncomingWebhook(
                buildStatusPayload(msgId, "sent").getBytes(StandardCharsets.UTF_8));
        assertEquals(0, delayedSentRes.getStatusesProcessed(), "Delayed 'sent' must still be ignored after restart when 'read' is in DB");
        assertEquals(1, delayedSentRes.getDuplicatesIgnored());

        // Separate message: 'sent' followed by 'failed' must NOT drop 'failed'
        String failMsgId = "wamid.SENT_THEN_FAILED_001";
        assertEquals(1, restartedService.processIncomingWebhook(buildStatusPayload(failMsgId, "sent").getBytes(StandardCharsets.UTF_8)).getStatusesProcessed());
        WhatsAppWebhookService.ProcessResult failedAfterSent = restartedService.processIncomingWebhook(
                buildStatusPayload(failMsgId, "failed").getBytes(StandardCharsets.UTF_8));
        assertEquals(1, failedAfterSent.getStatusesProcessed(), "'failed' status after 'sent' must be processed independently");
    }

    // =========================================================================
    // 21. V17 Flyway Migration & Outbound Safety Flag Verification
    // =========================================================================
    @Test
    @DisplayName("Audit 21: Flyway V17 migration applied cleanly and app.whatsapp.enabled remains false")
    void test_flywayV17MigrationAppliedAndOutboundDisabled() {
        assertFalse(whatsappEnabled, "app.whatsapp.enabled must remain false");
        assertNotNull(flyway, "Flyway must be active");
        MigrationInfo v17 = Arrays.stream(flyway.info().applied())
                .filter(m -> "17".equals(m.getVersion().getVersion()))
                .findFirst()
                .orElse(null);
        assertNotNull(v17, "Flyway migration V17 must be applied");
        assertEquals(MigrationState.SUCCESS, v17.getState());
    }

    private WhatsAppWebhookService createRealDbService() {
        WhatsAppWebhookService svc = new WhatsAppWebhookService();
        svc.setConfiguredVerifyToken(TEST_VERIFY_TOKEN);
        svc.setConfiguredAppSecret(TEST_SECRET);
        svc.setObjectMapper(objectMapper);
        svc.setWebhookEventRepository(realEventRepository);
        svc.clearInMemoryCaches();
        return svc;
    }

    private WhatsAppMediaService mediaServiceReturning(String mimeType, String sha256, java.util.function.Supplier<InputStream> streamSupplier) {
        String shaPart = sha256 != null ? String.format(",\"sha256\":\"%s\"", sha256) : "";
        String json = String.format("{\"url\":\"https://scontent.xx.fbcdn.net/v/file\",\"mime_type\":\"%s\"%s}", mimeType, shaPart);
        return new StubbedHttpWhatsAppMediaService(mockStorageService, objectMapper, "secret_meta_token") {
            @Override
            protected HttpResponse<String> handleString(HttpRequest req) {
                return mockStringResponse(req.uri(), 200, json, Map.of());
            }

            @Override
            protected HttpResponse<InputStream> handleStream(HttpRequest req) {
                return mockStreamResponse(req.uri(), 200, streamSupplier.get(), Map.of());
            }
        };
    }

    private void assertNoTempFilesRemain(String mediaIdPrefix) throws IOException {
        Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
        try (Stream<Path> files = Files.list(tmpDir)) {
            List<Path> leaked = files
                    .filter(p -> p.getFileName().toString().startsWith("wa_media_" + mediaIdPrefix))
                    .toList();
            assertTrue(leaked.isEmpty(), "Temporary media files must be cleaned up after failure: " + leaked);
        }
    }

    private abstract static class StubbedHttpWhatsAppMediaService extends WhatsAppMediaService {
        protected StubbedHttpWhatsAppMediaService(DocumentStorageService storage, ObjectMapper mapper, String token) {
            super(storage, mapper, token);
        }

        @Override
        protected java.net.InetAddress[] resolveHostAddresses(String host) throws java.net.UnknownHostException {
            if (isTrustedMetaHost(host)) {
                return new java.net.InetAddress[]{java.net.InetAddress.getByAddress(host, new byte[]{(byte) 157, (byte) 240, 22, 35})};
            }
            return super.resolveHostAddresses(host);
        }

        @Override
        protected HttpResponse<String> sendStringRequest(HttpRequest request) {
            return handleString(request);
        }

        @Override
        protected HttpResponse<InputStream> sendStreamRequest(HttpRequest request) {
            return handleStream(request);
        }

        protected abstract HttpResponse<String> handleString(HttpRequest req);

        protected HttpResponse<InputStream> handleStream(HttpRequest req) {
            throw new UnsupportedOperationException("No stream stub defined");
        }
    }

    private static <T> HttpResponse<T> mockResponse(URI uri, int status, T body, Map<String, List<String>> headers) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return status; }
            @Override public HttpRequest request() { return HttpRequest.newBuilder(uri).build(); }
            @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HttpHeaders.of(headers, (a, b) -> true); }
            @Override public T body() { return body; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
            @Override public URI uri() { return uri; }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
        };
    }

    private static HttpResponse<String> mockStringResponse(URI uri, int status, String body, Map<String, List<String>> headers) {
        return mockResponse(uri, status, body, headers);
    }

    private static HttpResponse<InputStream> mockStreamResponse(URI uri, int status, InputStream body, Map<String, List<String>> headers) {
        return mockResponse(uri, status, body, headers);
    }

    private String buildStatusPayload(String statusId, String statusVal) {
        return String.format("""
                {
                  "object": "whatsapp_business_account",
                  "entry": [{
                    "id": "WABA_001",
                    "changes": [{
                      "value": {
                        "messaging_product": "whatsapp",
                        "metadata": { "display_phone_number": "15550001", "phone_number_id": "PN_001" },
                        "statuses": [{
                          "id": "%s",
                          "status": "%s",
                          "timestamp": "1700000000",
                          "recipient_id": "919876543210"
                        }]
                      },
                      "field": "messages"
                    }]
                  }]
                }
                """, statusId, statusVal);
    }

    // =========================================================================
    // Mock Implementations for Isolated Unit/Security Audit Tests
    // =========================================================================

    private static class MockWhatsAppWebhookEventRepository implements WhatsAppWebhookEventRepository {
        private final Map<String, WhatsAppWebhookEventEntity> store = new HashMap<>();
        private boolean simulateUniqueConstraintViolation = false;

        public void setSimulateUniqueConstraintViolation(boolean simulate) {
            this.simulateUniqueConstraintViolation = simulate;
        }

        @Override
        public boolean existsByEventKey(String eventKey) {
            return store.containsKey(eventKey);
        }

        @Override
        public boolean existsByEventKeyAndStatusIn(String eventKey, Collection<String> statuses) {
            WhatsAppWebhookEventEntity entity = store.get(eventKey);
            return entity != null && statuses.stream().anyMatch(s -> s.equalsIgnoreCase(entity.getStatus()));
        }

        @Override
        public Optional<WhatsAppWebhookEventEntity> findByEventKey(String eventKey) {
            return Optional.ofNullable(store.get(eventKey));
        }

        @Override
        public <S extends WhatsAppWebhookEventEntity> S save(S entity) {
            if (simulateUniqueConstraintViolation) {
                throw new DataIntegrityViolationException("Duplicate key violation: " + entity.getEventKey());
            }
            if (entity.getId() == null) {
                if (store.containsKey(entity.getEventKey())) {
                    throw new DataIntegrityViolationException("Duplicate key violation: " + entity.getEventKey());
                }
                entity.setId(UUID.randomUUID());
            }
            store.put(entity.getEventKey(), entity);
            return entity;
        }

        @Override
        public int transitionStatusAtomically(String eventKey, String expectedStatus, String newStatus, java.time.LocalDateTime now) {
            WhatsAppWebhookEventEntity entity = store.get(eventKey);
            if (entity != null && expectedStatus.equalsIgnoreCase(entity.getStatus())) {
                entity.setStatus(newStatus);
                entity.setRetryCount((entity.getRetryCount() != null ? entity.getRetryCount() : 0) + 1);
                entity.setUpdatedAt(now);
                return 1;
            }
            return 0;
        }

        @Override
        public int recoverStaleProcessingAtomically(String eventKey, LocalDateTime staleCutoff, int maxRetries, LocalDateTime now) {
            WhatsAppWebhookEventEntity entity = store.get(eventKey);
            if (entity != null && "PROCESSING".equalsIgnoreCase(entity.getStatus())) {
                LocalDateTime last = entity.getUpdatedAt() != null ? entity.getUpdatedAt() : entity.getProcessedAt();
                int retries = entity.getRetryCount() != null ? entity.getRetryCount() : 0;
                if (last != null && last.isBefore(staleCutoff) && retries < maxRetries) {
                    entity.setStatus("PROCESSING");
                    entity.setRetryCount(retries + 1);
                    entity.setUpdatedAt(now);
                    return 1;
                }
            }
            return 0;
        }

        @Override
        public int markPermanentlyFailedAtomically(String eventKey, LocalDateTime now) {
            WhatsAppWebhookEventEntity entity = store.get(eventKey);
            if (entity != null && ("FAILED".equalsIgnoreCase(entity.getStatus()) || "PROCESSING".equalsIgnoreCase(entity.getStatus()))) {
                entity.setStatus("PERMANENTLY_FAILED");
                entity.setUpdatedAt(now);
                return 1;
            }
            return 0;
        }

        @Override
        public void deleteAll() {
            store.clear();
        }

        // Unused Spring Data JPA methods
        @Override public List<WhatsAppWebhookEventEntity> findAll() { return new ArrayList<>(store.values()); }
        @Override public List<WhatsAppWebhookEventEntity> findAllById(Iterable<UUID> uuids) { return List.of(); }
        @Override public <S extends WhatsAppWebhookEventEntity> List<S> saveAll(Iterable<S> entities) { return List.of(); }
        @Override public Optional<WhatsAppWebhookEventEntity> findById(UUID uuid) { return Optional.empty(); }
        @Override public boolean existsById(UUID uuid) { return false; }
        @Override public long count() { return store.size(); }
        @Override public void deleteById(UUID uuid) {}
        @Override public void delete(WhatsAppWebhookEventEntity entity) {}
        @Override public void deleteAllById(Iterable<? extends UUID> uuids) {}
        @Override public void deleteAll(Iterable<? extends WhatsAppWebhookEventEntity> entities) {}
        @Override public void flush() {}
        @Override public <S extends WhatsAppWebhookEventEntity> S saveAndFlush(S entity) { return save(entity); }
        @Override public <S extends WhatsAppWebhookEventEntity> List<S> saveAllAndFlush(Iterable<S> entities) { return List.of(); }
        @Override public void deleteAllInBatch(Iterable<WhatsAppWebhookEventEntity> entities) {}
        @Override public void deleteAllByIdInBatch(Iterable<UUID> uuids) {}
        @Override public void deleteAllInBatch() {}
        @Override public WhatsAppWebhookEventEntity getOne(UUID uuid) { return null; }
        @Override public WhatsAppWebhookEventEntity getById(UUID uuid) { return null; }
        @Override public WhatsAppWebhookEventEntity getReferenceById(UUID uuid) { return null; }
        @Override public <S extends WhatsAppWebhookEventEntity> Optional<S> findOne(org.springframework.data.domain.Example<S> example) { return Optional.empty(); }
        @Override public <S extends WhatsAppWebhookEventEntity> List<S> findAll(org.springframework.data.domain.Example<S> example) { return List.of(); }
        @Override public <S extends WhatsAppWebhookEventEntity> List<S> findAll(org.springframework.data.domain.Example<S> example, org.springframework.data.domain.Sort sort) { return List.of(); }
        @Override public <S extends WhatsAppWebhookEventEntity> org.springframework.data.domain.Page<S> findAll(org.springframework.data.domain.Example<S> example, org.springframework.data.domain.Pageable pageable) { return null; }
        @Override public <S extends WhatsAppWebhookEventEntity> long count(org.springframework.data.domain.Example<S> example) { return 0; }
        @Override public <S extends WhatsAppWebhookEventEntity> boolean exists(org.springframework.data.domain.Example<S> example) { return false; }
        @Override public <S extends WhatsAppWebhookEventEntity, R> R findBy(org.springframework.data.domain.Example<S> example, java.util.function.Function<org.springframework.data.repository.query.FluentQuery.FetchableFluentQuery<S>, R> queryFunction) { return null; }
        @Override public List<WhatsAppWebhookEventEntity> findAll(org.springframework.data.domain.Sort sort) { return List.of(); }
        @Override public org.springframework.data.domain.Page<WhatsAppWebhookEventEntity> findAll(org.springframework.data.domain.Pageable pageable) { return null; }
    }

    private static class MockDocumentStorageService implements DocumentStorageService {
        private final Set<String> existingFiles = new HashSet<>();
        private int storeCount = 0;

        public void addExistingFile(String key) {
            existingFiles.add(key);
        }

        public int getStoreCount() {
            return storeCount;
        }

        @Override
        public String storeFile(InputStream inputStream, long size, String mimeType, String storageKey) {
            storeCount++;
            existingFiles.add(storageKey);
            return storageKey;
        }

        @Override
        public InputStream retrieveFile(String storageKey) {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public void deleteFile(String storageKey) {
            existingFiles.remove(storageKey);
        }

        @Override
        public boolean fileExists(String storageKey) {
            return existingFiles.contains(storageKey);
        }

        @Override
        public long getFileSize(String storageKey) {
            return 1024L;
        }
    }
}
