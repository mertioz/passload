package site.aymen.passload;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;
import okio.Okio;

final class DeviceTransfer {
    record Device(String name, String secret) {}
    interface Source { InputStream open() throws IOException; }
    record Document(String name, Source source) {}
    record Payload(String text, List<Document> files) {}
    private interface Body { void write(DataOutputStream output) throws IOException; }

    private static final MediaType BINARY = MediaType.get("application/octet-stream");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build();
    private final String relay;

    DeviceTransfer() { this("https://ppng.io/passload-devices-v1/"); }
    DeviceTransfer(String relay) { this.relay = relay; }

    static String normalizeCode(String input) {
        String code = input.trim().toUpperCase(Locale.ROOT);
        if (code.startsWith("PASSLOAD-PAIR:")) code = code.substring(14);
        code = code.replaceAll("[\\s-]", "").replace('O', '0').replace('I', '1').replace('L', '1');
        if (!code.matches("[0-9A-HJKMNP-TV-Z]{16}")) throw new IllegalArgumentException("Invalid pairing code");
        return code;
    }

    Device pair(String input, String phone, String requestId) throws IOException, JSONException {
        byte[] root = DeviceWire.utf8(normalizeCode(input));
        try (Session session = connect(root, requestId, true, phone)) {
            if (!"paired".equals(session.reply.optString("kind"))) throw new IOException("Expired code");
            String secret = session.reply.getString("secret");
            DeviceWire.root(secret);
            return new Device(session.reply.getString("name"), secret);
        }
    }

    void push(Device device, Payload payload) throws IOException, JSONException {
        if (payload.files.size() > DeviceWire.MAX_FILES || payload.text.length() > DeviceWire.MAX_TEXT ||
            (payload.files.isEmpty() && payload.text.trim().isEmpty())) throw new IllegalArgumentException("Invalid payload");
        String id = DeviceWire.hex(DeviceWire.random(16));
        byte[] root = DeviceWire.root(device.secret);
        JSONArray files = new JSONArray();
        for (Document file : payload.files) files.put(file.name);
        byte[] manifest = json(new JSONObject().put("text", payload.text).put("files", files));
        if (manifest.length > DeviceWire.FRAME) throw new IOException("Manifest too large");

        try (Session session = connect(root, id, false, "")) {
            String nonce = session.reply.optString("challenge");
            if (!"ready".equals(session.reply.optString("kind")) || !nonce.matches("[a-f0-9]{32}"))
                throw new IOException("Invalid session");
            String suffix = id + "/" + nonce;
            byte[] data = DeviceWire.key(root, "data/" + suffix);
            String receipt = "receipt/" + suffix;
            JSONObject delivered;
            if (session.socket != null) {
                writePayload(session.output, data, manifest, payload.files);
                delivered = object(DeviceWire.read(session.input, DeviceWire.key(root, receipt), 0, DeviceWire.CONTROL));
            } else {
                // Once the body has begun, automatic retries could create a second copy on the desktop.
                post(root, "data/" + suffix, -1, output -> writePayload(output, data, manifest, payload.files));
                delivered = relayReply(root, receipt);
            }
            if (!delivered.optBoolean("ok")) throw new IOException("Computer rejected the transfer");
        }
    }

