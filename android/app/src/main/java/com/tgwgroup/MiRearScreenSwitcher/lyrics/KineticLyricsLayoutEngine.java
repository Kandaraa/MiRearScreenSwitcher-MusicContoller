package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java, host-JVM-testable playback clock interpolator, word-progress solver,
 * horizontal swipe-to-sync math, and multi-script line wrapping engine (Latin, Arabic RTL, CJK)
 * for {@link KineticLyricsView}.
 *
 * All hot-path frame updates populate reusable structs with zero per-frame heap allocations.
 */
public final class KineticLyricsLayoutEngine {
    static final long LINE_TRANSITION_DURATION_MS = 280L;
    public static final long INSTRUMENTAL_GAP_THRESHOLD_MS = 4000L;
    public static final long MAX_SYNC_OFFSET_MS = 90_000L;
    private static final float SWIPE_FINE_THRESHOLD_DP = 100f;
    private static final float SWIPE_FINE_MS_PER_DP = 1000f / 60f;
    private static final float SWIPE_ACCEL_MS_PER_DP = 2500f / 60f;
    private static final long HOLD_SEEK_ACCEL_THRESHOLD_MS = 1500L;
    private static final float HOLD_SEEK_SLOW_MS_PER_SEC = 5000f;
    private static final float HOLD_SEEK_FAST_MS_PER_SEC = 15000f;

    public interface TextWidthMeasurer {
        float measureText(String text);
    }

    /**
     * Reusable per-frame state populated with zero allocations on every Choreographer tick.
     */
    public static final class FrameState {
        public long interpolatedPositionMs;
        public long effectivePositionMs;
        public int activeLineIndex = -1;
        public int previousLineIndex = -1;
        public int nextLineIndex = -1;
        public int activeWordIndex = -1;
        public float wordProgress = 0f;
        public float lineProgress = 0f;
        public float lineTransition = 1f;
        public float beatScale = 1f;
        public float glowIntensity = 0.25f;
        public float songProgress = 0f;
        public float passageCountdownProgress = 0f;
        public boolean isInstrumentalPassage = false;
        public boolean isChorus = false;
        public boolean isRtl = false;
        public boolean isCjk = false;
        public boolean lineChangedThisFrame = false;
        public boolean wordChangedThisFrame = false;

        public void reset() {
            interpolatedPositionMs = 0L;
            effectivePositionMs = 0L;
            activeLineIndex = -1;
            previousLineIndex = -1;
            nextLineIndex = -1;
            activeWordIndex = -1;
            wordProgress = 0f;
            lineProgress = 0f;
            lineTransition = 1f;
            beatScale = 1f;
            glowIntensity = 0.25f;
            songProgress = 0f;
            passageCountdownProgress = 0f;
            isInstrumentalPassage = false;
            isChorus = false;
            isRtl = false;
            isCjk = false;
            lineChangedThisFrame = false;
            wordChangedThisFrame = false;
        }
    }

    /**
     * Visually positioned word inside a wrapped row (LTR or RTL visual coordinates).
     */
    public static final class PositionedWord {
        public int wordIndex;
        public String text = "";
        public float x;
        public float width;
        public boolean isBackgroundVocal;

        void set(int wordIndex, String text, float x, float width, boolean isBackgroundVocal) {
            this.wordIndex = wordIndex;
            this.text = text != null ? text : "";
            this.x = x;
            this.width = width;
            this.isBackgroundVocal = isBackgroundVocal;
        }
    }

    /**
     * Single visual wrapped row belonging to a lyric line.
     */
    public static final class WrappedRow {
        public final List<PositionedWord> words = new ArrayList<>();
        public float totalWidth;
        public boolean isRtl;
        public boolean isCjk;

        void clear(boolean isRtl, boolean isCjk) {
            words.clear();
            totalWidth = 0f;
            this.isRtl = isRtl;
            this.isCjk = isCjk;
        }
    }

    /**
     * Reusable wrapped layout for one {@link SyncedLyrics.LyricLine}, recomputed only when
     * the line index, view width, or typography preset changes.
     */
    public static final class WrappedLineLayout {
        public final List<WrappedRow> rows = new ArrayList<>();
        public int sourceLineIndex = -1;
        public boolean isRtl;
        public boolean isCjk;
        public float maxRowWidth;
        public int activeRowCount;

        private final List<PositionedWord> wordPool = new ArrayList<>();
        private int wordPoolCursor = 0;

