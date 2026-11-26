package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.os.SystemClock;
import android.util.Log;

import com.tgwgroup.MiRearScreenSwitcher.BuildConfig;

import java.util.Locale;

/**
 * Real-time zero-allocation audio energy & beat analyzer wrapping Android {@link Visualizer}
 * (session 0) with an automatic silence/offload watchdog and Lyrics-Cadence synthetic fallback.
 *
 * RECORD_AUDIO is strictly optional: if denied, disabled, or audio offload/DRM produces
 * all-zero FFT frames, {@link #updateFrame} seamlessly synthesizes musical beat & cadence
 * energy from the active {@link SyncedLyrics} timing.
 */
public final class AudioEnergyAnalyzer {
    private static final String LOG_TAG = "MRSS_AudioEnergy";
    private static final int MAX_CAPTURE_SIZE = 256;
    private static final int MAX_CAPTURE_RATE_MHZ = 20_000; // 20 Hz
    static final long LIVE_SIGNAL_STALE_MS = 1500L;
    static final long VISUALIZER_RETRY_COOLDOWN_MS = 60_000L;
    private static final long DEBUG_TELEMETRY_INTERVAL_MS = 250L;
    private static final boolean VERBOSE_FFT_LOG = false;
    private static final long NO_FAILURE_SENTINEL = Long.MIN_VALUE / 2L;
    private static final float DEFAULT_SYNTHETIC_BPM = 112f;

    interface PermissionChecker {
        boolean isGranted(Context ctx);
    }

    interface VisualizerHandle {
        boolean isEnabled();
        boolean setEnabled(boolean enabled);
        void release();

        default int getScalingMode() {
            return -1;
        }
    }

    interface VisualizerFactory {
        VisualizerHandle createAndStart(Visualizer.OnDataCaptureListener listener);
    }

    interface MonotonicClock {
        long nowMs();
    }

    private final FftBeatProcessor fftProcessor = new FftBeatProcessor();
    private final Object liveLock = new Object();
    private final AudioEnergySnapshot currentSnapshot = new AudioEnergySnapshot();
    private final PermissionChecker permissionChecker;
    private final VisualizerFactory visualizerFactory;
    private final MonotonicClock clock;

    private VisualizerHandle visualizerHandle;
    private volatile Context appContext;
    private volatile boolean started = false;
    private volatile boolean liveAudioEnabled = true;
    private volatile boolean visualizerActive = false;
    private boolean lastObservedPermissionGranted = false;
    private long lastVisualizerInitFailureMs = NO_FAILURE_SENTINEL;
    private boolean failureWarningLogged = false;

    // Live FFT targets written on Visualizer callback thread, consumed on UI Choreographer thread
    private float liveTargetBass = 0f;
    private float liveTargetMid = 0f;
    private float liveTargetHigh = 0f;
    private float liveTargetOverall = 0f;
    private float liveTargetBpm = DEFAULT_SYNTHETIC_BPM;
    private float pendingLiveBeatImpulse = 0f;
    private long lastNonZeroAudioMs = -10_000L;
    private volatile float latestRawPeak = 0f;
    private long lastDebugTelemetryMs = -10_000L;

    // UI-frame smoothed state (zero allocations in updateFrame / readSnapshot)
    private float curBass = 0f;
    private float curMid = 0f;
    private float curHigh = 0f;
    private float curOverall = 0f;
    private float curBeatImpulse = 0f;
    private float curBpm = DEFAULT_SYNTHETIC_BPM;
    private boolean curUsingLiveAudio = false;
    private long lastFrameMs = -1L;

    // Cached synthetic cadence metrics per SyncedLyrics reference (avoids per-frame scan)
    private SyncedLyrics cachedLyricsRef = null;
    private float cachedSyntheticBpm = DEFAULT_SYNTHETIC_BPM;
    private float cachedCadenceIntensity = 0.54f;
    private int lastActiveLineIdx = -1;
    private int lastActiveWordIdx = -1;
    private long lastSyntheticBeatTick = -1L;

