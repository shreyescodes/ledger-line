package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.Notification;

/** Notifications waiting to be sent. */
public interface NotificationStore {

    void add(Notification notification);
}
