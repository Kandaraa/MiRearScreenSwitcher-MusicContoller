package com.tgwgroup.MiRearScreenSwitcher.lyrics;

/**
 * COTODAMA-style kinetic typography mood classifier.
 *
 * Computes initial mood once from lyrical cadence & OLED palette hints, then optionally
 * adapts in AUTO mode using ~8s rolling live audio energy/BPM averages guarded by
 * >= 8000ms sustained-dominance hysteresis to eliminate visual flicker.
 */
public final class LyricsMoodClassifier {
    static final long HYSTERESIS_SUSTAINED_MS = 8000L;
    private static final double ROLLING_TAU_MS = 4000.0;

    public enum MoodPreference {
        AUTO,
        NEON_IMPACT,
        EDITORIAL_STAGGER,
        CYBER_PULSE,
        VELVET_DRIFT,
        KINETIC_POSTER
    }

    private MoodPreference preference = MoodPreference.AUTO;
    private KineticMood currentMood = KineticMood.EDITORIAL_STAGGER;

    // Rolling ~8s live energy & BPM state (zero allocations during updateWithLiveEnergy)
    private boolean rollingInitialized = false;
    private float rollingOverall = 0.45f;
    private float rollingBass = 0.45f;
    private float rollingHigh = 0.35f;
    private float rollingBpm = 112f;
    private long lastLiveUpdateMs = -1L;

    // Sustained-dominance hysteresis state
    private KineticMood pendingMood = null;
    private long pendingSinceMs = -1L;

    public void setPreference(MoodPreference preference) {
        this.preference = (preference != null) ? preference : MoodPreference.AUTO;
        KineticMood forced = mapFixedPreference(this.preference);
        if (forced != null) {
            this.currentMood = forced;
            resetHysteresis();
        }
    }

    public MoodPreference getPreference() {
        return preference;
    }

    public KineticMood getCurrentMood() {
        KineticMood forced = mapFixedPreference(preference);
        return forced != null ? forced : currentMood;
    }

    /**
     * Classifies the track's starting {@link KineticMood} from lyrical cadence metrics
     * and album art palette vibrancy/monochrome hints.
     */
    public KineticMood classifyInitial(SyncedLyrics lyrics, LyricsColorPalette palette) {
        resetLiveTracking();

        KineticMood forced = mapFixedPreference(preference);
        if (forced != null) {
            currentMood = forced;
            return currentMood;
        }

        float vibrancy = (palette != null) ? palette.avgVibrancy : 0.50f;
        boolean monochrome = (palette != null && palette.isMonochrome);

        if (lyrics == null || lyrics.lines.isEmpty()) {
            if (monochrome) {
                currentMood = KineticMood.EDITORIAL_STAGGER;
            } else if (vibrancy >= 0.65f) {
                currentMood = KineticMood.CYBER_PULSE;
            } else if (vibrancy <= 0.25f) {
                currentMood = KineticMood.VELVET_DRIFT;
            } else {
                currentMood = KineticMood.EDITORIAL_STAGGER;
            }
            return currentMood;
        }

        int lineCount = lyrics.lines.size();
        int totalWords = 0;
        int bgWordCount = 0;
        long totalWordDurMs = 0L;
        int timedWordCount = 0;
        long totalLineDurMs = 0L;
        long firstStartMs = Long.MAX_VALUE;
        long lastEndMs = 0L;

        for (int i = 0; i < lineCount; i++) {
            SyncedLyrics.LyricLine line = lyrics.lines.get(i);
            if (line.startTimeMs < firstStartMs) firstStartMs = line.startTimeMs;
            if (line.endTimeMs > lastEndMs) lastEndMs = line.endTimeMs;
            long lineDur = Math.max(0L, line.endTimeMs - line.startTimeMs);
            totalLineDurMs += lineDur;

            int wCount = line.words.size();
            if (wCount > 0) {
                totalWords += wCount;
                for (int w = 0; w < wCount; w++) {
                    SyncedLyrics.WordSpan ws = line.words.get(w);
                    if (line.isBackgroundLine || ws.isBackgroundVocal) {
                        bgWordCount++;
                    }
                    long wd = ws.endTimeMs - ws.startTimeMs;
                    if (wd > 0L) {
                        totalWordDurMs += wd;
                        timedWordCount++;
                    }
                }
            } else {
                int tokenCount = countSpaceTokens(line.text);
                totalWords += tokenCount;
                if (line.isBackgroundLine) {
                    bgWordCount += tokenCount;
                }
            }
        }

        long activeSpanMs = (lastEndMs > firstStartMs) ? (lastEndMs - firstStartMs) : lyrics.durationMs;
        if (activeSpanMs < 1000L) {
            activeSpanMs = Math.max(1000L, lineCount * 3000L);
        }

        float wordsPerMinute = (totalWords * 60_000f) / (float) activeSpanMs;
        float avgLineDurationMs = (float) totalLineDurMs / (float) lineCount;
        float avgWordDurationMs = timedWordCount > 0
                ? ((float) totalWordDurMs / (float) timedWordCount)
                : (totalWords > 0 ? ((float) activeSpanMs / (float) totalWords) : 500f);
        float backgroundVocalRatio = totalWords > 0 ? ((float) bgWordCount / (float) totalWords) : 0f;

        // 1. High-cadence / ad-lib-heavy / punchy delivery -> NEON_IMPACT
        if (wordsPerMinute >= 135f
                || (wordsPerMinute >= 105f && backgroundVocalRatio >= 0.14f)
                || (avgWordDurationMs <= 340f && wordsPerMinute >= 100f && vibrancy >= 0.40f)) {
            currentMood = KineticMood.NEON_IMPACT;
        }
        // 2. Slow sparse ballad / long vocal holds -> VELVET_DRIFT
        else if (wordsPerMinute <= 72f || avgLineDurationMs >= 4800f || avgWordDurationMs >= 680f) {
            currentMood = KineticMood.VELVET_DRIFT;
        }
        // 3. Vibrant energetic mid-fast rhythmic track -> CYBER_PULSE
        else if (!monochrome && wordsPerMinute >= 95f && vibrancy >= 0.55f) {
            currentMood = KineticMood.CYBER_PULSE;
        }
        // 4. Balanced / monochrome / editorial -> EDITORIAL_STAGGER
        else {
            currentMood = KineticMood.EDITORIAL_STAGGER;
        }

        return currentMood;
    }