        public void reset(int lineIndex, boolean isRtl, boolean isCjk) {
            this.sourceLineIndex = lineIndex;
            this.isRtl = isRtl;
            this.isCjk = isCjk;
            this.maxRowWidth = 0f;
            this.activeRowCount = 0;
            this.wordPoolCursor = 0;
            for (int i = 0; i < rows.size(); i++) {
                rows.get(i).clear(isRtl, isCjk);
            }
        }

        WrappedRow obtainRow() {
            WrappedRow row;
            if (activeRowCount < rows.size()) {
                row = rows.get(activeRowCount);
                row.clear(isRtl, isCjk);
            } else {
                row = new WrappedRow();
                row.clear(isRtl, isCjk);
                rows.add(row);
            }
            activeRowCount++;
            return row;
        }

        PositionedWord obtainWord(int wordIndex, String text, float x, float width, boolean isBg) {
            PositionedWord pw;
            if (wordPoolCursor < wordPool.size()) {
                pw = wordPool.get(wordPoolCursor);
            } else {
                pw = new PositionedWord();
                wordPool.add(pw);
            }
            wordPoolCursor++;
            pw.set(wordIndex, text, x, width, isBg);
            return pw;
        }
    }

    private int lastLineIndex = -2;
    private int lastWordIndex = -2;
    private long lineChangedAtElapsedMs = -1L;

    public void resetTiming() {
        lastLineIndex = -2;
        lastWordIndex = -2;
        lineChangedAtElapsedMs = -1L;
    }

    /**
     * Smoothly interpolates the current playback position at 60-120fps between MediaSession updates.
     */
    public static long interpolatePositionMs(
            long lastKnownPositionMs,
            long lastUpdateElapsedMs,
            long nowElapsedMs,
            float playbackSpeed,
            boolean isPlaying,
            long durationMs) {
        long pos = Math.max(0L, lastKnownPositionMs);
        if (isPlaying && lastUpdateElapsedMs > 0L && nowElapsedMs > lastUpdateElapsedMs) {
            long deltaMs = nowElapsedMs - lastUpdateElapsedMs;
            float safeSpeed = playbackSpeed > 0f ? playbackSpeed : 1.0f;
            pos = pos + Math.round(deltaMs * (double) safeSpeed);
        }
        if (durationMs > 0L && pos > durationMs) {
            pos = durationMs;
        }
        return Math.max(0L, pos);
    }

    public void updateFrameState(
            SyncedLyrics lyrics,
            long offsetMs,
            long lastKnownPositionMs,
            long lastUpdateElapsedMs,
            long nowElapsedMs,
            float playbackSpeed,
            boolean isPlaying,
            AudioEnergySnapshot snapshot,
            FrameState out) {
        long trackDurationMs = (lyrics != null) ? lyrics.durationMs : 0L;
        updateFrameState(lyrics, offsetMs, lastKnownPositionMs, trackDurationMs,
                lastUpdateElapsedMs, nowElapsedMs, playbackSpeed, isPlaying, snapshot, out);
    }

