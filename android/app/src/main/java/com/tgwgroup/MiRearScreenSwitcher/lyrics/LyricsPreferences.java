package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Persistent SharedPreferences store for COTODAMA Kinetic Lyrics settings and
 * independent Display 1 dual-camera progress ring calibration.
 *
 * All clamp, parsing, and orientation-mirroring helpers are pure Java so they can be
 * exhaustively verified in host-JVM unit tests.
 */
public final class LyricsPreferences {
    public static final String PREFS_NAME = "mrss_settings";

    public static final String KEY_LYRICS_ENABLED = "lyrics_enabled";
    public static final String KEY_MOOD_PREFERENCE = "lyrics_mood_preference";
    public static final String KEY_EDGE_GLOW_STYLE = "lyrics_edge_glow_style";
    public static final String KEY_LIVE_AUDIO_BEAT_ENABLED = "lyrics_live_audio_beat_enabled";
    public static final String KEY_FETCH_MODE = "lyrics_fetch_mode";

    public static final String KEY_CAMERA_RINGS_ENABLED = "lyrics_camera_rings_enabled";
    public static final String KEY_TOP_RING_OFFSET_X = "lyrics_top_ring_offset_x";
    public static final String KEY_TOP_RING_OFFSET_Y = "lyrics_top_ring_offset_y";
    public static final String KEY_TOP_RING_SIZE_DELTA = "lyrics_top_ring_size_delta";
    public static final String KEY_BOTTOM_RING_OFFSET_X = "lyrics_bottom_ring_offset_x";
    public static final String KEY_BOTTOM_RING_OFFSET_Y = "lyrics_bottom_ring_offset_y";
    public static final String KEY_BOTTOM_RING_SIZE_DELTA = "lyrics_bottom_ring_size_delta";
    public static final String KEY_CAMERA_RINGS_V2_MIGRATED = "camera_rings_defaults_v2_migrated";

    public static final float MIN_RING_OFFSET_PX = -100f;
    public static final float MAX_RING_OFFSET_PX = 100f;
    public static final float MIN_RING_SIZE_DELTA_PX = -60f;
    public static final float MAX_RING_SIZE_DELTA_PX = 80f;
    public static final float MIN_CAMERA_RING_RADIUS_PX = 24f;

    public enum EdgeGlowStyle {
        OFF,
        SUBTLE,
        BOLD
    }

    public static final class Snapshot {
        public final boolean lyricsEnabled;
        public final LyricsMoodClassifier.MoodPreference moodPreference;
        public final EdgeGlowStyle edgeGlowStyle;
        public final boolean liveAudioBeatEnabled;
        public final LyricsRepository.FetchMode fetchMode;

        public final boolean cameraRingsEnabled;
        public final float topRingOffsetX;
        public final float topRingOffsetY;
        public final float topRingSizeDelta;
        public final float bottomRingOffsetX;
        public final float bottomRingOffsetY;
        public final float bottomRingSizeDelta;

        public Snapshot(
                boolean lyricsEnabled,
                LyricsMoodClassifier.MoodPreference moodPreference,
                EdgeGlowStyle edgeGlowStyle,
                boolean liveAudioBeatEnabled,
                LyricsRepository.FetchMode fetchMode,
                boolean cameraRingsEnabled,
                float topRingOffsetX,
                float topRingOffsetY,
                float topRingSizeDelta,
                float bottomRingOffsetX,
                float bottomRingOffsetY,
                float bottomRingSizeDelta) {
            this.lyricsEnabled = lyricsEnabled;
            this.moodPreference = moodPreference != null
                    ? moodPreference : LyricsMoodClassifier.MoodPreference.AUTO;
            this.edgeGlowStyle = edgeGlowStyle != null ? edgeGlowStyle : EdgeGlowStyle.BOLD;
            this.liveAudioBeatEnabled = liveAudioBeatEnabled;
            this.fetchMode = fetchMode != null
                    ? fetchMode : LyricsRepository.FetchMode.INSTANT_PROGRESSIVE;
            this.cameraRingsEnabled = cameraRingsEnabled;
            this.topRingOffsetX = clampRingOffset(topRingOffsetX);
            this.topRingOffsetY = clampRingOffset(topRingOffsetY);
            this.topRingSizeDelta = clampRingSizeDelta(topRingSizeDelta);
            this.bottomRingOffsetX = clampRingOffset(bottomRingOffsetX);
            this.bottomRingOffsetY = clampRingOffset(bottomRingOffsetY);
            this.bottomRingSizeDelta = clampRingSizeDelta(bottomRingSizeDelta);
        }

