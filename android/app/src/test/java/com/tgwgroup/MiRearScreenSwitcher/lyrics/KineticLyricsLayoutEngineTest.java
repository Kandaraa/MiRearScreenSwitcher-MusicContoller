package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pure-Java host-JVM unit tests for {@link KineticLyricsLayoutEngine}:
 * 1. Smooth playback position interpolation (playing, paused, 1.5x speed, duration clamp)
 * 2. Word progress (0.0 .. 1.0) calculation with positive YouTube MV offsetMs
 * 3. Arabic RTL line flag & right-to-left intact word ordering + CJK wrapping without spaces
 */
public class KineticLyricsLayoutEngineTest {

    @Test
    public void testPlaybackPositionInterpolationPlayingPausedAndSpeedScaled() {
        // Playing at 1.0x speed: +1250ms elapsed -> 10_000 + 1250 = 11_250ms
        assertEquals(11_250L, KineticLyricsLayoutEngine.interpolatePositionMs(
                10_000L, 50_000L, 51_250L, 1.0f, true, 200_000L));

        // Playing at 1.5x speed: +1000ms elapsed -> 10_000 + 1500 = 11_500ms
        assertEquals(11_500L, KineticLyricsLayoutEngine.interpolatePositionMs(
                10_000L, 50_000L, 51_000L, 1.5f, true, 200_000L));

        // Paused: position freezes at lastKnownPositionMs regardless of elapsed time
        assertEquals(10_000L, KineticLyricsLayoutEngine.interpolatePositionMs(
                10_000L, 50_000L, 58_000L, 1.5f, false, 200_000L));

        // Clamps cleanly to track durationMs
        assertEquals(200_000L, KineticLyricsLayoutEngine.interpolatePositionMs(
                199_000L, 50_000L, 55_000L, 1.0f, true, 200_000L));
    }

    @Test
    public void testWordProgressWithPositiveYouTubeMvOffset() {
        List<SyncedLyrics.WordSpan> words = Arrays.asList(
                new SyncedLyrics.WordSpan("Hello", 10_000L, 11_000L, false, false),
                new SyncedLyrics.WordSpan("beautiful", 11_000L, 13_000L, false, false),
                new SyncedLyrics.WordSpan("world", 13_000L, 14_000L, false, false)
        );
        SyncedLyrics.LyricLine line = new SyncedLyrics.LyricLine(
                0, 10_000L, 14_000L, "Hello beautiful world", words, false, false, true, false);
        SyncedLyrics lyrics = new SyncedLyrics(
                "artist|hello", "Hello", "Artist", "", 200_000L,
                SyncedLyrics.SyncLevel.WORD, SyncedLyrics.SourceProvider.LRC_RED, false,
                Collections.singletonList(line), "US1234567890", "lrc.red");

        KineticLyricsLayoutEngine engine = new KineticLyricsLayoutEngine();
        KineticLyricsLayoutEngine.FrameState state = new KineticLyricsLayoutEngine.FrameState();
        AudioEnergySnapshot energy = new AudioEnergySnapshot();
        energy.bass = 0.7f;
        energy.beatImpulse = 1.0f;

        // Positive YouTube MV offset = +25_000ms:
        // Player at 37_000ms -> effectivePos = 12_000ms -> word 1 ("beautiful", 11_000..13_000) at 50% progress!
        engine.updateFrameState(
                lyrics, 25_000L,
                36_500L, 100_000L, 100_500L, 1.0f, true,
                energy, state);

        assertEquals(37_000L, state.interpolatedPositionMs);
        assertEquals(12_000L, state.effectivePositionMs);
        assertEquals(0, state.activeLineIndex);
        assertEquals(1, state.activeWordIndex);
        assertEquals(0.5f, state.wordProgress, 0.01f);
        assertTrue(state.isChorus);
        assertTrue("Chorus beat scale should exceed 1.14f on full impulse", state.beatScale > 1.14f);
        assertTrue("Glow intensity should respond strongly to bass + beat", state.glowIntensity > 0.80f);

        // Before shifted intro (player at 30_000ms -> effectivePos = 5_000ms < 10_000ms): no active line yet
        engine.updateFrameState(
                lyrics, 25_000L,
                30_000L, 100_500L, 100_500L, 1.0f, true,
                energy, state);
        assertEquals(-1, state.activeLineIndex);
        assertEquals(0, state.nextLineIndex);
    }