    /**
     * Populates {@code out} with active line/word indices, normalized word progress, song progress,
     * instrumental/interlude passage detection, line transition easing, and beat-driven scale/glow
     * factors with zero heap allocations.
     */
    public void updateFrameState(
            SyncedLyrics lyrics,
            long offsetMs,
            long lastKnownPositionMs,
            long mediaDurationMs,
            long lastUpdateElapsedMs,
            long nowElapsedMs,
            float playbackSpeed,
            boolean isPlaying,
            AudioEnergySnapshot snapshot,
            FrameState out) {
        if (out == null) return;

        long effectiveDurationMs = mediaDurationMs > 0L
                ? mediaDurationMs
                : (lyrics != null ? lyrics.durationMs : 0L);
        long interpPos = interpolatePositionMs(
                lastKnownPositionMs, lastUpdateElapsedMs, nowElapsedMs,
                playbackSpeed, isPlaying, effectiveDurationMs);
        long effectivePos = interpPos - offsetMs;

        out.interpolatedPositionMs = interpPos;
        out.effectivePositionMs = effectivePos;
        out.songProgress = computeSongProgress(interpPos, effectiveDurationMs);

        int activeLineIdx = -1;
        int prevLineIdx = -1;
        int nextLineIdx = -1;
        int activeWordIdx = -1;
        float wordProgress = 0f;
        float lineProgress = 0f;
        float passageCountdown = 0f;
        boolean isInstrumentalPassage = false;
        boolean isChorus = false;
        boolean isRtl = false;
        boolean isCjk = false;

        if (lyrics != null && !lyrics.isInstrumental && !lyrics.lines.isEmpty()) {
            int lineCount = lyrics.lines.size();
            activeLineIdx = lyrics.findActiveLineIndex(interpPos, offsetMs);
            if (activeLineIdx >= 0 && activeLineIdx < lineCount) {
                SyncedLyrics.LyricLine line = lyrics.lines.get(activeLineIdx);
                boolean emptyLine = line.text.trim().isEmpty();
                boolean inLongPostLineBreak = false;
                if (!emptyLine && line.endTimeMs > line.startTimeMs && effectivePos >= line.endTimeMs) {
                    if (activeLineIdx + 1 < lineCount) {
                        long gapToNext = lyrics.lines.get(activeLineIdx + 1).startTimeMs - line.endTimeMs;
                        if (gapToNext >= INSTRUMENTAL_GAP_THRESHOLD_MS) {
                            inLongPostLineBreak = true;
                        }
                    } else if ((effectivePos - line.endTimeMs) >= 2000L) {
                        inLongPostLineBreak = true;
                    }
                }

                if (emptyLine || inLongPostLineBreak) {
                    prevLineIdx = inLongPostLineBreak ? activeLineIdx : (activeLineIdx > 0 ? activeLineIdx - 1 : -1);
                    nextLineIdx = (activeLineIdx + 1 < lineCount) ? (activeLineIdx + 1) : -1;
                    activeLineIdx = -1;
                    isInstrumentalPassage = true;
                    if (nextLineIdx >= 0) {
                        long breakStart = inLongPostLineBreak ? line.endTimeMs : line.startTimeMs;
                        long breakEnd = lyrics.lines.get(nextLineIdx).startTimeMs;
                        long breakSpan = Math.max(1L, breakEnd - breakStart);
                        passageCountdown = clamp01((float) (effectivePos - breakStart) / (float) breakSpan);
                    }
                } else {
                    prevLineIdx = activeLineIdx > 0 ? (activeLineIdx - 1) : -1;
                    nextLineIdx = (activeLineIdx + 1 < lineCount) ? (activeLineIdx + 1) : -1;
                    isChorus = line.isChorus;
                    isRtl = line.isRtl;
                    isCjk = line.isCjk;

                    long lineDur = Math.max(1L, line.endTimeMs - line.startTimeMs);
                    lineProgress = clamp01((float) (effectivePos - line.startTimeMs) / (float) lineDur);

                    activeWordIdx = lyrics.findActiveWordIndex(line, interpPos, offsetMs);
                    if (activeWordIdx >= 0 && activeWordIdx < line.words.size()) {
                        SyncedLyrics.WordSpan ws = line.words.get(activeWordIdx);
                        long wordDur = Math.max(1L, ws.endTimeMs - ws.startTimeMs);
                        wordProgress = clamp01((float) (effectivePos - ws.startTimeMs) / (float) wordDur);
                    }
                }
            } else {
                // Initial intro, mid-song instrumental gap, or outro
                isInstrumentalPassage = true;
                for (int i = 0; i < lineCount; i++) {
                    if (lyrics.lines.get(i).startTimeMs > effectivePos) {
                        nextLineIdx = i;
                        prevLineIdx = i > 0 ? (i - 1) : -1;
                        break;
                    }
                }
                if (nextLineIdx >= 0) {
                    long breakStart = (prevLineIdx >= 0) ? lyrics.lines.get(prevLineIdx).endTimeMs : 0L;
                    long breakEnd = lyrics.lines.get(nextLineIdx).startTimeMs;
                    long breakSpan = Math.max(1L, breakEnd - breakStart);
                    passageCountdown = clamp01((float) (effectivePos - breakStart) / (float) breakSpan);
                }
            }
        } else {
            isInstrumentalPassage = true;
        }

        boolean lineChanged = (activeLineIdx != lastLineIndex);
        boolean wordChanged = (lineChanged || activeWordIdx != lastWordIndex);
        if (lineChanged) {
            lastLineIndex = activeLineIdx;
            lineChangedAtElapsedMs = nowElapsedMs;
        }
        lastWordIndex = activeWordIdx;

        float transition = 1f;
        if (lineChangedAtElapsedMs >= 0L && nowElapsedMs >= lineChangedAtElapsedMs) {
            long elapsed = nowElapsedMs - lineChangedAtElapsedMs;
            if (elapsed < LINE_TRANSITION_DURATION_MS) {
                float t = (float) elapsed / (float) LINE_TRANSITION_DURATION_MS;
                float inv = 1f - t;
                transition = 1f - inv * inv * inv; // cubic ease-out
            }
        }

        float bass = snapshot != null ? snapshot.bass : 0f;
        float beat = snapshot != null ? snapshot.beatImpulse : 0f;
        float chorusBoost = isChorus ? 1.22f : 1.0f;

        out.activeLineIndex = activeLineIdx;
        out.previousLineIndex = prevLineIdx;
        out.nextLineIndex = nextLineIdx;
        out.activeWordIndex = activeWordIdx;
        out.wordProgress = wordProgress;
        out.lineProgress = lineProgress;
        out.lineTransition = transition;
        out.beatScale = 1.0f + beat * 0.14f * chorusBoost;
        out.glowIntensity = clamp01((0.20f + bass * 0.42f + beat * 0.38f) * (isChorus ? 1.18f : 1.0f));
        out.passageCountdownProgress = passageCountdown;
        out.isInstrumentalPassage = isInstrumentalPassage;
        out.isChorus = isChorus;
        out.isRtl = isRtl;
        out.isCjk = isCjk;
        out.lineChangedThisFrame = lineChanged;
        out.wordChangedThisFrame = wordChanged;
    }

