package site.aymen.passload;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class DeviceBook {
    private static final String DEVICES = "computers";
    private static final String BACKGROUND = "computerBackground";
    private static final int LIMIT = 8;
    static final int NAME_LENGTH = 80;

    static synchronized List<DeviceTransfer.Device> read(Context context) {
        ArrayList<DeviceTransfer.Device> devices = new ArrayList<>();
        try {
            JSONArray stored = new JSONArray(prefs(context).getString(DEVICES, "[]"));
            for (int i = 0; i < stored.length() && devices.size() < LIMIT; i++) {
                JSONObject entry = stored.optJSONObject(i);
                if (entry == null) continue;
                String key = entry.optString("key");
                String name = entry.optString("name");
                if (!name.isEmpty() && key.matches("[a-f0-9]{64}")) devices.add(new DeviceTransfer.Device(name, key));
            }
        } catch (JSONException ignored) { }
        return devices;
    }

    static synchronized void remember(Context context, DeviceTransfer.Device device) throws IOException, JSONException {
        List<DeviceTransfer.Device> devices = read(context);
        devices.removeIf(item -> item.secret().equals(device.secret()));
        if (devices.size() >= LIMIT) throw new IOException("Too many computers");
        devices.add(0, device);
        save(context, devices);
    }

    static synchronized void forget(Context context, DeviceTransfer.Device device) throws IOException, JSONException {
        List<DeviceTransfer.Device> devices = read(context);
        devices.removeIf(item -> item.secret().equals(device.secret()));
        save(context, devices);
    }

    static synchronized void rename(Context context, DeviceTransfer.Device device, String name) throws IOException, JSONException {
        List<DeviceTransfer.Device> devices = read(context);
        String clean = name.replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        if (clean.isEmpty()) return;
        for (int index = 0; index < devices.size(); index++) {
            DeviceTransfer.Device current = devices.get(index);
            if (!current.secret().equals(device.secret())) continue;
            if (!current.name().equals(clean)) {
                devices.set(index, new DeviceTransfer.Device(clean, current.secret()));
                save(context, devices);
            }
            return;
        }
    }

    static boolean background(Context context) { return prefs(context).getBoolean(BACKGROUND, true); }
    static void setBackground(Context context, boolean enabled) { prefs(context).edit().putBoolean(BACKGROUND, enabled).apply(); }
    static boolean shouldListen(Context context) { return background(context) && !read(context).isEmpty(); }

    static String id(DeviceTransfer.Device device) { return DeviceWire.hex(DeviceWire.key(DeviceWire.root(device.secret()), "local-id")); }

    private static void save(Context context, List<DeviceTransfer.Device> devices) throws IOException, JSONException {
        JSONArray values = new JSONArray();
        for (DeviceTransfer.Device item : devices) values.put(new JSONObject().put("name", item.name()).put("key", item.secret()));
        if (!prefs(context).edit().putString(DEVICES, values.toString()).commit()) throw new IOException("Could not save devices");
    }

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("devices", Context.MODE_PRIVATE); }
    private DeviceBook() {}
}