    // Pre-allocated Visualizer callback to avoid allocation on start/restart
    private final Visualizer.OnDataCaptureListener captureListener = new Visualizer.OnDataCaptureListener() {
        @Override
        public void onWaveFormDataCapture(Visualizer v, byte[] waveform, int samplingRate) {
            // Unused; waveform capture disabled for minimal overhead
        }

        @Override
        public void onFftDataCapture(Visualizer v, byte[] fft, int samplingRate) {
            onRawFftCaptured(fft, samplingRate, clock.nowMs());
        }
    };

    public AudioEnergyAnalyzer() {
        this(AudioEnergyAnalyzer::checkAndroidRecordAudioPermission,
                AudioEnergyAnalyzer::createAndroidVisualizerHandle,
                AudioEnergyAnalyzer::monotonicNowMs);
    }

    AudioEnergyAnalyzer(PermissionChecker permissionChecker, VisualizerFactory visualizerFactory) {
        this(permissionChecker, visualizerFactory, AudioEnergyAnalyzer::monotonicNowMs);
    }

    AudioEnergyAnalyzer(
            PermissionChecker permissionChecker,
            VisualizerFactory visualizerFactory,
            MonotonicClock clock) {
        this.permissionChecker = permissionChecker != null
                ? permissionChecker
                : AudioEnergyAnalyzer::checkAndroidRecordAudioPermission;
        this.visualizerFactory = visualizerFactory != null
                ? visualizerFactory
                : AudioEnergyAnalyzer::createAndroidVisualizerHandle;
        this.clock = clock != null ? clock : AudioEnergyAnalyzer::monotonicNowMs;
    }

    public void setLiveAudioEnabled(boolean enabled) {
        boolean wasEnabled = this.liveAudioEnabled;
        this.liveAudioEnabled = enabled;
        if (!enabled) {
            synchronized (liveLock) {
                disableVisualizerLocked();
                clearLiveTargetsLocked();
            }
            return;
        }
        // Dynamically re-evaluate RECORD_AUDIO permission and activate Visualizer immediately if started
        Context ctx = this.appContext;
        if (started) {
            refreshVisualizerState(ctx, !wasEnabled);
        } else {
            boolean granted = hasRecordAudioPermission(ctx);
            synchronized (liveLock) {
                if (granted && !lastObservedPermissionGranted) {
                    lastVisualizerInitFailureMs = NO_FAILURE_SENTINEL;
                    failureWarningLogged = false;
                }
                lastObservedPermissionGranted = granted;
            }
        }
    }

    public void setLiveAudioEnabled(Context ctx, boolean enabled) {
        rememberContext(ctx);
        setLiveAudioEnabled(enabled);
    }

    public boolean isLiveAudioEnabled() {
        return liveAudioEnabled;
    }

    public boolean isVisualizerReady() {
        return visualizerActive;
    }

