package com.finflow.notification;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/notifications")
@PreAuthorize("hasAnyRole('customer','ops')")
public class NotificationController {

    private final NotificationService notifications;

    public NotificationController(NotificationService notifications) {
        this.notifications = notifications;
    }

    /** The caller's own notifications, newest first. Add ?unread=true to hide the ones already read. */
    @GetMapping
    @PreAuthorize("hasRole('customer')")
    public List<Notification> mine(@RequestParam(defaultValue = "false") boolean unread,
                                   @AuthenticationPrincipal Jwt jwt) {
        return notifications.forUser(jwt.getSubject(), unread);
    }

    @PostMapping("/{id}/read")
    @PreAuthorize("hasRole('customer')")
    public ResponseEntity<Void> markRead(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        boolean found = notifications.markRead(id, jwt.getSubject());
        return ResponseEntity.status(found ? HttpStatus.NO_CONTENT : HttpStatus.NOT_FOUND).build();
    }

    /** Alerts for the operations / fraud team: flagged transfers and reversals that failed. */
    @GetMapping("/alerts")
    @PreAuthorize("hasRole('ops')")
    public List<Notification> alerts() {
        return notifications.alerts();
    }
}
