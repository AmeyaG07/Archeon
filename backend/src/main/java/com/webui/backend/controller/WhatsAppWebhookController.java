package com.webui.backend.controller;

import com.webui.backend.service.WhatsAppWebhookService;
import com.webui.backend.service.WhatsAppWebhookService.HandshakeResult;
import com.webui.backend.service.WhatsAppWebhookService.ProcessResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/webhooks/whatsapp")
@lombok.AllArgsConstructor
@lombok.NoArgsConstructor
public class WhatsAppWebhookController {

    @Autowired
    private WhatsAppWebhookService whatsAppWebhookService;

    /**
     * Requirement A: Webhook Verification Handshake (GET).
     * Meta verifies ownership of the webhook endpoint by sending hub.mode, hub.verify_token, and hub.challenge.
     */
    @GetMapping(produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> verifyWebhook(
            @RequestParam(name = "hub.mode", required = false) String mode,
            @RequestParam(name = "hub.verify_token", required = false) String verifyToken,
            @RequestParam(name = "hub.challenge", required = false) String challenge) {

        HandshakeResult result = whatsAppWebhookService.verifyHandshake(mode, verifyToken, challenge);

        switch (result.getStatus()) {
            case SUCCESS:
                return ResponseEntity.ok()
                        .contentType(MediaType.TEXT_PLAIN)
                        .body(result.getChallenge());

            case MISSING_PARAMETERS:
            case INVALID_MODE:
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(result.getErrorMessage());

            case TOKEN_MISMATCH:
            default:
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(result.getErrorMessage());
        }
    }

    /**
     * Requirement B & C: Webhook Event Reception (POST).
     * Meta delivers event notifications (messages, delivery status updates) via POST with optional X-Hub-Signature-256.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> handleIncomingWebhook(
            @RequestHeader(name = "X-Hub-Signature-256", required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawPayload) {

        if (rawPayload == null || rawPayload.length == 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "Payload body cannot be null or empty"));
        }

        // Verify HMAC-SHA256 signature if app secret is configured
        if (!whatsAppWebhookService.verifySignature(signatureHeader, rawPayload)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Invalid webhook signature"));
        }

        try {
            ProcessResult result = whatsAppWebhookService.processIncomingWebhook(rawPayload);

            if (result.isLegacyReconciled()) {
                return ResponseEntity.ok(Map.of(
                        "status", "RECONCILED",
                        "details", result.getDetails()
                ));
            }

            return ResponseEntity.ok(Map.of(
                    "status", "EVENT_RECEIVED",
                    "messagesProcessed", result.getMessagesProcessed(),
                    "statusesProcessed", result.getStatusesProcessed(),
                    "duplicatesIgnored", result.getDuplicatesIgnored()
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            log.error("Internal error processing WhatsApp webhook payload: {}", e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Internal error processing webhook event"));
        }
    }
}
