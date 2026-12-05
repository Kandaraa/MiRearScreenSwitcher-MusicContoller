package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Per-(trackKey, packageName, roundedDurationSec) sync offset store for calibrating
 * YouTube Music Video intros/outros independently from studio audio players (Spotify, YT Music).
 * Persists as JSON at {@code filesDir/mrss_lyrics/offsets.json} with a 300-entry LRU cap.
 */
public final class LyricsOffsetStore {
    private static final String SUBDIR_NAME = "mrss_lyrics";
    private static final String OFFSETS_FILENAME = "offsets.json";
    private static final int MAX_ENTRIES = 300;
    private static final long AUTO_OFFSET_MIN_DELTA_MS = 6000L;
    private static final long AUTO_OFFSET_MAX_DELTA_MS = 90_000L;

    public static final class OffsetResolution {
        public final long offsetMs;
        public final long suggestedOffsetMs;
        public final boolean isAutoDetected;
        public final boolean isUserCalibrated;
        public final long durationDeltaMs;

        public OffsetResolution(
                long offsetMs,
                boolean isAutoDetected,
                boolean isUserCalibrated,
                long durationDeltaMs) {
            this(offsetMs, isAutoDetected ? durationDeltaMs : offsetMs,
                    isAutoDetected, isUserCalibrated, durationDeltaMs);
        }

        public OffsetResolution(
                long offsetMs,
                long suggestedOffsetMs,
                boolean isAutoDetected,
                boolean isUserCalibrated,
                long durationDeltaMs) {
            this.offsetMs = offsetMs;
            this.suggestedOffsetMs = suggestedOffsetMs;
            this.isAutoDetected = isAutoDetected;
            this.isUserCalibrated = isUserCalibrated;
            this.durationDeltaMs = durationDeltaMs;
        }
    }

    private static final class SavedRecord {
        final long offsetMs;
        final boolean userCalibrated;
        long lastUsedMs;

        SavedRecord(long offsetMs, boolean userCalibrated, long lastUsedMs) {
            this.offsetMs = offsetMs;
            this.userCalibrated = userCalibrated;
            this.lastUsedMs = lastUsedMs;
        }
    }

    private static volatile LyricsOffsetStore defaultInstance;

    private final File storageFile;
    private final Object lock = new Object();
    private boolean loaded = false;
    private final Map<String, SavedRecord> records = new HashMap<>();

    public LyricsOffsetStore(Context context) {
        this(new File(new File(context.getApplicationContext().getFilesDir(), SUBDIR_NAME), OFFSETS_FILENAME));
    }

    LyricsOffsetStore(File storageFile) {
        this.storageFile = storageFile;
    }

    public static LyricsOffsetStore getInstance(Context context) {
        LyricsOffsetStore inst = defaultInstance;
        if (inst == null) {
            synchronized (LyricsOffsetStore.class) {
                inst = defaultInstance;
                if (inst == null) {
                    inst = new LyricsOffsetStore(context);
                    defaultInstance = inst;
                }
            }
        }
        return inst;
    }

    public static String buildOffsetKey(String trackKey, String packageName, long playerDurationMs) {
        String key = trackKey != null ? trackKey : "";
        String pkg = packageName != null ? packageName.trim().toLowerCase(Locale.ROOT) : "";
        long roundedSec = Math.round(Math.max(0L, playerDurationMs) / 1000.0);
        return key + "|" + pkg + "|" + roundedSec;
    }