    @Test
    public void testArabicRtlWordOrderingAndCjkNoSpaceWrapping() {
        KineticLyricsLayoutEngine.TextWidthMeasurer fixedCharMeasurer = text -> text.length() * 10f;
        KineticLyricsLayoutEngine.WrappedLineLayout layout = new KineticLyricsLayoutEngine.WrappedLineLayout();

        // 1. Arabic RTL: logical words ["يا", "حبيبي", "نسيني"] stay intact and order Right-to-Left visually
        List<SyncedLyrics.WordSpan> arWords = Arrays.asList(
                new SyncedLyrics.WordSpan("يا", 1000L, 1400L, false, false),
                new SyncedLyrics.WordSpan("حبيبي", 1400L, 2200L, false, false),
                new SyncedLyrics.WordSpan("نسيني", 2200L, 3000L, false, false)
        );
        SyncedLyrics.LyricLine arLine = new SyncedLyrics.LyricLine(
                0, 1000L, 3000L, "يا حبيبي نسيني", arWords, false, true, false, false);

        KineticLyricsLayoutEngine.wrapLine(arLine, 200f, fixedCharMeasurer, fixedCharMeasurer, layout);
        assertTrue(layout.isRtl);
        assertFalse(layout.isCjk);
        assertEquals(1, layout.activeRowCount);

        KineticLyricsLayoutEngine.WrappedRow arRow = layout.rows.get(0);
        assertEquals(3, arRow.words.size());
        // Intact Arabic words (never split mid-word)
        assertEquals("يا", arRow.words.get(0).text);
        assertEquals("حبيبي", arRow.words.get(1).text);
        assertEquals("نسيني", arRow.words.get(2).text);
        // Right-to-Left visual coordinates: word 0 is rightmost, word 1 middle, word 2 leftmost (x == 0)
        assertTrue("Word 0 must sit to the right of word 1 in RTL",
                arRow.words.get(0).x > arRow.words.get(1).x);
        assertTrue("Word 1 must sit to the right of word 2 in RTL",
                arRow.words.get(1).x > arRow.words.get(2).x);
        assertEquals(0f, arRow.words.get(2).x, 0.01f);

        // 2. CJK line wrapping across WordSpan boundaries WITHOUT ASCII spaces
        List<SyncedLyrics.WordSpan> cjkWords = Arrays.asList(
                new SyncedLyrics.WordSpan("無敵の", 1000L, 1500L, false, false),  // 30px
                new SyncedLyrics.WordSpan("笑顔で", 1500L, 2000L, false, false),  // 30px
                new SyncedLyrics.WordSpan("荒らす", 2000L, 2500L, false, false),  // 30px
                new SyncedLyrics.WordSpan("メディア", 2500L, 3200L, false, false) // 40px
        );
        SyncedLyrics.LyricLine cjkLine = new SyncedLyrics.LyricLine(
                1, 1000L, 3200L, "無敵の笑顔で荒らすメディア", cjkWords, false, false, true, true);

        // Max width 70px -> row 0 fits "無敵の"+"笑顔で" (60px, 0 space gap!), row 1 fits "荒らす"+"メディア" (70px)
        KineticLyricsLayoutEngine.wrapLine(cjkLine, 70f, fixedCharMeasurer, fixedCharMeasurer, layout);
        assertTrue(layout.isCjk);
        assertFalse(layout.isRtl);
        assertEquals(2, layout.activeRowCount);

        KineticLyricsLayoutEngine.WrappedRow r0 = layout.rows.get(0);
        KineticLyricsLayoutEngine.WrappedRow r1 = layout.rows.get(1);
        assertEquals(2, r0.words.size());
        assertEquals("無敵の", r0.words.get(0).text);
        assertEquals("笑顔で", r0.words.get(1).text);
        // Zero ASCII space gap between adjacent CJK spans
        assertEquals(30f, r0.words.get(1).x, 0.01f);
        assertEquals(60f, r0.totalWidth, 0.01f);

        assertEquals(2, r1.words.size());
        assertEquals("荒らす", r1.words.get(0).text);
        assertEquals("メディア", r1.words.get(1).text);
        assertEquals(30f, r1.words.get(1).x, 0.01f);
        assertEquals(70f, r1.totalWidth, 0.01f);
    }

