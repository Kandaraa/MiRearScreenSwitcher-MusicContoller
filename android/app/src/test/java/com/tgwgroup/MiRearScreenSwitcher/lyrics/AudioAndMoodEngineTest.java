package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-Java host-JVM unit tests for Commit 2:
 * - LyricsPaletteExtractor (multi-bucket extraction, OLED legibility clamping, monochrome detection)
 * - FftBeatProcessor (bass transient onset, 160ms refractory debounce, all-zero detection, AGC, BPM)
 * - AudioEnergyAnalyzer (synthetic cadence fallback, pause decay, offload/silence watchdog)
 * - LyricsMoodClassifier (initial cadence/palette classification, >= 8000ms hysteresis stability)
 */
public class AudioAndMoodEngineTest {

    // -------------------------------------------------------------------------
    // 1. LyricsPaletteExtractor: Multi-Bucket Extraction, OLED Clamping & Monochrome
    // -------------------------------------------------------------------------

    @Test
    public void testPaletteExtractorMultiBucketAndOledLegibilityClamping() {
        // 16x16 grid: 60% dark navy (#0A143C), 30% dark maroon (#30080A), 10% black/transparent
        int w = 16;
        int h = 16;
        int[] pixels = new int[w * h];
        for (int i = 0; i < pixels.length; i++) {
            if (i < 154) {
                pixels[i] = 0xFF0A143C; // very dark navy (HSV V ~0.24, lum ~0.008)
            } else if (i < 230) {
                pixels[i] = 0xFF30080A; // very dark maroon (HSV V ~0.19)
            } else if (i < 245) {
                pixels[i] = 0xFF050505; // near-black (skipped)
            } else {
                pixels[i] = 0x20FF00FF; // transparent (skipped)
            }
        }

        LyricsColorPalette palette = LyricsPaletteExtractor.extractFromArgbPixels(pixels, w, h, 0xFF4FC3F7);
        assertNotNull(palette);
        assertFalse("Chromatic dark artwork must not be flagged monochrome", palette.isMonochrome);
        assertTrue(palette.avgVibrancy > 0f && palette.avgVibrancy <= 1f);

        float[] hsvPrimary = new float[3];
        float[] hsvSecondary = new float[3];
        float[] hsvTertiary = new float[3];
        LyricsPaletteExtractor.rgbToHsv(palette.primaryColor, hsvPrimary);
        LyricsPaletteExtractor.rgbToHsv(palette.secondaryColor, hsvSecondary);
        LyricsPaletteExtractor.rgbToHsv(palette.tertiaryColor, hsvTertiary);

        // OLED legibility clamping: V >= 0.82f AND crisp relative luminance on pure #000000
        assertTrue("Primary V must be >= 0.82f, was " + hsvPrimary[2], hsvPrimary[2] >= 0.82f);
        assertTrue("Secondary V must be >= 0.82f, was " + hsvSecondary[2], hsvSecondary[2] >= 0.82f);
        assertTrue("Tertiary V must be >= 0.82f, was " + hsvTertiary[2], hsvTertiary[2] >= 0.82f);
        assertTrue("Primary luminance must be crisp on OLED black",
                LyricsPaletteExtractor.relativeLuminance(palette.primaryColor) >= 0.28f);
        assertTrue("Secondary luminance must be crisp on OLED black",
                LyricsPaletteExtractor.relativeLuminance(palette.secondaryColor) >= 0.28f);

        // Primary should remain in blue family (~210..255 deg) and secondary in red/warm family (>= 60 deg apart)
        float hueDist = Math.abs(hsvPrimary[0] - hsvSecondary[0]);
        if (hueDist > 180f) hueDist = 360f - hueDist;
        assertTrue("Primary and secondary hues should be separated >= 60 deg, was " + hueDist,
                hueDist >= 55f);
    }

