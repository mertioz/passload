package site.aymen.passload;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class ShareService extends Service {
    static final String CREATE = "site.aymen.passload.CREATE";
    static final String STOP = "site.aymen.passload.STOP";
    static final String DEVICES = "site.aymen.passload.DEVICES";
    static final String PUSH = "site.aymen.passload.PUSH";
    private static final long MAX_LIFETIME = 7L * 24 * 60 * 60 * 1000;
    private static final int NOTIFICATION = 74;
    private static final String CHANNEL = "active_shares";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService preparation = Executors.newSingleThreadExecutor();
    private final ExecutorService deviceWorker = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor zipWorkers = new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS,
        new SynchronousQueue<>());
    private final ConcurrentHashMap<String, Share> shares = new ConcurrentHashMap<>();
    private final Set<Listener> listeners = new HashSet<>();
    private final IBinder binding = new LocalBinder();
    private final Runnable timer = this::collect;
    private final Object serverLock = new Object();
    private TlsIdentity tls;
    private TransferServer server;
    private HostEngine engine;
    private PowerManager.WakeLock awake;
    private int generation;
    private volatile int pending;
    private volatile boolean destroyed;
    private boolean foreground;
    private boolean pushing;
    private String deviceResult;

    interface Listener {
        void changed(Share created, String error);
    }

    final class LocalBinder extends Binder {
        ShareService service() { return ShareService.this; }
    }

    @Override public IBinder onBind(Intent intent) { return binding; }

    @Override public void onCreate() {
        super.onCreate();
        CopyText copy = new CopyText(this);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, copy.text("ActiveLinks"),
            NotificationManager.IMPORTANCE_LOW));
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Passload:sharing");
        awake.setReferenceCounted(false);
        File folder = new File(getCacheDir(), "share-documents");
        preparation.execute(() -> {
            File[] stale = folder.listFiles(file -> file.isFile() && file.getName().startsWith("file-") &&
                file.getName().endsWith(".cache"));
            if (stale != null) for (File file : stale) file.delete();
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || DEVICES.equals(intent.getAction())) {
            if (DeviceBook.shouldListen(this)) foreground();
            idle();
            return restartMode();
        }
        if (STOP.equals(intent.getAction())) {
            stopAll();
            return restartMode();
        }
        if (PUSH.equals(intent.getAction())) {
            foreground();
            push(intent);
            return restartMode();
        }
        if (!CREATE.equals(intent.getAction())) return restartMode();
        foreground();

        ClipData chosen = intent.getClipData();
        long duration = intent.getLongExtra("duration", 0);
        if (chosen == null || chosen.getItemCount() == 0 || chosen.getItemCount() > Share.MAX_FILES ||
            duration <= 0 || duration > MAX_LIFETIME) {
            report(null, "CreateFailed");
            idle();
            return restartMode();
        }
        List<Uri> uris = new ArrayList<>();
        for (int i = 0; i < chosen.getItemCount(); i++) uris.add(chosen.getItemAt(i).getUri());
        Share.Details detail = Share.Details.of(intent.getStringExtra("title"), intent.getStringExtra("description"));
        boolean publicNetwork = intent.getBooleanExtra("public", true);
        int requestGeneration = generation;
        pending++;
        updateForeground();
        report(null, null);
        schedule();
        preparation.execute(() -> prepare(uris, publicNetwork, duration, detail, requestGeneration));
        return restartMode();
    }

    private int restartMode() { return DeviceBook.shouldListen(this) ? START_STICKY : START_NOT_STICKY; }

    private void foreground() {
        if (foreground) return;
        startForeground(NOTIFICATION, notification());
        foreground = true;
    }

    private void push(Intent intent) {
        if (pushing) return;
        String id = intent.getStringExtra("device");
        ClipData selection = intent.getClipData();
        String text = intent.getStringExtra("text");
        DeviceTransfer.Device device = DeviceBook.read(this).stream()
            .filter(candidate -> DeviceBook.id(candidate).equals(id)).findFirst().orElse(null);
        if (device == null || text == null || text.length() > DeviceWire.MAX_TEXT ||
            selection != null && selection.getItemCount() > DeviceWire.MAX_FILES) {
            deviceResult = "DeviceSendFailed";
            report(null, null);
            idle();
            return;
        }
        pushing = true;
        deviceResult = null;
        updateForeground();
        report(null, null);
        deviceWorker.execute(() -> {
            String result = "DeviceSent";
            try {
                List<DeviceTransfer.Document> files = new ArrayList<>();
                if (selection != null) for (int i = 0; i < selection.getItemCount(); i++) {
                    Uri uri = selection.getItemAt(i).getUri();
                    if (uri == null || !"content".equals(uri.getScheme())) throw new IOException("Invalid file URI");
                    files.add(new DeviceTransfer.Document(displayName(uri), () -> getContentResolver().openInputStream(uri)));
                }
                new DeviceTransfer().push(device, new DeviceTransfer.Payload(text, files));
            } catch (Exception ex) { result = "DeviceSendFailed"; }
            String status = result;
            main.post(() -> {
                if (destroyed) return;
                pushing = false;
                deviceResult = status;
                report(null, null);
                idle();
            });
        });
    }

    private String displayName(Uri uri) {
        try (Cursor metadata = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (metadata != null && metadata.moveToFirst()) {
                String name = metadata.getString(0);
                if (name != null && !name.isEmpty()) return name.substring(0, Math.min(256, name.length()));
            }
        } catch (RuntimeException ignored) { }
        return "Passload";
    }

    boolean pushing() { return pushing; }
    String takeDeviceResult() {
        String result = deviceResult;
        deviceResult = null;
        return result;
    }

    private void prepare(List<Uri> uris, boolean publicNetwork, long duration, Share.Details detail, int requestGeneration) {
        List<Share.Source> files = new ArrayList<>();
        Share created = null;
        String error = null;
        try {
            NetworkAddress.Route route = NetworkAddress.read(this, publicNetwork);
            if (route == null) throw new SharingException(publicNetwork ? "NoNetwork" : "WifiRequired");
            for (Uri uri : uris) {
                try { files.add(Share.Source.prepare(this, uri)); }
                catch (IOException | RuntimeException ex) { throw new SharingException("PickingFailed"); }
            }

            Share.Invite invite = publicNetwork ? Share.Invite.create() : null;
            synchronized (serverLock) {
                if (destroyed) throw new IOException("Sharing stopped");
                if (server == null) {
                    if (tls == null) tls = TlsIdentity.create();
                    TransferServer next = new TransferServer(this, shares, tls, zipWorkers);
                    try {
                        next.start(12_000, true);
                        server = next;
                    } catch (IOException | RuntimeException ex) {
                        next.stop();
                        throw ex;
                    }
                }
                created = new Share(files, publicNetwork, duration, route.origin(server.getListeningPort()),
                    tls.fingerprint, route.localPrefixes(), detail, invite);
            }
        } catch (SharingException ex) {
            error = ex.getMessage();
        } catch (Exception ex) {
            error = "CreateFailed";
        } finally {
            if (created == null) for (Share.Source file : files) file.deleteTemporary();
        }
        Share share = created;
        String failure = error;
        if (destroyed) {
            if (share != null) share.close();
            return;
        }
        main.post(() -> {
            pending--;
            if (destroyed || requestGeneration != generation) {
                if (share != null) share.close();
            } else if (share == null) {
                report(null, failure);
            } else {
                shares.put(share.token, share);
                if (share.invite != null) {
                    if (engine == null) openEngine();
                    if (engine != null) engine.start(share);
                    else share.invite = null;
                }
                report(share, null);
            }
            idle();
        });
    }

    private void openEngine() {
        try {
            engine = new HostEngine(this, shares, zipWorkers, new HostEngine.Listener() {
                @Override public void updated() { report(null, null); }
                @Override public void boot() {
                    if (engine != null) for (Share share : shares.values()) engine.start(share);
                }
                @Override public void lost() {
                    engine = null;
                    for (Share share : shares.values()) share.online = false;
                    if (shares.values().stream().anyMatch(share -> share.active() && share.invite != null)) {
                        main.postDelayed(() -> { if (!destroyed && engine == null && !shares.isEmpty()) openEngine(); }, 2_500);
                    }
                    report(null, null);
                }
            });
        } catch (RuntimeException | LinkageError ignored) { engine = null; }
    }

    void subscribe(Listener listener) { listeners.add(listener); }
    void unsubscribe(Listener listener) { listeners.remove(listener); }
    boolean creating() { return pending > 0; }
    List<Share> activeShares() {
        List<Share> active = new ArrayList<>();
        for (Share share : shares.values()) if (share.active()) active.add(share);
        active.sort(Comparator.comparingLong(share -> share.expiresAt));
        return active;
    }

    void update(Share share, Share.Details details) {
        if (!share.active()) return;
        share.details = details;
        report(null, null);
    }

    void revoke(Share share) {
        remove(share);
        report(null, null);
        idle();
    }

    private void remove(Share share) {
        if (shares.remove(share.token, share)) {
            if (engine != null) engine.stop(share);
            share.close();
        }
    }

    private void stopAll() {
        generation++;
        for (Share share : shares.values()) remove(share);
        report(null, null);
        idle();
    }

    private void collect() {
        boolean expired = false;
        for (Share share : shares.values()) {
            if (!share.active()) {
                remove(share);
                expired = true;
            }
        }
        if (expired) report(null, null);
        idle();
    }

    private void schedule() {
        main.removeCallbacks(timer);
        long now = android.os.SystemClock.elapsedRealtime();
        long wait = 30_000;
        for (Share share : shares.values()) wait = Math.min(wait, Math.max(100, share.expiresElapsed - now));
        main.postDelayed(timer, wait);
    }

    private void idle() {
        if (destroyed) return;
        if (!shares.isEmpty() || pending > 0) {
            updateForeground();
            schedule();
            return;
        }
        main.removeCallbacks(timer);
        if (!pushing && awake.isHeld()) awake.release();
        if (engine != null) { engine.close(); engine = null; }
        closeServerWhenIdle();
        if (pushing || DeviceBook.shouldListen(this)) {
            foreground();
            updateForeground();
            return;
        }
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
        }
        stopSelf();
    }

    private void closeServerWhenIdle() {
        preparation.execute(() -> {
            synchronized (serverLock) {
                if ((destroyed || shares.isEmpty() && pending == 0) && server != null) {
                    server.stop();
                    server = null;
                }
            }
        });
    }

    private void updateForeground() {
        if ((!shares.isEmpty() || pending > 0 || pushing) && !awake.isHeld()) awake.acquire(MAX_LIFETIME + 60_000);
        if (foreground) getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
    }

    private Notification notification() {
        CopyText copy = new CopyText(this);
        int count = shares.size();
        String body = count > 0 ? copy.text(count == 1 ? "TrayLinksOne" : "TrayLinksMany", count) :
            copy.text(pending > 0 ? "CreatingLink" : pushing ? "DeviceSending" : "PairBackground");
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, ShareService.class).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_transfer)
            .setContentTitle("Passload").setContentText(body).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true);
        if (count > 0 || pending > 0) builder.addAction(new Notification.Action.Builder(null, copy.text("StopAll"), stop).build());
        return builder.build();
    }

    private void report(Share created, String error) {
        for (Listener listener : new ArrayList<>(listeners)) listener.changed(created, error);
    }

    @Override public void onDestroy() {
        destroyed = true;
        main.removeCallbacksAndMessages(null);
        for (Share share : shares.values()) remove(share);
        if (engine != null) { engine.close(); engine = null; }
        if (awake != null && awake.isHeld()) awake.release();
        closeServerWhenIdle();
        preparation.shutdown();
        deviceWorker.shutdownNow();
        zipWorkers.shutdownNow();
        listeners.clear();
        super.onDestroy();
    }

    private static final class SharingException extends Exception {
        SharingException(String label) { super(label); }
    }
}
