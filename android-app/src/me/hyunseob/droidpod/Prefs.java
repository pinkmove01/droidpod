package me.hyunseob.droidpod;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What the user has set, as it is kept in SharedPreferences, and the values
 * among it that must never be read off DroidPod's own screen.
 */
final class Prefs {
    private static final String TAG = "DroidPod";

    public static final String PREFS = "droidpod_prefs";
    public static final String KEY_HOSTNAME = "ts_hostname";
    public static final String KEY_AUTHKEY = "ts_authkey";
    public static final String KEY_PAIRING_CODE = "pairing_code";
    /** Kill switch: while true, nothing remote reaches the phone. Survives restarts. */
    public static final String KEY_PAUSED = "paused";
    /** Sensitive App Guard, on unless the user turns it off. */
    public static final String KEY_SENSITIVE_GUARD = "sensitive_guard";
    /** The owner's protected apps, as {@link SensitiveApps#of} reads them. */
    static final String KEY_GUARD_APPS = "guard_apps";
    /** On-screen edge glow, status label and agent cursor while an agent controls the phone, on by default. */
    public static final String KEY_SHOW_OVERLAY = "show_overlay";
    private static final String KEY_KEEP_SCREEN_ON = "keep_screen_on";
    /** How the MCP endpoint is served: {@link #MODE_FUNNEL} (default) or {@link #MODE_TAILNET}. */
    public static final String KEY_NETWORK_MODE = "network_mode";
    public static final String MODE_FUNNEL = "funnel";
    public static final String MODE_TAILNET = "tailnet";
    /** Where new notifications are pushed. Empty means the webhook is off. */
    public static final String KEY_WEBHOOK_URL = "webhook_url";
    /** Optional HMAC-SHA256 signing secret for webhook bodies. */
    public static final String KEY_WEBHOOK_SECRET = "webhook_secret";
    /** Optional comma-separated package filter; empty pushes every app the guard allows. */
    public static final String KEY_WEBHOOK_PACKAGES = "webhook_packages";
    public static final String DEFAULT_HOSTNAME = "droidpod";
    /** Set by MainActivity once the initial 5-step setup has completed at least once. */
    public static final String KEY_SETUP_COMPLETED = "setup_completed_once";
    /** Set when the user requests a Tailscale node reset; cleared only after tsnet state is deleted. */
    static final String KEY_PENDING_TS_RESET = "pending_ts_reset";
    static final String KEY_LAST_EXIT_TS = "last_seen_exit_ts";
    /** Continuous auto-click watcher, off until the owner turns it on. */
    public static final String KEY_AUTO_CLICK_ENABLED = "auto_click_enabled";
    /** One word, or several separated by commas, whose button is tapped when it appears. */
    public static final String KEY_AUTO_CLICK_TEXT = "auto_click_text";
    /** Optional comma-separated package filter; empty means every app the guard allows. */
    public static final String KEY_AUTO_CLICK_PACKAGE = "auto_click_package";
    /** Minimum milliseconds between two auto-clicks. */
    public static final String KEY_AUTO_CLICK_COOLDOWN_MS = "auto_click_cooldown_ms";
    /** Passenger announcement, off until the owner turns it on. */
    public static final String KEY_ANNOUNCEMENT_ENABLED = "announcement_enabled";
    /** Seconds to wait after route guidance starts before announcing. */
    public static final String KEY_ANNOUNCEMENT_DELAY_SECONDS = "announcement_delay_seconds";
    /** The announcement text with {dest} and {eta} placeholders, used when the bundled voice is off. */
    public static final String KEY_ANNOUNCEMENT_TEMPLATE = "announcement_template";
    /** Whether the bundled studio voice MP3s are played instead of TextToSpeech, on by default. */
    public static final String KEY_ANNOUNCEMENT_VOICE = "announcement_voice";
    /** Whether the arrival announcement (하차 안내) is included, on by default. */
    public static final String KEY_ANNOUNCEMENT_ARRIVAL = "announcement_arrival";
    /** Local read-only HUD relay for the back-seat tablet (port 18480), on by default. */
    public static final String KEY_HUD_ENABLED = "hud_enabled";
    /** Whether the app asks GitHub once a day for a newer release, on by default. */
    static final String KEY_UPDATE_CHECKS = "update_checks";
    /** Whether a paired client with control access may start an update, on by default. */
    static final String KEY_AGENT_UPDATES = "agent_updates";
    /** What the last check found: a version newer than the app had then, or empty. */
    static final String KEY_UPDATE_LATEST = "update_latest";
    static final String KEY_UPDATE_CHECKED_AT = "update_checked_at";
    /** The version the user was last notified about, so each is announced once. */
    static final String KEY_UPDATE_NOTIFIED = "update_notified";
    /** The version that handed an update to Android's installer, so the next start can say that it worked. */
    static final String KEY_UPDATE_FROM = "update_from";
    private static volatile Pattern pairingCodePattern;
    /** The saved webhook URL and signing secret, blanked out of DroidPod's own screen like the code. */
    private static volatile String[] webhookRedactions = new String[0];

