package site.aymen.passload;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class DeviceBoot extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if ((Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) &&
            DeviceBook.shouldListen(context)) {
            try { context.startForegroundService(new Intent(context, ShareService.class).setAction(ShareService.DEVICES)); }
            catch (IllegalStateException | SecurityException ignored) {
                // If this phone restricts autostart, MainActivity starts the service on its next launch.
            }
        }
    }
}
