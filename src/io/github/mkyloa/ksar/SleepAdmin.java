package io.github.mkyloa.ksar;

/**
 * Device admin with one policy, "lock the screen", so the sleep timer can put the TV to sleep (lockNow). It can't
 * wipe, see or change anything. Off until granted over adb (see README); remove it the same way before uninstalling.
 */
public class SleepAdmin extends android.app.admin.DeviceAdminReceiver {
}
