package site.aymen.passload;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;

final class HostEngine implements AutoCloseable {
    private static final String ORIGIN = "https://appassets.androidplatform.net";
    private static final String ENTRY = ORIGIN + "/engine/index.html";
    private static final List<String> ASSETS = Arrays.asList("index.html", "bridge.js", "host.js", "wire.js",
        "pipe.js", "language.js", "socket-meeting.js", "locales.json");
    private final Context context;
    private final ContentResolver resolver;
    private final Map<String, Share> shares;
    private final Executor zipWorkers;
    private final Listener listener;
    private final WebView view;
    private boolean ready;
    private boolean closed;

    interface Listener {
        void updated();
        void boot();
        void lost();
    }

    HostEngine(Context context, Map<String, Share> shares, Executor zipWorkers, Listener listener) {
        this.context = context;
        resolver = context.getContentResolver();
        this.shares = shares;
        this.zipWorkers = zipWorkers;
        this.listener = listener;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
            throw new IllegalStateException("Origin-scoped WebView bridge unavailable");
        view = new WebView(context);
        view.getSettings().setJavaScriptEnabled(true);
        view.getSettings().setAllowFileAccess(false);
        view.getSettings().setAllowContentAccess(false);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView webView, WebResourceRequest request) {
                return !ENTRY.equals(request.getUrl().toString());
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView webView, WebResourceRequest request) {
                return intercept(request);
            }

            @Override public boolean onRenderProcessGone(WebView webView, RenderProcessGoneDetail detail) {
                close();
                listener.lost();
                return true;
            }
        });
        WebViewCompat.addWebMessageListener(view, "PassloadNative", Collections.singleton(ORIGIN),
            (webView, message, sourceOrigin, mainFrame, reply) -> {
                if (mainFrame && "https".equals(sourceOrigin.getScheme()) && "appassets.androidplatform.net".equals(sourceOrigin.getHost())
                    && sourceOrigin.getPort() == -1) receive(message.getData());
            });
        view.loadUrl(ENTRY);
    }

    private WebResourceResponse intercept(WebResourceRequest request) {
        Uri uri = request.getUrl();
        String path = uri.getEncodedPath();
        if ("https".equals(uri.getScheme()) && "ppng.io".equals(uri.getHost()) &&
            uri.getPort() == -1 && path != null && path.startsWith("/passload-v2/"))
            return null;
        if (!"https".equals(uri.getScheme()) || !"appassets.androidplatform.net".equals(uri.getHost()) ||
            uri.getPort() != -1 || !"GET".equals(request.getMethod()) || path == null)
            return missing();
        try {
            if (path.startsWith("/engine/")) {
                String name = path.substring("/engine/".length());
                if (ASSETS.contains(name)) {
                    String mime = name.endsWith(".js") ? "text/javascript" :
                        name.endsWith(".json") ? "application/json" : "text/html";
                    return response(mime, "UTF-8", context.getAssets().open("engine/" + name), -1);
                }
                return missing();
            }
            Matcher target = TransferServer.PATH.matcher(path);
            Share share = target.matches() ? shares.get(target.group(1)) : null;
            if (share == null || !share.active() || share.invite == null || target.group(2) == null) return missing();
            String action = target.group(2);
            if ("manifest".equals(action)) {
                byte[] info = share.manifest();
                return response("application/json", "UTF-8", new ByteArrayInputStream(info), info.length);
            }
            if ("all.zip".equals(action)) return response("application/zip", null, share.zip(resolver, zipWorkers, null), -1);
            int index = Integer.parseInt(target.group(3));
            if (index >= share.files.size()) return missing();
            Share.Source file = share.files.get(index);
            return response(TransferServer.BINARY, null, share.guard(file.open(resolver), file.size(), null), file.size());
        } catch (IOException | JSONException | SecurityException ex) {
            return missing();
        }
    }

    private static WebResourceResponse response(String mime, String encoding, InputStream input, long size) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        if (size >= 0) headers.put("Content-Length", Long.toString(size));
        return new WebResourceResponse(mime, encoding, 200, "OK", headers, input);
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
            Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    void start(Share share) {
        Share.Invite invite = share.invite;
        if (!ready || closed || invite == null || !share.active()) return;
        try {
            send(new JSONObject().put("op", "start").put("token", share.token).put("until", share.expiresAt)
                .put("room", invite.room()).put("key", invite.key()).put("owner", invite.owner()));
        } catch (JSONException ex) {
            throw new IllegalStateException(ex);
        }
    }

    void stop(Share share) {
        if (!ready || closed || share.invite == null) return;
        try {
            send(new JSONObject().put("op", "stop").put("token", share.token));
        } catch (JSONException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void send(JSONObject message) {
        view.evaluateJavascript("window.passloadHostReceive(" + message + ")", null);
    }

    private void receive(String data) {
        if (closed || data == null || data.length() > 2048) return;
        try {
            JSONObject message = new JSONObject(data);
            String operation = message.optString("op");
            if ("boot".equals(operation)) {
                ready = true;
                listener.boot();
                return;
            }
            Share share = shares.get(message.optString("token"));
            if (share == null || !share.active()) return;
            switch (operation) {
                case "online":
                    share.online = true;
                    break;
                case "failed":
                case "offline":
                    share.online = false;
                    break;
                case "download":
                    share.record(message.optInt("file", -2), message.isNull("address") ? null : message.optString("address"),
                        "WebRTC");
                    break;
                default:
                    return;
            }
            listener.updated();
        } catch (JSONException ignored) {}
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        view.stopLoading();
        view.destroy();
    }
}
