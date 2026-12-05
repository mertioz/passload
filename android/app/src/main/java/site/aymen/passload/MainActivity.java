package site.aymen.passload;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PersistableBundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import com.google.zxing.integration.android.IntentIntegrator;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String NIGHT_THEME = "nightTheme";
    private static final int PICK_FILES = 1, SAVE_FILE = 2, NOTIFY = 3, PICK_DEVICE_FILES = 4, NOTIFY_DEVICE = 5;
    private static final long[] DURATIONS = {900_000, 3_600_000, 86_400_000, 604_800_000};
    private enum Page { SEND, RECEIVE, LINKS, DEVICES }

    private record Palette(int style, int paper, int surface, int ink, int muted, int line,
                           int selected, int selection, int notice, int warning, int ripple, int primaryRipple) {
        static final Palette DAY = new Palette(R.style.PassloadTheme, 0xFFFAFAF9, 0xFFFFFFFF, 0xFF202120,
            0xFF5E615E, 0xFFDFE1DE, 0xFFE9EAE7, 0xFFDEE8F4, 0xFFE9EDE7, 0xFFFFEEE1, 0x16000000, 0x35FFFFFF);
        static final Palette NIGHT = new Palette(R.style.PassloadNightTheme, 0xFF181918, 0xFF212321, 0xFFEFEEEC,
            0xFFB5B8B2, 0xFF3B3D39, 0xFF30332F, 0xFF3D4B5D, 0xFF252D26, 0xFF3A2A21, 0x23FFFFFF, 0x26000000);
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final LinkedHashMap<Uri, Share.Source> draft = new LinkedHashMap<>();
    private Page page = Page.SEND;
    private CopyText copy;
    private LinearLayout root, navigation, tabs, content;
    private ScrollView scroll;
    private View rule;
    private TextView message;
    private Palette palette;
    private Context themed;
    private boolean messageWarning;
    private ShareService service;
    private boolean bound, sending, working;
    private boolean publicNetwork = true;
    private int duration = 1;
    private Share.Details detail = Share.Details.of("", "");
    private String receiveUrl = "";
    private Receiver.Address receivedAddress;
    private Receiver.Manifest received;
    private String destinationLink;
    private Receiver.FileItem destinationFile;
    private final ArrayList<Uri> deviceFiles = new ArrayList<>();
    private String deviceText = "", deviceCode = "", pairingId, pairingCode;
    private int computerIndex;
    private boolean pairing, pushing;

    private final ShareService.Listener changes = (created, error) -> {
        sending = service != null && service.creating();
        deviceState();
        if (error != null) notice(copy.text(error), true);
        if (created != null) {
            draft.clear();
            detail = Share.Details.of("", "");
            page = Page.LINKS;
            render();
            copyLink(created);
        } else if (page != Page.RECEIVE) render();
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((ShareService.LocalBinder) binder).service();
            service.subscribe(changes);
            sending = service.creating();
            deviceState();
            render();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            sending = false;
            render();
        }
    };

    @Override public void onCreate(Bundle saved) {
        palette = CopyText.settings(this).getBoolean(NIGHT_THEME, false) ? Palette.NIGHT : Palette.DAY;
        setTheme(palette.style);
        super.onCreate(saved);
        themed = new ContextThemeWrapper(this, palette.style);
        copy = new CopyText(this);
        if (saved != null) {
            page = Page.valueOf(saved.getString("page", Page.SEND.name()));
            publicNetwork = saved.getBoolean("public", true);
            duration = saved.getInt("duration", 1);
            detail = Share.Details.of(saved.getString("title"), saved.getString("description"));
            receiveUrl = saved.getString("receive", "");
            deviceText = saved.getString("deviceText", "");
            deviceCode = saved.getString("deviceCode", "");
            computerIndex = saved.getInt("computerIndex");
            ArrayList<Uri> files = saved.getParcelableArrayList("deviceFiles");
            if (files != null) deviceFiles.addAll(files);
            destinationLink = saved.getString("destinationLink");
            if (saved.containsKey("destinationId"))
                destinationFile = new Receiver.FileItem(saved.getInt("destinationId"), saved.getString("destinationName"),
                    saved.getLong("destinationSize"));
        }

        root = column();
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() |
                    WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        navigation = new LinearLayout(this);
        navigation.setGravity(Gravity.CENTER_VERTICAL);
        navigation.setPadding(dp(12), dp(6), dp(12), dp(6));
        var tabScroller = new HorizontalScrollView(this);
        tabScroller.setHorizontalScrollBarEnabled(false);
        tabs = row();
        tabScroller.addView(tabs, new HorizontalScrollView.LayoutParams(-2, -1));
        navigation.addView(tabScroller, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(navigation, new LinearLayout.LayoutParams(-1, dp(62)));
        rule = new View(this);
        root.addView(rule, new LinearLayout.LayoutParams(-1, dp(1)));
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = column();
        content.setPadding(dp(22), dp(22), dp(22), dp(26));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        message = label("", 14, palette.ink);
        message.setPadding(dp(18), dp(11), dp(18), dp(11));
        message.setOnClickListener(v -> message.setVisibility(View.GONE));
        message.setVisibility(View.GONE);
        root.addView(message);
        setContentView(root);
        applyWindowColors();
        if (saved == null) sharedToComputer(getIntent());
        render();
        if (saved != null) {
            ArrayList<Uri> previous = saved.getParcelableArrayList("draft");
            if (previous != null && !previous.isEmpty()) addFiles(previous);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, ShareService.class), connection, Context.BIND_AUTO_CREATE);
        if (DeviceBook.shouldListen(this)) syncDeviceBackground();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        sharedToComputer(intent);
        render();
    }

    @Override protected void onStop() {
        if (service != null) { service.unsubscribe(changes); service = null; }
        if (bound) { unbindService(connection); bound = false; }
        super.onStop();
    }

    @Override protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("page", page.name());
        out.putBoolean("public", publicNetwork);
        out.putInt("duration", duration);
        out.putString("title", detail.title());
        out.putString("description", detail.description());
        out.putString("receive", receiveUrl);
        out.putString("deviceText", deviceText);
        out.putString("deviceCode", deviceCode);
        out.putInt("computerIndex", computerIndex);
        out.putParcelableArrayList("deviceFiles", deviceFiles);
        out.putParcelableArrayList("draft", new ArrayList<>(draft.keySet()));
        out.putString("destinationLink", destinationLink);
        if (destinationFile != null) {
            out.putInt("destinationId", destinationFile.id());
            out.putString("destinationName", destinationFile.name());
            out.putLong("destinationSize", destinationFile.size());
        }
    }

    private void render() {
        if (isDestroyed()) return;
        tabs.removeAllViews();
        addTab(Page.SEND, "Send");
        addTab(Page.RECEIVE, "Receive");
        addTab(Page.LINKS, "Links");
        addTab(Page.DEVICES, "ComputerTab");
        if (navigation.getChildCount() > 1) navigation.removeViewAt(1);
        android.widget.ImageView settings = new android.widget.ImageView(this);
        settings.setImageResource(R.drawable.ic_settings);
        settings.setColorFilter(palette.ink);
        settings.setContentDescription(copy.text("Settings"));
        settings.setPadding(dp(11), dp(11), dp(11), dp(11));
        settings.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.ripple), null,
            shape(palette.surface, 0, 12)));
        settings.setFocusable(true);
        settings.setOnClickListener(v -> settings());
        var settingsLayout = new LinearLayout.LayoutParams(dp(48), dp(48));
        settingsLayout.leftMargin = dp(4);
        navigation.addView(settings, settingsLayout);

        content.removeAllViews();
        switch (page) {
            case SEND: renderSend(); break;
            case RECEIVE: renderReceive(); break;
            case LINKS: renderLinks(); break;
            case DEVICES: renderDevices(); break;
        }
    }

    private void addTab(Page target, String key) {
        int count = target == Page.LINKS && service != null ? service.activeShares().size() : 0;
        TextView tab = action(copy.text(key) + (count > 0 ? " " + count : ""), false, () -> {
            page = target;
            message.setVisibility(View.GONE);
            render();
            scroll.scrollTo(0, 0);
        });
        boolean selected = page == target;
        tab.setSelected(selected);
        tab.setSingleLine(true);
        tab.setTextColor(selected ? palette.ink : palette.muted);
        if (target == Page.DEVICES) tab.setContentDescription(copy.text("MyComputer"));
        tab.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.ripple),
            shape(selected ? palette.selected : palette.paper, 0, 10), null));
        tab.setPadding(dp(11), 0, dp(11), 0);
        tabs.addView(tab, new LinearLayout.LayoutParams(-2, dp(48)));
        if (selected) tab.post(() -> tab.requestRectangleOnScreen(new Rect(0, 0, tab.getWidth(), tab.getHeight())));
    }

    private void sharedToComputer(Intent intent) {
        if (intent == null || !(Intent.ACTION_SEND.equals(intent.getAction()) || Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()))) return;
        if (pushing) { notice(copy.text("DeviceSending"), false); return; }
        page = Page.DEVICES;
        deviceFiles.clear();
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        deviceText = text == null || text.length() > DeviceWire.MAX_TEXT ? "" : text.toString();
        if (text != null && text.length() > DeviceWire.MAX_TEXT) notice(copy.text("DeviceSelectionTooLarge"), true);
        readDeviceFiles(intent);
        try {
            if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                ArrayList<android.os.Parcelable> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) for (var item : list) if (item instanceof Uri uri) addDeviceFile(uri);
            } else if (intent.getParcelableExtra(Intent.EXTRA_STREAM) instanceof Uri uri) addDeviceFile(uri);
        } catch (android.os.BadParcelableException ignored) { }
    }

    private void readDeviceFiles(Intent intent) {
        ClipData items = intent.getClipData();
        if (items == null) addDeviceFile(intent.getData());
        else for (int i = 0; i < items.getItemCount(); i++) addDeviceFile(items.getItemAt(i).getUri());
    }

    private void addDeviceFile(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || deviceFiles.contains(uri)) return;
        if (deviceFiles.size() >= DeviceWire.MAX_FILES) { notice(copy.text("DeviceSelectionTooLarge"), true); return; }
        deviceFiles.add(uri);
    }

    private void renderDevices() {
        add(content, heading(copy.text("MyComputer")), 0);
        List<DeviceTransfer.Device> computers = DeviceBook.read(this);
        boolean busy = pairing || pushing;
        if (!computers.isEmpty()) {
            computerIndex = Math.min(computerIndex, computers.size() - 1);
            LinearLayout transfer = card();
            Spinner computersInput = choice(computers.stream().map(DeviceTransfer.Device::name).toArray(String[]::new), computerIndex,
                index -> computerIndex = index);
            computersInput.setEnabled(!busy);
            add(transfer, computersInput, 0);
            EditText input = field(copy.text("DeviceMessageHint"), deviceText);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setMinLines(2);
            input.setMaxLines(5);
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(DeviceWire.MAX_TEXT)});
            input.setEnabled(!busy);
            add(transfer, input, 8);
            if (!deviceFiles.isEmpty()) {
                TextView files = action(copy.count(deviceFiles.size()) + "  ×", false, () -> { deviceFiles.clear(); render(); });
                files.setEnabled(!busy);
                add(transfer, files, 5);
            }
            TextView pick = action(copy.text("AddFiles"), false, () -> {
                Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(picker, PICK_DEVICE_FILES); }
                catch (android.content.ActivityNotFoundException ex) { notice(copy.text("PickingFailed"), true); }
            });
            pick.setEnabled(!busy);
            add(transfer, pick, 5);
            TextView push = action(copy.text(pushing ? "DeviceSending" : "SendToComputer"), true, () -> pushDevice(computers.get(computerIndex)));
            push.setEnabled(!busy && (!deviceFiles.isEmpty() || !deviceText.trim().isEmpty()));
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                    deviceText = value.toString();
                    push.setEnabled(!busy && (!deviceFiles.isEmpty() || !deviceText.trim().isEmpty()));
                }
                @Override public void afterTextChanged(Editable value) {}
            });
            add(transfer, push, 8);
            add(content, transfer, 16);
            LinearLayout actions = row();
            TextView rename = action(copy.text("RenameDevice"), false, () -> renameComputer(computers.get(computerIndex)));
            rename.setEnabled(!busy);
            LinearLayout.LayoutParams renameLayout = new LinearLayout.LayoutParams(0, -2, 1);
            renameLayout.setMarginEnd(dp(8));
            actions.addView(rename, renameLayout);
            TextView remove = action(copy.text("ForgetDevice"), false, () -> forget(computers.get(computerIndex)));
            remove.setEnabled(!busy);
            actions.addView(remove, new LinearLayout.LayoutParams(0, -2, 1));
            add(content, actions, 5);
        }

        if (computers.size() < 8) {
            LinearLayout pair = card();
            add(pair, label(copy.text("PhonePairHint"), 14, palette.muted), 0);
            EditText code = field(copy.text("PairCode"), deviceCode);
            code.setSingleLine(true);
            code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            code.setEnabled(!busy);
            add(pair, code, 10);
            code.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence value, int start, int before, int count) { deviceCode = value.toString(); }
                @Override public void afterTextChanged(Editable value) {}
            });
            TextView join = action(copy.text(pairing ? "Pairing" : "PairDevice"), computers.isEmpty(), () -> pairDevice(deviceCode));
            join.setEnabled(!busy);
            add(pair, join, 7);
            TextView scan = action(copy.text("ScanPairQr"), false, () -> new IntentIntegrator(this)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE).setPrompt(copy.text("ScanPairQr"))
                .setBeepEnabled(false).setBarcodeImageEnabled(false).initiateScan());
            scan.setEnabled(!busy);
            add(pair, scan, 5);
            add(content, pair, 14);
        }
    }

    private void pairDevice(String entered) {
        if (pairing) return;
        String code;
        try { code = DeviceTransfer.normalizeCode(entered); }
        catch (IllegalArgumentException ex) { notice(copy.text("InvalidPairCode"), true); return; }
        if (!code.equals(pairingCode)) {
            pairingCode = code;
            pairingId = DeviceWire.hex(DeviceWire.random(16));
        }
        String id = pairingId;
        pairing = true;
        render();
        io.execute(() -> {
            boolean saved = false;
            try {
                DeviceTransfer.Device device = new DeviceTransfer().pair(code, Build.MODEL, id);
                DeviceBook.remember(getApplicationContext(), device);
                saved = true;
            } catch (Exception ignored) { }
            boolean success = saved;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                pairing = false;
                if (success) {
                    computerIndex = 0;
                    deviceCode = "";
                    pairingCode = pairingId = null;
                    syncDeviceBackground();
                    if (Build.VERSION.SDK_INT >= 33 && !CopyText.settings(this).getBoolean("notification_requested", false)) {
                        CopyText.settings(this).edit().putBoolean("notification_requested", true).apply();
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY_DEVICE);
                    }
                }
                render();
                notice(copy.text(success ? "DevicePaired" : "PairFailed"), !success);
            });
        });
    }

    private void pushDevice(DeviceTransfer.Device computer) {
        if (pushing) return;
        Intent request = new Intent(this, ShareService.class).setAction(ShareService.PUSH)
            .putExtra("device", DeviceBook.id(computer)).putExtra("text", deviceText);
        if (!deviceFiles.isEmpty()) {
            ClipData files = ClipData.newRawUri("Passload", deviceFiles.get(0));
            for (int i = 1; i < deviceFiles.size(); i++) files.addItem(new ClipData.Item(deviceFiles.get(i)));
            request.setClipData(files);
            request.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try {
            pushing = true;
            startForegroundService(request);
            render();
        } catch (RuntimeException ex) {
            pushing = false;
            render();
            notice(copy.text("DeviceSendFailed"), true);
        }
    }

    private void deviceState() {
        if (service == null) return;
        pushing = service.pushing();
        String result = service.takeDeviceResult();
        if (result != null) {
            if ("DeviceSent".equals(result)) { deviceFiles.clear(); deviceText = ""; }
            notice(copy.text(result), !"DeviceSent".equals(result));
        }
    }

    private void renameComputer(DeviceTransfer.Device computer) {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(5), dp(20), 0);
        EditText name = field(copy.text("DeviceName"), computer.name());
        name.setSingleLine(true);
        name.setSelectAllOnFocus(true);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(DeviceBook.NAME_LENGTH)});
        add(form, name, 5);
        AlertDialog dialog = new AlertDialog.Builder(themed).setTitle(copy.text("RenameDevice"))
            .setView(form).setNegativeButton(copy.text("Cancel"), null)
            .setPositiveButton(copy.text("Save"), (box, button) -> {
                try { DeviceBook.rename(this, computer, name.getText().toString()); render(); }
                catch (Exception ex) { notice(copy.text("Unavailable"), true); }
            }).show();
        var save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                save.setEnabled(!value.toString().trim().isEmpty());
            }
            @Override public void afterTextChanged(Editable value) {}
        });
    }

    private void forget(DeviceTransfer.Device computer) {
        new AlertDialog.Builder(themed).setTitle(copy.text("ForgetDevice")).setMessage(computer.name())
            .setNegativeButton(copy.text("Cancel"), null).setPositiveButton(copy.text("ForgetDevice"), (dialog, button) -> {
                try {
                    DeviceBook.forget(this, computer);
                    syncDeviceBackground();
                    render();
                } catch (Exception ex) { notice(copy.text("Unavailable"), true); }
            }).show();
    }

    private void syncDeviceBackground() {
        Intent keep = new Intent(this, ShareService.class).setAction(ShareService.DEVICES);
        try {
            if (DeviceBook.shouldListen(this)) startForegroundService(keep);
            else if (service != null) startService(keep);
        } catch (RuntimeException ignored) { }
    }

    private void renderSend() {
        add(content, heading(copy.text("ShareFiles")), 0);
        LinearLayout selection = card();
        if (draft.isEmpty()) {
            selection.setGravity(Gravity.CENTER_HORIZONTAL);
            selection.setPadding(dp(16), dp(26), dp(16), dp(22));
            var symbol = new android.widget.ImageView(this);
            symbol.setImageResource(R.drawable.ic_transfer);
            symbol.setColorFilter(palette.ink);
            selection.addView(symbol, new LinearLayout.LayoutParams(dp(27), dp(27)));
            var description = label(copy.text("PickAtLeastOne"), 16, palette.muted);
            description.setGravity(Gravity.CENTER);
            add(selection, description, 10);
            add(selection, action(copy.text("BrowseFiles"), false, this::browse), 9);
        } else {
            add(selection, label(copy.count(draft.size()), 16, palette.ink), 0);
            for (var entry : draft.entrySet()) {
                Share.Source file = entry.getValue();
                LinearLayout row = row();
                TextView name = label(file.name() + (file.size() >= 0 ? "\n" + copy.size(file.size()) : ""), 15, palette.ink);
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                TextView remove = action("×", false, () -> { draft.remove(entry.getKey()); render(); });
                remove.setContentDescription(copy.text("Remove") + " " + file.name());
                remove.setEnabled(!sending);
                row.addView(remove, new LinearLayout.LayoutParams(dp(44), dp(44)));
                add(selection, row, 4);
            }
            add(selection, action(copy.text("AddFiles"), false, this::browse), 8);
        }
        add(content, selection, 16);

        LinearLayout options = row();
        LinearLayout modes = column(), times = column();
        add(modes, label(copy.text("LinkType"), 13, palette.muted), 0);
        add(modes, choice(new String[]{copy.text("PublicNetwork"), copy.text("PrivateNetwork")}, publicNetwork ? 0 : 1,
            value -> publicNetwork = value == 0), 5);
        add(times, label(copy.text("Expiration"), 13, palette.muted), 0);
        add(times, choice(new String[]{copy.text("FifteenMinutes"), copy.text("OneHour"), copy.text("OneDay"), copy.text("SevenDays")},
            duration, value -> duration = value), 5);
        var display = getResources().getConfiguration();
        if (display.screenWidthDp / display.fontScale < 280) {
            options.setOrientation(LinearLayout.VERTICAL);
            add(options, modes, 0);
            add(options, times, 10);
        } else {
            options.addView(modes, new LinearLayout.LayoutParams(0, -2, 1));
            var timeLayout = new LinearLayout.LayoutParams(0, -2, .8f);
            timeLayout.leftMargin = dp(12);
            options.addView(times, timeLayout);
        }
        add(content, options, 17);
        add(content, action(detail.title().isEmpty() ? copy.text("ShareDetails") : detail.title(), false,
            () -> editDetails(null)), 10);
        TextView create = action(copy.text(sending ? "CreatingLink" : "CreateLink"), true, this::beginSharing);
        create.setEnabled(!sending && !draft.isEmpty());
        add(content, create, 11);
        TextView hint = label(copy.text("KeepPhoneOn"), 13, palette.muted);
        hint.setGravity(Gravity.CENTER);
        add(content, hint, 11);
    }

    private void browse() {
        if (sending) return;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(picker, PICK_FILES); }
        catch (android.content.ActivityNotFoundException ex) { notice(copy.text("PickingFailed"), true); }
    }

    private void addFiles(List<Uri> paths) {
        io.execute(() -> {
            List<Share.Source> selected = new ArrayList<>();
            for (Uri path : paths) {
                if (selected.size() >= Share.MAX_FILES + 1) break;
                try { selected.add(Share.Source.inspect(getContentResolver(), path)); }
                catch (RuntimeException ignored) {}
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                boolean limited = false;
                for (Share.Source item : selected) {
                    if (draft.containsKey(item.uri())) continue;
                    if (draft.size() == Share.MAX_FILES) { limited = true; break; }
                    draft.put(item.uri(), item);
                }
                if (limited) notice(copy.text("ShareCountLimit"), true);
                else if (selected.isEmpty()) notice(copy.text("PickingFailed"), true);
                if (page == Page.SEND) render();
            });
        });
    }

    private void beginSharing() {
        if (draft.isEmpty() || sending || service == null) return;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !CopyText.settings(this).getBoolean("notification_requested", false)) {
            CopyText.settings(this).edit().putBoolean("notification_requested", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY);
        } else sendDraft();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(code, permissions, result);
        if (code == NOTIFY && !draft.isEmpty() && !sending) sendDraft();
    }

    private void sendDraft() {
        ClipData sources = null;
        for (Uri uri : draft.keySet()) {
            if (sources == null) sources = ClipData.newRawUri("Passload", uri);
            else sources.addItem(new ClipData.Item(uri));
        }
        if (sources == null) return;
        Intent share = new Intent(this, ShareService.class).setAction(ShareService.CREATE)
            .putExtra("public", publicNetwork).putExtra("duration", DURATIONS[duration])
            .putExtra("title", detail.title()).putExtra("description", detail.description());
        share.setClipData(sources);
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            sending = true;
            startForegroundService(share);
            render();
        } catch (RuntimeException ex) {
            sending = false;
            render();
            notice(copy.text("CreateFailed"), true);
        }
    }

    private void renderLinks() {
        add(content, heading(copy.text("ActiveLinks")), 0);
        List<Share> active = service == null ? java.util.Collections.emptyList() : service.activeShares();
        if (active.isEmpty()) {
            LinearLayout empty = card();
            add(empty, label(copy.text(sending ? "CreatingLink" : "NoActiveLinks"), 16, palette.muted), 0);
            add(empty, action(copy.text("SelectFiles"), false, () -> { page = Page.SEND; render(); }), 12);
            add(content, empty, 16);
            return;
        }
        for (Share share : active) {
            LinearLayout card = card();
            add(card, label(share.name(), 19, palette.ink), 0);
            String summary = copy.count(share.files.size()) + " · " + copy.size(share.totalBytes);
            summary += " · " + copy.text(share.publicNetwork ? "PublicNetwork" : "PrivateNetwork");
            add(card, label(summary, 13, palette.muted), 5);
            add(card, label(copy.text("ExpiresAt", copy.time(share.expiresAt)), 13, palette.muted), 4);
            if (!share.details.description().isEmpty()) add(card, label(share.details.description(), 14, palette.ink), 7);
            TextView address = label(share.link(), 13, palette.muted);
            address.setSingleLine(true);
            address.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            address.setTextIsSelectable(true);
            address.setPadding(dp(9), dp(9), dp(9), dp(9));
            address.setBackground(shape(palette.paper, palette.line, 7));
            add(card, address, 10);
            LinearLayout actions = row();
            actions.addView(action(copy.text("CopyLink"), true, () -> copyLink(share)), new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams sendLayout = new LinearLayout.LayoutParams(0, -2, 1);
            sendLayout.leftMargin = dp(8);
            actions.addView(action(copy.text("ShareLink"), false, () -> shareLink(share)), sendLayout);
            add(card, actions, 9);
            add(card, action(copy.text("EditLink"), false, () -> editDetails(share)), 5);
            long count = share.downloads();
            add(card, action(copy.text(count == 1 ? "DownloadCountOne" : "DownloadCountMany", count), false,
                () -> showHistory(share)), 3);
            add(card, action(copy.text("StopSharing"), false, () -> { if (service != null) service.revoke(share); }), 3);
            if (share.publicNetwork) {
                String hint = copy.text(share.invite == null ? "DirectOnly" : "PublicLinkHint");
                add(card, label(hint, 13, palette.muted), 5);
            }
            add(content, card, 13);
        }
    }

    private void editDetails(Share share) {
        if (share == null && sending) return;
        Share.Details previous = share == null ? detail : share.details;
        LinearLayout form = column();
        form.setPadding(dp(20), dp(5), dp(20), 0);
        EditText name = field(copy.text("LinkName"), previous.title());
        name.setSingleLine(true);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        EditText description = field(copy.text("Description"), previous.description());
        description.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        description.setMinLines(3);
        description.setGravity(Gravity.TOP | Gravity.START);
        description.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1200)});
        add(form, name, 5);
        add(form, description, 10);
        new AlertDialog.Builder(themed).setTitle(copy.text(share == null ? "ShareDetails" : "EditLink"))
            .setView(form).setNegativeButton(copy.text("Cancel"), null)
            .setPositiveButton(copy.text("Save"), (dialog, button) -> {
                Share.Details next = Share.Details.of(name.getText().toString(), description.getText().toString());
                if (share == null) { detail = next; render(); }
                else if (service != null && share.active()) {
                    service.update(share, next);
                    notice(copy.text("LinkUpdated"), false);
                } else notice(copy.text("LinkExpired"), true);
            }).show();
    }

    private void copyLink(Share share) {
        if (!share.active()) { notice(copy.text("LinkExpired"), true); return; }
        ClipData clip = ClipData.newPlainText("Passload", share.link());
        PersistableBundle description = new PersistableBundle();
        description.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(description);
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        notice(copy.text("LinkCopied"), false);
    }

    private void shareLink(Share share) {
        if (!share.active()) { notice(copy.text("LinkExpired"), true); return; }
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, share.link());
        startActivity(Intent.createChooser(send, copy.text("ShareLink")));
    }

    private void showHistory(Share share) {
        StringBuilder text = new StringBuilder(copy.text("TransferHistoryHint"));
        for (Share.Download item : share.history()) {
            text.append("\n\n").append(item.name()).append('\n').append(copy.time(item.time())).append(" · ")
                .append(item.mode()).append("\n").append(item.address() == null ? copy.text("Unavailable") : item.address());
        }
        new AlertDialog.Builder(themed).setTitle(copy.text("Downloads")).setMessage(text)
            .setPositiveButton(android.R.string.ok, null).show();
    }

    private void renderReceive() {
        add(content, heading(copy.text("ReceiveFiles")), 0);
        EditText input = field(copy.text("SenderLink"), receiveUrl);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setEnabled(!working);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) { receiveUrl = value.toString(); }
            @Override public void afterTextChanged(Editable value) {}
        });
        add(content, input, 17);
        TextView open = action(copy.text(working ? "ConnectingToSender" : "OpenLink"), true, this::openReceived);
        open.setEnabled(!working);
        add(content, open, 11);

        if (receivedAddress != null && receivedAddress.browser() != null && received == null && !working) {
            add(content, label(copy.text("PublicReceive"), 14, palette.muted), 13);
            if (receivedAddress.direct() != null)
                add(content, action("HTTPS", false, () -> inspectDirect(receivedAddress.direct())), 8);
        }
        if (received == null) return;
        LinearLayout result = card();
        String title = received.title().isEmpty() ? copy.count(received.files().size()) : received.title();
        add(result, label(title, 19, palette.ink), 0);
        if (!received.description().isEmpty()) add(result, label(received.description(), 14, palette.muted), 6);
        for (Receiver.FileItem file : received.files()) {
            LinearLayout row = row();
            row.addView(label(file.name() + "\n" + copy.size(file.size()), 15, palette.ink), new LinearLayout.LayoutParams(0, -2, 1));
            TextView download = action(copy.text("Download"), false, () -> chooseDestination(file));
            download.setEnabled(!working);
            row.addView(download);
            add(result, row, 9);
        }
        if (received.files().size() > 1) {
            TextView zip = action(copy.text("DownloadZip"), false, () -> chooseDestination(null));
            zip.setEnabled(!working);
            add(result, zip, 10);
        }
        add(result, label(copy.text("ExpiresAt", copy.time(received.expires())), 13, palette.muted), 10);
        add(content, result, 15);
    }

    private void openReceived() {
        if (working) return;
        received = null;
        receivedAddress = null;
        try {
            receivedAddress = Receiver.Address.parse(receiveUrl);
            if (receivedAddress.browser() != null) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(receivedAddress.browser())));
                notice(copy.text("LinkOpenedInBrowser"), false);
                render();
            } else inspectDirect(receivedAddress.direct());
        } catch (IllegalArgumentException ex) {
            render();
            notice(copy.text("CompleteLinkRequired"), true);
        } catch (android.content.ActivityNotFoundException ex) {
            render();
            notice(copy.text("RecipientUnreachable"), true);
        }
    }

    private void inspectDirect(String link) {
        working = true;
        render();
        io.execute(() -> {
            Receiver.Manifest result = null;
            try { result = new Receiver(link).inspect(); } catch (Exception ignored) {}
            Receiver.Manifest manifest = result;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                working = false;
                received = manifest;
                if (page == Page.RECEIVE) render();
                if (manifest == null) notice(copy.text("RecipientUnreachable"), true);
            });
        });
    }

    private void chooseDestination(Receiver.FileItem file) {
        if (working || receivedAddress == null || receivedAddress.direct() == null) return;
        destinationLink = receivedAddress.direct();
        destinationFile = file;
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(file == null ? "application/zip" : TransferServer.BINARY)
            .putExtra(Intent.EXTRA_TITLE, file == null ? "Passload.zip" : file.name());
        try { startActivityForResult(picker, SAVE_FILE); }
        catch (android.content.ActivityNotFoundException ex) { notice(copy.text("DownloadFailed"), true); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        var scanned = IntentIntegrator.parseActivityResult(request, result, data);
        if (scanned != null) {
            if (scanned.getContents() != null) pairDevice(scanned.getContents());
            return;
        }
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_DEVICE_FILES) {
            readDeviceFiles(data);
            render();
            return;
        }
        if (request == PICK_FILES) {
            List<Uri> uris = new ArrayList<>();
            ClipData items = data.getClipData();
            if (items != null) {
                for (int i = 0; i < items.getItemCount(); i++) uris.add(items.getItemAt(i).getUri());
            } else if (data.getData() != null) uris.add(data.getData());
            if (!uris.isEmpty()) addFiles(uris);
        } else if (request == SAVE_FILE && destinationLink != null && data.getData() != null) {
            download(data.getData(), destinationLink, destinationFile);
        }
    }

    private void download(Uri destination, String link, Receiver.FileItem file) {
        if (!"content".equals(destination.getScheme())) return;
        working = true;
        render();
        notice(copy.text("Downloading"), false);
        io.execute(() -> {
            boolean succeeded;
            try {
                new Receiver(link).download(getContentResolver(), destination, file);
                succeeded = true;
            } catch (Exception ex) {
                succeeded = false;
                try { android.provider.DocumentsContract.deleteDocument(getContentResolver(), destination); }
                catch (Exception ignored) {}
            }
            boolean saved = succeeded;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                working = false;
                if (page == Page.RECEIVE) render();
                notice(copy.text(saved ? "DownloadSavedMobile" : "DownloadFailed"), !saved);
            });
        });
    }

    private void settings() {
        new AlertDialog.Builder(themed).setTitle(copy.text("Settings"))
            .setItems(new String[]{copy.text("Theme"), copy.text("Language"), copy.text("StartWithDevice"), copy.text("PrivacyPolicy"),
                copy.text("SoftwareLicenses")}, (dialog, choice) -> {
                if (choice == 0) themes();
                else if (choice == 1) languages();
                else if (choice == 2) new AlertDialog.Builder(themed).setTitle(copy.text("StartWithDevice"))
                    .setMultiChoiceItems(new String[]{copy.text("PairBackground")}, new boolean[]{DeviceBook.background(this)}, (box, item, on) -> {
                        DeviceBook.setBackground(this, on);
                        syncDeviceBackground();
                    }).setPositiveButton(android.R.string.ok, null).show();
                else if (choice == 3) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/mertioz/passload/blob/main/PRIVACY.md"))); }
                    catch (android.content.ActivityNotFoundException ex) { notice(copy.text("Unavailable"), true); }
                }
                else try {
                    String text = CopyText.asset(this, "NOTICE") + "\n\n" + CopyText.asset(this, "LICENSE")
                        + "\n\n" + CopyText.asset(this, "nanohttpd-LICENSE.txt")
                        + "\n\n" + CopyText.asset(this, "device-NOTICE.txt");
                    new AlertDialog.Builder(themed).setTitle(copy.text("SoftwareLicenses")).setMessage(text)
                        .setPositiveButton(android.R.string.ok, null).show();
                } catch (IOException ex) { notice(copy.text("Unavailable"), true); }
            }).show();
    }

    private void themes() {
        new AlertDialog.Builder(themed).setTitle(copy.text("Theme"))
            .setSingleChoiceItems(new String[]{copy.text("DayTheme"), copy.text("NightTheme")}, palette == Palette.NIGHT ? 1 : 0,
                (dialog, index) -> {
                    dialog.dismiss();
                    Palette selected = index == 1 ? Palette.NIGHT : Palette.DAY;
                    if (selected == palette) return;
                    CopyText.settings(this).edit().putBoolean(NIGHT_THEME, index == 1).apply();
                    palette = selected;
                    themed = new ContextThemeWrapper(this, palette.style);
                    applyWindowColors();
                    render();
                }).setNegativeButton(copy.text("Cancel"), null).show();
    }

    private void applyWindowColors() {
        root.setBackgroundColor(palette.paper);
        rule.setBackgroundColor(palette.line);
        message.setTextColor(palette.ink);
        message.setBackgroundColor(messageWarning ? palette.warning : palette.notice);
        var window = getWindow();
        window.setStatusBarColor(palette.paper);
        window.setNavigationBarColor(palette.paper);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(palette == Palette.DAY ? bars : 0, bars);
            }
        } else {
            View decor = window.getDecorView();
            int bars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~bars) | (palette == Palette.DAY ? bars : 0));
        }
    }

    private void languages() {
        String[] names = CopyText.LANGUAGE_NAMES.clone();
        names[0] = copy.text("SystemLanguage");
        String current = CopyText.settings(this).getString("language", "");
        int selected = java.util.Arrays.asList(CopyText.LANGUAGES).indexOf(current);
        new AlertDialog.Builder(themed).setTitle(copy.text("Language"))
            .setSingleChoiceItems(names, Math.max(0, selected), (dialog, index) -> {
                CopyText.settings(this).edit().putString("language", CopyText.LANGUAGES[index]).apply();
                copy = new CopyText(this);
                message.setVisibility(View.GONE);
                dialog.dismiss();
                render();
            }).setNegativeButton(copy.text("Cancel"), null).show();
    }

    private void notice(String value, boolean warning) {
        messageWarning = warning;
        message.setText(value);
        message.setBackgroundColor(warning ? palette.warning : palette.notice);
        message.setVisibility(View.VISIBLE);
    }

    private TextView heading(String text) {
        TextView view = label(text, 30, palette.ink);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private EditText field(String hint, String text) {
        EditText field = new EditText(themed);
        field.setTextSize(15);
        field.setTextColor(palette.ink);
        field.setHintTextColor(palette.muted);
        field.setHighlightColor(palette.selection);
        field.setPadding(dp(11), dp(11), dp(11), dp(11));
        field.setMinHeight(dp(48));
        field.setBackground(shape(palette.surface, palette.line, 9));
        field.setHint(hint);
        field.setText(text);
        return field;
    }

    private TextView action(String text, boolean primary, Runnable click) {
        TextView view = label(text, 14, primary ? palette.paper : palette.ink);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), dp(5), dp(12), dp(5));
        view.setMinimumHeight(dp(44));
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        int[] disabled = {-android.R.attr.state_enabled};
        view.setTextColor(new ColorStateList(new int[][]{disabled, {}},
            new int[]{palette.muted, primary ? palette.paper : palette.ink}));
        var background = new StateListDrawable();
        background.addState(disabled, shape(palette.selected, palette.line, 9));
        background.addState(new int[0], shape(primary ? palette.ink : palette.surface, primary ? 0 : palette.line, 9));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? palette.primaryRipple : palette.ripple), background, null));
        view.setFocusable(true);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private Spinner choice(String[] items, int selection, java.util.function.IntConsumer onChange) {
        Spinner spinner = new Spinner(themed, Spinner.MODE_DROPDOWN);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(themed, android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selection);
        spinner.setMinimumHeight(dp(48));
        spinner.setEnabled(!sending);
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                onChange.accept(position);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        return spinner;
    }

    private LinearLayout card() {
        LinearLayout card = column();
        card.setBackground(shape(palette.surface, palette.line, 13));
        card.setPadding(dp(14), dp(13), dp(14), dp(13));
        return card;
    }

    private GradientDrawable shape(int color, int stroke, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        if (stroke != 0) background.setStroke(dp(1), stroke);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private void add(LinearLayout parent, View child, int space) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(space);
        parent.addView(child, params);
    }

    private int dp(float pixels) { return Math.round(pixels * getResources().getDisplayMetrics().density); }
}
