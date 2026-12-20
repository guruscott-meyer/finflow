package com.finflow.notification;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class NotificationRepository {

    private static final String COLUMNS =
            "id, audience, recipient, type, severity, title, message, transfer_id, created_at, read_at";

    private static final RowMapper<Notification> MAPPER = (rs, n) -> {
        OffsetDateTime readAt = rs.getObject("read_at", OffsetDateTime.class);
        return new Notification(
                rs.getObject("id", UUID.class),
                rs.getString("audience"),
                rs.getString("recipient"),
                rs.getString("type"),
                rs.getString("severity"),
                rs.getString("title"),
                rs.getString("message"),
                rs.getObject("transfer_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                readAt == null ? null : readAt.toInstant());
    };

    private final JdbcClient jdbc;

    public NotificationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns false if this transfer already has a notification of this type (nothing is inserted). */
    public boolean insert(UUID id, String audience, String recipient, String type, String severity,
                          String title, String message, UUID transferId) {
        return jdbc.sql("""
                INSERT INTO notifications (id, audience, recipient, type, severity, title, message, transfer_id)
                VALUES (:id, :audience, :recipient, :type, :severity, :title, :message, :transferId)
                ON CONFLICT (transfer_id, type) DO NOTHING
                """)
                .param("id", id)
                .param("audience", audience)
                .param("recipient", recipient, Types.VARCHAR)
                .param("type", type)
                .param("severity", severity)
                .param("title", title)
                .param("message", message)
                .param("transferId", transferId)
                .update() == 1;
    }

    public List<Notification> findForUser(String recipient, boolean unreadOnly) {
        return jdbc.sql("SELECT " + COLUMNS + """
                 FROM notifications
                WHERE audience = 'USER' AND recipient = :recipient
                  AND (:unreadOnly = FALSE OR read_at IS NULL)
                ORDER BY created_at DESC, id DESC
                LIMIT 100
                """)
                .param("recipient", recipient)
                .param("unreadOnly", unreadOnly)
                .query(MAPPER).list();
    }

    public List<Notification> findAlerts() {
        return jdbc.sql("SELECT " + COLUMNS + """
                 FROM notifications
                WHERE audience = 'OPS'
                ORDER BY created_at DESC, id DESC
                LIMIT 100
                """)
                .query(MAPPER).list();
    }

    public List<Notification> findByTransfer(UUID transferId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM notifications WHERE transfer_id = :transferId ORDER BY created_at, id")
                .param("transferId", transferId)
                .query(MAPPER).list();
    }

    /** Only the recipient can mark their own notification read. Marking twice is harmless. */
    public boolean markRead(UUID id, String recipient) {
        return jdbc.sql("""
                UPDATE notifications SET read_at = COALESCE(read_at, now())
                WHERE id = :id AND audience = 'USER' AND recipient = :recipient
                """)
                .param("id", id)
                .param("recipient", recipient)
                .update() == 1;
    }
}
