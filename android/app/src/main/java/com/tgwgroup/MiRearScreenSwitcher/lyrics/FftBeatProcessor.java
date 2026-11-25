package com.tgwgroup.MiRearScreenSwitcher.lyrics;

/**
 * Pure-Java, zero-allocation FFT band analyzer, adaptive auto-gain (AGC),
 * bass beat-onset detector, and smoothed BPM estimator.
 *
 * Designed for direct use from Android {@link android.media.audiofx.Visualizer}
 * FFT callbacks as well as deterministic host-JVM unit tests.
 */
public final class FftBeatProcessor {
    static final int HISTORY_SIZE = 43;
    static final int BPM_HISTORY_SIZE = 8;
    static final float BEAT_THRESHOLD_MULTIPLIER = 1.38f;
    static final long REFRACTORY_DEBOUNCE_MS = 160L;
    static final float MIN_BASS_NOISE_FLOOR = 6.0f;
    static final float MIN_AGC_PEAK = 8.0f;
    static final float AGC_PEAK_DECAY = 0.992f;
    static final float MIN_BPM = 65f;
    static final float MAX_BPM = 175f;
    static final float DEFAULT_BPM = 112f;

    private static final long MIN_BEAT_INTERVAL_MS = 342L; // ~175 BPM
    private static final long MAX_BEAT_INTERVAL_MS = 923L; // ~65 BPM

    private final float[] bassHistory = new float[HISTORY_SIZE];
    private int historyIndex = 0;
    private int historyCount = 0;
    private float bassHistorySum = 0f;

    private final long[] beatIntervalsMs = new long[BPM_HISTORY_SIZE];
    private int intervalIndex = 0;
    private int intervalCount = 0;
    private long lastBeatMs = -10_000L;

    private float agcBassPeak = MIN_AGC_PEAK;
    private float agcMidPeak = MIN_AGC_PEAK;
    private float agcHighPeak = MIN_AGC_PEAK;

    private float normBass = 0f;
    private float normMid = 0f;
    private float normHigh = 0f;
    private float normOverall = 0f;
    private float beatImpulse = 0f;
    private float estimatedBpm = DEFAULT_BPM;
    private boolean beatDetectedOnLastFrame = false;

    public FftBeatProcessor() {
        reset();
    }

    /**
     * Resets all circular buffers, AGC ceilings, and beat history without heap allocations.
     */
    public void reset() {
        for (int i = 0; i < HISTORY_SIZE; i++) {
            bassHistory[i] = 0f;
        }
        historyIndex = 0;
        historyCount = 0;
        bassHistorySum = 0f;

        for (int i = 0; i < BPM_HISTORY_SIZE; i++) {
            beatIntervalsMs[i] = 0L;
        }
        intervalIndex = 0;
        intervalCount = 0;
        lastBeatMs = -10_000L;

        agcBassPeak = MIN_AGC_PEAK;
        agcMidPeak = MIN_AGC_PEAK;
        agcHighPeak = MIN_AGC_PEAK;

        normBass = 0f;
        normMid = 0f;
        normHigh = 0f;
        normOverall = 0f;
        beatImpulse = 0f;
        estimatedBpm = DEFAULT_BPM;
        beatDetectedOnLastFrame = false;
    }