        public static Snapshot defaults() {
            return new Snapshot(
                    true,
                    LyricsMoodClassifier.MoodPreference.AUTO,
                    EdgeGlowStyle.BOLD,
                    true,
                    LyricsRepository.FetchMode.INSTANT_PROGRESSIVE,
                    true,
                    0f, 0f, 0f,
                    0f, 0f, 0f);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new HashMap<>();
            map.put("lyricsEnabled", lyricsEnabled);
            map.put("moodPreference", moodPreference.name());
            map.put("edgeGlowStyle", edgeGlowStyle.name());
            map.put("liveAudioBeatEnabled", liveAudioBeatEnabled);
            map.put("fetchMode", fetchMode.name());
            map.put("cameraRingsEnabled", cameraRingsEnabled);
            map.put("topRingOffsetX", (double) topRingOffsetX);
            map.put("topRingOffsetY", (double) topRingOffsetY);
            map.put("topRingSizeDelta", (double) topRingSizeDelta);
            map.put("bottomRingOffsetX", (double) bottomRingOffsetX);
            map.put("bottomRingOffsetY", (double) bottomRingOffsetY);
            map.put("bottomRingSizeDelta", (double) bottomRingSizeDelta);
            return map;
        }
    }

    private LyricsPreferences() {}

    public static SharedPreferences getPrefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isLyricsPrefKey(String key) {
        if (key == null) return false;
        return KEY_LYRICS_ENABLED.equals(key)
                || KEY_MOOD_PREFERENCE.equals(key)
                || KEY_EDGE_GLOW_STYLE.equals(key)
                || KEY_LIVE_AUDIO_BEAT_ENABLED.equals(key)
                || KEY_FETCH_MODE.equals(key)
                || KEY_CAMERA_RINGS_ENABLED.equals(key)
                || KEY_TOP_RING_OFFSET_X.equals(key)
                || KEY_TOP_RING_OFFSET_Y.equals(key)
                || KEY_TOP_RING_SIZE_DELTA.equals(key)
                || KEY_BOTTOM_RING_OFFSET_X.equals(key)
                || KEY_BOTTOM_RING_OFFSET_Y.equals(key)
                || KEY_BOTTOM_RING_SIZE_DELTA.equals(key);
    }

