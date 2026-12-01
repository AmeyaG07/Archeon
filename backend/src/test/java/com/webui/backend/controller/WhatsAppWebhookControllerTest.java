package com.webui.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.webui.backend.service.WhatsAppWebhookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

public class WhatsAppWebhookControllerTest {

    private MockMvc mockMvc;
    private WhatsAppWebhookService whatsAppWebhookService;
    private ObjectMapper objectMapper;

    private static final String APP_SECRET = "test_app_secret_456";
    private static final String VERIFY_TOKEN = "test_verify_token_123";

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        whatsAppWebhookService = new WhatsAppWebhookService();
        whatsAppWebhookService.setConfiguredVerifyToken(VERIFY_TOKEN);
        whatsAppWebhookService.setConfiguredAppSecret(APP_SECRET);
        whatsAppWebhookService.setObjectMapper(objectMapper);
        whatsAppWebhookService.clearDeduplicationCache();

        WhatsAppWebhookController controller = new WhatsAppWebhookController(whatsAppWebhookService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private String calculateSignature(String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        SecretKeySpec secretKey = new SecretKeySpec(APP_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        mac.init(secretKey);
        byte[] hmacBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        return "sha256=" + HexFormat.of().formatHex(hmacBytes);
    }

    // =========================================================================
    // 1. Successful Webhook Verification (GET)
    // =========================================================================
    @Test
    @DisplayName("1. Successful Webhook Verification Handshake")
    void shouldVerifyWebhookSuccessfully() throws Exception {
        String challenge = "CHALLENGE_STRING_XYZ_12345";

        mockMvc.perform(get("/api/webhooks/whatsapp")
                        .param("hub.mode", "subscribe")
                        .param("hub.verify_token", VERIFY_TOKEN)
                        .param("hub.challenge", challenge))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string(challenge));
    }

    // =========================================================================
    // 2. Invalid Verification Token (GET)
    // =========================================================================
    @Test
    @DisplayName("2. Webhook Verification Rejected with Invalid Token")
    void shouldRejectWebhookWithInvalidVerifyToken() throws Exception {
        mockMvc.perform(get("/api/webhooks/whatsapp")
                        .param("hub.mode", "subscribe")
                        .param("hub.verify_token", "wrong_token_unauthorized")
                        .param("hub.challenge", "some_challenge"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("token mismatch")));
    }

    // =========================================================================
    // 3. Missing Verification Parameters (GET)
    // =========================================================================
    @Test
    @DisplayName("3. Webhook Verification Rejected When Parameters Are Missing or Mode Invalid")
    void shouldRejectWebhookWhenParametersMissing() throws Exception {
        // Missing challenge
        mockMvc.perform(get("/api/webhooks/whatsapp")
                        .param("hub.mode", "subscribe")
                        .param("hub.verify_token", VERIFY_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Missing required verification parameters")));

        // Missing verify token
        mockMvc.perform(get("/api/webhooks/whatsapp")
                        .param("hub.mode", "subscribe")
                        .param("hub.challenge", "some_challenge"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Missing required verification parameters")));

        // No parameters at all
        mockMvc.perform(get("/api/webhooks/whatsapp"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Missing required verification parameters")));

        // Invalid hub.mode
        mockMvc.perform(get("/api/webhooks/whatsapp")
                        .param("hub.mode", "unsubscribe")
                        .param("hub.verify_token", VERIFY_TOKEN)
                        .param("hub.challenge", "challenge_123"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Invalid hub.mode")));
    }

    // =========================================================================
    // 4. Valid Incoming Message Event (POST)
    // =========================================================================
    @Test
    @DisplayName("4. Process Valid Incoming WhatsApp Message Event")
    void shouldProcessValidIncomingMessageEvent() throws Exception {
        String payload = """
                {
                  "object": "whatsapp_business_account",
                  "entry": [
                    {
                      "id": "102938475619283",
                      "changes": [
                        {
                          "value": {
                            "messaging_product": "whatsapp",
                            "metadata": {
                              "display_phone_number": "+919876543210",
                              "phone_number_id": "104829384918234"
                            },
                            "contacts": [
                              {
                                "profile": { "name": "Client Representative" },
                                "wa_id": "919876543210"
                              }
                            ],
                            "messages": [
                              {
                                "from": "919876543210",
                                "id": "wamid.TEST_MSG_VALID_001",
                                "timestamp": "1700000000",
                                "type": "text",
                                "text": { "body": "Enquiry regarding Villa Lumiere project" }
                              }
                            ]
                          },
                          "field": "messages"
                        }
                      ]
                    }
                  ]
                }
                """;

        String signature = calculateSignature(payload);

        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EVENT_RECEIVED"))
                .andExpect(jsonPath("$.messagesProcessed").value(1))
                .andExpect(jsonPath("$.statusesProcessed").value(0))
                .andExpect(jsonPath("$.duplicatesIgnored").value(0));
    }

    // =========================================================================
    // 5. Message Status Event (POST)
    // =========================================================================
    @Test
    @DisplayName("5. Process WhatsApp Message Status Update Event")
    void shouldProcessMessageStatusEvent() throws Exception {
        String payload = """
                {
                  "object": "whatsapp_business_account",
                  "entry": [
                    {
                      "id": "102938475619283",
                      "changes": [
                        {
                          "value": {
                            "messaging_product": "whatsapp",
                            "metadata": {
                              "display_phone_number": "+919876543210",
                              "phone_number_id": "104829384918234"
                            },
                            "statuses": [
                              {
                                "id": "wamid.STATUS_MSG_001",
                                "status": "delivered",
                                "timestamp": "1700000010",
                                "recipient_id": "919876543210",
                                "pricing": {
                                  "billable": true,
                                  "pricing_model": "CBP",
                                  "category": "utility"
                                }
                              }
                            ]
                          },
                          "field": "messages"
                        }
                      ]
                    }
                  ]
                }
                """;

        String signature = calculateSignature(payload);

        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EVENT_RECEIVED"))
                .andExpect(jsonPath("$.messagesProcessed").value(0))
                .andExpect(jsonPath("$.statusesProcessed").value(1))
                .andExpect(jsonPath("$.duplicatesIgnored").value(0));
    }

    // =========================================================================
    // 6. Malformed Payload (POST)
    // =========================================================================
    @Test
    @DisplayName("6. Reject Malformed Webhook Payload")
    void shouldRejectMalformedPayload() throws Exception {
        String invalidJson = "{ this is definitely not valid json }";
        String signature = calculateSignature(invalidJson);

        // Invalid JSON syntax
        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature)
                        .content(invalidJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());

        // Empty body
        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", "sha256=123")
                        .content(new byte[0]))
                .andExpect(status().isBadRequest());

        // Unrecognized object / missing required Meta structure
        String unrecognizedStructure = "{\"random_field\": \"unknown_value\"}";
        String signature2 = calculateSignature(unrecognizedStructure);

        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature2)
                        .content(unrecognizedStructure))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Malformed or unsupported WhatsApp webhook payload")));
    }

    // =========================================================================
    // 7. Duplicate Event Handling (POST)
    // =========================================================================
    @Test
    @DisplayName("7. Idempotently Handle Duplicate Webhook Events")
    void shouldHandleDuplicateWebhookEventsGracefully() throws Exception {
        String payload = """
                {
                  "object": "whatsapp_business_account",
                  "entry": [
                    {
                      "id": "102938475619283",
                      "changes": [
                        {
                          "value": {
                            "messaging_product": "whatsapp",
                            "metadata": {
                              "display_phone_number": "+919876543210",
                              "phone_number_id": "104829384918234"
                            },
                            "messages": [
                              {
                                "from": "919876543210",
                                "id": "wamid.DUPLICATE_TEST_ID_999",
                                "timestamp": "1700000000",
                                "type": "text",
                                "text": { "body": "Duplicate test check" }
                              }
                            ]
                          },
                          "field": "messages"
                        }
                      ]
                    }
                  ]
                }
                """;

        String signature = calculateSignature(payload);

        // First delivery: processed successfully
        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messagesProcessed").value(1))
                .andExpect(jsonPath("$.duplicatesIgnored").value(0));

        // Second delivery (duplicate): detected, acknowledged with 200 OK without re-processing
        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messagesProcessed").value(0))
                .andExpect(jsonPath("$.duplicatesIgnored").value(1));
    }

    // =========================================================================
    // 8. Invalid Webhook Signature (POST)
    // =========================================================================
    @Test
    @DisplayName("8. Reject Webhook Event with Invalid Signature")
    void shouldRejectInvalidWebhookSignature() throws Exception {
        String payload = """
                {
                  "object": "whatsapp_business_account",
                  "entry": []
                }
                """;

        // Invalid signature header
        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", "sha256=0000000000000000000000000000000000000000000000000000000000000000")
                        .content(payload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Invalid webhook signature"));

        // Missing signature header when app secret is configured
        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("Invalid webhook signature"));

        // Valid signature passes
        String validSignature = calculateSignature(payload);
        mockMvc.perform(post("/api/webhooks/whatsapp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", validSignature)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EVENT_RECEIVED"));
    }
}
