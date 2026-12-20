package com.finflow.notification;

/**
 * How a notification reaches a person. v1 only logs it: real delivery (email, SMS, push)
 * is outside the scope of this version. A real channel would implement this interface.
 */
public interface NotificationSender {

    /** recipient is null for ops alerts. */
    void send(String audience, String recipient, String title, String message);
}
