package com.finflow.notification;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.finflow.events.FinflowMessage;
import com.finflow.events.TransferCompleted;
import com.finflow.events.TransferFailed;
import com.finflow.events.TransferFlagged;
import com.finflow.events.TransferReversalFailed;
import com.finflow.events.TransferReversed;
import com.finflow.events.TransferStuck;

@Service
public class NotificationService {

    private final NotificationRepository repo;
    private final NotificationSender sender;

    public NotificationService(NotificationRepository repo, NotificationSender sender) {
        this.repo = repo;
        this.sender = sender;
    }

    /**
     * Turns an event into a notification (FR-N1, FR-N2).
     *
     * @return true if a new notification was created; false if the event needs none or was
     *         already handled (Kafka may deliver an event twice)
     */
    @Transactional
    public boolean handle(FinflowMessage message) {
        if (message instanceof TransferCompleted e) {
            return create("USER", e.requestedBy(), "TRANSFER_COMPLETED", "INFO", "Transfer completed",
                    "Your transfer of " + money(e.amount(), e.currency()) + " was completed.", e.transferId());
        }
        if (message instanceof TransferFailed e) {
            return create("USER", e.requestedBy(), "TRANSFER_FAILED", "WARNING", "Transfer failed",
                    "Your transfer of " + money(e.amount(), e.currency()) + " could not be completed ("
                            + describe(e.reason()) + "). No money was taken.", e.transferId());
        }
        if (message instanceof TransferReversed e) {
            return create("USER", e.requestedBy(), "TRANSFER_REVERSED", "WARNING", "Transfer reversed",
                    "Your transfer of " + money(e.amount(), e.currency())
                            + " was reversed after a security review. The money has been returned to your account.",
                    e.transferId());
        }
        if (message instanceof TransferFlagged e) {
            return create("OPS", null, "TRANSFER_FLAGGED", "ALERT", "Transfer flagged as suspicious",
                    "Transfer " + e.transferId() + " of " + money(e.amount(), e.currency()) + " by user "
                            + e.requestedBy() + " was flagged (" + e.reason() + "). An automatic reversal has started.",
                    e.transferId());
        }
        if (message instanceof TransferReversalFailed e) {
            return create("OPS", null, "TRANSFER_REVERSAL_FAILED", "ALERT", "Reversal failed: manual action needed",
                    "Transfer " + e.transferId() + " of " + money(e.amount(), e.currency()) + " by user "
                            + e.requestedBy() + " was flagged but could not be reversed (" + e.reason() + ").",
                    e.transferId());
        }
        if (message instanceof TransferStuck e) {
            return create("OPS", null, "TRANSFER_STUCK", "ALERT", "Transfer stuck: manual follow-up may be needed",
                    "Transfer " + e.transferId() + " of " + money(e.amount(), e.currency()) + " by user "
                            + e.requestedBy() + " has not moved past " + e.stage() + " after " + e.attempts()
                            + " retries. It keeps being retried and will finish by itself once the problem is fixed.",
                    e.transferId());
        }
        return false;
    }

    private boolean create(String audience, String recipient, String type, String severity,
                           String title, String message, UUID transferId) {
        boolean created = repo.insert(UUID.randomUUID(), audience, recipient, type, severity, title, message, transferId);
        if (created) {
            sender.send(audience, recipient, title, message);
        }
        return created;
    }

    @Transactional(readOnly = true)
    public List<Notification> forUser(String userId, boolean unreadOnly) {
        return repo.findForUser(userId, unreadOnly);
    }

    @Transactional(readOnly = true)
    public List<Notification> alerts() {
        return repo.findAlerts();
    }

    @Transactional(readOnly = true)
    public List<Notification> forTransfer(UUID transferId) {
        return repo.findByTransfer(transferId);
    }

    /** False if there is no such notification for this user. */
    @Transactional
    public boolean markRead(UUID id, String userId) {
        return repo.markRead(id, userId);
    }

    private static String money(BigDecimal amount, String currency) {
        return amount.stripTrailingZeros().toPlainString() + " " + currency;
    }

    private static String describe(String reason) {
        if (reason == null) {
            return "unknown reason";
        }
        return switch (reason) {
            case "INSUFFICIENT_FUNDS" -> "insufficient funds";
            case "ACCOUNT_NOT_FOUND" -> "an account could not be found";
            case "CURRENCY_MISMATCH" -> "the currency does not match the account";
            default -> reason.toLowerCase(Locale.ROOT).replace('_', ' ');
        };
    }
}