    @Test
    public void testMusicalIntroReadyStateAndNonDestructiveVideoSyncPillText() {
        SyncedLyrics.LyricLine line0 = new SyncedLyrics.LyricLine(
                0, 32_000L, 36_000L, "نسيني الدنيا",
                Arrays.asList(
                        new SyncedLyrics.WordSpan("نسيني", 32_000L, 34_000L, false, false),
                        new SyncedLyrics.WordSpan("الدنيا", 34_000L, 36_000L, false, false)),
                false, true, false, false);
        SyncedLyrics lyrics = new SyncedLyrics(
                "ragheb|nasini", "نسيني الدنيا", "راغب علامة", "", 240_000L,
                SyncedLyrics.SyncLevel.WORD, SyncedLyrics.SourceProvider.LRC_RED, false,
                Collections.singletonList(line0), "AE123", "lrc.red");

        KineticLyricsLayoutEngine engine = new KineticLyricsLayoutEngine();
        KineticLyricsLayoutEngine.FrameState state = new KineticLyricsLayoutEngine.FrameState();
        AudioEnergySnapshot energy = new AudioEnergySnapshot();

        // At 16s into a 32s musical intro: activeLineIndex == -1, nextLineIndex == 0 (Intro Ready preview!)
        engine.updateFrameState(lyrics, 0L, 16_000L, 1000L, 1000L, 1.0f, true, energy, state);
        assertEquals(-1, state.activeLineIndex);
        assertEquals(0, state.nextLineIndex);
        assertEquals(16_000L, state.effectivePositionMs);

        // Video sync suggestion pill formatting
        assertEquals("Video +33s · Sync", KineticLyricsView.formatAutoOffsetPillText(33_000L));
        assertEquals("Video +12.5s · Sync", KineticLyricsView.formatAutoOffsetPillText(12_500L));
    }

