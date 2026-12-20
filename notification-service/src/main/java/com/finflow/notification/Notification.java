package com.finflow.notification;

import java.time.Instant;
import java.util.UUID;

/**
 * audience is USER (recipient = the customer's user id) or OPS (recipient is null).
 * readAt is null until the customer marks it read.
 */
public record Notification(UUID id, String audience, String recipient, String type, String severity,
                           String title, String message, UUID transferId, Instant createdAt, Instant readAt) {
}