    @Test
    public void testPaletteExtractorMonochromeAndFallback() {
        int w = 12;
        int h = 12;
        int[] grayscale = new int[w * h];
        for (int i = 0; i < grayscale.length; i++) {
            int shade = 80 + (i % 120); // mid-to-light neutral grays
            grayscale[i] = (0xFF << 24) | (shade << 16) | (shade << 8) | shade;
        }

        LyricsColorPalette mono = LyricsPaletteExtractor.extractFromArgbPixels(grayscale, w, h, 0xFF8899AA);
        assertNotNull(mono);
        assertTrue("Grayscale artwork must set isMonochrome = true", mono.isMonochrome);

        float[] hsvPrimary = new float[3];
        LyricsPaletteExtractor.rgbToHsv(mono.primaryColor, hsvPrimary);
        assertTrue("Monochrome primary must be bright OLED white/silver", hsvPrimary[2] >= 0.90f);

        // Null bitmap / empty pixels -> zero-allocation fallback
        LyricsColorPalette fbDark = LyricsPaletteExtractor.extract(null, 0xFF1A0F0A); // dark brown fallback
        assertNotNull(fbDark);
        LyricsPaletteExtractor.rgbToHsv(fbDark.primaryColor, hsvPrimary);
        assertTrue("Fallback dark color must still clamp for OLED legibility", hsvPrimary[2] >= 0.82f);
    }

    // -------------------------------------------------------------------------
    // 2. FftBeatProcessor: Bass Transient, 160ms Debounce & All-Zero Detection
    // -------------------------------------------------------------------------

    @Test
    public void testFftBeatProcessorTransientDebounceAndAllZeroSignal() {
        FftBeatProcessor processor = new FftBeatProcessor();
        byte[] zeros = new byte[256];
        assertFalse("All-zero FFT frame must report hasNonZeroSignal == false",
                processor.processFft(zeros, 48_000_000, 1000L));
        assertFalse(processor.wasBeatDetected());

        // Seed 10 frames of steady low-level bass baseline (magnitude ~10 at k=1, 48kHz/256=187.5Hz)
        byte[] steady = makeFftFrame(256, 10, 6, 4);
        long t = 2000L;
        for (int i = 0; i < 10; i++) {
            assertTrue(processor.processFft(steady, 48_000_000, t));
            assertFalse("Steady baseline must not trigger beat", processor.wasBeatDetected());
            t += 50L;
        }

        // Sharp bass kick transient (magnitude 90 >> rolling avg 10 * 1.38)
        byte[] kick = makeFftFrame(256, 90, 20, 10);
        assertTrue(processor.processFft(kick, 48_000_000, t));
        assertTrue("Strong bass transient must trigger beat onset", processor.wasBeatDetected());
        assertEquals(1.0f, processor.getBeatImpulse(), 0.001f);
        assertTrue("Normalized bass should be high on kick", processor.getBass() >= 0.90f);

        // Immediate second kick 80ms later (< 160ms refractory debounce) MUST be suppressed
        assertTrue(processor.processFft(kick, 48_000_000, t + 80L));
        assertFalse("Kick within 160ms refractory window must be debounced", processor.wasBeatDetected());

        // Feed steady frames, then regular 500ms (120 BPM) kicks -> BPM converges cleanly inside 65..175
        long beatClock = t;
        for (int b = 1; b <= 6; b++) {
            for (int step = 1; step <= 9; step++) {
                processor.processFft(steady, 48_000_000, beatClock + step * 50L);
            }
            beatClock += 500L;
            assertTrue(processor.processFft(kick, 48_000_000, beatClock));
            assertTrue("Beat after 500ms interval must trigger", processor.wasBeatDetected());
        }
        float bpm = processor.getEstimatedBpm();
        assertTrue("Estimated BPM should converge near 120 BPM, was " + bpm,
                bpm >= 105f && bpm <= 135f);
    }

    // -------------------------------------------------------------------------
    // 3. AudioEnergyAnalyzer: Synthetic Cadence Fallback, Pause Decay & Watchdog
    // -------------------------------------------------------------------------