    public boolean hasRecordAudioPermission(Context ctx) {
        Context target = ctx != null ? ctx : this.appContext;
        try {
            return permissionChecker.isGranted(target);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Starts live Visualizer(0) FFT capture if {@code liveAudioEnabled} is true and
     * {@link Manifest.permission#RECORD_AUDIO} is currently granted.
     * Idempotent when already running; enforces a 60s failure cooldown on init errors.
     */
    public void start(Context ctx) {
        rememberContext(ctx);
        started = true;
        refreshVisualizerState(ctx != null ? ctx : this.appContext, false);
    }

    private void refreshVisualizerState(Context ctx, boolean explicitReEnableToggle) {
        boolean granted = hasRecordAudioPermission(ctx);
        synchronized (liveLock) {
            boolean permissionJustGranted = granted && !lastObservedPermissionGranted;
            lastObservedPermissionGranted = granted;
            if (permissionJustGranted || explicitReEnableToggle) {
                lastVisualizerInitFailureMs = NO_FAILURE_SENTINEL;
                failureWarningLogged = false;
            }

            if (!started || !liveAudioEnabled || !granted) {
                if (!granted && visualizerHandle != null) {
                    releaseVisualizerLocked();
                } else {
                    disableVisualizerLocked();
                }
                clearLiveTargetsLocked();
                return;
            }

            // Idempotent fast-path: already active and enabled
            if (visualizerHandle != null) {
                if (visualizerHandle.isEnabled()) {
                    visualizerActive = true;
                    return;
                }
                if (visualizerHandle.setEnabled(true)) {
                    visualizerActive = true;
                    return;
                }
                releaseVisualizerLocked();
            }

            // 60-second failure cooldown to prevent initCheck failed -3 log/retry spam
            long now = clock.nowMs();
            if (lastVisualizerInitFailureMs > (NO_FAILURE_SENTINEL / 2L)
                    && (now - lastVisualizerInitFailureMs) < VISUALIZER_RETRY_COOLDOWN_MS) {
                visualizerActive = false;
                return;
            }

            try {
                VisualizerHandle created = visualizerFactory.createAndStart(captureListener);
                if (created != null) {
                    visualizerHandle = created;
                    visualizerActive = true;
                    lastVisualizerInitFailureMs = NO_FAILURE_SENTINEL;
                    failureWarningLogged = false;
                } else {
                    recordInitFailureLocked(now, "initCheck");
                }
            } catch (Throwable t) {
                releaseVisualizerLocked();
                recordInitFailureLocked(now, t.getClass().getSimpleName());
            }
        }
    }

    private void recordInitFailureLocked(long nowMs, String reason) {
        visualizerActive = false;
        lastVisualizerInitFailureMs = nowMs;
        if (!failureWarningLogged) {
            failureWarningLogged = true;
            logSafeW("Visualizer(0) unavailable (" + reason + "), using cadence fallback (60s cooldown)");
        }
    }

    private void rememberContext(Context ctx) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext();
            this.appContext = (app != null) ? app : ctx;
        } catch (Throwable ignored) {
            this.appContext = ctx;
        }
    }

    /**
     * Pauses Visualizer capture and zeroes live targets (e.g. when playback pauses or display turns off).
     */
    public void pause() {
        started = false;
        synchronized (liveLock) {
            disableVisualizerLocked();
            clearLiveTargetsLocked();
        }
    }

    /**
     * Disables and releases the Visualizer and resets all internal state cleanly.
     */
    public void release() {
        started = false;
        synchronized (liveLock) {
            releaseVisualizerLocked();
            clearLiveTargetsLocked();
        }
        appContext = null;
        curBass = 0f;
        curMid = 0f;
        curHigh = 0f;
        curOverall = 0f;
        curBeatImpulse = 0f;
        curBpm = DEFAULT_SYNTHETIC_BPM;
        curUsingLiveAudio = false;
        lastFrameMs = -1L;
        lastActiveLineIdx = -1;
        lastActiveWordIdx = -1;
        lastSyntheticBeatTick = -1L;
        cachedLyricsRef = null;
        latestRawPeak = 0f;
        lastDebugTelemetryMs = -10_000L;
        currentSnapshot.reset();
    }

    /**
     * Package-private direct FFT hook used by {@link #captureListener} and host-JVM unit tests.
     * Performs zero heap allocations.
     */
    void onRawFftCaptured(byte[] fft, int samplingRateMhz, long nowElapsedMs) {
        if (!liveAudioEnabled) return;
        float peak = 0f;
        if (VERBOSE_FFT_LOG && BuildConfig.DEBUG && fft != null && fft.length >= 2) {
            float dc = Math.abs((float) fft[0]);
            if (dc > peak) peak = dc;
            for (int i = 2; i + 1 < fft.length; i += 2) {
                float re = fft[i];
                float im = fft[i + 1];
                float mag = (float) Math.sqrt(re * re + im * im);
                if (mag > peak) peak = mag;
            }
        }
        synchronized (liveLock) {
            latestRawPeak = peak;
            boolean hasNonZero = fftProcessor.processFft(fft, samplingRateMhz, nowElapsedMs);
            if (!hasNonZero) {
                return;
            }
            lastNonZeroAudioMs = nowElapsedMs;
            liveTargetBass = fftProcessor.getBass();
            liveTargetMid = fftProcessor.getMid();
            liveTargetHigh = fftProcessor.getHigh();
            liveTargetOverall = fftProcessor.getOverall();
            liveTargetBpm = fftProcessor.getEstimatedBpm();
            if (fftProcessor.wasBeatDetected()) {
                pendingLiveBeatImpulse = 1.0f;
            }
        }
    }

    /**
     * Advances smoothing, beat-impulse decay, and synthetic cadence fallback for one display frame.
     * Guaranteed zero heap allocations.
     */
    public void updateFrame(
            long nowElapsedMs,
            long trackPositionMs,
            boolean isPlaying,
            SyncedLyrics lyrics,
            int activeLineIdx,
            int activeWordIdx,
            float playbackSpeed,
            AudioEnergySnapshot out) {
        long dtMs;
        if (lastFrameMs < 0L) {
            dtMs = 16L;
        } else {
            long rawDt = nowElapsedMs - lastFrameMs;
            dtMs = rawDt < 1L ? 1L : (rawDt > 50L ? 50L : rawDt);
        }
        lastFrameMs = nowElapsedMs;

        float bandAlpha = 1f - (float) Math.exp(-dtMs / 65.0);
        float pauseDecayAlpha = 1f - (float) Math.exp(-dtMs / 180.0);
        // Smooth beat transient decay (~220ms effective envelope)
        float impulseDecay = (float) Math.exp(-dtMs / 95.0);
        float bpmAlpha = 1f - (float) Math.exp(-dtMs / 400.0);

        if (!isPlaying) {
            curBass += (0f - curBass) * pauseDecayAlpha;
            curMid += (0f - curMid) * pauseDecayAlpha;
            curHigh += (0f - curHigh) * pauseDecayAlpha;
            curOverall += (0f - curOverall) * pauseDecayAlpha;
            curBeatImpulse *= impulseDecay;
            if (curBass < 0.001f) curBass = 0f;
            if (curMid < 0.001f) curMid = 0f;
            if (curHigh < 0.001f) curHigh = 0f;
            if (curOverall < 0.001f) curOverall = 0f;
            if (curBeatImpulse < 0.001f) curBeatImpulse = 0f;
            curUsingLiveAudio = false;
            synchronized (liveLock) {
                pendingLiveBeatImpulse = 0f;
            }
            writeSnapshot(out);
            return;
        }

        // Snapshot live FFT targets atomically
        float targetBass;
        float targetMid;
        float targetHigh;
        float targetOverall;
        float targetBpm;
        float consumedBeat;
        boolean liveFresh;

        synchronized (liveLock) {
            liveFresh = liveAudioEnabled
                    && lastNonZeroAudioMs >= 0L
                    && (nowElapsedMs - lastNonZeroAudioMs) <= LIVE_SIGNAL_STALE_MS;
            targetBass = liveTargetBass;
            targetMid = liveTargetMid;
            targetHigh = liveTargetHigh;
            targetOverall = liveTargetOverall;
            targetBpm = liveTargetBpm;
            consumedBeat = pendingLiveBeatImpulse;
            pendingLiveBeatImpulse = 0f;
        }

        if (liveFresh) {
            curUsingLiveAudio = true;
            curBass += (targetBass - curBass) * bandAlpha;
            curMid += (targetMid - curMid) * bandAlpha;
            curHigh += (targetHigh - curHigh) * bandAlpha;
            curOverall += (targetOverall - curOverall) * bandAlpha;
            curBeatImpulse *= impulseDecay;
            if (consumedBeat > curBeatImpulse) {
                curBeatImpulse = consumedBeat;
            }
            curBpm += (clampRange(targetBpm, 60f, 180f) - curBpm) * bpmAlpha;
            lastActiveLineIdx = activeLineIdx;
            lastActiveWordIdx = activeWordIdx;
        } else {
            // Automatic Lyrics-Cadence synthetic fallback
            curUsingLiveAudio = false;
            updateCachedLyricsCadence(lyrics);

            float safeSpeed = clampRange(playbackSpeed > 0f ? playbackSpeed : 1f, 0.5f, 2.0f);
            float effBpm = clampRange(cachedSyntheticBpm * safeSpeed, 60f, 180f);
            double beatPeriodMs = 60_000.0 / effBpm;
            long clockPosMs = trackPositionMs > 0L ? trackPositionMs : nowElapsedMs;
            if (clockPosMs < 0L) clockPosMs = 0L;

            long beatTick = (long) Math.floor(clockPosMs / beatPeriodMs);
            double beatPhase = (clockPosMs - (beatTick * beatPeriodMs)) / beatPeriodMs;
            if (beatPhase < 0.0) beatPhase = 0.0;
            if (beatPhase > 1.0) beatPhase = 1.0;

            boolean beatCrossed = (lastSyntheticBeatTick >= 0L && beatTick != lastSyntheticBeatTick);
            lastSyntheticBeatTick = beatTick;

            boolean lineChanged = (activeLineIdx >= 0 && activeLineIdx != lastActiveLineIdx);
            boolean wordChanged = (activeWordIdx >= 0 && activeWordIdx != lastActiveWordIdx);
            lastActiveLineIdx = activeLineIdx;
            lastActiveWordIdx = activeWordIdx;

            float downbeatWave = (float) Math.pow(Math.max(0.0, Math.cos(beatPhase * Math.PI)), 2.0);
            float midWave = 0.5f + 0.5f * (float) Math.sin(beatPhase * Math.PI * 2.0 + 0.6);
            float highWave = (float) Math.abs(Math.sin(beatPhase * Math.PI * 2.0));

            float intensity = cachedCadenceIntensity;
            float synBass = clamp01(intensity * (0.34f + 0.52f * downbeatWave));
            float synMid = clamp01(intensity * (0.36f + 0.34f * midWave) + (wordChanged ? 0.16f : 0f));
            float synHigh = clamp01(intensity * (0.24f + 0.28f * highWave) + (lineChanged ? 0.14f : 0f));
            float synOverall = clamp01(synBass * 0.45f + synMid * 0.35f + synHigh * 0.20f);

            curBass += (synBass - curBass) * bandAlpha;
            curMid += (synMid - curMid) * bandAlpha;
            curHigh += (synHigh - curHigh) * bandAlpha;
            curOverall += (synOverall - curOverall) * bandAlpha;

            curBeatImpulse *= impulseDecay;
            if (beatCrossed) {
                curBeatImpulse = Math.max(curBeatImpulse, 0.72f);
            }
            if (lineChanged) {
                curBeatImpulse = Math.max(curBeatImpulse, 0.55f);
            } else if (wordChanged) {
                curBeatImpulse = Math.max(curBeatImpulse, 0.32f);
            }
            curBpm += (effBpm - curBpm) * bpmAlpha;
        }

        curBass = clamp01(curBass);
        curMid = clamp01(curMid);
        curHigh = clamp01(curHigh);
        curOverall = clamp01(curOverall);
        curBeatImpulse = clamp01(curBeatImpulse);
        curBpm = clampRange(curBpm, 60f, 180f);

        writeSnapshot(out);

        if (VERBOSE_FFT_LOG && BuildConfig.DEBUG
                && (nowElapsedMs - lastDebugTelemetryMs) >= DEBUG_TELEMETRY_INTERVAL_MS) {
            lastDebugTelemetryMs = nowElapsedMs;
            int scaling = readVisualizerScalingModeSafe();
            logSafeD(String.format(
                    Locale.US,
                    "mode=%s rawPeak=%.2f bass=%.2f mid=%.2f rms=%.2f beat=%.2f scaling=%d",
                    curUsingLiveAudio ? "LIVE" : "CADENCE",
                    latestRawPeak,
                    curBass,
                    curMid,
                    curOverall,
                    curBeatImpulse,
                    scaling));
        }
    }

    private int readVisualizerScalingModeSafe() {
        synchronized (liveLock) {
            if (visualizerHandle == null) return -1;
            try {
                return visualizerHandle.getScalingMode();
            } catch (Throwable ignored) {
                return -1;
            }
        }
    }

    /**
     * Copies the latest computed energy snapshot into {@code out} with zero heap allocations.
     */
    public void readSnapshot(AudioEnergySnapshot out) {
        if (out != null) {
            out.copyFrom(currentSnapshot);
        }
    }

    private void writeSnapshot(AudioEnergySnapshot out) {
        currentSnapshot.bass = curBass;
        currentSnapshot.mid = curMid;
        currentSnapshot.high = curHigh;
        currentSnapshot.overall = curOverall;
        currentSnapshot.beatImpulse = curBeatImpulse;
        currentSnapshot.estimatedBpm = curBpm;
        currentSnapshot.usingLiveAudio = curUsingLiveAudio;
        if (out != null) {
            out.copyFrom(currentSnapshot);
        }
    }

    private void updateCachedLyricsCadence(SyncedLyrics lyrics) {
        if (lyrics == cachedLyricsRef) {
            return;
        }
        cachedLyricsRef = lyrics;
        if (lyrics == null || lyrics.lines.isEmpty()) {
            cachedSyntheticBpm = DEFAULT_SYNTHETIC_BPM;
            cachedCadenceIntensity = 0.54f;
            return;
        }

        int lineCount = lyrics.lines.size();
        int totalWords = 0;
        long firstStart = Long.MAX_VALUE;
        long lastEnd = 0L;
        for (int i = 0; i < lineCount; i++) {
            SyncedLyrics.LyricLine line = lyrics.lines.get(i);
            if (line.startTimeMs < firstStart) firstStart = line.startTimeMs;
            if (line.endTimeMs > lastEnd) lastEnd = line.endTimeMs;
            int wCount = line.words.size();
            totalWords += (wCount > 0) ? wCount : countSpaceTokens(line.text);
        }

        long spanMs = (lastEnd > firstStart) ? (lastEnd - firstStart) : lyrics.durationMs;
        if (spanMs < 2000L) {
            cachedSyntheticBpm = DEFAULT_SYNTHETIC_BPM;
            cachedCadenceIntensity = 0.54f;
            return;
        }

        float wpm = (totalWords * 60_000f) / (float) spanMs;
        // Map lyrical density (40..180 WPM) to musical synthetic BPM (76..146) and intensity (0.36..0.78)
        float t = clamp01((wpm - 40f) / 140f);
        cachedSyntheticBpm = 76f + t * 70f;
        cachedCadenceIntensity = 0.36f + t * 0.42f;
    }

    private static int countSpaceTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        int count = 0;
        boolean inToken = false;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            boolean ws = Character.isWhitespace(text.charAt(i));
            if (!ws && !inToken) {
                count++;
                inToken = true;
            } else if (ws) {
                inToken = false;
            }
        }
        return count;
    }

    private static boolean checkAndroidRecordAudioPermission(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static VisualizerHandle createAndroidVisualizerHandle(
            Visualizer.OnDataCaptureListener listener) {
        try {
            final Visualizer v = new Visualizer(0);
            int[] range = Visualizer.getCaptureSizeRange();
            int captureSize = chooseCaptureSize(range);
            v.setCaptureSize(captureSize);

            int maxRate = Visualizer.getMaxCaptureRate();
            int captureRate = Math.min(Math.max(maxRate, 1000), MAX_CAPTURE_RATE_MHZ);
            v.setDataCaptureListener(listener, captureRate, false, true);
            try {
                int scalingStatus = v.setScalingMode(Visualizer.SCALING_MODE_NORMALIZED);
                if (scalingStatus != Visualizer.SUCCESS) {
                    logSafeW("Visualizer setScalingMode(NORMALIZED) returned status=" + scalingStatus);
                }
            } catch (Throwable t) {
                logSafeW("Visualizer setScalingMode(NORMALIZED) failed: " + t.getMessage());
            }
            v.setEnabled(true);
            int actualScaling = -1;
            try {
                actualScaling = v.getScalingMode();
            } catch (Throwable ignored) {}
            logSafeD("Visualizer(0) started: captureSize=" + captureSize
                    + " rateMhz=" + captureRate + " scaling=" + actualScaling);
            return new VisualizerHandle() {
                @Override
                public boolean isEnabled() {
                    try {
                        return v.getEnabled();
                    } catch (Throwable ignored) {
                        return false;
                    }
                }

                @Override
                public boolean setEnabled(boolean enabled) {
                    try {
                        v.setEnabled(enabled);
                        return true;
                    } catch (Throwable ignored) {
                        return false;
                    }
                }

                @Override
                public int getScalingMode() {
                    try {
                        return v.getScalingMode();
                    } catch (Throwable ignored) {
                        return -1;
                    }
                }

                @Override
                public void release() {
                    try {
                        v.setEnabled(false);
                    } catch (Throwable ignored) {}
                    try {
                        v.release();
                    } catch (Throwable ignored) {}
                }
            };
        } catch (Throwable t) {
            return null;
        }
    }

    private void disableVisualizerLocked() {
        visualizerActive = false;
        if (visualizerHandle != null) {
            try {
                visualizerHandle.setEnabled(false);
            } catch (Throwable ignored) {}
        }
    }

    private void releaseVisualizerLocked() {
        visualizerActive = false;
        if (visualizerHandle != null) {
            try {
                visualizerHandle.release();
            } catch (Throwable ignored) {}
            visualizerHandle = null;
        }
    }

    private void clearLiveTargetsLocked() {
        liveTargetBass = 0f;
        liveTargetMid = 0f;
        liveTargetHigh = 0f;
        liveTargetOverall = 0f;
        liveTargetBpm = DEFAULT_SYNTHETIC_BPM;
        pendingLiveBeatImpulse = 0f;
        lastNonZeroAudioMs = -10_000L;
        latestRawPeak = 0f;
        fftProcessor.reset();
    }

    static int chooseCaptureSize(int[] range) {
        if (range == null || range.length < 2) {
            return MAX_CAPTURE_SIZE;
        }
        int minSize = Math.max(128, range[0]);
        int maxAllowed = Math.min(range[1], MAX_CAPTURE_SIZE);
        if (maxAllowed < minSize) {
            return minSize;
        }
        int size = 1;
        while ((size << 1) <= maxAllowed) {
            size <<= 1;
        }
        return Math.max(minSize, size);
    }

    private static long monotonicNowMs() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            return System.nanoTime() / 1_000_000L;
        }
    }

    private static void logSafeD(String msg) {
        if (!BuildConfig.DEBUG) return;
        try {
            Log.d(LOG_TAG, msg);
        } catch (Throwable ignored) {}
    }

    private static void logSafeW(String msg) {
        try {
            Log.w(LOG_TAG, msg);
        } catch (Throwable ignored) {}
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v) || v < 0f) return 0f;
        return Math.min(v, 1f);
    }

    private static float clampRange(float v, float min, float max) {
        if (Float.isNaN(v)) return min;
        return Math.max(min, Math.min(v, max));
    }
}