    @Test
    public void testHorizontalSwipeToSyncDirectionDualSpeedAndClamping() {
        float density = 2.0f; // 60dp == 120px, 100dp == 200px

        // 1. Swiping RIGHT (dx > 0) advances lyrics (positive lead -> more negative offsetMs -> higher effectivePos)
        long right60dp = KineticLyricsLayoutEngine.applySwipeToOffsetMs(0L, 120f, density);
        assertEquals(-1000L, right60dp);
        assertEquals("Sync +1.0s", KineticLyricsLayoutEngine.formatManualSyncPillText(right60dp));

        // 2. Swiping LEFT (dx < 0) rewinds lyrics (negative lead -> more positive offsetMs -> lower effectivePos)
        long left90dp = KineticLyricsLayoutEngine.applySwipeToOffsetMs(0L, -180f, density);
        assertEquals(1500L, left90dp);
        assertEquals("Sync -1.5s", KineticLyricsLayoutEngine.formatManualSyncPillText(left90dp));

        // Verify live word movement: player at 11_500ms, word 0 is 10s..11s, word 1 is 11s..12s, word 2 is 12s..13s
        List<SyncedLyrics.WordSpan> words = Arrays.asList(
                new SyncedLyrics.WordSpan("One", 10_000L, 11_000L, false, false),
                new SyncedLyrics.WordSpan("Two", 11_000L, 12_000L, false, false),
                new SyncedLyrics.WordSpan("Three", 12_000L, 13_000L, false, false)
        );
        SyncedLyrics.LyricLine line = new SyncedLyrics.LyricLine(
                0, 10_000L, 13_000L, "One Two Three", words, false);
        SyncedLyrics lyrics = new SyncedLyrics(
                "k|t", "T", "K", "", 180_000L,
                SyncedLyrics.SyncLevel.WORD, SyncedLyrics.SourceProvider.LRC_RED, false,
                Collections.singletonList(line));

        KineticLyricsLayoutEngine engine = new KineticLyricsLayoutEngine();
        KineticLyricsLayoutEngine.FrameState state = new KineticLyricsLayoutEngine.FrameState();
        AudioEnergySnapshot energy = new AudioEnergySnapshot();

        // Neutral offset=0 -> word 1 ("Two")
        engine.updateFrameState(lyrics, 0L, 11_500L, 1000L, 1000L, 1.0f, true, energy, state);
        assertEquals(1, state.activeWordIndex);

        // Swipe RIGHT 60dp (offset = -1000ms) -> effectivePos = 12_500ms -> advances forward to word 2 ("Three")!
        engine.updateFrameState(lyrics, right60dp, 11_500L, 1000L, 1000L, 1.0f, true, energy, state);
        assertEquals(12_500L, state.effectivePositionMs);
        assertEquals(2, state.activeWordIndex);

        // Swipe LEFT 60dp (offset = +1000ms) -> effectivePos = 10_500ms -> rewinds backward to word 0 ("One")!
        long left60dp = KineticLyricsLayoutEngine.applySwipeToOffsetMs(0L, -120f, density);
        engine.updateFrameState(lyrics, left60dp, 11_500L, 1000L, 1000L, 1.0f, true, energy, state);
        assertEquals(10_500L, state.effectivePositionMs);
        assertEquals(0, state.activeWordIndex);

        // 3. Dual-speed acceleration beyond 100dp: 220dp = 100dp*(1000/60) + 120dp*(2500/60) = 6666.7ms -> 6700ms
        long right220dp = KineticLyricsLayoutEngine.applySwipeToOffsetMs(0L, 440f, density);
        assertEquals(-6700L, right220dp);
        assertEquals("Sync +6.7s", KineticLyricsLayoutEngine.formatManualSyncPillText(right220dp));

        // 4. Hard clamping at +/- 90_000ms and zero formatting
        assertEquals(-90_000L, KineticLyricsLayoutEngine.applySwipeToOffsetMs(0L, 20_000f, density));
        assertEquals(90_000L, KineticLyricsLayoutEngine.applySwipeToOffsetMs(0L, -20_000f, density));
        assertEquals("Sync 0.0s", KineticLyricsLayoutEngine.formatManualSyncPillText(0L));
    }

