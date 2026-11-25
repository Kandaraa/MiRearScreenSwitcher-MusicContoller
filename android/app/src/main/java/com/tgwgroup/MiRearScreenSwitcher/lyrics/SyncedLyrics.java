package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable, R8/ProGuard-safe data models for multi-provider synced lyrics
 * (word-synced, line-synced, and plain text) with zero-allocation active line/word lookup,
 * YouTube MV offset shifting, CJK/RTL script detection, ISRC & attribution metadata,
 * and org.json serialization for fast local disk caching.
 */
public final class SyncedLyrics {
    private static final int JSON_SCHEMA_VERSION = 2;
    private static final long BRIEF_GAP_HOLD_MS = 2500L;

    public enum SyncLevel {
        WORD,
        LINE,
        PLAIN
    }

    public enum SourceProvider {
        CUSTOM_LOCAL,
        CACHE,
        LRC_RED,
        BINIMUM_LRC_RED,
        BETTER_LYRICS,
        LRCLIB,
        KUGOU,
        NETEASE,
        LYRICS_OVH,
        NONE
    }

    public static final class WordSpan {
        public final String text;
        public final long startTimeMs;
        public final long endTimeMs;
        public final boolean isEstimated;
        public final boolean isBackgroundVocal;

        public WordSpan(
                String text,
                long startTimeMs,
                long endTimeMs,
                boolean isEstimated,
                boolean isBackgroundVocal) {
            this.text = text != null ? text.trim() : "";
            this.startTimeMs = Math.max(0L, startTimeMs);
            this.endTimeMs = Math.max(this.startTimeMs, endTimeMs);
            this.isEstimated = isEstimated;
            this.isBackgroundVocal = isBackgroundVocal;
        }

        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("t", text);
            obj.put("s", startTimeMs);
            obj.put("e", endTimeMs);
            if (isEstimated) obj.put("est", true);
            if (isBackgroundVocal) obj.put("bg", true);
            return obj;
        }

