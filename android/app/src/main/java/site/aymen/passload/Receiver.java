package site.aymen.passload;

import android.content.ContentResolver;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class Receiver {
    private static final Pattern DIRECT = Pattern.compile("^/s/[A-Za-z0-9_-]{43}/?$");
    private static final Pattern FINGERPRINT = Pattern.compile("^sha256=([0-9A-Fa-f]{64})$");
    private static final Pattern PORTAL = Pattern.compile("^v1\\.(\\d{13})\\.([A-Za-z0-9_-]{1,512})(\\.[A-Za-z0-9_-]{87}\\.[A-Za-z0-9_-]{43})?$");
    private static final Pattern LEGACY = Pattern.compile("^p2\\.[A-Za-z0-9_-]{87}\\.[A-Za-z0-9_-]{43}\\.\\d{10,13}$");
    private static final int MAX_MANIFEST = 4 * 1024 * 1024;
    private final String base;
    private final SSLContext ssl;

    record Address(String direct, String browser) {
        static Address parse(String value) {
            String input = value.trim();
            URI address = URI.create(input);
            if ("https".equals(address.getScheme()) && address.getRawQuery() == null && address.getUserInfo() == null) {
                if ("transfer.aymen.site".equalsIgnoreCase(address.getHost()) &&
                    (address.getPort() == -1 || address.getPort() == 443) && "/".equals(address.getRawPath())) {
                    Matcher invitation = PORTAL.matcher(address.getRawFragment() == null ? "" : address.getRawFragment());
                    if (invitation.matches()) {
                        String direct = new String(Base64.decode(invitation.group(2), Base64.URL_SAFE | Base64.NO_WRAP),
                            StandardCharsets.UTF_8);
                        validateDirect(URI.create(direct));
                        return new Address(direct, invitation.group(3) == null ? null : input);
                    }
                }
                if ("mertioz.github.io".equalsIgnoreCase(address.getHost()) && address.getPort() == -1 &&
                    "/passload/recevoir/".equals(address.getRawPath()) && address.getRawFragment() != null &&
                    LEGACY.matcher(address.getRawFragment()).matches())
                    return new Address(null, input);
            }
            validateDirect(address);
            return new Address(input, null);
        }
    }

    private static Matcher validateDirect(URI address) {
        Matcher fingerprint = FINGERPRINT.matcher(address.getRawFragment() == null ? "" : address.getRawFragment());
        if (!"https".equals(address.getScheme()) || address.getHost() == null || address.getRawQuery() != null ||
            address.getUserInfo() != null || address.getPort() == 0 || address.getPort() > 65535 ||
            !DIRECT.matcher(address.getRawPath()).matches() || !fingerprint.matches())
            throw new IllegalArgumentException("Invalid Passload link");
        return fingerprint;
    }

    Receiver(String direct) throws Exception {
        URI address = URI.create(direct);
        String digest = validateDirect(address).group(1);
        byte[] expected = new byte[32];
        for (int i = 0; i < expected.length; i++) expected[i] = (byte) Integer.parseInt(digest.substring(i * 2, i * 2 + 2), 16);
        base = address.getScheme() + "://" + address.getRawAuthority() + address.getRawPath().replaceFirst("/$", "");
        X509TrustManager pin = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("Client certificates are not accepted");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                try {
                    if (chain == null || chain.length == 0 ||
                        !MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())))
                        throw new CertificateException("Passload certificate fingerprint differs from the link");
                    chain[0].checkValidity();
                } catch (java.security.GeneralSecurityException ex) {
                    throw new CertificateException(ex);
                }
            }
        };
        ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{pin}, null);
    }

    Manifest inspect() throws Exception {
        HttpsURLConnection connection = connect("/manifest");
        try (InputStream input = connection.getInputStream(); ByteArrayOutputStream json = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (json.size() + read > MAX_MANIFEST) throw new IOException("Manifest too large");
                json.write(buffer, 0, read);
            }
            JSONObject object = new JSONObject(new String(json.toByteArray(), StandardCharsets.UTF_8));
            JSONArray array = object.getJSONArray("files");
            if (array.length() == 0 || array.length() > 10_000) throw new IOException("Invalid file count");
            List<FileItem> files = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject file = array.getJSONObject(i);
                long size = file.getLong("size");
                if (file.getInt("id") != i || size < 0) throw new IOException("Invalid file");
                files.add(new FileItem(i, Share.safeName(file.getString("name")), size));
            }
            return new Manifest(object.optString("name"), object.optString("description"),
                Instant.parse(object.getString("expiresAt")).toEpochMilli(), files);
        } finally {
            connection.disconnect();
        }
    }

    void download(ContentResolver resolver, Uri destination, FileItem file) throws IOException {
        HttpsURLConnection connection = connect(file == null ? "/all.zip" : "/files/" + file.id);
        try (InputStream input = connection.getInputStream(); OutputStream output = resolver.openOutputStream(destination, "wt")) {
            if (output == null) throw new IOException("Destination unavailable");
            long bytes = Share.copy(input, output);
            if (file != null && bytes != file.size) throw new IOException("Incomplete download");
        } finally {
            connection.disconnect();
        }
    }

    private HttpsURLConnection connect(String path) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new java.net.URL(base + path).openConnection();
        connection.setSSLSocketFactory(ssl.getSocketFactory());
        // The link identifies the sender by the exact certificate, including local IP links.
        connection.setHostnameVerifier((host, session) -> URI.create(base).getHost().equalsIgnoreCase(host) ||
            ("[" + host + "]").equalsIgnoreCase(URI.create(base).getHost()));
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(35_000);
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("Transfer returned HTTP " + status);
            return connection;
        } catch (IOException ex) {
            connection.disconnect();
            throw ex;
        }
    }

    record FileItem(int id, String name, long size) {}
    record Manifest(String title, String description, long expires, List<FileItem> files) {}
}