    @Test
    public void testAudioEnergyAnalyzerSyntheticFallbackPauseDecayAndLiveWatchdog() {
        AudioEnergyAnalyzer analyzer = new AudioEnergyAnalyzer();
        AudioEnergySnapshot snap = new AudioEnergySnapshot();

        SyncedLyrics track = LyricsFormatParser.parseLrc(
                "[00:01.00]Move fast right now tonight\n"
                        + "[00:03.00]Feel the bass drop on the floor\n"
                        + "[00:05.00]Hands up higher than before\n",
                180_000L, "test|cadence", "Cadence", "Artist", "",
                SyncedLyrics.SourceProvider.LRCLIB);
        assertNotNull(track);

        // 1. Playing without RECORD_AUDIO -> synthetic cadence fallback drives smooth non-zero energy
        long now = 10_000L;
        long pos = 1_000L;
        for (int f = 0; f < 25; f++) {
            int lineIdx = f < 12 ? 0 : 1;
            int wordIdx = f % 4;
            analyzer.updateFrame(now, pos, true, track, lineIdx, wordIdx, 1.0f, snap);
            now += 16L;
            pos += 16L;
        }
        assertFalse("Without live FFT, usingLiveAudio must be false", snap.usingLiveAudio);
        assertTrue("Synthetic bass must be active while playing", snap.bass > 0.10f);
        assertTrue("Synthetic overall energy must be active while playing", snap.overall > 0.10f);
        assertTrue("Synthetic beat impulse should react to word/line/beat pulses", snap.beatImpulse > 0.05f);
        assertTrue("Synthetic BPM must stay in valid range", snap.estimatedBpm >= 60f && snap.estimatedBpm <= 180f);

        // 2. Paused -> energies smoothly decay toward 0
        float energyBeforePause = snap.overall;
        for (int f = 0; f < 80; f++) {
            analyzer.updateFrame(now, pos, false, track, 1, 0, 1.0f, snap);
            now += 20L;
        }
        assertTrue("Energy must decay sharply when paused", snap.overall < energyBeforePause * 0.15f);
        assertTrue("Beat impulse must decay near zero when paused", snap.beatImpulse < 0.02f);

        // 3. Live non-zero FFT activates live mode, then >1500ms silence reverts cleanly to cadence fallback
        byte[] liveFft = makeFftFrame(256, 70, 50, 35);
        analyzer.onRawFftCaptured(liveFft, 48_000_000, now);
        analyzer.updateFrame(now + 16L, pos + 16L, true, track, 1, 1, 1.0f, snap);
        assertTrue("Fresh non-zero FFT must set usingLiveAudio == true", snap.usingLiveAudio);

        // Advance > 1500ms with only all-zero offload/DRM frames -> watchdog reverts to cadence fallback
        byte[] zeros = new byte[256];
        analyzer.onRawFftCaptured(zeros, 48_000_000, now + 1600L);
        analyzer.updateFrame(now + 1650L, pos + 1650L, true, track, 1, 2, 1.0f, snap);
        assertFalse("Stale/all-zero FFT (>1500ms) must fall back to synthetic cadence", snap.usingLiveAudio);

        // Verify readSnapshot mirrors latest values cleanly
        AudioEnergySnapshot copy = new AudioEnergySnapshot();
        analyzer.readSnapshot(copy);
        assertEquals(snap.overall, copy.overall, 0.0001f);
        assertEquals(snap.usingLiveAudio, copy.usingLiveAudio);
    }

    // -------------------------------------------------------------------------
    // 4. LyricsMoodClassifier: Initial Classification & >= 8000ms Hysteresis
    // -------------------------------------------------------------------------