    /** The 6-digit code a client must enter on the OAuth consent page. Created on first use. */
    public static String getPairingCode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (Prefs.class) {
            String code = sp.getString(KEY_PAIRING_CODE, "");
            if (code.length() != 6) {
                code = newPairingCode();
                sp.edit().putString(KEY_PAIRING_CODE, code).apply();
            }
            rememberForRedaction(code);
            return code;
        }
    }

    /** Replaces the pairing code. tsfunnel reads it per approval, so this needs no restart. */
    public static String rotatePairingCode(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (Prefs.class) {
            String code = newPairingCode();
            sp.edit().putString(KEY_PAIRING_CODE, code).apply();
            rememberForRedaction(code);
            return code;
        }
    }

    private static String newPairingCode() {
        return String.format(Locale.US, "%06d", new SecureRandom().nextInt(1_000_000));
    }

    /**
     * Every caller that can put the code on screen gets it from the two
     * methods above, so the pattern is always in place before the code is.
     */
    private static void rememberForRedaction(String code) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < code.length(); i++) {
            // Digits may be grouped or spaced out on screen ("123 456").
            if (i > 0) re.append("[\\s\\p{Z}\\p{Pd}._]*");
            re.append(code.charAt(i));
        }
        pairingCodePattern = Pattern.compile(re.toString());
    }

    /**
     * Blanks the pairing code out of text read from DroidPod's own screen. A
     * remote client that could read the code could pass it on and let someone
     * else pair, so no tool result may ever contain it.
     */
    public static String redactPairingCode(String s) {
        Pattern p = pairingCodePattern;
        if (p == null || s == null || s.isEmpty()) return s;
        return p.matcher(s).replaceAll("[hidden]");
    }

    /**
     * Everything that must not be read off DroidPod's own screen: the pairing
     * code, and the webhook URL and signing secret. A webhook URL often carries
     * a token of its own, and the secret lets its holder forge deliveries.
     */
    public static String redactOwnSecrets(String s) {
        if (s == null || s.isEmpty()) return s;
        for (String secret : webhookRedactions) {
            if (s.contains(secret)) s = s.replace(secret, "[hidden]");
        }
        return redactPairingCode(s);
    }

    public static String networkMode(Context ctx) {
        String mode = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_NETWORK_MODE, MODE_FUNNEL);
        return MODE_TAILNET.equals(mode) ? MODE_TAILNET : MODE_FUNNEL;
    }

    public static boolean isPaused(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PAUSED, false);
    }

    static boolean isPendingTsReset(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PENDING_TS_RESET, false);
    }

    static boolean setPendingTsReset(Context ctx, boolean pending) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (pending) ed.putBoolean(KEY_PENDING_TS_RESET, true);
        else ed.remove(KEY_PENDING_TS_RESET);
        return ed.commit();
    }

    public static boolean sensitiveGuardEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SENSITIVE_GUARD, true);
    }

    public static void setSensitiveGuard(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SENSITIVE_GUARD, enabled).apply();
        Log.i(TAG, "sensitive_guard=" + enabled);
    }

    /**
     * The protected apps: only the owner's saved rules. Read for
     * every check and never kept by a caller for longer than one pass, so a
     * change counts at once and a fresh process cannot check without it.
     */
    static SensitiveApps sensitiveApps(Context ctx) {
        return SensitiveApps.of(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_GUARD_APPS, ""));
    }

    /** Saves the list and brings what was worked out from the old one up to date. Only the app's own screen calls this. */
    static void saveSensitiveApps(Context ctx, SensitiveApps list) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_GUARD_APPS, list.saved).commit();
        NotificationBridgeService.protectedAppsChanged(ctx);
        PhoneAccessibilityService.clearScreenshotsNow();
        // Numbers only: which apps someone protects says a lot about them.
        Log.i(TAG, "guard_apps added=" + list.added().size() + " allowed=" + list.allowed().size());
    }

    public static boolean showOverlayEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SHOW_OVERLAY, true);
    }

    public static void setShowOverlay(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SHOW_OVERLAY, enabled).apply();
        Log.i(TAG, "show_overlay=" + enabled);
        if (!enabled) PhoneAccessibilityService.hideOverlayNow();
    }

    static boolean keepScreenOn(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_KEEP_SCREEN_ON, true);
    }

    static void setKeepScreenOn(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply();
        if (!enabled) PhoneAccessibilityService.releaseScreenHold();
    }

    public static boolean autoClickEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_CLICK_ENABLED, false);
    }

    /** The words to watch for, as saved; {@link AutoClick#DEFAULT_TEXT} until the owner saves another. */
    public static String autoClickText(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_AUTO_CLICK_TEXT, AutoClick.DEFAULT_TEXT);
    }

    /** Optional package filter, as saved; empty means any app the guard allows. */
    public static String autoClickPackage(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_AUTO_CLICK_PACKAGE, "");
    }

    static long autoClickCooldownMs(Context ctx) {
        return AutoClick.normalizeCooldown(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_AUTO_CLICK_COOLDOWN_MS, AutoClick.DEFAULT_COOLDOWN_MS));
    }

    /** Saves the watcher's settings. Only the app's own screen calls this, so no client can turn it on. */
    static void saveAutoClick(Context ctx, boolean enabled, String text, String packages) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String cleanText = AutoClick.normalizeText(text);
        String cleanPackages = AutoClick.normalizePackages(packages);
        long cooldown = AutoClick.normalizeCooldown(sp.getLong(KEY_AUTO_CLICK_COOLDOWN_MS, AutoClick.DEFAULT_COOLDOWN_MS));
        sp.edit()
                .putBoolean(KEY_AUTO_CLICK_ENABLED, enabled)
                .putString(KEY_AUTO_CLICK_TEXT, cleanText)
                .putString(KEY_AUTO_CLICK_PACKAGE, cleanPackages)
                .putLong(KEY_AUTO_CLICK_COOLDOWN_MS, cooldown)
                .apply();
        // Neither the watched words nor the package names go to logcat: counts only.
        Log.i(TAG, "auto_click=" + (enabled ? "on" : "off") + " keywords=" + AutoClick.keywords(cleanText).size()
                + " filtered=" + !AutoClick.packages(cleanPackages).isEmpty());
    }

    public static boolean announcementEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ANNOUNCEMENT_ENABLED, false);
    }

    /** Seconds after guidance starts before the announcement, in range; {@link Announcement#DEFAULT_DELAY_SECONDS} by default. */
    public static int announcementDelaySeconds(Context ctx) {
        return Announcement.normalizeDelaySeconds(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_ANNOUNCEMENT_DELAY_SECONDS, Announcement.DEFAULT_DELAY_SECONDS));
    }

    /** The saved announcement text; {@link Announcement#DEFAULT_TEMPLATE} until the owner saves another. */
    public static String announcementTemplate(Context ctx) {
        return Announcement.normalizeTemplate(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ANNOUNCEMENT_TEMPLATE, Announcement.DEFAULT_TEMPLATE));
    }

    /** Whether the bundled studio voice MP3s are used, true until the owner turns them off. */
    public static boolean announcementVoiceEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ANNOUNCEMENT_VOICE, true);
    }

    /** Whether the arrival announcement is played too, true until the owner turns it off. */
    public static boolean announcementArrivalEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ANNOUNCEMENT_ARRIVAL, true);
    }

    /** Saves the announcement settings, keeping the current voice and arrival switches. */
    static void saveAnnouncement(Context ctx, boolean enabled, int delaySeconds, String template) {
        saveAnnouncement(ctx, enabled, delaySeconds, template,
                announcementVoiceEnabled(ctx), announcementArrivalEnabled(ctx));
    }

    /** Saves the announcement settings. Only the app's own screen calls this, so no client can turn it on. */
    static void saveAnnouncement(Context ctx, boolean enabled, int delaySeconds, String template,
            boolean voice, boolean arrival) {
        int delay = Announcement.normalizeDelaySeconds(delaySeconds);
        String clean = Announcement.normalizeTemplate(template);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ANNOUNCEMENT_ENABLED, enabled)
                .putInt(KEY_ANNOUNCEMENT_DELAY_SECONDS, delay)
                .putString(KEY_ANNOUNCEMENT_TEMPLATE, clean)
                .putBoolean(KEY_ANNOUNCEMENT_VOICE, voice)
                .putBoolean(KEY_ANNOUNCEMENT_ARRIVAL, arrival)
                .apply();
        // The template itself stays out of logcat: whether it is the default and the delay are enough.
        Log.i(TAG, "announcement=" + (enabled ? "on" : "off") + " delay_s=" + delay
                + " template=" + (Announcement.DEFAULT_TEMPLATE.equals(clean) ? "default" : "custom")
                + " voice=" + (voice ? "on" : "off") + " arrival=" + (arrival ? "on" : "off"));
        if (!enabled) {
            PhoneAccessibilityService.cancelAnnouncementNow();
            AnnouncementPlayer.stop();
        }
    }

    /** Whether the tablet HUD relay is served on port 18480, on until the owner turns it off. */
    public static boolean hudEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_HUD_ENABLED, true);
    }

    /** Saves the HUD relay switch. Only the app's own screen calls this. */
    public static void setHudEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_HUD_ENABLED, enabled)
                .apply();
        Log.i(TAG, "hud_enabled=" + enabled);
        PhoneAccessibilityService.hudSettingChanged();
    }

    static boolean updateChecksEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_UPDATE_CHECKS, true);
    }

    static void setUpdateChecks(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_UPDATE_CHECKS, enabled).apply();
        Log.i(TAG, "update_checks=" + enabled);
    }

    static boolean agentUpdatesEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AGENT_UPDATES, true);
    }

    /** Only the app's own screen calls this, so no client can give itself the right. */
    static void setAgentUpdates(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AGENT_UPDATES, enabled).commit();
        Log.i(TAG, "agent_updates=" + enabled);
        if (!enabled) Updater.cancelAgentUpdate(null);
    }

    public static String webhookUrl(Context ctx) {
        return webhookPref(ctx, KEY_WEBHOOK_URL);
    }

    public static String webhookSecret(Context ctx) {
        return webhookPref(ctx, KEY_WEBHOOK_SECRET);
    }

    public static String webhookPackages(Context ctx) {
        return webhookPref(ctx, KEY_WEBHOOK_PACKAGES);
    }

    /** Every read refreshes the redaction list, so it is in place before a value can reach the screen. */
    private static String webhookPref(Context ctx, String key) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        rememberWebhookForRedaction(sp.getString(KEY_WEBHOOK_URL, ""), sp.getString(KEY_WEBHOOK_SECRET, ""));
        return sp.getString(key, "");
    }

    private static void rememberWebhookForRedaction(String url, String secret) {
        List<String> out = new ArrayList<>();
        // Anything shorter would blank ordinary words out of the tree.
        if (url.length() >= 4) out.add(url);
        if (secret.length() >= 4) out.add(secret);
        webhookRedactions = out.toArray(new String[0]);
    }

    /** Whether url is something the webhook can be pointed at. The real checks run in tsfunnel. */
    public static boolean looksLikeWebhookUrl(String url) {
        Uri u = Uri.parse(url);
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.US);
        return ("http".equals(scheme) || "https".equals(scheme)) && u.getHost() != null && !u.getHost().isEmpty();
    }

    public static void saveWebhook(Context ctx, String url, String secret, String packages) {
        StringBuilder filter = new StringBuilder();
        for (String pkg : packages.split("[,\\s]+")) {
            if (pkg.isEmpty()) continue;
            if (filter.length() > 0) filter.append(", ");
            filter.append(pkg);
        }
        rememberWebhookForRedaction(url, secret);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_WEBHOOK_URL, url)
                .putString(KEY_WEBHOOK_SECRET, secret)
                .putString(KEY_WEBHOOK_PACKAGES, filter.toString())
                .commit();
        BridgeState.update(bs -> {
            bs.webhookLast = "";
            bs.webhookLastOk = true;
        });
        // Never the URL or the secret: logcat is readable over adb.
        Log.i(TAG, "webhook " + (url.isEmpty() ? "off" : "saved") + " signed=" + !secret.isEmpty()
                + " filtered=" + (filter.length() > 0));
    }

    private Prefs() {
    }
}