    /**
     * Computes normalized song progress in {@code [0.0f, 1.0f]} for dual camera progress rings.
     */
    public static float computeSongProgress(long positionMs, long durationMs) {
        if (durationMs <= 0L || positionMs <= 0L) {
            return 0f;
        }
        if (positionMs >= durationMs) {
            return 1f;
        }
        return clamp01((float) positionMs / (float) durationMs);
    }

    /**
     * Computes the target seek position during press-and-hold side-zone seeking with smooth
     * acceleration (5s/sec for first 1.5s held, then 15s/sec), clamped strictly to {@code [0, durationMs]}.
     */
    public static long computeHoldSeekTargetMs(
            long startPosMs,
            long heldDurationMs,
            int direction,
            long trackDurationMs) {
        if (trackDurationMs <= 0L) {
            return 0L;
        }
        long clampedStart = Math.max(0L, Math.min(trackDurationMs, startPosMs));
        if (heldDurationMs <= 0L || direction == 0) {
            return clampedStart;
        }
        float deltaMs;
        if (heldDurationMs <= HOLD_SEEK_ACCEL_THRESHOLD_MS) {
            deltaMs = (heldDurationMs / 1000f) * HOLD_SEEK_SLOW_MS_PER_SEC;
        } else {
            deltaMs = (HOLD_SEEK_ACCEL_THRESHOLD_MS / 1000f) * HOLD_SEEK_SLOW_MS_PER_SEC
                    + ((heldDurationMs - HOLD_SEEK_ACCEL_THRESHOLD_MS) / 1000f) * HOLD_SEEK_FAST_MS_PER_SEC;
        }
        long signedDelta = direction > 0 ? Math.round(deltaMs) : -Math.round(deltaMs);
        long target = clampedStart + signedDelta;
        if (target < 0L) return 0L;
        if (target > trackDurationMs) return trackDurationMs;
        return target;
    }

    public static String formatSeekPillText(long targetMs, long durationMs, int direction) {
        String cur = formatClockMs(targetMs);
        String total = durationMs > 0L ? formatClockMs(durationMs) : "--:--";
        if (direction < 0) {
            return "« " + cur + " / " + total;
        }
        return cur + " / " + total + " »";
    }

    private static String formatClockMs(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long min = totalSec / 60L;
        long sec = totalSec % 60L;
        return String.format(Locale.US, "%02d:%02d", min, sec);
    }