    /**
     * Processes one raw Android Visualizer FFT frame with zero heap allocations.
     *
     * @param fft             Android Visualizer FFT byte array (DC at [0], Nyquist at [1], complex pairs at [2k, 2k+1])
     * @param samplingRateMhz Sampling rate in milliHertz (e.g. 44_100_000 or 48_000_000); also tolerates Hz
     * @param nowElapsedMs    Monotonic timestamp in milliseconds
     * @return {@code true} if the FFT frame contained non-zero signal; {@code false} for silence/offload/DRM all-zero frames
     */
    public boolean processFft(byte[] fft, int samplingRateMhz, long nowElapsedMs) {
        beatDetectedOnLastFrame = false;
        beatImpulse = 0f;

        if (fft == null || fft.length < 4) {
            return false;
        }

        int captureSize = fft.length;
        int numBins = captureSize / 2;

        // Fast zero-check across the raw FFT buffer
        boolean anyNonZero = false;
        for (int i = 0; i < captureSize; i++) {
            if (fft[i] != 0) {
                anyNonZero = true;
                break;
            }
        }
        if (!anyNonZero) {
            return false;
        }

        float sampleRateHz;
        if (samplingRateMhz <= 0) {
            sampleRateHz = 44100f;
        } else if (samplingRateMhz < 1_000_000) {
            sampleRateHz = (float) samplingRateMhz;
        } else {
            sampleRateHz = samplingRateMhz / 1000.0f;
        }
        float binWidthHz = sampleRateHz / captureSize;

        float bassSum = 0f;
        int bassCount = 0;
        float midSum = 0f;
        int midCount = 0;
        float highSum = 0f;
        int highCount = 0;

        for (int k = 1; k < numBins; k++) {
            int idx = k * 2;
            if (idx + 1 >= captureSize) break;
            float re = fft[idx];
            float im = fft[idx + 1];
            float mag = (float) Math.sqrt(re * re + im * im);
            float freqHz = k * binWidthHz;

            // Always map k == 1 to bass when binWidth >= 180Hz (e.g. 48kHz / 256 = 187.5Hz)
            if (k == 1 || (freqHz >= 20f && freqHz < 180f)) {
                bassSum += mag;
                bassCount++;
            } else if (freqHz >= 180f && freqHz < 2000f) {
                midSum += mag;
                midCount++;
            } else if (freqHz >= 2000f && freqHz <= 8000f) {
                highSum += mag;
                highCount++;
            }
        }

        float rawBass = bassCount > 0 ? (bassSum / bassCount) : 0f;
        float rawMid = midCount > 0 ? (midSum / midCount) : 0f;
        float rawHigh = highCount > 0 ? (highSum / highCount) : 0f;

        if (rawBass <= 0f && rawMid <= 0f && rawHigh <= 0f) {
            // Check DC/Nyquist-only non-zero edge case: treat tiny DC-only as non-zero signal with 0 bands
            normBass = 0f;
            normMid = 0f;
            normHigh = 0f;
            normOverall = 0f;
            return true;
        }

        // Adaptive Auto-Gain (AGC) with slowly decaying peak ceilings
        agcBassPeak = Math.max(MIN_AGC_PEAK, Math.max(rawBass, agcBassPeak * AGC_PEAK_DECAY));
        agcMidPeak = Math.max(MIN_AGC_PEAK, Math.max(rawMid, agcMidPeak * AGC_PEAK_DECAY));
        agcHighPeak = Math.max(MIN_AGC_PEAK, Math.max(rawHigh, agcHighPeak * AGC_PEAK_DECAY));

        normBass = clamp01(rawBass / agcBassPeak);
        normMid = clamp01(rawMid / agcMidPeak);
        normHigh = clamp01(rawHigh / agcHighPeak);
        normOverall = clamp01(normBass * 0.45f + normMid * 0.35f + normHigh * 0.20f);

        // Beat onset detection against rolling bass history BEFORE inserting current sample
        if (historyCount >= 4) {
            float rollingAvg = bassHistorySum / historyCount;
            boolean aboveThreshold = rawBass > rollingAvg * BEAT_THRESHOLD_MULTIPLIER
                    && rawBass >= MIN_BASS_NOISE_FLOOR;
            boolean refractoryCleared = (nowElapsedMs - lastBeatMs) >= REFRACTORY_DEBOUNCE_MS;
            if (aboveThreshold && refractoryCleared) {
                beatDetectedOnLastFrame = true;
                beatImpulse = 1.0f;
                if (lastBeatMs >= 0L) {
                    long intervalMs = nowElapsedMs - lastBeatMs;
                    if (intervalMs >= MIN_BEAT_INTERVAL_MS && intervalMs <= MAX_BEAT_INTERVAL_MS) {
                        recordBeatInterval(intervalMs);
                    }
                }
                lastBeatMs = nowElapsedMs;
            }
        }

        // Push current rawBass into O(1) circular history buffer
        if (historyCount == HISTORY_SIZE) {
            bassHistorySum -= bassHistory[historyIndex];
        } else {
            historyCount++;
        }
        bassHistory[historyIndex] = rawBass;
        bassHistorySum += rawBass;
        if (bassHistorySum < 0f) bassHistorySum = 0f;
        historyIndex = (historyIndex + 1) % HISTORY_SIZE;

        return true;
    }

    private void recordBeatInterval(long intervalMs) {
        beatIntervalsMs[intervalIndex] = intervalMs;
        intervalIndex = (intervalIndex + 1) % BPM_HISTORY_SIZE;
        if (intervalCount < BPM_HISTORY_SIZE) {
            intervalCount++;
        }

        long sum = 0L;
        for (int i = 0; i < intervalCount; i++) {
            sum += beatIntervalsMs[i];
        }
        if (sum > 0L && intervalCount > 0) {
            float avgIntervalMs = (float) sum / (float) intervalCount;
            float instantBpm = clampRange(60_000f / avgIntervalMs, MIN_BPM, MAX_BPM);
            estimatedBpm = clampRange(estimatedBpm * 0.72f + instantBpm * 0.28f, MIN_BPM, MAX_BPM);
        }
    }

    public float getBass() {
        return normBass;
    }

    public float getMid() {
        return normMid;
    }

    public float getHigh() {
        return normHigh;
    }

    public float getOverall() {
        return normOverall;
    }

    public float getBeatImpulse() {
        return beatImpulse;
    }

    public float getEstimatedBpm() {
        return estimatedBpm;
    }

    public boolean wasBeatDetected() {
        return beatDetectedOnLastFrame;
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
