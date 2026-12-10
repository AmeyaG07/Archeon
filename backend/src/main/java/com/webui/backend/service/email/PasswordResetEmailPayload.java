package com.webui.backend.service.email;

import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;

@Getter
@Builder
public class PasswordResetEmailPayload {
    private final String recipientEmail;
    private final String recipientName;
    private final String username;
    private final String resetUrl;
    private final LocalDateTime expiresAt;
}