    /**
     * Updates mood with live audio energy in AUTO mode using rolling ~8s averages and
     * >= 8000ms sustained-dominance hysteresis. Zero heap allocations.
     */
    public KineticMood updateWithLiveEnergy(AudioEnergySnapshot snapshot, long nowElapsedMs) {
        KineticMood forced = mapFixedPreference(preference);
        if (forced != null) {
            currentMood = forced;
            return currentMood;
        }
        if (snapshot == null || !snapshot.usingLiveAudio) {
            resetHysteresis();
            lastLiveUpdateMs = -1L;
            return currentMood;
        }

        if (!rollingInitialized || lastLiveUpdateMs < 0L) {
            rollingInitialized = true;
            rollingOverall = snapshot.overall;
            rollingBass = snapshot.bass;
            rollingHigh = snapshot.high;
            rollingBpm = snapshot.estimatedBpm;
            lastLiveUpdateMs = nowElapsedMs;
        } else {
            long rawDt = nowElapsedMs - lastLiveUpdateMs;
            if (rawDt > 0L) {
                long dtMs = Math.min(rawDt, 1000L);
                float alpha = 1f - (float) Math.exp(-dtMs / ROLLING_TAU_MS);
                rollingOverall += (snapshot.overall - rollingOverall) * alpha;
                rollingBass += (snapshot.bass - rollingBass) * alpha;
                rollingHigh += (snapshot.high - rollingHigh) * alpha;
                rollingBpm += (snapshot.estimatedBpm - rollingBpm) * alpha;
                lastLiveUpdateMs = nowElapsedMs;
            }
        }

        KineticMood candidate = evaluateLiveMoodCandidate(
                rollingOverall, rollingBass, rollingHigh, rollingBpm);

        if (candidate == currentMood) {
            resetHysteresis();
            return currentMood;
        }

        if (candidate != pendingMood) {
            pendingMood = candidate;
            pendingSinceMs = nowElapsedMs;
            return currentMood;
        }

        if (pendingSinceMs >= 0L && (nowElapsedMs - pendingSinceMs) >= HYSTERESIS_SUSTAINED_MS) {
            currentMood = pendingMood;
            resetHysteresis();
        }
        return currentMood;
    }

    private KineticMood evaluateLiveMoodCandidate(
            float overall, float bass, float high, float bpm) {
        if (bass >= 0.62f && overall >= 0.58f && bpm >= 115f) {
            return KineticMood.NEON_IMPACT;
        }
        if (overall >= 0.54f && (high >= 0.48f || bpm >= 122f)) {
            return KineticMood.CYBER_PULSE;
        }
        if (overall <= 0.30f && bass <= 0.32f && bpm <= 102f) {
            return KineticMood.VELVET_DRIFT;
        }
        if (overall >= 0.34f && overall <= 0.50f) {
            return KineticMood.EDITORIAL_STAGGER;
        }
        // Inside narrow transition deadbands, keep current mood to prevent oscillation
        return currentMood;
    }

    private void resetLiveTracking() {
        rollingInitialized = false;
        rollingOverall = 0.45f;
        rollingBass = 0.45f;
        rollingHigh = 0.35f;
        rollingBpm = 112f;
        lastLiveUpdateMs = -1L;
        resetHysteresis();
    }

    private void resetHysteresis() {
        pendingMood = null;
        pendingSinceMs = -1L;
    }

    private static KineticMood mapFixedPreference(MoodPreference pref) {
        if (pref == null || pref == MoodPreference.AUTO) return null;
        switch (pref) {
            case NEON_IMPACT:
                return KineticMood.NEON_IMPACT;
            case EDITORIAL_STAGGER:
                return KineticMood.EDITORIAL_STAGGER;
            case CYBER_PULSE:
                return KineticMood.CYBER_PULSE;
            case VELVET_DRIFT:
                return KineticMood.VELVET_DRIFT;
            case KINETIC_POSTER:
                return KineticMood.KINETIC_POSTER;
            default:
                return null;
        }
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
}
