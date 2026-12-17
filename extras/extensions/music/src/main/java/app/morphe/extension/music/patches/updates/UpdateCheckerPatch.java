package app.morphe.extension.music.patches.updates;

import static java.lang.Boolean.TRUE;
import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.LeadingMarginSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LineBackgroundSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileNotFoundException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.settings.BooleanSetting;
import app.morphe.extension.shared.settings.LongSetting;
import app.morphe.extension.shared.settings.Setting.ImportExport;
import app.morphe.extension.shared.settings.StringSetting;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.CustomDialog;
import app.morphe.extension.shared.ui.Dim;

/**
 * Checks a JSON file published with every release and offers the newer build.
 * The URLs, the build number, the version text and the notes of this build are set while patching.
 * <p>
 * Two channels: every release (stable and development builds), or stable builds only, which have a JSON
 * file of their own (written only for builds on a stable Morphe version).
 */
@SuppressWarnings("unused")
public final class UpdateCheckerPatch {

    public static final BooleanSetting UPDATE_CHECK =
            new BooleanSetting("morphe_update_check", TRUE);

    /** {@link #CHANNEL_ALL} or {@link #CHANNEL_STABLE}. */
    public static final StringSetting UPDATE_CHANNEL =
            new StringSetting("morphe_update_channel", "all");

    private static final String CHANNEL_ALL = "all";
    private static final String CHANNEL_STABLE = "stable";

    /** When the update dialog was last shown automatically, and for which build. */
    private static final LongSetting LAST_PROMPT =
            new LongSetting("morphe_update_last_prompt", 0L, false, ImportExport.EXCLUDE);

    private static final LongSetting PROMPTED_BUILD =
            new LongSetting("morphe_update_prompted_build", 0L, false, ImportExport.EXCLUDE);

    private static final LongSetting SKIPPED_BUILD =
            new LongSetting("morphe_update_skipped_build", 0L, false, ImportExport.EXCLUDE);

    /** The same build is offered again automatically only after this much time. */
    private static final long REMIND_INTERVAL_MS = 12 * 60 * 60 * 1000L;
    private static final int TIMEOUT_MS = 10_000;

    private static volatile boolean checking;

    /** Automatic check once per app launch (the activity may be recreated). */
    private static boolean checkedThisLaunch;

    private UpdateCheckerPatch() {
    }

    // Replaced while patching.
    private static String updateUrl() {
        return "";
    }

    // Replaced while patching.
    private static String stableUpdateUrl() {
        return "";
    }

    // Replaced while patching: the notes of this build, {"en": "...", ...}.
    private static String currentChangelogs() {
        return "";
    }

    // Replaced while patching.
    private static String currentBuild() {
        return "0";
    }

    // Replaced while patching.
    private static String versionInfo() {
        return "";
    }

