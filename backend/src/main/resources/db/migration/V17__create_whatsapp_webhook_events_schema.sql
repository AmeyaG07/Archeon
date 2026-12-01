-- ArcheOn Design Studio — Migration V17
-- Database-backed idempotency for Meta WhatsApp Cloud API Webhook

CREATE TABLE IF NOT EXISTS whatsapp_webhook_events (
    id UUID PRIMARY KEY,
    event_key VARCHAR(255) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    event_id VARCHAR(255) NOT NULL,
    sender_or_recipient VARCHAR(128),
    status VARCHAR(32) NOT NULL DEFAULT 'COMPLETED',
    error_message TEXT,
    retry_count INTEGER NOT NULL DEFAULT 0,
    processed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_whatsapp_webhook_event_key UNIQUE (event_key)
);

CREATE INDEX IF NOT EXISTS idx_whatsapp_webhook_events_key ON whatsapp_webhook_events(event_key);
CREATE INDEX IF NOT EXISTS idx_whatsapp_webhook_events_processed_at ON whatsapp_webhook_events(processed_at);