    @Test
    public void testInstrumentalPassageDetectionIntroMidSongGapAndEmptyLine() {
        SyncedLyrics.LyricLine line0 = new SyncedLyrics.LyricLine(
                0, 20_000L, 24_000L, "First verse line",
                Collections.singletonList(new SyncedLyrics.WordSpan("First", 20_000L, 24_000L, false, false)),
                false);
        // 10-second guitar solo gap between line0 end (24s) and line1 start (34s) >= 4000ms!
        SyncedLyrics.LyricLine line1 = new SyncedLyrics.LyricLine(
                1, 34_000L, 38_000L, "Chorus returns",
                Collections.singletonList(new SyncedLyrics.WordSpan("Chorus", 34_000L, 38_000L, false, false)),
                false);
        // Explicit empty instrumental line at 38s..45s
        SyncedLyrics.LyricLine line2Empty = new SyncedLyrics.LyricLine(
                2, 38_000L, 45_000L, "", Collections.emptyList(), false);
        SyncedLyrics.LyricLine line3 = new SyncedLyrics.LyricLine(
                3, 45_000L, 49_000L, "Final line",
                Collections.singletonList(new SyncedLyrics.WordSpan("Final", 45_000L, 49_000L, false, false)),
                false);

        SyncedLyrics lyrics = new SyncedLyrics(
                "band|solo", "Solo Song", "Band", "", 200_000L,
                SyncedLyrics.SyncLevel.WORD, SyncedLyrics.SourceProvider.LRC_RED, false,
                Arrays.asList(line0, line1, line2Empty, line3));

        KineticLyricsLayoutEngine engine = new KineticLyricsLayoutEngine();
        KineticLyricsLayoutEngine.FrameState state = new KineticLyricsLayoutEngine.FrameState();
        AudioEnergySnapshot energy = new AudioEnergySnapshot();

        // 1. Initial intro (10s < 20s): instrumental passage -> beat-reactive song title + 50% countdown
        engine.updateFrameState(lyrics, 0L, 10_000L, 200_000L, 1000L, 1000L, 1.0f, true, energy, state);
        assertTrue(state.isInstrumentalPassage);
        assertEquals(-1, state.activeLineIndex);
        assertEquals(0, state.nextLineIndex);
        assertEquals(0.50f, state.passageCountdownProgress, 0.02f);

        // 2. Vocal resumes at 21s -> exits instrumental passage cleanly
        engine.updateFrameState(lyrics, 0L, 21_000L, 200_000L, 1000L, 1000L, 1.0f, true, energy, state);
        assertFalse(state.isInstrumentalPassage);
        assertEquals(0, state.activeLineIndex);

        // 3. Mid-song 10s guitar solo (25s, immediately past line0 end 24s before 34s) -> instrumental passage!
        engine.updateFrameState(lyrics, 0L, 25_000L, 200_000L, 1000L, 1000L, 1.0f, true, energy, state);
        assertTrue(state.isInstrumentalPassage);
        assertEquals(-1, state.activeLineIndex);
        assertEquals(1, state.nextLineIndex);
        assertEquals(0.10f, state.passageCountdownProgress, 0.02f);

        // 4. Vocal resumes at 35s
        engine.updateFrameState(lyrics, 0L, 35_000L, 200_000L, 1000L, 1000L, 1.0f, true, energy, state);
        assertFalse(state.isInstrumentalPassage);
        assertEquals(1, state.activeLineIndex);

        // 5. Explicit empty lyric line at 41s -> instrumental passage!
        engine.updateFrameState(lyrics, 0L, 41_000L, 200_000L, 1000L, 1000L, 1.0f, true, energy, state);
        assertTrue(state.isInstrumentalPassage);
        assertEquals(-1, state.activeLineIndex);
        assertEquals(3, state.nextLineIndex);

        // 6. Final vocal resumes at 46s
        engine.updateFrameState(lyrics, 0L, 46_000L, 200_000L, 1000L, 1000L, 1.0f, true, energy, state);
        assertFalse(state.isInstrumentalPassage);
        assertEquals(3, state.activeLineIndex);
    }

    @Test
    public void testSongProgressAndHoldSeekClamping() {
        // Song progress ratio for dual camera rings
        assertEquals(0f, KineticLyricsLayoutEngine.computeSongProgress(10_000L, 0L), 0.0001f);
        assertEquals(0f, KineticLyricsLayoutEngine.computeSongProgress(-500L, 200_000L), 0.0001f);
        assertEquals(0.25f, KineticLyricsLayoutEngine.computeSongProgress(50_000L, 200_000L), 0.0001f);
        assertEquals(1.0f, KineticLyricsLayoutEngine.computeSongProgress(240_000L, 200_000L), 0.0001f);

        // Hold-seek forward: 1.0s held (slow phase 5s/sec) -> +5000ms
        assertEquals(65_000L, KineticLyricsLayoutEngine.computeHoldSeekTargetMs(60_000L, 1000L, 1, 200_000L));
        // Hold-seek forward: 2.5s held (1.5s * 5s/s + 1.0s * 15s/s = 22.5s) -> +22500ms
        assertEquals(82_500L, KineticLyricsLayoutEngine.computeHoldSeekTargetMs(60_000L, 2500L, 1, 200_000L));
        // Hold-seek backward: 1.0s held -> -5000ms
        assertEquals(55_000L, KineticLyricsLayoutEngine.computeHoldSeekTargetMs(60_000L, 1000L, -1, 200_000L));
        // Clamped strictly to [0, durationMs]
        assertEquals(0L, KineticLyricsLayoutEngine.computeHoldSeekTargetMs(4_000L, 3000L, -1, 200_000L));
        assertEquals(200_000L, KineticLyricsLayoutEngine.computeHoldSeekTargetMs(190_000L, 3000L, 1, 200_000L));

        // Seek pill formatting
        assertEquals("« 01:18 / 03:26", KineticLyricsLayoutEngine.formatSeekPillText(78_000L, 206_000L, -1));
        assertEquals("02:05 / 03:26 »", KineticLyricsLayoutEngine.formatSeekPillText(125_000L, 206_000L, 1));
    }
}
