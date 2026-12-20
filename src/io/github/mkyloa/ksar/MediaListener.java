package io.github.mkyloa.ksar;

import android.service.notification.NotificationListenerService;

/**
 * Empty on purpose. Android only hands out the list of playing media sessions to an app with an enabled
 * notification listener, so this exists for the "now playing" row; it ignores every notification.
 * Enable: adb shell cmd notification allow_listener io.github.mkyloa.ksar/.MediaListener
 */
public class MediaListener extends NotificationListenerService {
}
