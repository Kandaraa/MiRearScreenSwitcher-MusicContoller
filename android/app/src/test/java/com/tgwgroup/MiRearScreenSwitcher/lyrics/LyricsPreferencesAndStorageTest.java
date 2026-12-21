package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.content.SharedPreferences;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Host-JVM unit tests covering KandaVerso preferences, disk cache integrity,
 * offset store bounds, and AudioEnergyAnalyzer cross-thread FFT locking.
 */
public class LyricsPreferencesAndStorageTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    // =========================================================================
    // 1. LyricsPreferences: Enum Parsing, Clamping, Mirroring & v2 Migration
    // =========================================================================

    @Test
    public void testPreferencesEnumParsingAndClamping() {
        assertEquals(LyricsMoodClassifier.MoodPreference.NEON_IMPACT,
                LyricsPreferences.parseMoodPreference(" neon_impact "));
        assertEquals(LyricsMoodClassifier.MoodPreference.KINETIC_POSTER,
                LyricsPreferences.parseMoodPreference("kinetic_poster"));
        assertEquals(LyricsMoodClassifier.MoodPreference.AUTO,
                LyricsPreferences.parseMoodPreference("unknown_mood"));
        assertEquals(LyricsMoodClassifier.MoodPreference.AUTO,
                LyricsPreferences.parseMoodPreference(null));

        assertEquals(LyricsPreferences.EdgeGlowStyle.SUBTLE,
                LyricsPreferences.parseEdgeGlowStyle("subtle"));
        assertEquals(LyricsPreferences.EdgeGlowStyle.BOLD,
                LyricsPreferences.parseEdgeGlowStyle("INVALID"));

        assertEquals(LyricsRepository.FetchMode.WAIT_FOR_BEST,
                LyricsPreferences.parseFetchMode("wait_for_best"));
        assertEquals(LyricsRepository.FetchMode.INSTANT_PROGRESSIVE,
                LyricsPreferences.parseFetchMode(""));

        // Clamping & NaN/Infinity safety
        assertEquals(-100f, LyricsPreferences.clampRingOffset(-999f), 0.001f);
        assertEquals(100f, LyricsPreferences.clampRingOffset(250f), 0.001f);
        assertEquals(0f, LyricsPreferences.clampRingOffset(Float.NaN), 0.001f);
        assertEquals(0f, LyricsPreferences.clampRingOffset(Float.POSITIVE_INFINITY), 0.001f);

        assertEquals(-60f, LyricsPreferences.clampRingSizeDelta(-120f), 0.001f);
        assertEquals(80f, LyricsPreferences.clampRingSizeDelta(150f), 0.001f);
        assertEquals(0f, LyricsPreferences.clampRingSizeDelta(Float.NaN), 0.001f);

        // Orientation mirroring
        assertEquals(18f, LyricsPreferences.effectiveRingOffsetX(18f, true), 0.001f);
        assertEquals(-18f, LyricsPreferences.effectiveRingOffsetX(18f, false), 0.001f);
        assertEquals(100f, LyricsPreferences.effectiveRingOffsetX(-140f, false), 0.001f);

        // Size delta expansion + minimum floor
        assertEquals(180f, LyricsPreferences.applyRingSizeDelta(100f, 80f), 0.001f);
        assertEquals(LyricsPreferences.MIN_CAMERA_RING_RADIUS_PX,
                LyricsPreferences.applyRingSizeDelta(30f, -60f), 0.001f);
    }

    @Test
    public void testPreferencesV2CameraRingMigrationRunsOnceOnly() {
        InMemorySharedPreferences prefs = new InMemorySharedPreferences();
        // Simulate legacy pre-v2 saved manual offsets
        prefs.edit()
                .putFloat(LyricsPreferences.KEY_TOP_RING_OFFSET_X, 14f)
                .putFloat(LyricsPreferences.KEY_TOP_RING_OFFSET_Y, -9f)
                .putFloat(LyricsPreferences.KEY_TOP_RING_SIZE_DELTA, 12f)
                .putFloat(LyricsPreferences.KEY_BOTTOM_RING_OFFSET_X, -7f)
                .putFloat(LyricsPreferences.KEY_BOTTOM_RING_OFFSET_Y, 11f)
                .putFloat(LyricsPreferences.KEY_BOTTOM_RING_SIZE_DELTA, 8f)
                .apply();

        // First load executes one-time migration back to 0px defaults
        LyricsPreferences.Snapshot migrated = LyricsPreferences.load(prefs);
        assertTrue(prefs.getBoolean(LyricsPreferences.KEY_CAMERA_RINGS_V2_MIGRATED, false));
        assertEquals(0f, migrated.topRingOffsetX, 0.001f);
        assertEquals(0f, migrated.topRingOffsetY, 0.001f);
        assertEquals(0f, migrated.topRingSizeDelta, 0.001f);
        assertEquals(0f, migrated.bottomRingOffsetX, 0.001f);
        assertEquals(0f, migrated.bottomRingOffsetY, 0.001f);
        assertEquals(0f, migrated.bottomRingSizeDelta, 0.001f);

        // Subsequent user updates via updateFromMap must persist and NOT be reset again
        Map<String, Object> updates = new HashMap<>();
        updates.put("moodPreference", "CYBER_PULSE");
        updates.put("edgeGlowStyle", "SUBTLE");
        updates.put("topRingOffsetX", 22.0);
        updates.put("bottomRingSizeDelta", 15.0);
        LyricsPreferences.Snapshot updated = LyricsPreferences.updateFromMap(prefs, updates);
        assertEquals(LyricsMoodClassifier.MoodPreference.CYBER_PULSE, updated.moodPreference);
        assertEquals(LyricsPreferences.EdgeGlowStyle.SUBTLE, updated.edgeGlowStyle);
        assertEquals(22f, updated.topRingOffsetX, 0.001f);
        assertEquals(15f, updated.bottomRingSizeDelta, 0.001f);

        LyricsPreferences.Snapshot reloaded = LyricsPreferences.load(prefs);
        assertEquals(22f, reloaded.topRingOffsetX, 0.001f);
        assertEquals(15f, reloaded.bottomRingSizeDelta, 0.001f);
    }

    // =========================================================================
    // 2. LyricsDiskCache: Downgrade Protection, LRU Pruning, Delete & Concurrency
    // =========================================================================

    @Test
    public void testDiskCacheDowngradeProtectionAndSingleEntryDelete() throws Exception {
        File cacheDir = tempFolder.newFolder("cache_downgrade");
        LyricsDiskCache cache = new LyricsDiskCache(cacheDir);
        String trackKey = "daft punk|get lucky";

        SyncedLyrics lineLyrics = makeSampleLyrics(
                trackKey, "Get Lucky", "Daft Punk", 248_000L,
                SyncedLyrics.SyncLevel.LINE, SyncedLyrics.SourceProvider.LRCLIB);
        SyncedLyrics wordLyrics = makeSampleLyrics(
                trackKey, "Get Lucky", "Daft Punk", 248_000L,
                SyncedLyrics.SyncLevel.WORD, SyncedLyrics.SourceProvider.LRC_RED);
        SyncedLyrics plainLyrics = makeSampleLyrics(
                trackKey, "Get Lucky", "Daft Punk", 248_000L,
                SyncedLyrics.SyncLevel.PLAIN, SyncedLyrics.SourceProvider.LYRICS_OVH);

        cache.put(lineLyrics);
        assertEquals(SyncedLyrics.SyncLevel.LINE, cache.get(trackKey, 248_000L).syncLevel);

        // Upgrade LINE -> WORD succeeds
        cache.put(wordLyrics);
        assertEquals(SyncedLyrics.SyncLevel.WORD, cache.get(trackKey, 248_000L).syncLevel);

        // Downgrade WORD -> LINE or PLAIN must be rejected (both in memory and fresh disk cache)
        cache.put(lineLyrics);
        cache.put(plainLyrics);
        assertEquals(SyncedLyrics.SyncLevel.WORD, cache.get(trackKey, 248_000L).syncLevel);

        LyricsDiskCache freshReader = new LyricsDiskCache(cacheDir);
        SyncedLyrics fromDisk = freshReader.get(trackKey, 248_000L);
        assertNotNull(fromDisk);
        assertEquals(SyncedLyrics.SyncLevel.WORD, fromDisk.syncLevel);

        // Single-entry delete removes from both memory and disk
        int remaining = cache.deleteEntry(trackKey);
        assertEquals(0, remaining);
        assertNull(cache.get(trackKey, 248_000L));
        assertNull(new LyricsDiskCache(cacheDir).get(trackKey, 248_000L));
    }

    @Test
    public void testDiskCacheLruEvictionPreservesOffsetsAndCustomDir() throws Exception {
        File cacheDir = tempFolder.newFolder("cache_lru");
        File offsetsFile = new File(cacheDir, "offsets.json");
        try (FileOutputStream fos = new FileOutputStream(offsetsFile)) {
            fos.write("{}".getBytes(StandardCharsets.UTF_8));
        }
        File customDir = new File(cacheDir, "custom");
        assertTrue(customDir.mkdirs());
        File customLrc = new File(customDir, "demo.lrc");
        try (FileOutputStream fos = new FileOutputStream(customLrc)) {
            fos.write("[00:01.00]Hello".getBytes(StandardCharsets.UTF_8));
        }

        LyricsDiskCache cache = new LyricsDiskCache(cacheDir);
        for (int i = 0; i < 205; i++) {
            String key = "artist" + i + "|song" + i;
            cache.put(makeSampleLyrics(
                    key, "Song " + i, "Artist " + i, 180_000L,
                    SyncedLyrics.SyncLevel.LINE, SyncedLyrics.SourceProvider.LRCLIB));
        }

        assertEquals(200, cache.getCachedCount());
        assertTrue(offsetsFile.isFile());
        assertTrue(customLrc.isFile());

        cache.clearAll();
        assertEquals(0, cache.getCachedCount());
        assertTrue("offsets.json must survive clearAll()", offsetsFile.isFile());
        assertTrue("custom/ overrides must survive clearAll()", customLrc.isFile());
    }

    @Test
    public void testDiskCacheConcurrentPutProducesCleanJsonWithoutLeftoverTempFiles() throws Exception {
        File cacheDir = tempFolder.newFolder("cache_concurrent");
        LyricsDiskCache cache = new LyricsDiskCache(cacheDir);
        final String trackKey = "weeknd|blinding lights";

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            final int worker = t;
            futures.add(pool.submit(() -> {
                try {
                    start.await(2, TimeUnit.SECONDS);
                    for (int i = 0; i < 15; i++) {
                        SyncedLyrics.SyncLevel level = (worker % 2 == 0)
                                ? SyncedLyrics.SyncLevel.WORD
                                : SyncedLyrics.SyncLevel.LINE;
                        cache.put(makeSampleLyrics(
                                trackKey, "Blinding Lights", "The Weeknd", 200_000L,
                                level, SyncedLyrics.SourceProvider.LRC_RED));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        LyricsDiskCache fresh = new LyricsDiskCache(cacheDir);
        SyncedLyrics loaded = fresh.get(trackKey, 200_000L);
        assertNotNull(loaded);
        assertEquals(SyncedLyrics.SyncLevel.WORD, loaded.syncLevel);

        File[] leftoverTmps = cacheDir.listFiles((dir, name) -> name.contains(".tmp"));
        assertTrue(leftoverTmps == null || leftoverTmps.length == 0);
    }

    // =========================================================================
    // 3. LyricsOffsetStore: Key Formatting, 300-Entry Cap & Single-Entry Delete
    // =========================================================================

    @Test
    public void testOffsetStoreKeyFormattingCapAndDelete() throws Exception {
        File storageFile = new File(tempFolder.newFolder("offsets"), "offsets.json");
        LyricsOffsetStore store = new LyricsOffsetStore(storageFile);

        String trackKey = "stromae|papaoutai";
        store.save(trackKey, "com.google.android.youtube", 232_000L, -1500L, true);

        List<LyricsOffsetStore.OffsetEntrySummary> entries = store.listEntries();
        assertEquals(1, entries.size());
        LyricsOffsetStore.OffsetEntrySummary first = entries.get(0);
        assertEquals(trackKey, first.trackKey);
        assertEquals("Papaoutai — Stromae", first.displayTitle);
        assertEquals("YouTube", first.appLabel);
        assertEquals(-1500L, first.offsetMs);
        assertEquals(1500L, first.displayLeadMs);

        // Reload from disk verifies persistence
        LyricsOffsetStore reloaded = new LyricsOffsetStore(storageFile);
        assertEquals(1, reloaded.getSavedCount());
        LyricsOffsetStore.OffsetResolution res = reloaded.resolve(
                trackKey, "com.google.android.youtube", 232_000L, null, true);
        assertEquals(-1500L, res.offsetMs);
        assertTrue(res.isUserCalibrated);

        // Single-entry delete
        assertEquals(0, reloaded.deleteEntry(first.offsetKey));
        assertFalse(storageFile.exists());

        // Cap enforcement at 300 entries
        for (int i = 0; i < 310; i++) {
            store.save("artist" + i + "|title" + i, "com.spotify.music", 180_000L + i * 1000L, 500L, true);
        }
        assertEquals(300, store.getSavedCount());
    }

    // =========================================================================
    // 4. AudioEnergyAnalyzer: Cross-Thread FFT Capture vs. Pause/Reset Safety
    // =========================================================================

    @Test
    public void testAudioEnergyAnalyzerConcurrentFftCaptureAndPauseDoesNotThrow() throws Exception {
        final AudioEnergyAnalyzer analyzer = new AudioEnergyAnalyzer(
                ctx -> true,
                listener -> new AudioEnergyAnalyzer.VisualizerHandle() {
                    private boolean enabled = true;

                    @Override
                    public boolean isEnabled() {
                        return enabled;
                    }

                    @Override
                    public boolean setEnabled(boolean e) {
                        enabled = e;
                        return true;
                    }

                    @Override
                    public void release() {
                        enabled = false;
                    }
                },
                () -> 1000L);

        final byte[] fft = new byte[256];
        for (int i = 2; i < 24; i += 2) {
            fft[i] = 90;
            fft[i + 1] = 45;
        }

        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CountDownLatch start = new CountDownLatch(1);
        Thread captureThread = new Thread(() -> {
            try {
                start.await(2, TimeUnit.SECONDS);
                for (int i = 0; i < 600; i++) {
                    analyzer.onRawFftCaptured(fft, 44_100_000, 1000L + i * 10L);
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        });
        Thread uiThread = new Thread(() -> {
            try {
                start.await(2, TimeUnit.SECONDS);
                AudioEnergySnapshot snap = new AudioEnergySnapshot();
                for (int i = 0; i < 300; i++) {
                    analyzer.updateFrame(1000L + i * 16L, i * 16L, true, null, 0, 0, 1f, snap);
                    if (i % 15 == 0) {
                        analyzer.pause();
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        });

        captureThread.start();
        uiThread.start();
        start.countDown();
        captureThread.join(5000L);
        uiThread.join(5000L);
        analyzer.release();

        assertNull("Concurrent FFT capture + pause must never throw", failure.get());
    }

    // =========================================================================
    // 5. KineticPosterRenderer: Mood Mapping, Hero Word Picking & Script Safety
    // =========================================================================

    @Test
    public void testKineticPosterMoodMappingAndHeroWordClassifier() {
        LyricsMoodClassifier classifier = new LyricsMoodClassifier();
        classifier.setPreference(LyricsMoodClassifier.MoodPreference.KINETIC_POSTER);
        assertEquals(KineticMood.KINETIC_POSTER, classifier.getCurrentMood());
        assertEquals(KineticMood.KINETIC_POSTER, classifier.classifyInitial(null, null));

        // Latin tokens uppercase cleanly; RTL Arabic & CJK remain untouched
        assertEquals("INCOGNITO", KineticPosterRenderer.formatPosterToken("incognito", false, false));
        assertEquals("مرحبا", KineticPosterRenderer.formatPosterToken("مرحبا", true, false));
        assertEquals("夜空", KineticPosterRenderer.formatPosterToken("夜空", false, true));

        // Connector detection & hero word selection prefers longest punch word over connectors
        assertTrue(KineticPosterRenderer.isConnectorToken("the"));
        assertFalse(KineticPosterRenderer.isConnectorToken("INCOGNITO"));

        KineticPosterRenderer.PosterWord[] words = new KineticPosterRenderer.PosterWord[4];
        String[] raw = {"in", "the", "INCOGNITO", "hat"};
        for (int i = 0; i < raw.length; i++) {
            words[i] = new KineticPosterRenderer.PosterWord();
            words[i].displayText = KineticPosterRenderer.formatPosterToken(raw[i], false, false);
            words[i].isConnector = KineticPosterRenderer.isConnectorToken(raw[i]);
        }
        assertEquals(2, KineticPosterRenderer.pickHeroWordIndex(words, words.length));

        // Scene selection covers all 5 scenes cleanly and never returns out-of-range
        for (int line = 0; line < 10; line++) {
            int s = KineticPosterRenderer.selectSceneStyle(line, line % 3 == 0);
            assertTrue(s >= 0 && s < KineticPosterRenderer.SCENE_COUNT);
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static SyncedLyrics makeSampleLyrics(
            String trackKey,
            String title,
            String artist,
            long durationMs,
            SyncedLyrics.SyncLevel level,
            SyncedLyrics.SourceProvider source) {
        SyncedLyrics.WordSpan w1 = new SyncedLyrics.WordSpan(
                "Hello", 1000L, 1500L, level != SyncedLyrics.SyncLevel.WORD, false);
        SyncedLyrics.WordSpan w2 = new SyncedLyrics.WordSpan(
                "world", 1500L, 2200L, level != SyncedLyrics.SyncLevel.WORD, false);
        List<SyncedLyrics.WordSpan> words = new ArrayList<>();
        words.add(w1);
        words.add(w2);
        SyncedLyrics.LyricLine line = new SyncedLyrics.LyricLine(
                0, 1000L, 2500L, "Hello world", words, false);
        return new SyncedLyrics(
                trackKey, title, artist, "Album", durationMs,
                level, source, false, Collections.singletonList(line));
    }

    private static final class InMemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> map = new HashMap<>();

        @Override
        public Map<String, ?> getAll() {
            return new HashMap<>(map);
        }

        @Override
        public String getString(String key, String defValue) {
            Object v = map.get(key);
            return (v instanceof String) ? (String) v : defValue;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = map.get(key);
            return (v instanceof Set) ? new HashSet<>((Set<String>) v) : defValues;
        }

        @Override
        public int getInt(String key, int defValue) {
            Object v = map.get(key);
            return (v instanceof Integer) ? (Integer) v : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object v = map.get(key);
            return (v instanceof Long) ? (Long) v : defValue;
        }

        @Override
        public float getFloat(String key, float defValue) {
            Object v = map.get(key);
            return (v instanceof Float) ? (Float) v : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object v = map.get(key);
            return (v instanceof Boolean) ? (Boolean) v : defValue;
        }

        @Override
        public boolean contains(String key) {
            return map.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> staged = new HashMap<>();
                private final Set<String> removals = new HashSet<>();
                private boolean clearAll = false;

                @Override
                public Editor putString(String key, String value) {
                    staged.put(key, value);
                    return this;
                }

                @Override
                public Editor putStringSet(String key, Set<String> values) {
                    staged.put(key, values != null ? new HashSet<>(values) : null);
                    return this;
                }

                @Override
                public Editor putInt(String key, int value) {
                    staged.put(key, value);
                    return this;
                }

                @Override
                public Editor putLong(String key, long value) {
                    staged.put(key, value);
                    return this;
                }

                @Override
                public Editor putFloat(String key, float value) {
                    staged.put(key, value);
                    return this;
                }

                @Override
                public Editor putBoolean(String key, boolean value) {
                    staged.put(key, value);
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    removals.add(key);
                    return this;
                }

                @Override
                public Editor clear() {
                    clearAll = true;
                    return this;
                }

                @Override
                public boolean commit() {
                    apply();
                    return true;
                }

                @Override
                public void apply() {
                    if (clearAll) {
                        map.clear();
                    }
                    for (String r : removals) {
                        map.remove(r);
                    }
                    map.putAll(staged);
                }
            };
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}

        @Override
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
    }
}