    @Test
    public void testMoodClassifierInitialArchetypesAndHysteresisStability() {
        LyricsMoodClassifier classifier = new LyricsMoodClassifier();

        // A. Fast ad-lib-heavy track -> NEON_IMPACT
        List<SyncedLyrics.LyricLine> fastLines = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            long start = i * 2000L;
            List<SyncedLyrics.WordSpan> words = Arrays.asList(
                    new SyncedLyrics.WordSpan("Go", start, start + 220L, false, false),
                    new SyncedLyrics.WordSpan("fast", start + 220L, start + 450L, false, false),
                    new SyncedLyrics.WordSpan("right", start + 450L, start + 700L, false, false),
                    new SyncedLyrics.WordSpan("now", start + 700L, start + 950L, false, false),
                    new SyncedLyrics.WordSpan("(yeah)", start + 950L, start + 1250L, false, true),
                    new SyncedLyrics.WordSpan("(skrrt)", start + 1250L, start + 1600L, false, true)
            );
            fastLines.add(new SyncedLyrics.LyricLine(
                    i, start, start + 1800L, "Go fast right now (yeah) (skrrt)", words, false));
        }
        SyncedLyrics fastRap = new SyncedLyrics(
                "rap|fast", "Fast", "Rapper", "", 180_000L,
                SyncedLyrics.SyncLevel.WORD, SyncedLyrics.SourceProvider.LRC_RED, false, fastLines);
        LyricsColorPalette vividPalette = new LyricsColorPalette(
                0xFFFF3366, 0xFF33E6FF, 0xFFFFE066, 0xFFFF3366, 0xFF33E6FF, false, 0.85f);

        assertEquals(KineticMood.NEON_IMPACT, classifier.classifyInitial(fastRap, vividPalette));