    public static boolean isVideoPlayerPackage(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) {
            return false;
        }
        String pkg = packageName.trim().toLowerCase(Locale.ROOT);
        // Explicitly exclude YouTube Music (studio audio tracks, not music videos)
        if (pkg.contains("youtube.music") || pkg.contains("youtubemusic")) {
            return false;
        }
        return pkg.contains("youtube")
                || pkg.contains("vanced")
                || pkg.contains("revanced")
                || pkg.contains("newpipe")
                || pkg.contains("libretube")
                || pkg.contains("vimeo")
                || pkg.contains("tiktok")
                || pkg.contains("dailymotion");
    }

    public static OffsetResolution resolveOffset(
            Context ctx,
            String trackKey,
            String packageName,
            long playerDurationMs,
            SyncedLyrics lyrics,
            boolean isLikelyMusicVideo) {
        return getInstance(ctx).resolve(trackKey, packageName, playerDurationMs, lyrics, isLikelyMusicVideo);
    }

    public static void saveOffset(
            Context ctx,
            String trackKey,
            String packageName,
            long playerDurationMs,
            long offsetMs,
            boolean userCalibrated) {
        getInstance(ctx).save(trackKey, packageName, playerDurationMs, offsetMs, userCalibrated);
    }

    public static final class OffsetEntrySummary {
        public final String offsetKey;
        public final String trackKey;
        public final String displayTitle;
        public final String packageName;
        public final String appLabel;
        public final long offsetMs;
        public final long displayLeadMs;
        public final long updatedAtMs;

        public OffsetEntrySummary(
                String offsetKey,
                String trackKey,
                String displayTitle,
                String packageName,
                String appLabel,
                long offsetMs,
                long updatedAtMs) {
            this.offsetKey = offsetKey != null ? offsetKey : "";
            this.trackKey = trackKey != null ? trackKey : "";
            this.displayTitle = displayTitle != null ? displayTitle : "";
            this.packageName = packageName != null ? packageName : "";
            this.appLabel = appLabel != null ? appLabel : "Music";
            this.offsetMs = offsetMs;
            this.displayLeadMs = -offsetMs;
            this.updatedAtMs = Math.max(0L, updatedAtMs);
        }
    }

    public static int getSavedCount(Context ctx) {
        return getInstance(ctx).getSavedCount();
    }

    public static int clearAll(Context ctx) {
        return getInstance(ctx).clearAll();
    }

    public static List<OffsetEntrySummary> listEntries(Context ctx) {
        return getInstance(ctx).listEntries();
    }

    public static int deleteEntry(Context ctx, String offsetKey) {
        return getInstance(ctx).deleteEntry(offsetKey);
    }

    public int getSavedCount() {
        synchronized (lock) {
            ensureLoadedLocked();
            return records.size();
        }
    }

    /**
     * Lists all calibrated track offsets sorted most-recent-first.
     */
    public List<OffsetEntrySummary> listEntries() {
        List<OffsetEntrySummary> result = new ArrayList<>();
        synchronized (lock) {
            ensureLoadedLocked();
            for (Map.Entry<String, SavedRecord> entry : records.entrySet()) {
                String key = entry.getKey();
                SavedRecord rec = entry.getValue();
                if (key == null || rec == null) continue;
                ParsedOffsetKey parsed = parseOffsetKey(key);
                result.add(new OffsetEntrySummary(
                        key,
                        parsed.trackKey,
                        formatDisplayTitleFromTrackKey(parsed.trackKey),
                        parsed.packageName,
                        formatFriendlyAppLabel(parsed.packageName),
                        rec.offsetMs,
                        rec.lastUsedMs));
            }
        }
        Collections.sort(result, (a, b) -> Long.compare(b.updatedAtMs, a.updatedAtMs));
        return result;
    }

    /**
     * Removes a single saved sync offset by {@code offsetKey} and persists changes to disk.
     */
    public int deleteEntry(String offsetKey) {
        synchronized (lock) {
            ensureLoadedLocked();
            if (offsetKey != null && records.remove(offsetKey) != null) {
                if (records.isEmpty()) {
                    try {
                        if (storageFile != null && storageFile.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            storageFile.delete();
                        }
                    } catch (Throwable ignored) {}
                } else {
                    persistLocked();
                }
            }
            return records.size();
        }
    }

    private static final class ParsedOffsetKey {
        final String trackKey;
        final String packageName;

        ParsedOffsetKey(String trackKey, String packageName) {
            this.trackKey = trackKey;
            this.packageName = packageName;
        }
    }

    private static ParsedOffsetKey parseOffsetKey(String offsetKey) {
        // Format: "<artist>|<title>|<packageName>|<roundedSec>" (trackKey itself may contain '|')
        int lastSep = offsetKey.lastIndexOf('|');
        if (lastSep <= 0) {
            return new ParsedOffsetKey(offsetKey, "");
        }
        int prevSep = offsetKey.lastIndexOf('|', lastSep - 1);
        if (prevSep <= 0) {
            return new ParsedOffsetKey(offsetKey.substring(0, lastSep), "");
        }
        String trackKey = offsetKey.substring(0, prevSep);
        String pkg = offsetKey.substring(prevSep + 1, lastSep);
        return new ParsedOffsetKey(trackKey, pkg);
    }

    public static String formatDisplayTitleFromTrackKey(String trackKey) {
        if (trackKey == null || trackKey.trim().isEmpty()) {
            return "Unknown Track";
        }
        String raw = trackKey.trim();
        int sep = raw.indexOf('|');
        if (sep < 0) {
            return prettifyKeySegment(raw);
        }
        String artistPart = prettifyKeySegment(raw.substring(0, sep));
        String titlePart = prettifyKeySegment(raw.substring(sep + 1));
        if (!titlePart.isEmpty() && !artistPart.isEmpty()) {
            return titlePart + " — " + artistPart;
        }
        return !titlePart.isEmpty() ? titlePart : (!artistPart.isEmpty() ? artistPart : raw);
    }

    private static String prettifyKeySegment(String segment) {
        if (segment == null) return "";
        String trimmed = segment.trim();
        if (trimmed.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(trimmed.length());
        boolean capNext = true;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || c == '-' || c == '(' || c == '[') {
                sb.append(c);
                capNext = true;
            } else if (capNext && Character.isLowerCase(c)) {
                sb.append(Character.toTitleCase(c));
                capNext = false;
            } else {
                sb.append(c);
                capNext = false;
            }
        }
        return sb.toString();
    }

    public static String formatFriendlyAppLabel(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) {
            return "Music";
        }
        String pkg = packageName.trim().toLowerCase(Locale.ROOT);
        if (pkg.contains("youtube.music") || pkg.contains("youtubemusic")) return "YT Music";
        if (pkg.contains("youtube") || pkg.contains("vanced") || pkg.contains("revanced")) return "YouTube";
        if (pkg.contains("spotify")) return "Spotify";
        if (pkg.contains("apple.android.music")) return "Apple Music";
        if (pkg.contains("soundcloud")) return "SoundCloud";
        if (pkg.contains("deezer")) return "Deezer";
        if (pkg.contains("tidal")) return "TIDAL";
        if (pkg.contains("netease.cloudmusic")) return "NetEase";
        if (pkg.contains("qqmusic")) return "QQ Music";
        if (pkg.contains("miui.player") || pkg.contains("xiaomi.music")) return "Mi Music";
        if (pkg.contains("tiktok") || pkg.contains("musically")) return "TikTok";
        if (pkg.contains("chrome") || pkg.contains("firefox") || pkg.contains("brave")) return "Browser";
        int lastDot = pkg.lastIndexOf('.');
        String tail = (lastDot >= 0 && lastDot + 1 < pkg.length()) ? pkg.substring(lastDot + 1) : pkg;
        return prettifyKeySegment(tail);
    }

    public int clearAll() {
        synchronized (lock) {
            loaded = true;
            records.clear();
            try {
                if (storageFile != null && storageFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    storageFile.delete();
                }
            } catch (Throwable ignored) {}
            return records.size();
        }
    }

    public OffsetResolution resolve(
            String trackKey,
            String packageName,
            long playerDurationMs,
            SyncedLyrics lyrics,
            boolean isLikelyMusicVideo) {
        String offsetKey = buildOffsetKey(trackKey, packageName, playerDurationMs);
        synchronized (lock) {
            ensureLoadedLocked();
            SavedRecord saved = records.get(offsetKey);
            if (saved != null) {
                saved.lastUsedMs = System.currentTimeMillis();
                return new OffsetResolution(
                        saved.offsetMs, saved.offsetMs, false, saved.userCalibrated, saved.offsetMs);
            }
        }

        boolean isVideoContext = isLikelyMusicVideo || isVideoPlayerPackage(packageName);
        if (isVideoContext && lyrics != null && lyrics.durationMs > 0L) {
            long delta = playerDurationMs - lyrics.durationMs;
            if (delta > AUTO_OFFSET_MIN_DELTA_MS && delta <= AUTO_OFFSET_MAX_DELTA_MS) {
                long suggestedOffset = Math.round(delta / 500.0) * 500L;
                // Non-destructive default: keep offsetMs = 0L so outro-heavy official videos stay in sync,
                // while exposing suggestedOffsetMs for the subtle "Video +Xs · Sync" pill.
                return new OffsetResolution(0L, suggestedOffset, true, false, delta);
            }
        }

        return new OffsetResolution(0L, 0L, false, false, 0L);
    }

    public void save(
            String trackKey,
            String packageName,
            long playerDurationMs,
            long offsetMs,
            boolean userCalibrated) {
        String offsetKey = buildOffsetKey(trackKey, packageName, playerDurationMs);
        synchronized (lock) {
            ensureLoadedLocked();
            records.put(offsetKey, new SavedRecord(offsetMs, userCalibrated, System.currentTimeMillis()));
            pruneIfNeededLocked();
            persistLocked();
        }
    }

    private void ensureLoadedLocked() {
        if (loaded) return;
        loaded = true;
        if (storageFile == null || !storageFile.isFile()) return;
        try {
            String raw = readUtf8File(storageFile);
            if (raw == null || raw.trim().isEmpty()) return;
            JSONObject root = new JSONObject(raw);
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                JSONObject item = root.optJSONObject(k);
                if (item == null) continue;
                long offset = item.optLong("o", 0L);
                boolean userCal = item.optBoolean("u", false);
                long ts = item.optLong("t", 0L);
                records.put(k, new SavedRecord(offset, userCal, ts));
            }
        } catch (Throwable ignored) {}
    }

    private void pruneIfNeededLocked() {
        if (records.size() <= MAX_ENTRIES) return;
        List<Map.Entry<String, SavedRecord>> list = new ArrayList<>(records.entrySet());
        Collections.sort(list, Comparator.comparingLong(e -> e.getValue().lastUsedMs));
        int toRemove = records.size() - MAX_ENTRIES;
        for (int i = 0; i < toRemove; i++) {
            records.remove(list.get(i).getKey());
        }
    }

    private void persistLocked() {
        if (storageFile == null) return;
        try {
            File parent = storageFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return;
            }
            JSONObject root = new JSONObject();
            for (Map.Entry<String, SavedRecord> entry : records.entrySet()) {
                SavedRecord rec = entry.getValue();
                JSONObject item = new JSONObject();
                item.put("o", rec.offsetMs);
                item.put("u", rec.userCalibrated);
                item.put("t", rec.lastUsedMs);
                root.put(entry.getKey(), item);
            }
            byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
            File tmp = new File(parent, storageFile.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
                fos.flush();
            }
            if (!tmp.renameTo(storageFile)) {
                try (FileOutputStream fos = new FileOutputStream(storageFile)) {
                    fos.write(bytes);
                    fos.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Throwable ignored) {}
    }

    private static String readUtf8File(File file) throws Exception {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            return (!text.isEmpty() && text.charAt(0) == '\uFEFF') ? text.substring(1) : text;
        }
    }
}
