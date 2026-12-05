package site.aymen.passload;

import android.content.ContentResolver;
import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import android.net.Uri;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fi.iki.elonen.NanoHTTPD;

final class TransferServer extends NanoHTTPD {
    static final Pattern PATH = Pattern.compile("^/s/([A-Za-z0-9_-]{43})(?:/(manifest|all\\.zip|files/([0-9]{1,3})))?/?$");
    static final String BINARY = "application/octet-stream";
    private final Map<String, Share> shares;
    private final ContentResolver resolver;
    private final Executor zipWorkers;
    private final String template;
    private final JSONObject catalog;
    private final BoundedClients clients = new BoundedClients();

    TransferServer(Context context, Map<String, Share> shares, TlsIdentity tls, Executor zipWorkers) throws IOException {
        super(0);
        this.shares = shares;
        resolver = context.getContentResolver();
        this.zipWorkers = zipWorkers;
        template = CopyText.asset(context, "Recipient.html").replace("<!--theme-->", CopyText.asset(context, "style.css"));
        catalog = CopyText.json(context, "engine/locales.json");
        setAsyncRunner(clients);
        makeSecure(tls.context.getServerSocketFactory(), new String[]{"TLSv1.2"});
    }

    @Override public Response serve(IHTTPSession request) {
        String language = CopyText.browserLanguage(request.getHeaders().get("accept-language"));
        JSONObject text = catalog.optJSONObject(language);
        if (text == null) text = catalog.optJSONObject("en-US");
        if (request.getMethod() != Method.GET && request.getMethod() != Method.HEAD) {
            Response response = newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "");
            response.addHeader("Allow", "GET, HEAD");
            return secure(response);
        }
        Matcher path = PATH.matcher(request.getUri());
        Share share = path.matches() ? shares.get(path.group(1)) : null;
        if (share == null || !share.allows(request.getRemoteIpAddress()))
            return error(Response.Status.NOT_FOUND, language, text, "LinkUnavailable", "LinkUnavailableHint");
        try {
            String action = path.group(2);
            if (action == null) return secure(newFixedLengthResponse(Response.Status.OK, MIME_HTML,
                landing(share, language, text)));
            boolean head = request.getMethod() == Method.HEAD;
            if ("manifest".equals(action)) {
                byte[] info = share.manifest();
                return secure(newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8",
                    new ByteArrayInputStream(info), info.length));
            }
            String address = request.getRemoteIpAddress();
            if ("all.zip".equals(action)) {
                InputStream bytes = head ? empty() : share.zip(resolver, zipWorkers, () -> share.record(-1, address, "HTTPS"));
                return attachment(newChunkedResponse(Response.Status.OK, "application/zip", bytes), "Passload.zip");
            }
            int id = Integer.parseInt(path.group(3));
            if (id >= share.files.size()) return error(Response.Status.NOT_FOUND, language, text, "FileUnavailable", "FileUnavailableHint");
            Share.Source file = share.files.get(id);
            InputStream bytes = head ? empty() : share.guard(file.open(resolver), file.size(), () -> share.record(id, address, "HTTPS"));
            if (!head && file.size() == 0) share.record(id, address, "HTTPS");
            return attachment(newFixedLengthResponse(Response.Status.OK, BINARY, bytes, file.size()), file.name());
        } catch (IOException | JSONException | SecurityException ex) {
            return error(Response.Status.CONFLICT, language, text, "FileUnavailable", "FileUnavailableHint");
        }
    }

    private static InputStream empty() { return new ByteArrayInputStream(new byte[0]); }

    @Override protected boolean useGzipWhenAccepted(Response response) { return false; }

    @Override public void stop() {
        super.stop();
        clients.shutdown();
    }

    private static Response secure(Response response) {
        response.addHeader("Cache-Control", "no-store");
        response.addHeader("Referrer-Policy", "no-referrer");
        response.addHeader("X-Content-Type-Options", "nosniff");
        response.addHeader("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        response.closeConnection(true);
        return response;
    }

    private static Response attachment(Response response, String name) {
        String filename = Uri.encode(name).replace("'", "%27").replace("(", "%28").replace(")", "%29").replace("*", "%2A");
        response.addHeader("Content-Disposition", "attachment; filename*=UTF-8''" + filename);
        return secure(response);
    }

    private Response error(Response.Status status, String language, JSONObject text, String title, String hint) {
        return secure(newFixedLengthResponse(status, MIME_HTML, page(language, text.optString(title),
            "<h1>" + html(text.optString(title)) + "</h1><p>" + html(text.optString(hint)) + "</p>")));
    }

    private String landing(Share share, String language, JSONObject text) {
        String base = "/s/" + share.token;
        Share.Details detail = share.details;
        int count = share.files.size();
        String title = detail.title().isEmpty()
            ? CopyText.format(text.optString(count == 1 ? "SharedOne" : "SharedMany"), count)
            : detail.title();
        String units = text.optString("ByteUnits", "B KB MB GB TB PB");
        StringBuilder body = new StringBuilder("<h1>").append(html(title)).append("</h1><p>")
            .append(html(CopyText.size(share.totalBytes, language, units))).append("</p>");
        if (!detail.description().isEmpty())
            body.append("<p class='description'>").append(html(detail.description())).append("</p>");
        body.append("<ul>");
        for (int i = 0; i < count; i++) {
            Share.Source file = share.files.get(i);
            body.append("<li><div><b>").append(html(file.name())).append("</b><small>")
                .append(html(CopyText.size(file.size(), language, units)))
                .append("</small></div><a class='pick' href='").append(base).append("/files/").append(i)
                .append("' aria-label='").append(html(CopyText.format(text.optString("DownloadFile"), file.name())))
                .append("'>").append(html(text.optString("Download"))).append("</a></li>");
        }
        body.append("</ul>");
        if (count > 1) body.append("<a class='main' href='").append(base).append("/all.zip'>")
            .append(html(text.optString("DownloadZip"))).append("</a>");
        DateFormat expiry = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.forLanguageTag(language));
        expiry.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        body.append("<p class='note'>").append(html(CopyText.format(text.optString("Expiry"),
            expiry.format(new Date(share.expiresAt)) + " UTC"))).append("</p><p class='note'>")
            .append(html(text.optString("Tracking"))).append("</p>");
        return page(language, title, body.toString());
    }

    private String page(String language, String title, String body) {
        return template.replace("<!--language-->", language).replace("<!--page-title-->", html(title))
            .replace("<!--content-->", body);
    }

    private static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static final class BoundedClients implements AsyncRunner {
        private final Set<ClientHandler> active = ConcurrentHashMap.newKeySet();
        private final ThreadPoolExecutor threads = new ThreadPoolExecutor(0, 12, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>());

        @Override public void exec(ClientHandler handler) {
            active.add(handler);
            try {
                threads.execute(handler);
            } catch (RejectedExecutionException ex) {
                active.remove(handler);
                handler.close();
            }
        }

        @Override public void closed(ClientHandler handler) { active.remove(handler); }

        @Override public void closeAll() {
            for (ClientHandler handler : new ArrayList<>(active)) handler.close();
        }

        void shutdown() {
            closeAll();
            threads.shutdownNow();
        }
    }
}
