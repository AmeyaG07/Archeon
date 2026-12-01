package com.webui.backend.repository;

import com.webui.backend.model.WhatsAppWebhookEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface WhatsAppWebhookEventRepository extends JpaRepository<WhatsAppWebhookEventEntity, UUID> {
    boolean existsByEventKey(String eventKey);
    boolean existsByEventKeyAndStatusIn(String eventKey, Collection<String> statuses);
    Optional<WhatsAppWebhookEventEntity> findByEventKey(String eventKey);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE WhatsAppWebhookEventEntity e SET e.status = :newStatus, e.retryCount = e.retryCount + 1, e.updatedAt = :now WHERE e.eventKey = :eventKey AND e.status = :expectedStatus")
    int transitionStatusAtomically(
            @Param("eventKey") String eventKey,
            @Param("expectedStatus") String expectedStatus,
            @Param("newStatus") String newStatus,
            @Param("now") LocalDateTime now
    );

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE WhatsAppWebhookEventEntity e SET e.status = 'PROCESSING', e.retryCount = e.retryCount + 1, e.updatedAt = :now " +
           "WHERE e.eventKey = :eventKey AND e.status = 'PROCESSING' AND COALESCE(e.updatedAt, e.processedAt) < :staleCutoff AND e.retryCount < :maxRetries")
    int recoverStaleProcessingAtomically(
            @Param("eventKey") String eventKey,
            @Param("staleCutoff") LocalDateTime staleCutoff,
            @Param("maxRetries") int maxRetries,
            @Param("now") LocalDateTime now
    );

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE WhatsAppWebhookEventEntity e SET e.status = 'PERMANENTLY_FAILED', e.updatedAt = :now " +
           "WHERE e.eventKey = :eventKey AND e.status IN ('FAILED', 'PROCESSING')")
    int markPermanentlyFailedAtomically(
            @Param("eventKey") String eventKey,
            @Param("now") LocalDateTime now
    );
}