    /**
     * Wraps a {@link SyncedLyrics.LyricLine} into balanced visual rows fitting {@code maxWidthPx}:
     * - Latin / French / Romanian / Swedish: word-boundary wrapping with space gaps.
     * - Arabic RTL: intact connected cursive words laid out Right-to-Left visually (word 0 rightmost).
     * - CJK: wraps cleanly across {@link SyncedLyrics.WordSpan} boundaries without requiring ASCII spaces.
     */
    public static void wrapLine(
            SyncedLyrics.LyricLine line,
            float maxWidthPx,
            TextWidthMeasurer primaryMeasurer,
            TextWidthMeasurer bgVocalMeasurer,
            WrappedLineLayout out) {
        if (out == null) return;
        if (line == null) {
            out.reset(-1, false, false);
            return;
        }

        boolean isRtl = line.isRtl;
        boolean isCjk = line.isCjk;
        out.reset(line.index, isRtl, isCjk);

        float safeMaxWidth = Math.max(40f, maxWidthPx);
        TextWidthMeasurer measurer = primaryMeasurer;
        TextWidthMeasurer bgMeasurer = (bgVocalMeasurer != null) ? bgVocalMeasurer : primaryMeasurer;
        float spaceWidth = isCjk ? 0f : measurer.measureText(" ");

        List<SyncedLyrics.WordSpan> spans = line.words;
        if (spans.isEmpty()) {
            if (!line.text.isEmpty()) {
                float w = measurer.measureText(line.text);
                WrappedRow row = out.obtainRow();
                row.words.add(out.obtainWord(0, line.text, 0f, w, line.isBackgroundLine));
                row.totalWidth = w;
                out.maxRowWidth = w;
            }
            return;
        }

        int wordCount = spans.size();
        // Greedy word-boundary wrapping (keeping every Arabic cursive word intact and CJK spans atomic)
        WrappedRow currentRow = out.obtainRow();
        float cursorWidth = 0f;

        for (int i = 0; i < wordCount; i++) {
            SyncedLyrics.WordSpan ws = spans.get(i);
            String token = ws.text;
            if (token.isEmpty()) continue;

            boolean isBg = ws.isBackgroundVocal || line.isBackgroundLine;
            float w = (isBg ? bgMeasurer : measurer).measureText(token);
            float gap = (currentRow.words.isEmpty()) ? 0f : resolveWordGap(isCjk, currentRow, token, spaceWidth, measurer);

            if (!currentRow.words.isEmpty() && (cursorWidth + gap + w) > safeMaxWidth) {
                currentRow.totalWidth = cursorWidth;
                currentRow = out.obtainRow();
                cursorWidth = 0f;
                gap = 0f;
            }

            currentRow.words.add(out.obtainWord(i, token, cursorWidth + gap, w, isBg));
            cursorWidth += gap + w;
        }
        currentRow.totalWidth = cursorWidth;

        // Balance 2-row Latin/Arabic splits if the last row has a tiny single-word orphan
        if (out.activeRowCount == 2) {
            WrappedRow r0 = out.rows.get(0);
            WrappedRow r1 = out.rows.get(1);
            if (r0.words.size() >= 3 && r1.words.size() == 1) {
                PositionedWord moved = r0.words.get(r0.words.size() - 1);
                float gapBetween = isCjk ? 0f : spaceWidth;
                float newR1Width = moved.width + gapBetween + r1.totalWidth;
                if (newR1Width <= safeMaxWidth && newR1Width < r0.totalWidth) {
                    r0.words.remove(r0.words.size() - 1);
                    r1.words.add(0, moved);
                    recomputeRowPositionsLtr(r0, isCjk, spaceWidth, measurer);
                    recomputeRowPositionsLtr(r1, isCjk, spaceWidth, measurer);
                }
            }
        }

        // Convert row word X positions for RTL visual order (logical word 0 on the RIGHTMOST side)
        float maxW = 0f;
        for (int r = 0; r < out.activeRowCount; r++) {
            WrappedRow row = out.rows.get(r);
            if (isRtl) {
                applyRtlVisualPositions(row, spaceWidth);
            }
            if (row.totalWidth > maxW) {
                maxW = row.totalWidth;
            }
        }
        out.maxRowWidth = maxW;
    }

    private static float resolveWordGap(
            boolean lineIsCjk,
            WrappedRow row,
            String nextToken,
            float defaultSpaceWidth,
            TextWidthMeasurer measurer) {
        if (!lineIsCjk) {
            return defaultSpaceWidth;
        }
        // Inside CJK lines, omit space between CJK tokens, add a narrow space between adjacent Latin words
        PositionedWord prev = row.words.get(row.words.size() - 1);
        boolean prevCjk = SyncedLyrics.containsCjkScript(prev.text);
        boolean nextCjk = SyncedLyrics.containsCjkScript(nextToken);
        if (!prevCjk && !nextCjk) {
            return measurer.measureText(" ");
        }
        return 0f;
    }