    private Session connect(byte[] root, String id, boolean pairing, String name) throws IOException, JSONException {
        byte[] hello = json(new JSONObject().put("id", id).put("kind", pairing ? "pair" : "send").put("name", name));
        String route = "reply/" + id;
        byte[] key = DeviceWire.key(root, "hello");
        InetAddress local = discover(root);
        Exception localFailure = null;
        if (local != null) {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(local, DeviceWire.PORT), 1_500);
                socket.setSoTimeout(6_000);
                socket.setTcpNoDelay(true);
                BufferedSink sink = Okio.buffer(Okio.sink(socket));
                sink.timeout().timeout(45, TimeUnit.SECONDS);
                DataOutputStream output = new DataOutputStream(sink.outputStream());
                DataInputStream input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                output.write(DeviceWire.key(root, "lan"));
                DeviceWire.send(output, key, 0, hello, hello.length);
                output.flush();
                JSONObject reply = object(DeviceWire.read(input, DeviceWire.key(root, route), 0, DeviceWire.CONTROL));
                socket.setSoTimeout(45_000);
                return new Session(socket, input, output, reply);
            } catch (IOException | JSONException ex) {
                localFailure = ex;
                try { socket.close(); } catch (IOException ignored) { }
            }
        }

        try {
            post(root, "hello", hello.length + 32, output -> DeviceWire.send(output, key, 0, hello, hello.length));
            return new Session(null, null, null, relayReply(root, route));
        } catch (IOException | JSONException ex) {
            if (localFailure != null) ex.addSuppressed(localFailure);
            throw ex;
        }
    }

    private static InetAddress discover(byte[] root) {
        byte[] nonce = DeviceWire.random(16);
        byte[] probe = Arrays.copyOf(DeviceWire.key(root, "lan"), 48);
        System.arraycopy(nonce, 0, probe, 32, nonce.length);
        byte[] expected = DeviceWire.key(root, "discover/" + DeviceWire.hex(nonce));
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(450);
            Set<InetAddress> destinations = new LinkedHashSet<>();
            Enumeration<NetworkInterface> adapters = NetworkInterface.getNetworkInterfaces();
            if (adapters != null) while (adapters.hasMoreElements()) {
                NetworkInterface adapter = adapters.nextElement();
                if (!adapter.isUp() || adapter.isLoopback()) continue;
                adapter.getInterfaceAddresses().forEach(address -> {
                    if (address.getBroadcast() instanceof Inet4Address) destinations.add(address.getBroadcast());
                });
            }
            destinations.add(InetAddress.getByName("255.255.255.255"));
            for (int attempt = 0; attempt < 2; attempt++) {
                for (InetAddress destination : destinations) {
                    try { socket.send(new DatagramPacket(probe, probe.length, destination, DeviceWire.PORT)); }
                    catch (IOException ignored) { }
                }
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(450);
                while (System.nanoTime() < until) {
                    DatagramPacket answer = new DatagramPacket(new byte[64], 64);
                    try { socket.receive(answer); }
                    catch (SocketTimeoutException ex) { break; }
                    if (answer.getLength() == expected.length && answer.getPort() == DeviceWire.PORT &&
                        MessageDigest.isEqual(Arrays.copyOf(answer.getData(), answer.getLength()), expected)) return answer.getAddress();
                }
            }
        } catch (IOException | RuntimeException ignored) { }
        return null;
    }

    private static void writePayload(DataOutputStream output, byte[] key, byte[] manifest, List<Document> files) throws IOException {
        DeviceWire.send(output, key, 0, manifest, manifest.length);
        output.flush();
        byte[] buffer = new byte[DeviceWire.FRAME];
        int index = 1;
        for (Document file : files) {
            try (InputStream input = file.source.open()) {
                if (input == null) throw new IOException("File unavailable");
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (count == 0) continue;
                    if (index == Integer.MAX_VALUE) throw new IOException("File too large");
                    DeviceWire.send(output, key, index++, buffer, count);
                }
            }
            DeviceWire.send(output, key, index++, buffer, 0);
            output.flush();
        }
    }

    private void post(byte[] root, String purpose, long length, Body body) throws IOException {
        RequestBody stream = new RequestBody() {
            @Override public MediaType contentType() { return BINARY; }
            @Override public long contentLength() { return length; }
            @Override public boolean isOneShot() { return true; }
            @Override public void writeTo(BufferedSink sink) throws IOException {
                DataOutputStream output = new DataOutputStream(sink.outputStream());
                body.write(output);
                output.flush();
            }
        };
        Request request = new Request.Builder().url(path(root, purpose)).post(stream).build();
        try (Response response = HTTP.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("Relay unavailable");
            try (InputStream input = response.body().byteStream()) {
                ByteArrayOutputStream log = new ByteArrayOutputStream();
                byte[] buffer = new byte[1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (log.size() + count > 4096) throw new IOException("Invalid relay reply");
                    log.write(buffer, 0, count);
                }
                if (new String(log.toByteArray(), StandardCharsets.UTF_8).contains("[ERROR]")) throw new IOException("Relay disconnected");
            }
        }
    }

    private JSONObject relayReply(byte[] root, String purpose) throws IOException, JSONException {
        Request request = new Request.Builder().url(path(root, purpose)).build();
        try (Response response = HTTP.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("Relay unavailable");
            try (DataInputStream input = new DataInputStream(response.body().byteStream())) {
                byte[] clear = DeviceWire.read(input, DeviceWire.key(root, purpose), 0, DeviceWire.CONTROL);
                if (input.read() != -1) throw new IOException("Unexpected relay data");
                return object(clear);
            }
        }
    }

    private String path(byte[] root, String purpose) { return relay + DeviceWire.hex(DeviceWire.key(root, "relay/" + purpose)); }
    private static byte[] json(JSONObject object) { return DeviceWire.utf8(object.toString()); }
    private static JSONObject object(byte[] bytes) throws JSONException { return new JSONObject(new String(bytes, StandardCharsets.UTF_8)); }

    private record Session(Socket socket, DataInputStream input, DataOutputStream output, JSONObject reply) implements AutoCloseable {
        @Override public void close() throws IOException { if (socket != null) socket.close(); }
    }
}
