package site.aymen.passload;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.LinkAddress;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class Share {
    static final int MAX_FILES = 100;
    static final String PORTAL = "https://transfer.aymen.site/";
    private static final SecureRandom RANDOM = new SecureRandom();
    final String token = randomToken();
    final List<Source> files;
    final boolean publicNetwork;
    final long expiresAt;
    final long expiresElapsed;
    final String directLink;
    final List<LinkAddress> privateSubnets;
    final long totalBytes;
    volatile Invite invite;
    volatile Details details;
    volatile boolean online;
    volatile boolean revoked;
    final Set<InputStream> streams = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ArrayDeque<Download> recent = new ArrayDeque<>();
    private long downloads;

    Share(List<Source> sources, boolean publicNetwork, long lifetime, String httpsOrigin,
          String fingerprint, List<LinkAddress> privateSubnets, Details details, Invite invite) {
        this.files = Collections.unmodifiableList(new ArrayList<>(sources));
        this.publicNetwork = publicNetwork;
        this.expiresAt = System.currentTimeMillis() + lifetime;
        this.expiresElapsed = SystemClock.elapsedRealtime() + lifetime;
        this.directLink = httpsOrigin + "/s/" + token + "#sha256=" + fingerprint;
        this.privateSubnets = privateSubnets;
        this.details = details;
        this.invite = invite;
        long bytes = 0;
        for (Source source : files) bytes += source.size;
        totalBytes = bytes;
    }

    boolean active() {
        return !revoked && SystemClock.elapsedRealtime() < expiresElapsed && System.currentTimeMillis() < expiresAt;
    }

    String link() {
        if (!publicNetwork) return directLink;
        Invite rtc = invite;
        return PORTAL + "#v1." + expiresAt + "." + encode(directLink.getBytes(StandardCharsets.UTF_8))
            + (rtc == null ? "" : "." + rtc.room + "." + rtc.key);
    }

    String name() {
        Details metadata = details;
        if (!metadata.title.isEmpty()) return metadata.title;
        return files.get(0).name + (files.size() > 1 ? " +" + (files.size() - 1) : "");
    }

    boolean allows(String remote) {
        if (!active()) return false;
        if (publicNetwork) return true;
        try {
            InetAddress address = InetAddress.getByName(remote);
            for (LinkAddress subnet : privateSubnets) if (NetworkAddress.contains(subnet, address)) return true;
        } catch (IOException ignored) {}
        return false;
    }

    byte[] manifest() throws JSONException {
        Details metadata = details;
        JSONArray items = new JSONArray();
        for (int i = 0; i < files.size(); i++) {
            Source file = files.get(i);
            items.put(new JSONObject().put("id", i).put("name", file.name).put("size", file.size));
        }
        JSONObject info = new JSONObject().put("expiresAt", Instant.ofEpochMilli(expiresAt).toString()).put("files", items);
        if (!metadata.title.isEmpty()) info.put("name", metadata.title);
        if (!metadata.description.isEmpty()) info.put("description", metadata.description);
        return info.toString().getBytes(StandardCharsets.UTF_8);
    }

    synchronized void record(int file, String address, String mode) {
        if (!active() || file < -1 || file >= files.size()) return;
        String observed = address == null || address.length() > 64 || !address.matches("[0-9a-fA-F.:%]+") ? null : address;
        downloads++;
        recent.addFirst(new Download(file == -1 ? "Passload.zip" : files.get(file).name,
            System.currentTimeMillis(), observed, mode));
        if (recent.size() > 200) recent.removeLast();
    }

    synchronized long downloads() { return downloads; }
    synchronized List<Download> history() { return new ArrayList<>(recent); }

    void close() {
        revoked = true;
        for (InputStream stream : streams) {
            try { stream.close(); } catch (IOException ignored) {}
        }
        for (Source source : files) source.deleteTemporary();
    }

    InputStream guard(InputStream input, long expected, Runnable complete) throws IOException {
        var stream = new FilterInputStream(input) {
            long remaining = expected;
            boolean reported;

            void progress(int count) throws IOException {
                if (count < 0 && remaining > 0) throw new IOException("Incomplete source");
                if (remaining > 0 && count > 0) remaining -= count;
                if (!reported && (remaining == 0 || count == -1)) {
                    reported = true;
                    if (complete != null) complete.run();
                }
            }

            @Override public int read(byte[] buffer, int offset, int count) throws IOException {
                if (!active()) throw new IOException("Expired share");
                if (count == 0) return 0;
                int read = remaining == 0 ? -1 : in.read(buffer, offset, remaining < 0
                    ? count : (int) Math.min(count, remaining));
                progress(read);
                return read;
            }

            @Override public int read() throws IOException {
                byte[] byteValue = new byte[1];
                return read(byteValue, 0, 1) < 0 ? -1 : byteValue[0] & 255;
            }

            @Override public void close() throws IOException {
                streams.remove(this);
                super.close();
            }
        };
        streams.add(stream);
        if (!active()) {
            stream.close();
            throw new IOException("Expired share");
        }
        return stream;
    }

    InputStream zip(ContentResolver resolver, Executor worker, Runnable complete) throws IOException {
        if (!active()) throw new IOException("Expired share");
        ZipPipe reading = new ZipPipe();
        PipedOutputStream writing = new PipedOutputStream(reading);
        try {
            worker.execute(() -> {
                try (PipedOutputStream output = writing) {
                    try (ZipOutputStream zip = new ZipOutputStream(new OutputStream() {
                        @Override public void write(int value) throws IOException { output.write(value); }
                        @Override public void write(byte[] buffer, int off, int len) throws IOException { output.write(buffer, off, len); }
                    })) {
                        zip.setLevel(Deflater.NO_COMPRESSION);
                        Set<String> names = new HashSet<>();
                        for (Source file : files) {
                            String name = file.name;
                            for (int suffix = 2; !names.add(name.toLowerCase(Locale.ROOT)); suffix++) {
                                int dot = file.name.lastIndexOf('.');
                                name = dot <= 0 ? file.name + " (" + suffix + ")" :
                                    file.name.substring(0, dot) + " (" + suffix + ")" + file.name.substring(dot);
                            }
                            var entry = new ZipEntry(name);
                            zip.putNextEntry(entry);
                            try (InputStream input = guard(file.open(resolver), file.size, null)) {
                                copy(input, zip);
                            }
                            zip.closeEntry();
                        }
                    } catch (IOException | RuntimeException ex) {
                        reading.failure = new IOException("Incomplete archive", ex);
                    }
                } catch (IOException ex) {
                    reading.failure = ex;
                }
            });
        } catch (RejectedExecutionException ex) {
            reading.close();
            writing.close();
            throw new IOException("Download capacity reached", ex);
        }
        return guard(reading, -1, complete);
    }

    private static final class ZipPipe extends PipedInputStream {
        volatile IOException failure;
        ZipPipe() { super(65536); }
        @Override public synchronized int read(byte[] bytes, int offset, int count) throws IOException {
            int read = super.read(bytes, offset, count);
            if (read == -1 && failure != null) throw failure;
            return read;
        }
    }

    static long copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[65536];
        long size = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
            output.write(buffer, 0, read);
            size += read;
        }
        return size;
    }

    static String safeName(String name) {
        String clean = name.replace('\\', '/');
        clean = clean.substring(clean.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "").trim();
        if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) return "file";
        return clean.length() <= 180 ? clean : clean.substring(0, 180);
    }

    static String randomToken() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return encode(secret);
    }

    static String encode(byte[] bytes) {
        return Base64.encodeToString(bytes, Base64.NO_WRAP | Base64.NO_PADDING | Base64.URL_SAFE);
    }

    record Details(String title, String description) {
        static Details of(String title, String description) {
            return new Details(title == null ? "" : title.replaceAll("[\\p{Cntrl}]", " ").trim(),
                description == null ? "" : description.trim());
        }
    }

    record Download(String name, long time, String address, String mode) {}

    record Invite(String room, String key, String owner) {
        static Invite create() throws Exception {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair pair = generator.generateKeyPair();
            var point = ((ECPublicKey) pair.getPublic()).getW();
            byte[] raw = new byte[65];
            raw[0] = 4;
            pointBytes(point.getAffineX(), raw, 1);
            pointBytes(point.getAffineY(), raw, 33);
            return new Invite(encode(raw), randomToken(), encode(pair.getPrivate().getEncoded()));
        }

        private static void pointBytes(BigInteger coordinate, byte[] result, int offset) {
            byte[] encoded = coordinate.toByteArray();
            int length = Math.min(32, encoded.length);
            System.arraycopy(encoded, encoded.length - length, result, offset + 32 - length, length);
        }
    }

    record Source(Uri uri, String name, long size, File temporary) {
        static Source inspect(ContentResolver resolver, Uri uri) {
            if (uri == null || !"content".equals(uri.getScheme())) throw new IllegalArgumentException("Expected a document");
            String name = "file";
            long size = -1;
            try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                        null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (nameColumn >= 0 && !cursor.isNull(nameColumn)) name = safeName(cursor.getString(nameColumn));
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn);
                }
            }
            return new Source(uri, name, size, null);
        }

        static Source prepare(Context context, Uri uri) throws IOException {
            ContentResolver resolver = context.getContentResolver();
            Source metadata = inspect(resolver, uri);
            if (metadata.size >= 0) {
                try (InputStream ignored = metadata.open(resolver)) { return metadata; }
            }
            try (ParcelFileDescriptor file = resolver.openFileDescriptor(uri, "r")) {
                if (file != null && file.getStatSize() >= 0)
                    return new Source(uri, metadata.name, file.getStatSize(), null);
            } catch (IOException ignored) {}
            File folder = new File(context.getCacheDir(), "share-documents");
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Could not open application cache");
            File copy = File.createTempFile("file-", ".cache", folder);
            try (InputStream input = metadata.open(resolver); OutputStream output = new FileOutputStream(copy)) {
                long bytes = Share.copy(input, output);
                return new Source(uri, metadata.name, bytes, copy);
            } catch (IOException | RuntimeException ex) {
                copy.delete();
                throw ex;
            }
        }

        InputStream open(ContentResolver resolver) throws IOException {
            InputStream source = temporary == null ? resolver.openInputStream(uri) : new java.io.FileInputStream(temporary);
            if (source == null) throw new IOException("Document unavailable");
            return source;
        }

        void deleteTemporary() {
            if (temporary != null) temporary.delete();
        }
    }
}
