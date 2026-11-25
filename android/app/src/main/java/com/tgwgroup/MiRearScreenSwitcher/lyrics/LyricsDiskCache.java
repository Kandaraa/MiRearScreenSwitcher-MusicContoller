package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.content.Context;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two-tier synced lyrics cache:
 * - In-memory LRU (20 tracks) + 5-minute negative cache (never written to disk)
 * - Persistent JSON disk cache under {@code filesDir/mrss_lyrics/<md5(trackKey)>.json}
 *   with 200-file LRU eviction, ±5s fuzzy duration acceptance, and quality downgrade protection
 *   (never overwrites a cached WORD entry with LINE or PLAIN).
 */
public final class LyricsDiskCache {
    private static final String CACHE_DIR_NAME = "mrss_lyrics";
    private static final int MEMORY_CACHE_MAX_ENTRIES = 20;
    private static final int DISK_CACHE_MAX_FILES = 200;
    private static final long DURATION_TOLERANCE_MS = 5000L;
    private static final long NEGATIVE_CACHE_TTL_MS = 300_000L; // 5 minutes

    private final File cacheDir;
    private final Object lock = new Object();

    private final LinkedHashMap<String, SyncedLyrics> memoryLru =
            new LinkedHashMap<String, SyncedLyrics>(MEMORY_CACHE_MAX_ENTRIES + 2, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SyncedLyrics> eldest) {
                    return size() > MEMORY_CACHE_MAX_ENTRIES;
                }
            };

    private final ConcurrentHashMap<String, Long> negativeCacheExpiryMs = new ConcurrentHashMap<>();

    public LyricsDiskCache(Context context) {
        this(new File(context.getApplicationContext().getFilesDir(), CACHE_DIR_NAME));
    }

    LyricsDiskCache(File cacheDir) {
        this.cacheDir = cacheDir;
    }

    public boolean isNegativelyCached(String trackKey) {
        if (trackKey == null || trackKey.isEmpty()) return false;
        Long expiry = negativeCacheExpiryMs.get(trackKey);
        if (expiry == null) return false;
        long now = monotonicNowMs();
        if (now < expiry) {
            return true;
        }
        negativeCacheExpiryMs.remove(trackKey, expiry);
        return false;
    }

    public void putNegative(String trackKey) {
        if (trackKey == null || trackKey.isEmpty()) return;
        // Never allow a negative entry to shadow an already cached valid track
        if (get(trackKey, 0L) != null) return;
        negativeCacheExpiryMs.put(trackKey, monotonicNowMs() + NEGATIVE_CACHE_TTL_MS);
    }

    public void clearNegative(String trackKey) {
        if (trackKey != null) {
            negativeCacheExpiryMs.remove(trackKey);
        }
    }

    public SyncedLyrics get(String trackKey, long requestedDurationMs) {
        if (trackKey == null || trackKey.isEmpty()) {
            return null;
        }

        synchronized (lock) {
            SyncedLyrics mem = memoryLru.get(trackKey);
            if (mem != null && isDurationCompatible(mem.durationMs, requestedDurationMs)) {
                return mem.withSource(SyncedLyrics.SourceProvider.CACHE);
            }
        }

        File file = getCacheFile(trackKey);
        if (file == null || !file.isFile()) {
            return null;
        }

        try {
            String rawJson = readUtf8File(file);
            if (rawJson == null || rawJson.isEmpty()) {
                return null;
            }
            SyncedLyrics parsed = SyncedLyrics.fromJson(new JSONObject(rawJson));
            if (parsed == null) {
                return null;
            }
            if (!isDurationCompatible(parsed.durationMs, requestedDurationMs)) {
                return null;
            }
            // Touch mtime for LRU ordering
            try {
                //noinspection ResultOfMethodCallIgnored
                file.setLastModified(System.currentTimeMillis());
            } catch (Throwable ignored) {}

            synchronized (lock) {
                memoryLru.put(trackKey, parsed);
            }
            return parsed.withSource(SyncedLyrics.SourceProvider.CACHE);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public void put(SyncedLyrics lyrics) {
        if (lyrics == null || lyrics.trackKey.isEmpty()) {
            return;
        }
        negativeCacheExpiryMs.remove(lyrics.trackKey);

        synchronized (lock) {
            SyncedLyrics existingMem = memoryLru.get(lyrics.trackKey);
            if (existingMem != null && isHigherQuality(existingMem, lyrics)) {
                return;
            }
        }

        File file = getCacheFile(lyrics.trackKey);
        if (file != null && file.isFile()) {
            try {
                String existingRaw = readUtf8File(file);
                if (existingRaw != null && !existingRaw.isEmpty()) {
                    SyncedLyrics existingDisk = SyncedLyrics.fromJson(new JSONObject(existingRaw));
                    if (existingDisk != null
                            && isDurationCompatible(existingDisk.durationMs, lyrics.durationMs)
                            && isHigherQuality(existingDisk, lyrics)) {
                        synchronized (lock) {
                            memoryLru.put(lyrics.trackKey, existingDisk);
                        }
                        return;
                    }
                }
            } catch (Throwable ignored) {}
        }

        synchronized (lock) {
            memoryLru.put(lyrics.trackKey, lyrics);
        }

        if (file == null) return;
        try {
            if (!cacheDir.exists() && !cacheDir.mkdirs()) {
                return;
            }
            String serialized = lyrics.toJson().toString();
            File tmp = new File(cacheDir, file.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(serialized.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(serialized.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            pruneDiskCacheIfNeeded();
        } catch (Throwable ignored) {}
    }

    public static boolean isDurationCompatible(long cachedDurationMs, long requestedDurationMs) {
        if (requestedDurationMs <= 0L || cachedDurationMs <= 0L) {
            return true;
        }
        return Math.abs(cachedDurationMs - requestedDurationMs) <= DURATION_TOLERANCE_MS;
    }

    private static boolean isHigherQuality(SyncedLyrics existing, SyncedLyrics incoming) {
        int existingRank = qualityRank(existing);
        int incomingRank = qualityRank(incoming);
        return existingRank > incomingRank;
    }

    private static int qualityRank(SyncedLyrics lyrics) {
        if (lyrics == null) return 0;
        if (lyrics.source == SyncedLyrics.SourceProvider.CUSTOM_LOCAL) return 4;
        if (lyrics.isInstrumental) return 2;
        switch (lyrics.syncLevel) {
            case WORD:
                return 3;
            case LINE:
                return 2;
            case PLAIN:
            default:
                return 1;
        }
    }

    private void pruneDiskCacheIfNeeded() {
        try {
            File[] files = cacheDir.listFiles((dir, name) -> name.endsWith(".json"));
            if (files == null || files.length <= DISK_CACHE_MAX_FILES) {
                return;
            }
            Arrays.sort(files, Comparator.comparingLong(File::lastModified));
            int toDelete = files.length - DISK_CACHE_MAX_FILES;
            for (int i = 0; i < toDelete; i++) {
                //noinspection ResultOfMethodCallIgnored
                files[i].delete();
            }
        } catch (Throwable ignored) {}
    }

    private File getCacheFile(String trackKey) {
        String hash = md5Hex(trackKey);
        if (hash == null || hash.isEmpty()) return null;
        return new File(cacheDir, hash + ".json");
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

    static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static long monotonicNowMs() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            return System.currentTimeMillis();
        }
    }
}