    public static long currentBuildNumber() {
        try {
            return Long.parseLong(currentBuild().trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /**
     * Summary of the "Check now" preference.
     */
    public static String getVersionSummary() {
        String info = versionInfo();
        return info.isEmpty() ? "" : info;
    }

    /**
     * Injection point. Called when the main activity is created.
     */
    public static void onActivityCreated(Activity activity) {
        try {
            if (!UPDATE_CHECK.get()) return;
            if (checkedThisLaunch) return;
            checkedThisLaunch = true;
            check(activity, false);
        } catch (Exception ex) {
            Logger.printException(() -> "onActivityCreated failure", ex);
        }
    }

    /**
     * Called from the settings.
     */
    public static void checkNow(Activity activity) {
        check(activity, true);
    }

    /** The file of the selected channel. */
    private static String channelUrl() {
        final String stable = stableUpdateUrl();
        return CHANNEL_STABLE.equals(UPDATE_CHANNEL.get()) && !stable.isEmpty() ? stable : updateUrl();
    }

    private static void check(Activity activity, boolean manual) {
        final String url = channelUrl();
        if (updateUrl().isEmpty() || checking) return;

        if (!Utils.isNetworkConnected()) {
            if (manual) Utils.showToastShort(str("morphe_update_failed"));
            return;
        }

        checking = true;
        Utils.runOnBackgroundThread(() -> {
            try {
                // No stable build published yet: nothing newer on this channel.
                JSONObject json = fetch(url);
                final long latest = json == null ? 0 : json.getLong("build");
                final long current = currentBuildNumber();
                final long now = System.currentTimeMillis();
                final boolean skipped = !manual && latest == SKIPPED_BUILD.get();
                // Already offered recently: wait before reminding about the same build.
                final boolean remindLater = !manual && latest == PROMPTED_BUILD.get()
                        && now - LAST_PROMPT.get() < REMIND_INTERVAL_MS;

                if (latest <= current || skipped || remindLater) {
                    // Checked by hand: the notes of the installed build, without download choices.
                    // The update info of the installed build carries its notes as they are now (with the
                    // translations, also those added after the release).
                    if (manual) Utils.runOnMainThread(() -> showCurrentDialog(activity,
                            json != null && latest == current ? json : null));
                    return;
                }

                if (!manual) {
                    PROMPTED_BUILD.save(latest);
                    LAST_PROMPT.save(now);
                }
                Utils.runOnMainThread(() -> showUpdateDialog(activity, json, latest));
            } catch (Exception ex) {
                Logger.printInfo(() -> "Update check failed", ex);
                if (manual) Utils.runOnMainThread(() ->
                        Utils.showToastShort(str("morphe_update_failed")));
            } finally {
                checking = false;
            }
        });
    }

    /** @return Null if the file does not exist (the stable file before the first stable build). */
    private static JSONObject fetch(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setUseCaches(false);
        connection.setRequestProperty("Cache-Control", "no-cache");
        try {
            final int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND && !url.equals(updateUrl())) return null;
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException("HTTP " + code);
            }
            StringBuilder builder = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    builder.append(line).append('\n');
                }
            }
            return new JSONObject(builder.toString());
        } finally {
            connection.disconnect();
        }
    }

    private static void showUpdateDialog(Activity activity, JSONObject json, long latest) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        final String apkUrl = json.optString("apk_url", json.optString("release_url"));
        final String version = str("morphe_update_dialog_version",
                json.optString("yt_version"), json.optString("patches"));
        final String changelog = localizedChangelog(activity, json.optJSONObject("changelogs"),
                json.optString("changelog")).trim();
        final CharSequence message = styledChangelog(version, str("morphe_update_install_note"), changelog);

        CustomDialog dialog = new CustomDialog.Builder(activity)
                .setTitle(str("morphe_update_dialog_title"))
                .setMessage(message)
                .setOkButton(str("morphe_update_dialog_download"), () -> {
                    openUrl(activity, apkUrl);
                    // The browser downloads the APK, which is not installed by itself.
                    Utils.showToastLong(str("morphe_update_install_note"));
                })
                .setCancelButton() // Remind later.
                .setNeutralButton(str("morphe_update_dialog_skip"), () -> SKIPPED_BUILD.save(latest))
                .build();

        // The Cancel button uses the system language; the dialog itself uses the app language.
        final Button laterButton = dialog.getCancelButton();
        if (laterButton != null) laterButton.setText(str("morphe_update_dialog_later"));
        // Download, Later, Skip.
        stackButtons(activity, new Button[]{dialog.getOkButton(), laterButton, dialog.getNeutralButton()});

        Utils.showDialog(activity, dialog.getDialog());
    }

    /**
     * The installed build is the latest of the channel: its version and notes, with only an OK button.
     * The version line is the one of the update dialog, the notes are in the language of the app.
     *
     * @param json The update info of the installed build, or null to use the notes of the APK.
     */
    private static void showCurrentDialog(Activity activity, JSONObject json) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;

        JSONObject changelogs = json == null ? null : json.optJSONObject("changelogs");
        if (changelogs == null || changelogs.length() == 0) {
            try {
                final String text = currentChangelogs();
                if (!text.isEmpty()) changelogs = new JSONObject(text);
            } catch (Exception ex) {
                Logger.printDebug(() -> "Could not read the notes of this build", ex);
            }
        }
        final String changelog = localizedChangelog(activity, changelogs,
                json == null ? "" : json.optString("changelog")).trim();
        final CharSequence message = styledChangelog(currentVersion(json), str("morphe_update_install_note"), changelog);

        CustomDialog dialog = new CustomDialog.Builder(activity)
                .setTitle(str("morphe_update_latest"))
                .setMessage(message)
                .setOkButton()
                .build();
        Utils.showDialog(activity, dialog.getDialog());
    }

    /**
     * "YT Music RLX v<app> · RLX Patches <patches>", as in the update dialog and the release title.
     * Read from the update info of the installed build, else from the version text of the APK
     * ("v<app> · RLX <patches> · Build <build>").
     */
    private static String currentVersion(JSONObject json) {
        String app = json == null ? "" : json.optString("yt_version");
        String patches = json == null ? "" : json.optString("patches");
        final String info = versionInfo();
        if (app.isEmpty() || patches.isEmpty()) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("^v(\\S+)\\s*\u00B7\\s*RLX\\s+(\\S+)").matcher(info.trim());
            if (!matcher.find()) return info;
            app = matcher.group(1);
            patches = matcher.group(2);
        }
        return str("morphe_update_dialog_version", app, patches);
    }

    /**
     * Shows the buttons as full width rows in every language (Download, Later, Skip),
     * as the dialog already does when they do not fit in one row.
     */
    private static void stackButtons(Activity activity, Button[] buttons) {
        try {
            for (Button button : buttons) if (button == null) return;
            // The buttons are in a row of the button container, or in the container itself when they do not
            // fit in a row.
            ViewGroup parent = (ViewGroup) buttons[0].getParent();
            ViewGroup container = parent instanceof LinearLayout layout
                    && layout.getOrientation() == LinearLayout.HORIZONTAL
                    ? (ViewGroup) parent.getParent() : parent;
            container.removeAllViews();
            for (int i = 0; i < buttons.length; i++) {
                if (buttons[i].getParent() instanceof ViewGroup group) group.removeView(buttons[i]);
                buttons[i].setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Dim.dp(36)));
                if (i > 0) {
                    View spacer = new View(activity);
                    spacer.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, Dim.dp(8)));
                    container.addView(spacer);
                }
                container.addView(buttons[i]);
            }
        } catch (Exception ex) {
            Logger.printException(() -> "Could not stack the update dialog buttons", ex);
        }
    }


    /**
     * Section titles of the changelog are bold with a thin, faint rule under them, like the
     * headings of the release notes on GitHub. Separator lines of older changelogs are dropped.
     * The note below the version reminds that the downloaded APK has to be installed.
     * The two headings of the notes are shown in the language of the app.
     */
    private static CharSequence styledChangelog(String version, String note, String changelog) {
        SpannableStringBuilder text = new SpannableStringBuilder(version);
        final int foreground = ThemeUtils.getAppForegroundColor();
        final int ruleColor = (foreground & 0x00FFFFFF) | 0x33000000;
        if (note != null && !note.isEmpty()) {
            final int noteStart = text.append("\n").length();
            text.append("\u24D8 ").append(note);
            text.setSpan(new ForegroundColorSpan((foreground & 0x00FFFFFF) | 0xB3000000), noteStart,
                    text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            text.setSpan(new RelativeSizeSpan(0.9f), noteStart, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        // Wrapped lines of an item start under its text, not under the bullet.
        Paint bulletPaint = new Paint();
        bulletPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16,
                Resources.getSystem().getDisplayMetrics()));
        final int bulletIndent = Math.round(bulletPaint.measureText("\u2022 "));
        for (String line : changelog.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.chars().allMatch(c -> c == '\u2500')) continue;
            final boolean heading = !line.startsWith("\u2022");
            // A blank line before every section, a short gap between a rule and its items.
            text.append(heading ? "\n\n" : "\n");
            final int start = text.length();
            text.append(heading ? localizedHeading(line) : line);
            if (!heading) {
                text.setSpan(new LeadingMarginSpan.Standard(0, bulletIndent), start, text.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                final int end = text.length();
                text.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new RelativeSizeSpan(1.15f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new RuleSpan(ruleColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                final int gap = text.length();
                text.append("\n ");
                text.setSpan(new RelativeSizeSpan(0.4f), gap, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return text;
    }

    /** Draws a thin line along the bottom of a heading line, across the full width. */
    private static final class RuleSpan implements LineBackgroundSpan {
        private final int color;

        RuleSpan(int color) {
            this.color = color;
        }

        @Override
        public void drawBackground(Canvas canvas, Paint paint, int left, int right, int top,
                                   int baseline, int bottom, CharSequence text, int start, int end,
                                   int lineNumber) {
            final int oldColor = paint.getColor();
            final Paint.Style oldStyle = paint.getStyle();
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
            final float height = Math.max(1, Dim.dp(1));
            final float y = bottom - height;
            canvas.drawRect(left, y, right, bottom, paint);
            paint.setColor(oldColor);
            paint.setStyle(oldStyle);
        }
    }

    /**
     * "✨ New features", "🌟 Mod features" and "🔧 Other improvements" in the language of the app,
     * other headings as they are.
     */
    private static String localizedHeading(String heading) {
        if (heading.startsWith("\u2728")) return "\u2728 " + str("morphe_update_heading_features");
        if (heading.startsWith("\uD83C\uDF1F")) return "\uD83C\uDF1F " + str("morphe_update_heading_mod_features");
        if (heading.startsWith("\uD83D\uDD27")) return "\uD83D\uDD27 " + str("morphe_update_heading_improvements");
        return heading;
    }

    /**
     * Changelog in the app language, then English, then the default changelog.
     */
    private static String localizedChangelog(Activity activity, JSONObject changelogs, String fallback) {
        if (changelogs != null) {
            String language = activityLanguage(activity);
            // Russian is also the closest choice for these languages.
            if (language.equals("uk") || language.equals("be") || language.equals("kk")) {
                if (!changelogs.has(language)) language = "ru";
            }
            String text = changelogs.optString(language);
            if (text.isEmpty()) text = changelogs.optString("en");
            if (!text.isEmpty()) return text;
        }
        return fallback;
    }

    private static String activityLanguage(Activity activity) {
        try {
            return activity.getResources().getConfiguration()
                    .getLocales().get(0).getLanguage();
        } catch (Exception ex) {
            return java.util.Locale.getDefault().getLanguage();
        }
    }

    private static void openUrl(Activity activity, String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open " + url, ex);
        }
    }
}
