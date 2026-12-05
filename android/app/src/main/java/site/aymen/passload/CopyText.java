package site.aymen.passload;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CopyText {
    static final String[] LANGUAGES = {"", "fr-FR", "en-US", "de-DE", "es-ES", "ja-JP", "zh-CN"};
    static final String[] LANGUAGE_NAMES = {"", "Français", "English", "Deutsch", "Español", "日本語", "简体中文"};
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)\\}");
    final String language;
    private final Locale locale;
    private final JSONObject words;
    private final JSONObject extra;

    CopyText(Context context) {
        this(context, preferredLanguage(context));
    }

    private CopyText(Context context, String language) {
        this.language = language;
        locale = Locale.forLanguageTag(language);
        words = json(context, "languages/" + language + ".json");
        extra = json(context, "mobile-locales.json").optJSONObject(language);
    }

    static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("passload", Context.MODE_PRIVATE);
    }

    private static String preferredLanguage(Context context) {
        String selected = settings(context).getString("language", "");
        if (selected != null && !selected.isEmpty()) return match(selected, "en-US");
        var languages = context.getResources().getConfiguration().getLocales();
        for (int i = 0; i < languages.size(); i++) {
            String tag = match(languages.get(i).getLanguage(), null);
            if (tag != null) return tag;
        }
        return "en-US";
    }

    static String browserLanguage(String acceptLanguage) {
        if (acceptLanguage != null && acceptLanguage.length() <= 1024) try {
            List<Locale.LanguageRange> languages = Locale.LanguageRange.parse(acceptLanguage);
            for (Locale.LanguageRange preference : languages) {
                if (preference.getWeight() <= 0) continue;
                String matched = match(preference.getRange(), null);
                if (matched != null) return matched;
            }
        } catch (IllegalArgumentException ignored) {}
        return "en-US";
    }

    private static String match(String language, String fallback) {
        String name = Locale.forLanguageTag(language).getLanguage();
        for (int i = 1; i < LANGUAGES.length; i++) {
            if (LANGUAGES[i].startsWith(name + "-")) return LANGUAGES[i];
        }
        return fallback;
    }

    String text(String key, Object... arguments) {
        return format(extra == null ? words.optString(key, key) : extra.optString(key, words.optString(key, key)), arguments);
    }

    String count(int count) {
        return text(count == 1 ? "FileCountOne" : "FileCountMany", count);
    }

    String size(long bytes) {
        return size(bytes, language, text("ByteUnits"));
    }

    static String size(long bytes, String language, String labels) {
        String[] units = labels.split(" ");
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
        NumberFormat number = NumberFormat.getNumberInstance(Locale.forLanguageTag(language));
        number.setMaximumFractionDigits(value < 10 && unit > 0 ? 1 : 0);
        return number.format(value) + " " + units[unit];
    }

    String time(long millis) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(new Date(millis));
    }

    static String format(String template, Object... values) {
        if (values.length == 0) return template;
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            int index = Integer.parseInt(matcher.group(1));
            String value = index < values.length ? String.valueOf(values[index]) : matcher.group();
            matcher.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        return matcher.appendTail(result).toString();
    }

    static JSONObject json(Context context, String asset) {
        try {
            return new JSONObject(asset(context, asset));
        } catch (IOException | JSONException ex) {
            throw new IllegalStateException(asset, ex);
        }
    }

    static String asset(Context context, String path) throws IOException {
        try (InputStream input = context.getAssets().open(path); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