    public static boolean isLyricsEnabled(Context context) {
        if (context == null) return true;
        try {
            return getPrefs(context).getBoolean(KEY_LYRICS_ENABLED, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static LyricsRepository.FetchMode getFetchMode(Context context) {
        if (context == null) return LyricsRepository.FetchMode.INSTANT_PROGRESSIVE;
        try {
            return parseFetchMode(getPrefs(context).getString(KEY_FETCH_MODE, null));
        } catch (Throwable ignored) {
            return LyricsRepository.FetchMode.INSTANT_PROGRESSIVE;
        }
    }

    public static Snapshot load(Context context) {
        if (context == null) return Snapshot.defaults();
        try {
            return load(getPrefs(context));
        } catch (Throwable ignored) {
            return Snapshot.defaults();
        }
    }

    static Snapshot load(SharedPreferences prefs) {
        if (prefs == null) return Snapshot.defaults();
        ensureCameraRingDefaultsV2Migrated(prefs);
        return new Snapshot(
                prefs.getBoolean(KEY_LYRICS_ENABLED, true),
                parseMoodPreference(prefs.getString(KEY_MOOD_PREFERENCE, null)),
                parseEdgeGlowStyle(prefs.getString(KEY_EDGE_GLOW_STYLE, null)),
                prefs.getBoolean(KEY_LIVE_AUDIO_BEAT_ENABLED, true),
                parseFetchMode(prefs.getString(KEY_FETCH_MODE, null)),
                prefs.getBoolean(KEY_CAMERA_RINGS_ENABLED, true),
                prefs.getFloat(KEY_TOP_RING_OFFSET_X, 0f),
                prefs.getFloat(KEY_TOP_RING_OFFSET_Y, 0f),
                prefs.getFloat(KEY_TOP_RING_SIZE_DELTA, 0f),
                prefs.getFloat(KEY_BOTTOM_RING_OFFSET_X, 0f),
                prefs.getFloat(KEY_BOTTOM_RING_OFFSET_Y, 0f),
                prefs.getFloat(KEY_BOTTOM_RING_SIZE_DELTA, 0f));
    }

    /**
     * One-time migration when hardware-verified Xiaomi 17 Pro defaults are baked into base geometry:
     * resets any previously saved manual ring offsets/sizes back to 0 so they are never double-applied.
     */
    static void ensureCameraRingDefaultsV2Migrated(SharedPreferences prefs) {
        if (prefs == null) return;
        if (!prefs.getBoolean(KEY_CAMERA_RINGS_V2_MIGRATED, false)) {
            prefs.edit()
                    .putFloat(KEY_TOP_RING_OFFSET_X, 0f)
                    .putFloat(KEY_TOP_RING_OFFSET_Y, 0f)
                    .putFloat(KEY_TOP_RING_SIZE_DELTA, 0f)
                    .putFloat(KEY_BOTTOM_RING_OFFSET_X, 0f)
                    .putFloat(KEY_BOTTOM_RING_OFFSET_Y, 0f)
                    .putFloat(KEY_BOTTOM_RING_SIZE_DELTA, 0f)
                    .putBoolean(KEY_CAMERA_RINGS_V2_MIGRATED, true)
                    .apply();
        }
    }

    public static Snapshot updateFromMap(Context context, Map<String, Object> updates) {
        if (context == null) return Snapshot.defaults();
        return updateFromMap(getPrefs(context), updates);
    }

    static Snapshot updateFromMap(SharedPreferences prefs, Map<String, Object> updates) {
        if (prefs == null) return Snapshot.defaults();
        ensureCameraRingDefaultsV2Migrated(prefs);
        if (updates != null && !updates.isEmpty()) {
            SharedPreferences.Editor editor = prefs.edit();
            if (updates.containsKey("lyricsEnabled") && updates.get("lyricsEnabled") instanceof Boolean) {
                editor.putBoolean(KEY_LYRICS_ENABLED, (Boolean) updates.get("lyricsEnabled"));
            }
            if (updates.containsKey("moodPreference") && updates.get("moodPreference") instanceof String) {
                editor.putString(KEY_MOOD_PREFERENCE,
                        parseMoodPreference((String) updates.get("moodPreference")).name());
            }
            if (updates.containsKey("edgeGlowStyle") && updates.get("edgeGlowStyle") instanceof String) {
                editor.putString(KEY_EDGE_GLOW_STYLE,
                        parseEdgeGlowStyle((String) updates.get("edgeGlowStyle")).name());
            }
            if (updates.containsKey("liveAudioBeatEnabled")
                    && updates.get("liveAudioBeatEnabled") instanceof Boolean) {
                editor.putBoolean(KEY_LIVE_AUDIO_BEAT_ENABLED,
                        (Boolean) updates.get("liveAudioBeatEnabled"));
            }
            if (updates.containsKey("fetchMode") && updates.get("fetchMode") instanceof String) {
                editor.putString(KEY_FETCH_MODE,
                        parseFetchMode((String) updates.get("fetchMode")).name());
            }
            if (updates.containsKey("cameraRingsEnabled")
                    && updates.get("cameraRingsEnabled") instanceof Boolean) {
                editor.putBoolean(KEY_CAMERA_RINGS_ENABLED,
                        (Boolean) updates.get("cameraRingsEnabled"));
            }
            putClampedOffset(editor, KEY_TOP_RING_OFFSET_X, updates.get("topRingOffsetX"));
            putClampedOffset(editor, KEY_TOP_RING_OFFSET_Y, updates.get("topRingOffsetY"));
            putClampedSizeDelta(editor, KEY_TOP_RING_SIZE_DELTA, updates.get("topRingSizeDelta"));
            putClampedOffset(editor, KEY_BOTTOM_RING_OFFSET_X, updates.get("bottomRingOffsetX"));
            putClampedOffset(editor, KEY_BOTTOM_RING_OFFSET_Y, updates.get("bottomRingOffsetY"));
            putClampedSizeDelta(editor, KEY_BOTTOM_RING_SIZE_DELTA, updates.get("bottomRingSizeDelta"));
            editor.apply();
        }
        return load(prefs);
    }

    public static Snapshot resetCameraRings(Context context) {
        if (context == null) return Snapshot.defaults();
        SharedPreferences prefs = getPrefs(context);
        prefs.edit()
                .putFloat(KEY_TOP_RING_OFFSET_X, 0f)
                .putFloat(KEY_TOP_RING_OFFSET_Y, 0f)
                .putFloat(KEY_TOP_RING_SIZE_DELTA, 0f)
                .putFloat(KEY_BOTTOM_RING_OFFSET_X, 0f)
                .putFloat(KEY_BOTTOM_RING_OFFSET_Y, 0f)
                .putFloat(KEY_BOTTOM_RING_SIZE_DELTA, 0f)
                .putBoolean(KEY_CAMERA_RINGS_V2_MIGRATED, true)
                .apply();
        return load(prefs);
    }

    private static void putClampedOffset(SharedPreferences.Editor editor, String key, Object raw) {
        if (raw instanceof Number) {
            editor.putFloat(key, clampRingOffset(((Number) raw).floatValue()));
        }
    }

    private static void putClampedSizeDelta(SharedPreferences.Editor editor, String key, Object raw) {
        if (raw instanceof Number) {
            editor.putFloat(key, clampRingSizeDelta(((Number) raw).floatValue()));
        }
    }

    public static LyricsMoodClassifier.MoodPreference parseMoodPreference(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return LyricsMoodClassifier.MoodPreference.AUTO;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        for (LyricsMoodClassifier.MoodPreference p : LyricsMoodClassifier.MoodPreference.values()) {
            if (p.name().equals(norm)) {
                return p;
            }
        }
        return LyricsMoodClassifier.MoodPreference.AUTO;
    }

    public static EdgeGlowStyle parseEdgeGlowStyle(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return EdgeGlowStyle.BOLD;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        for (EdgeGlowStyle s : EdgeGlowStyle.values()) {
            if (s.name().equals(norm)) {
                return s;
            }
        }
        return EdgeGlowStyle.BOLD;
    }

    public static LyricsRepository.FetchMode parseFetchMode(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return LyricsRepository.FetchMode.INSTANT_PROGRESSIVE;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        for (LyricsRepository.FetchMode m : LyricsRepository.FetchMode.values()) {
            if (m.name().equals(norm)) {
                return m;
            }
        }
        return LyricsRepository.FetchMode.INSTANT_PROGRESSIVE;
    }

    public static float clampRingOffset(float offsetPx) {
        if (Float.isNaN(offsetPx) || Float.isInfinite(offsetPx)) {
            return 0f;
        }
        return Math.max(MIN_RING_OFFSET_PX, Math.min(MAX_RING_OFFSET_PX, offsetPx));
    }

    public static float clampRingSizeDelta(float sizeDeltaPx) {
        if (Float.isNaN(sizeDeltaPx) || Float.isInfinite(sizeDeltaPx)) {
            return 0f;
        }
        return Math.max(MIN_RING_SIZE_DELTA_PX, Math.min(MAX_RING_SIZE_DELTA_PX, sizeDeltaPx));
    }

    /**
     * Mirrors horizontal calibration offset when Display 1 is rotated 180 degrees
     * ({@code cameraOnLeft == false}) so rings stay aligned with physical lenses in both orientations.
     */
    public static float effectiveRingOffsetX(float offsetX, boolean cameraOnLeft) {
        float clamped = clampRingOffset(offsetX);
        return cameraOnLeft ? clamped : -clamped;
    }

    /**
     * Applies manual radius delta without choking user expansion across the full [-60, +80] px range,
     * clamping only to a safe minimum radius of {@link #MIN_CAMERA_RING_RADIUS_PX}.
     */
    public static float applyRingSizeDelta(float baseRadiusPx, float sizeDeltaPx) {
        float safeBase = (Float.isNaN(baseRadiusPx) || Float.isInfinite(baseRadiusPx)) ? 0f : baseRadiusPx;
        return Math.max(MIN_CAMERA_RING_RADIUS_PX, safeBase + clampRingSizeDelta(sizeDeltaPx));
    }
}