        public static WordSpan fromJson(JSONObject obj) {
            if (obj == null) return null;
            String t = obj.optString("t", "");
            long s = obj.optLong("s", 0L);
            long e = obj.optLong("e", s);
            boolean est = obj.optBoolean("est", false);
            boolean bg = obj.optBoolean("bg", false);
            return new WordSpan(t, s, e, est, bg);
        }
    }

    public static final class LyricLine {
        public final int index;
        public final long startTimeMs;
        public final long endTimeMs;
        public final String text;
        public final List<WordSpan> words;
        public final boolean isBackgroundLine;
        public final boolean isRtl;
        public final boolean isChorus;
        public final boolean isCjk;

        public LyricLine(
                int index,
                long startTimeMs,
                long endTimeMs,
                String text,
                List<WordSpan> words,
                boolean isBackgroundLine) {
            this(index, startTimeMs, endTimeMs, text, words, isBackgroundLine,
                    containsRtlScript(text), false, containsCjkScript(text));
        }

        public LyricLine(
                int index,
                long startTimeMs,
                long endTimeMs,
                String text,
                List<WordSpan> words,
                boolean isBackgroundLine,
                boolean isRtl) {
            this(index, startTimeMs, endTimeMs, text, words, isBackgroundLine,
                    isRtl, false, containsCjkScript(text));
        }

        public LyricLine(
                int index,
                long startTimeMs,
                long endTimeMs,
                String text,
                List<WordSpan> words,
                boolean isBackgroundLine,
                boolean isRtl,
                boolean isChorus,
                boolean isCjk) {
            this.index = index;
            this.startTimeMs = Math.max(0L, startTimeMs);
            this.endTimeMs = Math.max(this.startTimeMs, endTimeMs);
            this.text = text != null ? text.trim() : "";
            if (words == null || words.isEmpty()) {
                this.words = Collections.emptyList();
            } else {
                this.words = Collections.unmodifiableList(new ArrayList<>(words));
            }
            this.isBackgroundLine = isBackgroundLine;
            this.isRtl = isRtl;
            this.isChorus = isChorus;
            this.isCjk = isCjk;
        }

        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("i", index);
            obj.put("s", startTimeMs);
            obj.put("e", endTimeMs);
            obj.put("t", text);
            if (isBackgroundLine) obj.put("bg", true);
            if (isRtl) obj.put("rtl", true);
            if (isChorus) obj.put("ch", true);
            if (isCjk) obj.put("cjk", true);
            JSONArray wordsArr = new JSONArray();
            for (int i = 0; i < words.size(); i++) {
                wordsArr.put(words.get(i).toJson());
            }
            obj.put("w", wordsArr);
            return obj;
        }

        public static LyricLine fromJson(JSONObject obj, int fallbackIndex) {
            if (obj == null) return null;
            int idx = obj.optInt("i", fallbackIndex);
            long s = obj.optLong("s", 0L);
            long e = obj.optLong("e", s);
            String t = obj.optString("t", "");
            boolean bg = obj.optBoolean("bg", false);
            boolean rtl = obj.has("rtl") ? obj.optBoolean("rtl", false) : containsRtlScript(t);
            boolean chorus = obj.optBoolean("ch", false);
            boolean cjk = obj.has("cjk") ? obj.optBoolean("cjk", false) : containsCjkScript(t);
            JSONArray wordsArr = obj.optJSONArray("w");
            List<WordSpan> wordList = new ArrayList<>();
            if (wordsArr != null) {
                for (int i = 0; i < wordsArr.length(); i++) {
                    WordSpan ws = WordSpan.fromJson(wordsArr.optJSONObject(i));
                    if (ws != null && !ws.text.isEmpty()) {
                        wordList.add(ws);
                    }
                }
            }
            return new LyricLine(idx, s, e, t, wordList, bg, rtl, chorus, cjk);
        }
    }

    public final String trackKey;
    public final String title;
    public final String artist;
    public final String album;
    public final long durationMs;
    public final SyncLevel syncLevel;
    public final SourceProvider source;
    public final boolean isInstrumental;
    public final List<LyricLine> lines;
    public final String isrc;
    public final String attribution;

    public SyncedLyrics(
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs,
            SyncLevel syncLevel,
            SourceProvider source,
            boolean isInstrumental,
            List<LyricLine> lines) {
        this(trackKey, title, artist, album, durationMs, syncLevel, source, isInstrumental, lines, "", "");
    }

    public SyncedLyrics(
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs,
            SyncLevel syncLevel,
            SourceProvider source,
            boolean isInstrumental,
            List<LyricLine> lines,
            String isrc,
            String attribution) {
        this.trackKey = trackKey != null ? trackKey : "";
        this.title = title != null ? title : "";
        this.artist = artist != null ? artist : "";
        this.album = album != null ? album : "";
        this.durationMs = Math.max(0L, durationMs);
        this.syncLevel = syncLevel != null ? syncLevel : SyncLevel.PLAIN;
        this.source = source != null ? source : SourceProvider.NONE;
        this.isInstrumental = isInstrumental;
        if (lines == null || lines.isEmpty()) {
            this.lines = Collections.emptyList();
        } else {
            this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
        }
        this.isrc = isrc != null ? isrc : "";
        this.attribution = attribution != null ? attribution : "";
    }

    public SyncedLyrics withSource(SourceProvider overrideSource) {
        if (overrideSource == this.source) {
            return this;
        }
        return new SyncedLyrics(
                trackKey, title, artist, album, durationMs, syncLevel,
                overrideSource, isInstrumental, lines, isrc, attribution);
    }

    public SyncedLyrics withCanonicalTrackKey(String canonicalTrackKey) {
        if (canonicalTrackKey == null || canonicalTrackKey.equals(this.trackKey)) {
            return this;
        }
        return new SyncedLyrics(
                canonicalTrackKey, title, artist, album, durationMs, syncLevel,
                source, isInstrumental, lines, isrc, attribution);
    }

    public boolean hasRtlLines() {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).isRtl) {
                return true;
            }
        }
        return false;
    }

    public boolean hasCjkLines() {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).isCjk) {
                return true;
            }
        }
        return false;
    }

    /**
     * Zero-allocation binary search for the active lyric line at {@code positionMs} (offset = 0).
     */
    public int findActiveLineIndex(long positionMs) {
        return findActiveLineIndex(positionMs, 0L);
    }

    /**
     * Zero-allocation binary search for the active lyric line with MV/user sync offset.
     * Positive {@code offsetMs} shifts lyrics later in the video ({@code effectivePos = playerPositionMs - offsetMs}).
     */
    public int findActiveLineIndex(long playerPositionMs, long offsetMs) {
        long effectivePos = playerPositionMs - offsetMs;
        if (effectivePos < 0L) {
            return -1;
        }
        int count = lines.size();
        if (count == 0) {
            return -1;
        }
        if (effectivePos < lines.get(0).startTimeMs) {
            return -1;
        }

        int low = 0;
        int high = count - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            long midStart = lines.get(mid).startTimeMs;
            if (midStart <= effectivePos) {
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }

        if (high < 0) {
            return -1;
        }

        LyricLine candidate = lines.get(high);
        if (candidate.endTimeMs <= candidate.startTimeMs || effectivePos < candidate.endTimeMs) {
            return high;
        }

        if (high > 0) {
            LyricLine prev = lines.get(high - 1);
            if (effectivePos >= prev.startTimeMs && effectivePos < prev.endTimeMs) {
                return high - 1;
            }
        }

        long elapsedPastEnd = effectivePos - candidate.endTimeMs;
        if (high + 1 < count) {
            long gapToNext = lines.get(high + 1).startTimeMs - candidate.endTimeMs;
            if (gapToNext <= BRIEF_GAP_HOLD_MS || elapsedPastEnd < BRIEF_GAP_HOLD_MS) {
                return high;
            }
            return -1;
        }

        return elapsedPastEnd < BRIEF_GAP_HOLD_MS ? high : -1;
    }

    /**
     * Zero-allocation linear scan over a single line's word list (offset = 0).
     */
    public int findActiveWordIndex(LyricLine line, long positionMs) {
        return findActiveWordIndex(line, positionMs, 0L);
    }

    /**
     * Zero-allocation linear scan over a single line's word list with offset shifting.
     */
    public int findActiveWordIndex(LyricLine line, long playerPositionMs, long offsetMs) {
        long effectivePos = playerPositionMs - offsetMs;
        if (line == null || effectivePos < 0L) {
            return -1;
        }
        List<WordSpan> words = line.words;
        int count = words.size();
        if (count == 0 || effectivePos < words.get(0).startTimeMs) {
            return -1;
        }

        int lastStarted = -1;
        for (int i = 0; i < count; i++) {
            WordSpan w = words.get(i);
            if (w.startTimeMs > effectivePos) {
                break;
            }
            lastStarted = i;
            if (effectivePos < w.endTimeMs) {
                return i;
            }
        }
        return lastStarted;
    }

    /**
     * Detects Arabic or Hebrew Unicode scripts for RTL typography layout.
     */
    public static boolean containsRtlScript(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if ((c >= 0x0590 && c <= 0x05FF)      // Hebrew
                    || (c >= 0x0600 && c <= 0x06FF) // Arabic
                    || (c >= 0x0750 && c <= 0x077F) // Arabic Supplement
                    || (c >= 0x08A0 && c <= 0x08FF) // Arabic Extended-A
                    || (c >= 0xFB50 && c <= 0xFDFF) // Arabic Presentation Forms-A
                    || (c >= 0xFE70 && c <= 0xFEFF)) { // Arabic Presentation Forms-B
                return true;
            }
        }
        return false;
    }

    /**
     * Detects Hiragana, Katakana, CJK Unified Ideographs, or Hangul scripts.
     */
    public static boolean containsCjkScript(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (isCjkOrHangulChar(c)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isCjkOrHangulChar(char c) {
        return (c >= 0x3040 && c <= 0x309F)     // Hiragana
                || (c >= 0x30A0 && c <= 0x30FF) // Katakana
                || (c >= 0x4E00 && c <= 0x9FFF) // CJK Unified Ideographs
                || (c >= 0x3400 && c <= 0x4DBF) // CJK Extension A
                || (c >= 0xF900 && c <= 0xFAFF) // CJK Compatibility Ideographs
                || (c >= 0xAC00 && c <= 0xD7AF) // Hangul Syllables
                || (c >= 0x1100 && c <= 0x11FF) // Hangul Jamo
                || (c >= 0x3130 && c <= 0x318F); // Hangul Compatibility Jamo
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("v", JSON_SCHEMA_VERSION);
        obj.put("trackKey", trackKey);
        obj.put("title", title);
        obj.put("artist", artist);
        obj.put("album", album);
        obj.put("durationMs", durationMs);
        obj.put("syncLevel", syncLevel.name());
        obj.put("source", source.name());
        obj.put("isInstrumental", isInstrumental);
        if (!isrc.isEmpty()) obj.put("isrc", isrc);
        if (!attribution.isEmpty()) obj.put("attribution", attribution);
        JSONArray linesArr = new JSONArray();
        for (int i = 0; i < lines.size(); i++) {
            linesArr.put(lines.get(i).toJson());
        }
        obj.put("lines", linesArr);
        return obj;
    }

    public static SyncedLyrics fromJson(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        String trackKey = obj.optString("trackKey", "");
        String title = obj.optString("title", "");
        String artist = obj.optString("artist", "");
        String album = obj.optString("album", "");
        long durationMs = obj.optLong("durationMs", 0L);
        SyncLevel syncLevel = parseSyncLevel(obj.optString("syncLevel", "PLAIN"));
        SourceProvider source = parseSourceProvider(obj.optString("source", "NONE"));
        boolean isInstrumental = obj.optBoolean("isInstrumental", false);
        String isrc = obj.optString("isrc", "");
        String attribution = obj.optString("attribution", "");
        JSONArray linesArr = obj.optJSONArray("lines");
        List<LyricLine> lineList = new ArrayList<>();
        if (linesArr != null) {
            for (int i = 0; i < linesArr.length(); i++) {
                LyricLine line = LyricLine.fromJson(linesArr.optJSONObject(i), i);
                if (line != null) {
                    lineList.add(line);
                }
            }
        }
        return new SyncedLyrics(
                trackKey, title, artist, album, durationMs,
                syncLevel, source, isInstrumental, lineList, isrc, attribution);
    }

    private static SyncLevel parseSyncLevel(String value) {
        if (value == null) return SyncLevel.PLAIN;
        try {
            return SyncLevel.valueOf(value);
        } catch (IllegalArgumentException ignored) {
            return SyncLevel.PLAIN;
        }
    }

    private static SourceProvider parseSourceProvider(String value) {
        if (value == null) return SourceProvider.NONE;
        try {
            return SourceProvider.valueOf(value);
        } catch (IllegalArgumentException ignored) {
            return SourceProvider.NONE;
        }
    }
}