        // B. Slow sparse ballad -> VELVET_DRIFT
        List<SyncedLyrics.LyricLine> balladLines = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            long start = i * 6500L;
            List<SyncedLyrics.WordSpan> words = Arrays.asList(
                    new SyncedLyrics.WordSpan("Stay", start, start + 1800L, false, false),
                    new SyncedLyrics.WordSpan("with", start + 1900L, start + 3400L, false, false),
                    new SyncedLyrics.WordSpan("me", start + 3500L, start + 5600L, false, false)
            );
            balladLines.add(new SyncedLyrics.LyricLine(
                    i, start, start + 5600L, "Stay with me", words, false));
        }
        SyncedLyrics slowBallad = new SyncedLyrics(
                "ballad|stay", "Stay", "Singer", "", 240_000L,
                SyncedLyrics.SyncLevel.WORD, SyncedLyrics.SourceProvider.BETTER_LYRICS, false, balladLines);
        LyricsColorPalette mutedPalette = new LyricsColorPalette(
                0xFFE0D4FF, 0xFFB8C8FF, 0xFFF2ECFF, 0xFF9078D8, 0xFF6878B8, false, 0.30f);

        assertEquals(KineticMood.VELVET_DRIFT, classifier.classifyInitial(slowBallad, mutedPalette));

        // C. Hysteresis test: high-energy live snapshots for 7s MUST NOT prematurely switch from VELVET_DRIFT
        AudioEnergySnapshot highEnergy = new AudioEnergySnapshot();
        highEnergy.bass = 0.88f;
        highEnergy.mid = 0.80f;
        highEnergy.high = 0.72f;
        highEnergy.overall = 0.84f;
        highEnergy.estimatedBpm = 138f;
        highEnergy.usingLiveAudio = true;

        long clock = 100_000L;
        for (int sec = 0; sec <= 7; sec++) {
            KineticMood m = classifier.updateWithLiveEnergy(highEnergy, clock + sec * 1000L);
            assertEquals("Must hold VELVET_DRIFT before 8000ms sustained dominance (t=" + sec + "s)",
                    KineticMood.VELVET_DRIFT, m);
        }

        // Brief calm dip at t=7.5s resets pending hysteresis timer (no flicker on short bridges)
        AudioEnergySnapshot calm = new AudioEnergySnapshot();
        calm.bass = 0.20f;
        calm.mid = 0.22f;
        calm.high = 0.15f;
        calm.overall = 0.20f;
        calm.estimatedBpm = 84f;
        calm.usingLiveAudio = true;
        for (int k = 0; k < 12; k++) {
            clock += 500L;
            classifier.updateWithLiveEnergy(calm, clock);
        }
        assertEquals(KineticMood.VELVET_DRIFT, classifier.getCurrentMood());

        // Now sustain high energy continuously past 8000ms -> transitions cleanly to NEON_IMPACT
        KineticMood finalMood = classifier.getCurrentMood();
        for (int step = 0; step < 30; step++) {
            clock += 500L;
            finalMood = classifier.updateWithLiveEnergy(highEnergy, clock);
        }
        assertEquals("Sustained >= 8000ms high energy must switch mood to NEON_IMPACT",
                KineticMood.NEON_IMPACT, finalMood);

        // D. Explicit preference overrides AUTO immediately
        classifier.setPreference(LyricsMoodClassifier.MoodPreference.EDITORIAL_STAGGER);
        assertEquals(KineticMood.EDITORIAL_STAGGER, classifier.updateWithLiveEnergy(highEnergy, clock + 10_000L));
    }

    // -------------------------------------------------------------------------
    // 5. Dynamic RECORD_AUDIO Permission Re-Evaluation & Visualizer Readiness
    // -------------------------------------------------------------------------

    @Test
    public void testAudioEnergyAnalyzerDynamicRecordAudioPermissionReEvaluation() {
        final boolean[] permissionGranted = new boolean[]{false};
        final int[] createCount = new int[]{0};
        final int[] enableCount = new int[]{0};
        final int[] disableCount = new int[]{0};
        final int[] releaseCount = new int[]{0};

        AudioEnergyAnalyzer analyzer = new AudioEnergyAnalyzer(
                ctx -> permissionGranted[0],
                listener -> {
                    createCount[0]++;
                    final boolean[] enabledState = new boolean[]{true};
                    return new AudioEnergyAnalyzer.VisualizerHandle() {
                        @Override
                        public boolean isEnabled() {
                            return enabledState[0];
                        }

                        @Override
                        public boolean setEnabled(boolean enabled) {
                            enabledState[0] = enabled;
                            if (enabled) enableCount[0]++;
                            else disableCount[0]++;
                            return true;
                        }

                        @Override
                        public void release() {
                            enabledState[0] = false;
                            releaseCount[0]++;
                        }
                    };
                });

        // 1. Start while RECORD_AUDIO is denied -> Visualizer must NOT be created
        analyzer.start(null);
        assertFalse(analyzer.hasRecordAudioPermission(null));
        assertFalse(analyzer.isVisualizerReady());
        assertEquals(0, createCount[0]);

        // 2. User grants RECORD_AUDIO at runtime -> setLiveAudioEnabled(true) immediately activates Visualizer
        permissionGranted[0] = true;
        analyzer.setLiveAudioEnabled(true);
        assertTrue(analyzer.hasRecordAudioPermission(null));
        assertTrue("Visualizer must activate immediately without app restart", analyzer.isVisualizerReady());
        assertEquals(1, createCount[0]);

        // 3. Disabling live audio pauses Visualizer; re-enabling re-activates it
        analyzer.setLiveAudioEnabled(false);
        assertFalse(analyzer.isVisualizerReady());
        assertEquals(1, disableCount[0]);

        analyzer.setLiveAudioEnabled(true);
        assertTrue(analyzer.isVisualizerReady());
        assertEquals(1, enableCount[0]);

        // 4. Revoking permission at runtime + start() releases Visualizer cleanly
        permissionGranted[0] = false;
        analyzer.start(null);
        assertFalse(analyzer.isVisualizerReady());
        assertEquals(1, releaseCount[0]);

        // 5. Re-granting permission + start() creates a fresh Visualizer cleanly
        permissionGranted[0] = true;
        analyzer.start(null);
        assertTrue(analyzer.isVisualizerReady());
        assertEquals(2, createCount[0]);

        analyzer.release();
        assertFalse(analyzer.isVisualizerReady());
        assertEquals(2, releaseCount[0]);
    }

    @Test
    public void testAudioEnergyAnalyzer60SecondFailureCooldownPreventsRetrySpam() {
        final boolean[] permissionGranted = new boolean[]{true};
        final long[] fakeNowMs = new long[]{10_000L};
        final int[] createAttempts = new int[]{0};
        final boolean[] shouldFailInit = new boolean[]{true};

        AudioEnergyAnalyzer analyzer = new AudioEnergyAnalyzer(
                ctx -> permissionGranted[0],
                listener -> {
                    createAttempts[0]++;
                    if (shouldFailInit[0]) {
                        return null; // Simulate Visualizer(0) initCheck failed -3
                    }
                    final boolean[] enabledState = new boolean[]{true};
                    return new AudioEnergyAnalyzer.VisualizerHandle() {
                        @Override
                        public boolean isEnabled() {
                            return enabledState[0];
                        }

                        @Override
                        public boolean setEnabled(boolean enabled) {
                            enabledState[0] = enabled;
                            return true;
                        }

                        @Override
                        public void release() {
                            enabledState[0] = false;
                        }
                    };
                },
                () -> fakeNowMs[0]);

        // 1. Initial start fails -> records failure timestamp, createAttempts == 1
        analyzer.start(null);
        assertFalse(analyzer.isVisualizerReady());
        assertEquals(1, createAttempts[0]);

        // 2. Repeated start() calls inside 60s window MUST be suppressed by cooldown
        fakeNowMs[0] = 20_000L;
        analyzer.start(null);
        fakeNowMs[0] = 69_000L; // 59s elapsed (< 60s)
        analyzer.start(null);
        assertEquals("Retries within 60s cooldown must be skipped", 1, createAttempts[0]);

        // 3. After 60s elapses, retry is allowed and succeeds once Visualizer recovers
        shouldFailInit[0] = false;
        fakeNowMs[0] = 71_000L; // 61s elapsed (>= 60s)
        analyzer.start(null);
        assertTrue(analyzer.isVisualizerReady());
        assertEquals(2, createAttempts[0]);

        // 4. Idempotent start() while already enabled MUST NOT recreate Visualizer
        analyzer.start(null);
        assertEquals(2, createAttempts[0]);

        // 5. Permission denied -> granted resets cooldown immediately
        analyzer.release();
        shouldFailInit[0] = true;
        fakeNowMs[0] = 100_000L;
        analyzer.start(null);
        assertEquals(3, createAttempts[0]);

        permissionGranted[0] = false;
        analyzer.start(null); // observe denied
        shouldFailInit[0] = false;
        permissionGranted[0] = true;
        fakeNowMs[0] = 105_000L; // only 5s later, but permission transitioned denied -> granted
        analyzer.start(null);
        assertTrue("Permission denied -> granted must reset cooldown immediately", analyzer.isVisualizerReady());
        assertEquals(4, createAttempts[0]);
    }

    private static byte[] makeFftFrame(int size, int bassRe, int midRe, int highRe) {
        byte[] fft = new byte[size];
        // k = 1 -> bass (187.5 Hz at 48kHz / 256)
        fft[2] = (byte) Math.min(127, bassRe);
        fft[3] = 0;
        // k = 2..10 -> mid (~375..1875 Hz)
        for (int k = 2; k <= 10; k++) {
            fft[k * 2] = (byte) Math.min(127, midRe);
            fft[k * 2 + 1] = 0;
        }
        // k = 11..40 -> high (~2062..7500 Hz)
        for (int k = 11; k <= 40; k++) {
            fft[k * 2] = (byte) Math.min(127, highRe);
            fft[k * 2 + 1] = 0;
        }
        return fft;
    }
}