    private static void recomputeRowPositionsLtr(
            WrappedRow row, boolean isCjk, float spaceWidth, TextWidthMeasurer measurer) {
        float x = 0f;
        for (int i = 0; i < row.words.size(); i++) {
            PositionedWord pw = row.words.get(i);
            if (i > 0) {
                if (!isCjk) {
                    x += spaceWidth;
                } else {
                    PositionedWord prev = row.words.get(i - 1);
                    if (!SyncedLyrics.containsCjkScript(prev.text) && !SyncedLyrics.containsCjkScript(pw.text)) {
                        x += measurer.measureText(" ");
                    }
                }
            }
            pw.x = x;
            x += pw.width;
        }
        row.totalWidth = x;
    }

    private static void applyRtlVisualPositions(WrappedRow row, float spaceWidth) {
        int n = row.words.size();
        if (n == 0) {
            row.totalWidth = 0f;
            return;
        }
        float total = 0f;
        for (int i = 0; i < n; i++) {
            if (i > 0) total += spaceWidth;
            total += row.words.get(i).width;
        }
        row.totalWidth = total;

        // Logical index 0 sits on the far right; each subsequent word steps left
        float cursorRight = total;
        for (int i = 0; i < n; i++) {
            PositionedWord pw = row.words.get(i);
            cursorRight -= pw.width;
            pw.x = Math.max(0f, cursorRight);
            cursorRight -= spaceWidth;
        }
    }

    /**
     * Converts a horizontal drag distance ({@code totalDxPx}) into a quantized 100ms lyric lead delta:
     * - Swiping RIGHT ({@code totalDxPx > 0}) returns positive lead ({@code > 0}, advances lyrics -> Sync +X.Xs).
     * - Swiping LEFT ({@code totalDxPx < 0}) returns negative lead ({@code < 0}, rewinds lyrics -> Sync -X.Xs).
     * - Dual-speed ergonomic curve: 1.0s / 60dp for the first 100dp, then 2.5x acceleration (2.5s / 60dp).
     */
    public static long computeSwipeLeadDeltaMs(float totalDxPx, float density) {
        if (Math.abs(totalDxPx) < 0.001f) {
            return 0L;
        }
        float safeDensity = density > 0f ? density : 2.0f;
        float absDp = Math.abs(totalDxPx) / safeDensity;
        float rawMs;
        if (absDp <= SWIPE_FINE_THRESHOLD_DP) {
            rawMs = absDp * SWIPE_FINE_MS_PER_DP;
        } else {
            rawMs = (SWIPE_FINE_THRESHOLD_DP * SWIPE_FINE_MS_PER_DP)
                    + ((absDp - SWIPE_FINE_THRESHOLD_DP) * SWIPE_ACCEL_MS_PER_DP);
        }
        long quantizedMs = Math.round(rawMs / 100.0) * 100L;
        return totalDxPx > 0f ? quantizedMs : -quantizedMs;
    }

    /**
     * Applies a horizontal swipe delta to {@code dragStartOffsetMs} under the
     * {@code effectivePos = playerPosMs - offsetMs} convention, clamped to [-90s, +90s].
     */
    public static long applySwipeToOffsetMs(long dragStartOffsetMs, float totalDxPx, float density) {
        long deltaLeadMs = computeSwipeLeadDeltaMs(totalDxPx, density);
        long nextOffset = dragStartOffsetMs - deltaLeadMs;
        if (nextOffset < -MAX_SYNC_OFFSET_MS) return -MAX_SYNC_OFFSET_MS;
        if (nextOffset > MAX_SYNC_OFFSET_MS) return MAX_SYNC_OFFSET_MS;
        return nextOffset;
    }

    /**
     * Formats the manual sync pill text using user-facing lead sign ({@code -offsetMs}):
     * e.g. {@code offsetMs = -1500} (lyrics advanced +1.5s) -> {@code "Sync +1.5s"}.
     */
    public static String formatManualSyncPillText(long offsetMs) {
        long displayLeadMs = -offsetMs;
        if (displayLeadMs == 0L) {
            return "Sync 0.0s";
        }
        String sign = displayLeadMs > 0L ? "+" : "-";
        double sec = Math.abs(displayLeadMs) / 1000.0;
        return String.format(Locale.US, "Sync %s%.1fs", sign, sec);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v) || v < 0f) return 0f;
        return Math.min(v, 1f);
    }
}
