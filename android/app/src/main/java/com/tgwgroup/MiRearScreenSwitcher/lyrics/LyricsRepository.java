package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import com.tgwgroup.MiRearScreenSwitcher.BuildConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import javax.net.ssl.SSLException;

/**
 * Ultimate Universal Multi-Language Synced Lyrics Repository (10-thread bounded daemon pool).
 *
 * Pipeline:
 * - Stage -1 (0ms): Offline custom overrides (`files/mrss_lyrics/custom/`) & Memory/Disk cache
 * - Stage A (Parallel 4-way race):
 *     1. Binimum / lrc.red (`lyrics-api.binimum.org` -> `lrc.red/s/{isrc}.ttml` / Binimum storage)
 *     2. Better Lyrics public TTML cache (`api.betterlyrics.org`, strict 429 circuit breaker)
 *     3. LRCLIB exact + scored search (never picks instrumental when any lyrics exist)
 *     4. Stage 0 (`TrackIdentityResolver`: Deezer -> iTunes) -> direct `lrc.red` ISRC TTML
 *        + automatic cross-script retry on Binimum & LRCLIB
 *   Supports `INSTANT_PROGRESSIVE` (emit `LINE` immediately with `isFinal=false`, upgrade to `WORD`
 *   within 1800ms grace window) and `WAIT_FOR_BEST`.
 * - Stage B (Parallel regional fallback, ONLY if Stage A yielded no WORD/LINE):
 *     1. KuGou KRC binary word-karaoke -> LRC fallback
 *     2. lrc.red direct search (`lrc.red/search.json`)
 *     3. NetEase Cloud Music (`POST /api/cloudsearch/pc` -> YRC/LRC)
 * - Stage C (Plain-text safety net): LRCLIB plainLyrics -> `api.lyrics.ovh/v1/`
 */
public final class LyricsRepository {
    public static final String LOG_TAG = "MRSS_Lyrics";

    private static final String USER_AGENT =
            "MiRearScreenSwitcher/2.1 (https://github.com/Kandaraa/MiRearScreenSwitcher-MusicContoller)";
    private static final String CUSTOM_LYRICS_SUBDIR = "mrss_lyrics/custom";
    private static final String LRC_RED_ATTRIBUTION = "lrc.red";

    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 2200;
    private static final int DEFAULT_READ_TIMEOUT_MS = 3000;
    private static final int BINIMUM_CONNECT_TIMEOUT_MS = 1800;
    private static final int BINIMUM_READ_TIMEOUT_MS = 2200;
    private static final int KUGOU_CONNECT_TIMEOUT_MS = 2000;
    private static final int KUGOU_READ_TIMEOUT_MS = 2800;
    private static final int LYRICS_OVH_CONNECT_TIMEOUT_MS = 1500;
    private static final int LYRICS_OVH_READ_TIMEOUT_MS = 2500;

    private static final long STAGE_A_TOTAL_CAP_MS = 3800L;
    private static final long STAGE_A_WORD_UPGRADE_GRACE_MS = 2600L;
    private static final long STAGE_B_TOTAL_CAP_MS = 3500L;
    private static final long BETTER_LYRICS_DEFAULT_COOLDOWN_MS = 600_000L; // 10 min
    private static final long KUGOU_UPGRADE_MAX_DURATION_DRIFT_MS = 8000L;
    private static final Pattern FOLDED_FEAT_TAIL_PATTERN =
            Pattern.compile("(?:^|\\s+)(?:feat|ft|featuring|with)\\s+.*$");

    public enum FetchMode {
        INSTANT_PROGRESSIVE,
        WAIT_FOR_BEST
    }

    public interface Callback {
        void onLyricsResult(String trackKey, SyncedLyrics lyrics, boolean isFinal);
    }

    private static final class HttpResult {
        final int statusCode;
        final String contentType;
        final String body;
        final String retryAfterHeader;
        final String errorKind;

        HttpResult(int statusCode, String contentType, String body, String retryAfterHeader, String errorKind) {
            this.statusCode = statusCode;
            this.contentType = contentType != null ? contentType : "";
            this.body = body != null ? body : "";
            this.retryAfterHeader = retryAfterHeader;
            this.errorKind = errorKind;
        }

        boolean isNetworkError() {
            return errorKind != null;
        }

        boolean isJsonContent() {
            String ct = contentType.toLowerCase(Locale.ROOT);
            if (ct.contains("json")) return true;
            String trimmed = body.trim();
            return trimmed.startsWith("{") || trimmed.startsWith("[");
        }
    }

    private static final class LrclibOutcome {
        final SyncedLyrics syncedOrInstrumental;
        final String plainText;

        LrclibOutcome(SyncedLyrics syncedOrInstrumental, String plainText) {
            this.syncedOrInstrumental = syncedOrInstrumental;
            this.plainText = plainText;
        }
    }

    private static final class StageAOutcome {
        final SyncedLyrics bestLyrics;
        final String plainFallback;
        final TrackIdentityResolver.CanonicalTrack canonicalTrack;
        final boolean alreadyEmittedPreliminary;

        StageAOutcome(
                SyncedLyrics bestLyrics,
                String plainFallback,
                TrackIdentityResolver.CanonicalTrack canonicalTrack,
                boolean alreadyEmittedPreliminary) {
            this.bestLyrics = bestLyrics;
            this.plainFallback = plainFallback;
            this.canonicalTrack = canonicalTrack;
            this.alreadyEmittedPreliminary = alreadyEmittedPreliminary;
        }
    }

    static final class Stage0Result {
        final TrackIdentityResolver.CanonicalTrack canonicalTrack;
        final SyncedLyrics lyrics;

        Stage0Result(TrackIdentityResolver.CanonicalTrack canonicalTrack, SyncedLyrics lyrics) {
            this.canonicalTrack = canonicalTrack;
            this.lyrics = lyrics;
        }
    }

    interface Stage0CandidateResolver {
        TrackIdentityResolver.CanonicalTrack resolveIdentity(
                LyricsTrackSanitizer.QueryCandidate candidate, long durationMs);

        SyncedLyrics fetchByIsrc(
                TrackIdentityResolver.CanonicalTrack canonical, long effDurationMs);

        SyncedLyrics fetchBinimum(
                LyricsTrackSanitizer.QueryCandidate candidate, long effDurationMs);

        SyncedLyrics fetchLrclibSynced(
                LyricsTrackSanitizer.QueryCandidate candidate, long effDurationMs);
    }

    private static final class InFlightFetch {
        final String requestedTrackKey;
        final List<Callback> subscribers = new ArrayList<>(2);
        SyncedLyrics latestPreliminary;
        boolean finished;

        InFlightFetch(String requestedTrackKey, Callback initialCallback) {
            this.requestedTrackKey = requestedTrackKey;
            if (initialCallback != null) {
                this.subscribers.add(initialCallback);
            }
        }
    }

    private static volatile LyricsRepository instance;

    private final Context appContext;
    private final LyricsDiskCache cache;
    private final TrackIdentityResolver identityResolver = new TrackIdentityResolver();
    private final AtomicInteger threadSeq = new AtomicInteger(1);
    private final ExecutorService executor = Executors.newFixedThreadPool(10, r -> {
        Thread t = new Thread(r, "MRSS-Lyrics-" + threadSeq.getAndIncrement());
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong requestSeq = new AtomicLong(0L);
    private final Object inFlightLock = new Object();
    private final Map<String, InFlightFetch> inFlightFetches = new HashMap<>();
    private volatile long betterLyricsBlockedUntilMs = 0L;

    private LyricsRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.cache = new LyricsDiskCache(this.appContext);
    }

    public static LyricsRepository getInstance(Context context) {
        LyricsRepository inst = instance;
        if (inst == null) {
            synchronized (LyricsRepository.class) {
                inst = instance;
                if (inst == null) {
                    inst = new LyricsRepository(context);
                    instance = inst;
                }
            }
        }
        return inst;
    }

    public SyncedLyrics getCachedLyrics(String rawTitle, String rawArtist, String rawAlbum, long durationMs) {
        LyricsTrackSanitizer.SanitizedTrack track = LyricsTrackSanitizer.sanitize(rawTitle, rawArtist, rawAlbum);
        if (track.cleanTitle.isEmpty()) {
            return null;
        }
        SyncedLyrics custom = loadCustomLocalOverride(track, durationMs);
        if (custom != null) {
            return custom;
        }
        return cache.get(track.trackKey, durationMs);
    }

    public int getCachedTracksCount() {
        return cache.getCachedCount();
    }

    public int clearLyricsCache() {
        cache.clearAll();
        return cache.getCachedCount();
    }

    public List<LyricsDiskCache.CacheEntrySummary> listCachedTracks() {
        return cache.listEntries();
    }

    public int deleteCachedTrack(String cacheKey) {
        return cache.deleteEntry(cacheKey);
    }

    public long fetchLyricsAsync(
            final String rawTitle,
            final String rawArtist,
            final String rawAlbum,
            final long durationMs,
            final Callback callback) {
        return fetchLyricsAsync(rawTitle, rawArtist, rawAlbum, durationMs, FetchMode.INSTANT_PROGRESSIVE, callback);
    }

    public long fetchLyricsAsync(
            final String rawTitle,
            final String rawArtist,
            final String rawAlbum,
            final long durationMs,
            final FetchMode mode,
            final Callback callback) {
        final long seq = requestSeq.incrementAndGet();
        final FetchMode effectiveMode = (mode != null) ? mode : FetchMode.INSTANT_PROGRESSIVE;
        final LyricsTrackSanitizer.SanitizedTrack track =
                LyricsTrackSanitizer.sanitize(rawTitle, rawArtist, rawAlbum);
        final String requestedTrackKey = track.trackKey;

        if (track.cleanTitle.isEmpty() || "unknown".equalsIgnoreCase(track.cleanTitle)) {
            if (callback != null) {
                executor.execute(() -> invokeCallbackSafe(callback, requestedTrackKey, null, true));
            }
            return seq;
        }

        // Coalesce concurrent requests for the same canonical trackKey so NotificationService prefetch
        // + RearMediaShadeController + YouTube metadata bursts share one HTTP waterfall and never drop callbacks!
        final InFlightFetch fetchToRun;
        final SyncedLyrics replayPreliminary;
        synchronized (inFlightLock) {
            InFlightFetch existing = inFlightFetches.get(requestedTrackKey);
            if (existing != null && !existing.finished) {
                if (callback != null) {
                    existing.subscribers.add(callback);
                }
                replayPreliminary = existing.latestPreliminary;
                fetchToRun = null;
            } else {
                InFlightFetch created = new InFlightFetch(requestedTrackKey, callback);
                inFlightFetches.put(requestedTrackKey, created);
                fetchToRun = created;
                replayPreliminary = null;
            }
        }

        if (fetchToRun == null) {
            if (callback != null && replayPreliminary != null) {
                executor.execute(() -> invokeCallbackSafe(
                        callback, requestedTrackKey,
                        normalizeResultTrackKey(requestedTrackKey, replayPreliminary), false));
            }
            return seq;
        }

        executor.execute(() -> runFullPipeline(track, durationMs, effectiveMode, fetchToRun));
        return seq;
    }

    public SyncedLyrics fetchLyricsSync(
            String rawTitle,
            String rawArtist,
            String rawAlbum,
            long durationMs) {
        final SyncedLyrics[] finalHolder = new SyncedLyrics[1];
        LyricsTrackSanitizer.SanitizedTrack track = LyricsTrackSanitizer.sanitize(rawTitle, rawArtist, rawAlbum);
        InFlightFetch syncFetch = new InFlightFetch(track.trackKey, (key, lyrics, isFinal) -> {
            if (isFinal) {
                finalHolder[0] = lyrics;
            }
        });
        runFullPipeline(track, durationMs, FetchMode.WAIT_FOR_BEST, syncFetch);
        return finalHolder[0];
    }

    static SyncedLyrics normalizeResultTrackKey(String requestedTrackKey, SyncedLyrics resolved) {
        if (resolved == null) return null;
        return resolved.withCanonicalTrackKey(requestedTrackKey);
    }

    private void emitPreliminaryToSubscribers(InFlightFetch fetch, SyncedLyrics preliminary) {
        if (fetch == null || preliminary == null) return;
        SyncedLyrics normalized = normalizeResultTrackKey(fetch.requestedTrackKey, preliminary);
        List<Callback> snapshot;
        synchronized (inFlightLock) {
            if (fetch.finished) return;
            fetch.latestPreliminary = normalized;
            snapshot = new ArrayList<>(fetch.subscribers);
        }
        for (int i = 0; i < snapshot.size(); i++) {
            invokeCallbackSafe(snapshot.get(i), fetch.requestedTrackKey, normalized, false);
        }
    }

    private void emitFinalToSubscribers(InFlightFetch fetch, SyncedLyrics finalResult) {
        if (fetch == null) return;
        SyncedLyrics normalized = normalizeResultTrackKey(fetch.requestedTrackKey, finalResult);
        List<Callback> snapshot;
        synchronized (inFlightLock) {
            fetch.finished = true;
            if (inFlightFetches.get(fetch.requestedTrackKey) == fetch) {
                inFlightFetches.remove(fetch.requestedTrackKey);
            }
            snapshot = new ArrayList<>(fetch.subscribers);
            fetch.subscribers.clear();
        }
        for (int i = 0; i < snapshot.size(); i++) {
            invokeCallbackSafe(snapshot.get(i), fetch.requestedTrackKey, normalized, true);
        }
    }

    private static void invokeCallbackSafe(
            Callback callback, String requestedTrackKey, SyncedLyrics lyrics, boolean isFinal) {
        if (callback == null) return;
        try {
            callback.onLyricsResult(requestedTrackKey, lyrics, isFinal);
        } catch (Throwable ignored) {}
    }

    // =========================================================================
    // Main Multi-Stage Pipeline
    // =========================================================================

    private void runFullPipeline(
            LyricsTrackSanitizer.SanitizedTrack track,
            long durationMs,
            FetchMode mode,
            InFlightFetch inFlight) {
        long startMs = monotonicNowMs();
        final String requestedTrackKey = track.trackKey;
        boolean emittedFinal = false;
        try {
            if (track.cleanTitle.isEmpty() || "unknown".equalsIgnoreCase(track.cleanTitle)) {
                emitFinalToSubscribers(inFlight, null);
                emittedFinal = true;
                return;
            }

            // Stage -1: Offline custom override -> Memory/Disk cache (0ms)
            SyncedLyrics custom = loadCustomLocalOverride(track, durationMs);
            if (custom != null) {
                custom = normalizeResultTrackKey(requestedTrackKey, custom);
                logResolved(custom, true, monotonicNowMs() - startMs);
                emitFinalToSubscribers(inFlight, custom);
                emittedFinal = true;
                return;
            }

            SyncedLyrics cached = cache.get(requestedTrackKey, durationMs);
            if (cached != null) {
                cached = normalizeResultTrackKey(requestedTrackKey, cached);
                logResolved(cached, true, monotonicNowMs() - startMs);
                emitFinalToSubscribers(inFlight, cached);
                emittedFinal = true;
                return;
            }
            if (cache.isNegativelyCached(requestedTrackKey)) {
                emitFinalToSubscribers(inFlight, null);
                emittedFinal = true;
                return;
            }

            long durationSec = durationMs > 0L ? Math.round(durationMs / 1000.0) : 0L;
            List<LyricsTrackSanitizer.QueryCandidate> candidates = track.candidates;
            LyricsTrackSanitizer.QueryCandidate cand0 = candidates.get(0);

            // Stage A: 4-way parallel race on Candidate 1 (Binimum + BetterLyrics + LRCLIB + Stage 0 Deezer/iTunes->lrc.red)
            StageAOutcome primaryStageA = runPrimaryStageA(
                    track, cand0, durationMs, durationSec, mode, inFlight, startMs);

            SyncedLyrics winner = primaryStageA.bestLyrics;
            String fallbackPlain = primaryStageA.plainFallback;
            TrackIdentityResolver.CanonicalTrack canonical = primaryStageA.canonicalTrack;

            // Multi-candidate Stage A fallback (Candidates 2..4) when Candidate 1 produced no synced lyrics
            if (!hasUsableSyncedLyrics(winner) && candidates.size() > 1) {
                for (int i = 1; i < candidates.size(); i++) {
                    LyricsTrackSanitizer.QueryCandidate cand = candidates.get(i);
                    StageAOutcome nextStageA = runSecondaryStageA(track, cand, durationMs, durationSec, true);
                    if (nextStageA.canonicalTrack != null && (canonical == null || canonical.isrc.isEmpty())) {
                        canonical = nextStageA.canonicalTrack;
                    }
                    if (nextStageA.plainFallback != null && fallbackPlain == null) {
                        fallbackPlain = nextStageA.plainFallback;
                    }
                    if (hasUsableSyncedLyrics(nextStageA.bestLyrics)) {
                        winner = nextStageA.bestLyrics;
                        break;
                    } else if (winner == null && nextStageA.bestLyrics != null) {
                        winner = nextStageA.bestLyrics;
                    }
                }
            }

            // Stage B: Regional synced fallback (KuGou KRC/LRC + lrc.red search + NetEase cloudsearch/pc)
            // Runs ONLY if Stage A yielded no WORD or LINE synced lyrics
            if (!hasUsableSyncedLyrics(winner)) {
                LyricsTrackSanitizer.QueryCandidate stageBCand = (canonical != null && !canonical.title.isEmpty())
                        ? new LyricsTrackSanitizer.QueryCandidate(
                                canonical.artist, canonical.title, canonical.artist, canonical.title)
                        : cand0;
                long stageBDurationMs = (canonical != null && canonical.studioDurationMs > 0L)
                        ? canonical.studioDurationMs
                        : durationMs;

                SyncedLyrics stageBWinner = runStageB(track, stageBCand, stageBDurationMs);
                if (stageBWinner == null && stageBCand != cand0) {
                    // Also try original Candidate 1 if CanonicalTrack missed in regional catalogs
                    stageBWinner = runStageB(track, cand0, durationMs);
                }
                if (stageBWinner != null) {
                    winner = stageBWinner;
                }
            }

            // Stage C: Plain-text safety net (LRCLIB plainLyrics -> lyrics.ovh)
            if (winner == null) {
                if (fallbackPlain != null && !fallbackPlain.trim().isEmpty()) {
                    winner = LyricsFormatParser.parsePlainText(
                            fallbackPlain, durationMs, requestedTrackKey,
                            track.strictTitle, track.strictArtist, track.rawAlbum,
                            SyncedLyrics.SourceProvider.LRCLIB);
                } else {
                    LyricsTrackSanitizer.QueryCandidate ovhCand = (canonical != null && !canonical.title.isEmpty())
                            ? new LyricsTrackSanitizer.QueryCandidate(
                                    canonical.artist, canonical.title, canonical.artist, canonical.title)
                            : cand0;
                    winner = fetchFromLyricsOvh(track, ovhCand, durationMs);
                }
            }

            long latencyMs = monotonicNowMs() - startMs;
            if (winner != null) {
                winner = normalizeResultTrackKey(requestedTrackKey, winner);
                cache.put(winner);
                logResolved(winner, true, latencyMs);
                emitFinalToSubscribers(inFlight, winner);
                emittedFinal = true;
            } else {
                cache.putNegative(requestedTrackKey);
                logSafeD("Lyrics not found: title=\"" + track.strictTitle + "\" artist=\""
                        + track.strictArtist + "\" mv=" + track.isLikelyMusicVideo
                        + " candidates=" + candidates.size() + " latency=" + latencyMs + "ms");
                emitFinalToSubscribers(inFlight, null);
                emittedFinal = true;
            }
        } finally {
            if (!emittedFinal) {
                emitFinalToSubscribers(inFlight, null);
            }
        }
    }

    // =========================================================================
    // Stage -1: Offline Custom Overrides (files/mrss_lyrics/custom/)
    // =========================================================================

    private SyncedLyrics loadCustomLocalOverride(
            LyricsTrackSanitizer.SanitizedTrack track, long durationMs) {
        try {
            File customDir = new File(appContext.getFilesDir(), CUSTOM_LYRICS_SUBDIR);
            if (!customDir.isDirectory()) {
                return null;
            }
            String md5 = LyricsDiskCache.md5Hex(track.trackKey);
            String safeBase = sanitizeFilename(
                    (track.cleanArtist.isEmpty() ? "" : (track.cleanArtist + " - ")) + track.cleanTitle);

            File[] candidates = new File[]{
                    new File(customDir, md5 + ".ttml"),
                    new File(customDir, md5 + ".lrc"),
                    safeBase.isEmpty() ? null : new File(customDir, safeBase + ".ttml"),
                    safeBase.isEmpty() ? null : new File(customDir, safeBase + ".lrc")
            };

            for (int i = 0; i < candidates.length; i++) {
                File f = candidates[i];
                if (f == null || !f.isFile()) continue;
                String content = readUtf8File(f);
                if (content == null || content.trim().isEmpty()) continue;
                if (f.getName().endsWith(".ttml")) {
                    SyncedLyrics parsed = LyricsFormatParser.parseTtml(
                            content, track.trackKey, track.strictTitle, track.strictArtist,
                            track.rawAlbum, durationMs, SyncedLyrics.SourceProvider.CUSTOM_LOCAL, "", "");
                    if (parsed != null && !parsed.lines.isEmpty()) return parsed;
                } else {
                    SyncedLyrics parsed = LyricsFormatParser.parseLrc(
                            content, durationMs, track.trackKey, track.strictTitle,
                            track.strictArtist, track.rawAlbum, SyncedLyrics.SourceProvider.CUSTOM_LOCAL);
                    if (parsed != null && !parsed.lines.isEmpty()) return parsed;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String sanitizeFilename(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[/\\\\:*?\"<>|]", "_").trim();
    }

    // =========================================================================
    // Stage A: Parallel 4-Way Race (Binimum, BetterLyrics, LRCLIB, Stage 0 -> lrc.red)
    // =========================================================================

    private StageAOutcome runPrimaryStageA(
            final LyricsTrackSanitizer.SanitizedTrack track,
            final LyricsTrackSanitizer.QueryCandidate cand,
            final long durationMs,
            final long durationSec,
            final FetchMode mode,
            final InFlightFetch inFlight,
            final long pipelineStartMs) {
        final Object stageLock = new Object();
        final SyncedLyrics[] binimumHolder = new SyncedLyrics[1];
        final SyncedLyrics[] blHolder = new SyncedLyrics[1];
        final LrclibOutcome[] lrcHolder = new LrclibOutcome[1];
        final SyncedLyrics[] stage0LyricsHolder = new SyncedLyrics[1];
        final SyncedLyrics[] kugouUpgradeHolder = new SyncedLyrics[1];
        final TrackIdentityResolver.CanonicalTrack[] canonicalHolder = new TrackIdentityResolver.CanonicalTrack[1];

        final int[] completed = new int[1];
        final long[] firstLineReadyAtMs = new long[]{-1L};
        final boolean[] wordFound = new boolean[]{false};

        final boolean launchBl = (monotonicNowMs() >= betterLyricsBlockedUntilMs);
        final int[] launchedCount = new int[]{launchBl ? 4 : 3};
        final boolean[] kugouUpgradeLaunched = new boolean[]{false};
        final Future<?>[] kugouUpgradeFuture = new Future<?>[1];
        final long blDurationSec = track.isLikelyMusicVideo ? 0L : durationSec;

        // Task 1: Binimum -> lrc.red / Binimum storage TTML
        Future<?> binimumFuture = executor.submit(() -> {
            SyncedLyrics res = fetchFromBinimum(track, cand, durationMs);
            synchronized (stageLock) {
                binimumHolder[0] = res;
                if (isTrueWordSynced(res)) wordFound[0] = true;
                else if (isLineSynced(res) && firstLineReadyAtMs[0] < 0L) firstLineReadyAtMs[0] = monotonicNowMs();
                completed[0]++;
                stageLock.notifyAll();
            }
        });

        // Task 2: Better Lyrics public TTML cache
        Future<?> blFuture = null;
        if (launchBl) {
            blFuture = executor.submit(() -> {
                SyncedLyrics res = fetchFromBetterLyrics(track, cand, durationMs, blDurationSec);
                synchronized (stageLock) {
                    blHolder[0] = res;
                    if (isTrueWordSynced(res)) wordFound[0] = true;
                    else if (isLineSynced(res) && firstLineReadyAtMs[0] < 0L) firstLineReadyAtMs[0] = monotonicNowMs();
                    completed[0]++;
                    stageLock.notifyAll();
                }
            });
        }

        // Task 3: LRCLIB exact + scored search
        Future<?> lrcFuture = executor.submit(() -> {
            LrclibOutcome outcome = fetchFromLrclib(track, cand, durationMs, durationSec);
            synchronized (stageLock) {
                lrcHolder[0] = outcome;
                if (outcome != null && isTrueWordSynced(outcome.syncedOrInstrumental)) {
                    wordFound[0] = true;
                } else if (outcome != null && isLineSynced(outcome.syncedOrInstrumental)
                        && firstLineReadyAtMs[0] < 0L) {
                    firstLineReadyAtMs[0] = monotonicNowMs();
                }
                completed[0]++;
                stageLock.notifyAll();
            }
        });

        // Task 4: Stage 0 (Deezer/iTunes) -> Direct lrc.red ISRC TTML + swapped/canonical retry
        Future<?> stage0Future = executor.submit(() -> {
            Stage0Result s0 = runStage0Resolution(track.candidates, durationMs,
                    createDefaultStage0Resolver(track));
            synchronized (stageLock) {
                canonicalHolder[0] = s0.canonicalTrack;
                stage0LyricsHolder[0] = s0.lyrics;
                if (isTrueWordSynced(s0.lyrics)) wordFound[0] = true;
                else if (isLineSynced(s0.lyrics) && firstLineReadyAtMs[0] < 0L) firstLineReadyAtMs[0] = monotonicNowMs();
                completed[0]++;
                stageLock.notifyAll();
            }
        });

        boolean emittedPreliminaryLine = false;
        final long totalDeadlineMs = monotonicNowMs() + STAGE_A_TOTAL_CAP_MS;

        synchronized (stageLock) {
            while (!wordFound[0]) {
                // In INSTANT_PROGRESSIVE mode, emit first LINE result immediately (isFinal=false)
                // and launch a lightweight KuGou KRC WORD-only upgrade in parallel within the same grace window
                if (mode == FetchMode.INSTANT_PROGRESSIVE && firstLineReadyAtMs[0] >= 0L) {
                    SyncedLyrics interimLine = pickBestLineOnly(
                            lrcHolder[0] != null ? lrcHolder[0].syncedOrInstrumental : null,
                            binimumHolder[0],
                            stage0LyricsHolder[0],
                            blHolder[0]);
                    if (!emittedPreliminaryLine && interimLine != null) {
                        emittedPreliminaryLine = true;
                        SyncedLyrics tagged = normalizeResultTrackKey(track.trackKey, interimLine);
                        logResolved(tagged, false, monotonicNowMs() - pipelineStartMs);
                        emitPreliminaryToSubscribers(inFlight, tagged);
                    }
                    if (!kugouUpgradeLaunched[0]) {
                        kugouUpgradeLaunched[0] = true;
                        launchedCount[0]++;
                        final TrackIdentityResolver.CanonicalTrack snapCanon = canonicalHolder[0];
                        final long refLineDurMs = (interimLine != null && interimLine.durationMs > 0L)
                                ? interimLine.durationMs
                                : 0L;
                        final long kugouDurMs = (snapCanon != null && snapCanon.studioDurationMs > 0L)
                                ? snapCanon.studioDurationMs
                                : (refLineDurMs > 0L ? refLineDurMs : durationMs);
                        kugouUpgradeFuture[0] = executor.submit(() -> {
                            SyncedLyrics krcRes = fetchFromKuGou(track, cand, kugouDurMs, true, refLineDurMs);
                            synchronized (stageLock) {
                                if (isTrueWordSynced(krcRes)) {
                                    kugouUpgradeHolder[0] = krcRes;
                                    wordFound[0] = true;
                                }
                                completed[0]++;
                                stageLock.notifyAll();
                            }
                        });
                    }
                }

                if (completed[0] >= launchedCount[0]) {
                    break;
                }

                long now = monotonicNowMs();
                long effectiveDeadline = totalDeadlineMs;
                if (firstLineReadyAtMs[0] >= 0L) {
                    effectiveDeadline = Math.min(totalDeadlineMs, firstLineReadyAtMs[0] + STAGE_A_WORD_UPGRADE_GRACE_MS);
                }
                long remaining = effectiveDeadline - now;
                if (remaining <= 0L) {
                    break;
                }
                try {
                    stageLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        binimumFuture.cancel(true);
        if (blFuture != null) blFuture.cancel(true);
        lrcFuture.cancel(true);
        stage0Future.cancel(true);
        if (kugouUpgradeFuture[0] != null) kugouUpgradeFuture[0].cancel(true);

        SyncedLyrics binRes;
        SyncedLyrics blRes;
        LrclibOutcome lrcOutcome;
        SyncedLyrics s0Res;
        SyncedLyrics kugouRes;
        TrackIdentityResolver.CanonicalTrack canonical;
        synchronized (stageLock) {
            binRes = binimumHolder[0];
            blRes = blHolder[0];
            lrcOutcome = lrcHolder[0];
            s0Res = stage0LyricsHolder[0];
            kugouRes = kugouUpgradeHolder[0];
            canonical = canonicalHolder[0];
        }

        SyncedLyrics lrcRes = lrcOutcome != null ? lrcOutcome.syncedOrInstrumental : null;
        String plain = lrcOutcome != null ? lrcOutcome.plainText : null;
        SyncedLyrics best = pickBestStageA(s0Res, binRes, blRes, lrcRes, kugouRes);

        return new StageAOutcome(best, plain, canonical, emittedPreliminaryLine);
    }

    private Stage0CandidateResolver createDefaultStage0Resolver(final LyricsTrackSanitizer.SanitizedTrack track) {
        return new Stage0CandidateResolver() {
            @Override
            public TrackIdentityResolver.CanonicalTrack resolveIdentity(
                    LyricsTrackSanitizer.QueryCandidate candidate, long durationMs) {
                return identityResolver.resolve(candidate, durationMs);
            }

            @Override
            public SyncedLyrics fetchByIsrc(
                    TrackIdentityResolver.CanonicalTrack canonical, long effDurationMs) {
                return fetchDirectLrcRedByIsrc(
                        canonical.isrc, track.trackKey,
                        canonical.title, canonical.artist, canonical.album,
                        effDurationMs, SyncedLyrics.SourceProvider.LRC_RED);
            }

            @Override
            public SyncedLyrics fetchBinimum(
                    LyricsTrackSanitizer.QueryCandidate candidate, long effDurationMs) {
                return fetchFromBinimum(track, candidate, effDurationMs);
            }

            @Override
            public SyncedLyrics fetchLrclibSynced(
                    LyricsTrackSanitizer.QueryCandidate candidate, long effDurationMs) {
                long effDurSec = effDurationMs > 0L ? Math.round(effDurationMs / 1000.0) : 0L;
                LrclibOutcome out = fetchFromLrclib(track, candidate, effDurationMs, effDurSec);
                return out != null ? out.syncedOrInstrumental : null;
            }
        };
    }

    static Stage0Result runStage0Resolution(
            List<LyricsTrackSanitizer.QueryCandidate> candidates,
            long durationMs,
            Stage0CandidateResolver resolver) {
        if (candidates == null || candidates.isEmpty() || resolver == null) {
            return new Stage0Result(null, null);
        }

        TrackIdentityResolver.CanonicalTrack bestCanonical = null;
        SyncedLyrics bestLyrics = null;

        // 1. Primary candidate first
        LyricsTrackSanitizer.QueryCandidate primary = candidates.get(0);
        TrackIdentityResolver.CanonicalTrack primaryCanon = resolver.resolveIdentity(primary, durationMs);
        if (primaryCanon != null) {
            bestCanonical = primaryCanon;
            long effDur = primaryCanon.studioDurationMs > 0L ? primaryCanon.studioDurationMs : durationMs;
            if (!primaryCanon.isrc.isEmpty()) {
                bestLyrics = resolver.fetchByIsrc(primaryCanon, effDur);
            }
            if (!isTrueWordSynced(bestLyrics) && isDifferentCanonical(primary, primaryCanon)) {
                LyricsTrackSanitizer.QueryCandidate canonCand = new LyricsTrackSanitizer.QueryCandidate(
                        primaryCanon.artist, primaryCanon.title, primaryCanon.artist, primaryCanon.title);
                SyncedLyrics canonBin = resolver.fetchBinimum(canonCand, effDur);
                if (isTrueWordSynced(canonBin)) {
                    bestLyrics = canonBin;
                } else if (bestLyrics == null) {
                    if (canonBin != null) {
                        bestLyrics = canonBin;
                    } else {
                        SyncedLyrics canonLrc = resolver.fetchLrclibSynced(canonCand, effDur);
                        if (canonLrc != null) {
                            bestLyrics = canonLrc;
                        }
                    }
                }
            }
        }

        if (isTrueWordSynced(bestLyrics) || candidates.size() <= 1) {
            return new Stage0Result(bestCanonical, bestLyrics);
        }

        // 2. Fall through to swapped ("Title - Artist") & core-title candidates for ISRC / WORD resolution
        for (int i = 1; i < candidates.size(); i++) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            LyricsTrackSanitizer.QueryCandidate alt = candidates.get(i);
            if (alt == null || alt.cleanTitle.isEmpty()) continue;

            TrackIdentityResolver.CanonicalTrack altCanon = resolver.resolveIdentity(alt, durationMs);
            if (altCanon != null) {
                if (bestCanonical == null || (bestCanonical.isrc.isEmpty() && !altCanon.isrc.isEmpty())) {
                    bestCanonical = altCanon;
                }
                long effDur = altCanon.studioDurationMs > 0L ? altCanon.studioDurationMs : durationMs;
                if (!altCanon.isrc.isEmpty()) {
                    SyncedLyrics isrcHit = resolver.fetchByIsrc(altCanon, effDur);
                    if (isTrueWordSynced(isrcHit)) {
                        return new Stage0Result(altCanon, isrcHit);
                    }
                    if (bestLyrics == null && isrcHit != null) {
                        bestLyrics = isrcHit;
                    }
                }
                SyncedLyrics altBin = resolver.fetchBinimum(alt, effDur);
                if (isTrueWordSynced(altBin)) {
                    return new Stage0Result(altCanon, altBin);
                }
                if (bestLyrics == null && altBin != null) {
                    bestLyrics = altBin;
                }
                if (isDifferentCanonical(alt, altCanon)) {
                    LyricsTrackSanitizer.QueryCandidate canonCand = new LyricsTrackSanitizer.QueryCandidate(
                            altCanon.artist, altCanon.title, altCanon.artist, altCanon.title);
                    SyncedLyrics canonBin = resolver.fetchBinimum(canonCand, effDur);
                    if (isTrueWordSynced(canonBin)) {
                        return new Stage0Result(altCanon, canonBin);
                    }
                    if (bestLyrics == null && canonBin != null) {
                        bestLyrics = canonBin;
                    }
                }
            } else if (alt.isSwapped) {
                SyncedLyrics swappedBin = resolver.fetchBinimum(alt, durationMs);
                if (isTrueWordSynced(swappedBin)) {
                    return new Stage0Result(bestCanonical, swappedBin);
                }
                if (bestLyrics == null && swappedBin != null) {
                    bestLyrics = swappedBin;
                }
            }
        }

        return new Stage0Result(bestCanonical, bestLyrics);
    }

    private StageAOutcome runSecondaryStageA(
            final LyricsTrackSanitizer.SanitizedTrack track,
            final LyricsTrackSanitizer.QueryCandidate cand,
            final long durationMs,
            final long durationSec,
            final boolean omitDurationFilter) {
        final Object stageLock = new Object();
        final SyncedLyrics[] binHolder = new SyncedLyrics[1];
        final SyncedLyrics[] blHolder = new SyncedLyrics[1];
        final LrclibOutcome[] lrcHolder = new LrclibOutcome[1];
        final SyncedLyrics[] s0Holder = new SyncedLyrics[1];
        final TrackIdentityResolver.CanonicalTrack[] canonHolder = new TrackIdentityResolver.CanonicalTrack[1];
        final int[] completed = new int[1];
        final boolean[] wordFound = new boolean[]{false};

        final boolean launchBl = (monotonicNowMs() >= betterLyricsBlockedUntilMs);
        final int launched = launchBl ? 4 : 3;

        Future<?> binF = executor.submit(() -> {
            SyncedLyrics res = fetchFromBinimum(track, cand, durationMs);
            synchronized (stageLock) {
                binHolder[0] = res;
                if (isTrueWordSynced(res)) wordFound[0] = true;
                completed[0]++;
                stageLock.notifyAll();
            }
        });
        Future<?> lrcF = executor.submit(() -> {
            LrclibOutcome outcome = fetchFromLrclib(track, cand, durationMs, omitDurationFilter ? 0L : durationSec);
            synchronized (stageLock) {
                lrcHolder[0] = outcome;
                if (outcome != null && isTrueWordSynced(outcome.syncedOrInstrumental)) wordFound[0] = true;
                completed[0]++;
                stageLock.notifyAll();
            }
        });
        Future<?> s0F = executor.submit(() -> {
            TrackIdentityResolver.CanonicalTrack canonical = identityResolver.resolve(cand, durationMs);
            SyncedLyrics s0Res = null;
            if (canonical != null && !canonical.isrc.isEmpty()) {
                long effDur = canonical.studioDurationMs > 0L ? canonical.studioDurationMs : durationMs;
                s0Res = fetchDirectLrcRedByIsrc(
                        canonical.isrc, track.trackKey,
                        canonical.title, canonical.artist, canonical.album,
                        effDur, SyncedLyrics.SourceProvider.LRC_RED);
            }
            synchronized (stageLock) {
                canonHolder[0] = canonical;
                s0Holder[0] = s0Res;
                if (isTrueWordSynced(s0Res)) wordFound[0] = true;
                completed[0]++;
                stageLock.notifyAll();
            }
        });
        Future<?> blF = null;
        if (launchBl) {
            blF = executor.submit(() -> {
                SyncedLyrics res = fetchFromBetterLyrics(track, cand, durationMs, omitDurationFilter ? 0L : durationSec);
                synchronized (stageLock) {
                    blHolder[0] = res;
                    if (isTrueWordSynced(res)) wordFound[0] = true;
                    completed[0]++;
                    stageLock.notifyAll();
                }
            });
        }

        long deadline = monotonicNowMs() + 2400L;
        synchronized (stageLock) {
            while (!wordFound[0] && completed[0] < launched) {
                long rem = deadline - monotonicNowMs();
                if (rem <= 0L) break;
                try {
                    stageLock.wait(rem);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        binF.cancel(true);
        lrcF.cancel(true);
        s0F.cancel(true);
        if (blF != null) blF.cancel(true);

        SyncedLyrics best;
        String plain;
        TrackIdentityResolver.CanonicalTrack canon;
        synchronized (stageLock) {
            SyncedLyrics lrcRes = lrcHolder[0] != null ? lrcHolder[0].syncedOrInstrumental : null;
            plain = lrcHolder[0] != null ? lrcHolder[0].plainText : null;
            canon = canonHolder[0];
            best = pickBestStageA(s0Holder[0], binHolder[0], blHolder[0], lrcRes, null);
        }
        return new StageAOutcome(best, plain, canon, false);
    }

    // =========================================================================
    // Stage B: Parallel Regional Fallback (KuGou KRC/LRC + lrc.red Search + NetEase)
    // =========================================================================

    private SyncedLyrics runStageB(
            final LyricsTrackSanitizer.SanitizedTrack track,
            final LyricsTrackSanitizer.QueryCandidate cand,
            final long durationMs) {
        final Object lock = new Object();
        final SyncedLyrics[] kugouHolder = new SyncedLyrics[1];
        final SyncedLyrics[] lrcRedHolder = new SyncedLyrics[1];
        final SyncedLyrics[] neteaseHolder = new SyncedLyrics[1];
        final int[] completed = new int[1];
        final boolean[] wordFound = new boolean[]{false};

        Future<?> kugouF = executor.submit(() -> {
            SyncedLyrics res = fetchFromKuGou(track, cand, durationMs);
            synchronized (lock) {
                kugouHolder[0] = res;
                if (isWordSynced(res)) wordFound[0] = true;
                completed[0]++;
                lock.notifyAll();
            }
        });
        Future<?> lrcRedF = executor.submit(() -> {
            SyncedLyrics res = fetchFromLrcRedSearch(track, cand, durationMs);
            synchronized (lock) {
                lrcRedHolder[0] = res;
                if (isWordSynced(res)) wordFound[0] = true;
                completed[0]++;
                lock.notifyAll();
            }
        });
        Future<?> neteaseF = executor.submit(() -> {
            SyncedLyrics res = fetchFromNetEase(track, cand, durationMs);
            synchronized (lock) {
                neteaseHolder[0] = res;
                if (isWordSynced(res)) wordFound[0] = true;
                completed[0]++;
                lock.notifyAll();
            }
        });

        long deadline = monotonicNowMs() + STAGE_B_TOTAL_CAP_MS;
        synchronized (lock) {
            while (!wordFound[0] && completed[0] < 3) {
                long rem = deadline - monotonicNowMs();
                if (rem <= 0L) break;
                try {
                    lock.wait(rem);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        kugouF.cancel(true);
        lrcRedF.cancel(true);
        neteaseF.cancel(true);

        synchronized (lock) {
            // Prefer WORD: lrc.red > KuGou KRC > NetEase YRC, then LINE: KuGou LRC > NetEase LRC > lrc.red LINE
            if (isWordSynced(lrcRedHolder[0])) return lrcRedHolder[0];
            if (isWordSynced(kugouHolder[0])) return kugouHolder[0];
            if (isWordSynced(neteaseHolder[0])) return neteaseHolder[0];
            if (isLineSynced(lrcRedHolder[0])) return lrcRedHolder[0];
            if (isLineSynced(kugouHolder[0])) return kugouHolder[0];
            if (isLineSynced(neteaseHolder[0])) return neteaseHolder[0];
            if (neteaseHolder[0] != null && neteaseHolder[0].isInstrumental) return neteaseHolder[0];
            return null;
        }
    }

    // =========================================================================
    // Provider: Binimum / lrc.red Direct TTML
    // =========================================================================

    private SyncedLyrics fetchFromBinimum(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs) {
        if (cand.cleanTitle.isEmpty()) return null;

        StringBuilder url = new StringBuilder("https://lyrics-api.binimum.org/?track=");
        url.append(urlEncode(cand.cleanTitle));
        if (!cand.cleanArtist.isEmpty()) {
            url.append("&artist=").append(urlEncode(cand.cleanArtist));
        }

        HttpResult res = httpGet(url.toString(), null, BINIMUM_CONNECT_TIMEOUT_MS, BINIMUM_READ_TIMEOUT_MS);
        if (res.isNetworkError() || res.statusCode != 200 || !res.isJsonContent()) {
            return null;
        }

        try {
            JSONObject root = new JSONObject(res.body);
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) return null;

            String normTargetTitle = LyricsTrackSanitizer.foldForMatching(cand.cleanTitle);
            String normTargetArtist = LyricsTrackSanitizer.extractPrimaryArtistNormalized(cand.cleanArtist);

            JSONObject bestItem = null;
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;

                String cTitle = LyricsTrackSanitizer.foldForMatching(
                        firstNonEmpty(item.optString("title", ""), item.optString("track", ""), item.optString("name", "")));
                String cArtist = LyricsTrackSanitizer.foldForMatching(item.optString("artist", ""));
                int matchScore = scoreMetadataMatch(normTargetTitle, normTargetArtist, cTitle, cArtist);
                if (matchScore < 0) continue;

                long itemDurMs = parseFlexibleDurationMs(item.optDouble("duration", 0.0));
                int durBonus = scoreDurationBonus(durationMs, itemDurMs, track.isLikelyMusicVideo);
                if (durBonus == Integer.MIN_VALUE) continue;

                String timingType = item.optString("timing_type", "");
                int timingBonus = "word".equalsIgnoreCase(timingType) ? 300 : 100;

                int total = timingBonus + matchScore + durBonus;
                if (total > bestScore) {
                    bestScore = total;
                    bestItem = item;
                }
            }

            if (bestItem == null) return null;

            String isrc = bestItem.optString("isrc", "").trim();
            String lyricsUrl = bestItem.optString("lyricsUrl", "").trim();
            long itemDurMs = parseFlexibleDurationMs(bestItem.optDouble("duration", 0.0));
            long effDurMs = itemDurMs > 0L ? itemDurMs : durationMs;
            String itemTitle = firstNonEmpty(bestItem.optString("title", ""), cand.strictTitle);
            String itemArtist = firstNonEmpty(bestItem.optString("artist", ""), cand.strictArtist);
            String itemAlbum = firstNonEmpty(bestItem.optString("album", ""), track.rawAlbum);

            if (!lyricsUrl.isEmpty()) {
                HttpResult ttmlRes = httpGet(lyricsUrl, null, BINIMUM_CONNECT_TIMEOUT_MS, BINIMUM_READ_TIMEOUT_MS);
                if (!ttmlRes.isNetworkError() && ttmlRes.statusCode == 200 && !ttmlRes.body.trim().isEmpty()) {
                    String attrib = (lyricsUrl.contains("lrc.red") || res.body.contains("HIT-LRC-RED"))
                            ? LRC_RED_ATTRIBUTION
                            : LRC_RED_ATTRIBUTION;
                    SyncedLyrics parsed = LyricsFormatParser.parseTtml(
                            ttmlRes.body, track.trackKey, itemTitle, itemArtist, itemAlbum,
                            effDurMs, SyncedLyrics.SourceProvider.BINIMUM_LRC_RED, isrc, attrib);
                    if (parsed != null && !parsed.lines.isEmpty()) {
                        return parsed;
                    }
                }
            }

            if (!isrc.isEmpty()) {
                return fetchDirectLrcRedByIsrc(
                        isrc, track.trackKey, itemTitle, itemArtist, itemAlbum,
                        effDurMs, SyncedLyrics.SourceProvider.BINIMUM_LRC_RED);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private SyncedLyrics fetchDirectLrcRedByIsrc(
            String isrc,
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs,
            SyncedLyrics.SourceProvider source) {
        if (isrc == null || isrc.trim().isEmpty()) return null;
        String cleanIsrc = isrc.trim();

        String[] urls = new String[]{
                "https://lrc.red/s/" + urlEncodePath(cleanIsrc) + ".ttml",
                "https://lyrics-storage.binimum.org/" + urlEncodePath(cleanIsrc) + ".ttml"
        };
        for (int i = 0; i < urls.length; i++) {
            HttpResult res = httpGet(urls[i], null, BINIMUM_CONNECT_TIMEOUT_MS, BINIMUM_READ_TIMEOUT_MS);
            if (!res.isNetworkError() && res.statusCode == 200 && !res.body.trim().isEmpty()) {
                SyncedLyrics parsed = LyricsFormatParser.parseTtml(
                        res.body, trackKey, title, artist, album,
                        durationMs, source, cleanIsrc, LRC_RED_ATTRIBUTION);
                if (parsed != null && !parsed.lines.isEmpty()) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private SyncedLyrics fetchFromLrcRedSearch(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs) {
        String query = (cand.cleanArtist.isEmpty()
                ? cand.cleanTitle
                : (cand.cleanArtist + " " + cand.cleanTitle)).trim();
        if (query.isEmpty()) return null;

        String url = "https://lrc.red/search.json?q=" + urlEncode(query);
        HttpResult res = httpGet(url, null, BINIMUM_CONNECT_TIMEOUT_MS, BINIMUM_READ_TIMEOUT_MS);
        if (res.isNetworkError() || res.statusCode != 200 || !res.isJsonContent()) {
            return null;
        }

        try {
            JSONObject root = new JSONObject(res.body);
            JSONArray hits = root.optJSONArray("hits");
            if (hits == null || hits.length() == 0) return null;

            String normTargetTitle = LyricsTrackSanitizer.foldForMatching(cand.cleanTitle);
            String normTargetArtist = LyricsTrackSanitizer.extractPrimaryArtistNormalized(cand.cleanArtist);

            JSONObject bestHit = null;
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < Math.min(hits.length(), 10); i++) {
                JSONObject hit = hits.optJSONObject(i);
                if (hit == null) continue;
                String isrc = hit.optString("isrc", "").trim();
                if (isrc.isEmpty()) continue;

                String cTitle = LyricsTrackSanitizer.foldForMatching(
                        firstNonEmpty(hit.optString("title", ""), hit.optString("name", "")));
                String cArtist = LyricsTrackSanitizer.foldForMatching(hit.optString("artist", ""));
                int matchScore = scoreMetadataMatch(normTargetTitle, normTargetArtist, cTitle, cArtist);
                if (matchScore < 0) continue;

                long hitDurMs = parseFlexibleDurationMs(hit.optDouble("duration", 0.0));
                int durBonus = scoreDurationBonus(durationMs, hitDurMs, track.isLikelyMusicVideo);
                if (durBonus == Integer.MIN_VALUE) continue;

                int total = matchScore + durBonus;
                if (total > bestScore) {
                    bestScore = total;
                    bestHit = hit;
                }
            }

            if (bestHit == null) return null;
            String isrc = bestHit.optString("isrc", "").trim();
            long hitDurMs = parseFlexibleDurationMs(bestHit.optDouble("duration", 0.0));
            return fetchDirectLrcRedByIsrc(
                    isrc,
                    track.trackKey,
                    firstNonEmpty(bestHit.optString("title", ""), cand.strictTitle),
                    firstNonEmpty(bestHit.optString("artist", ""), cand.strictArtist),
                    firstNonEmpty(bestHit.optString("album", ""), track.rawAlbum),
                    hitDurMs > 0L ? hitDurMs : durationMs,
                    SyncedLyrics.SourceProvider.LRC_RED);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // =========================================================================
    // Provider: Better Lyrics Public TTML Cache
    // =========================================================================

    static String buildBetterLyricsUrl(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationSec) {
        if (cand == null || cand.cleanTitle.isEmpty()) {
            return "";
        }
        boolean isMv = track != null && track.isLikelyMusicVideo;
        StringBuilder url = new StringBuilder("https://api.betterlyrics.org/getLyrics?s=");
        url.append(urlEncode(cand.cleanTitle));
        if (!cand.cleanArtist.isEmpty()) {
            url.append("&a=").append(urlEncode(cand.cleanArtist));
        }
        if (track != null && !track.rawAlbum.isEmpty() && !isMv) {
            url.append("&al=").append(urlEncode(track.rawAlbum));
        }
        if (durationSec > 0L && !isMv) {
            url.append("&d=").append(durationSec);
        }
        return url.toString();
    }

    private SyncedLyrics fetchFromBetterLyrics(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs,
            long durationSec) {
        if (cand == null || cand.cleanTitle.isEmpty() || monotonicNowMs() < betterLyricsBlockedUntilMs) {
            return null;
        }

        String url = buildBetterLyricsUrl(track, cand, durationSec);
        if (url.isEmpty()) {
            return null;
        }

        HttpResult res = httpGet(url, null, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
        if (res.isNetworkError()) {
            return null;
        }
        if (res.statusCode == 429) {
            long retryAfterMs = parseRetryAfterMs(res.retryAfterHeader);
            long cooldownMs = Math.max(retryAfterMs, BETTER_LYRICS_DEFAULT_COOLDOWN_MS);
            betterLyricsBlockedUntilMs = monotonicNowMs() + cooldownMs;
            logSafeW("provider=BETTER_LYRICS status=429 cooldown=" + (cooldownMs / 1000L) + "s");
            return null;
        }
        if (res.statusCode != 200 || !res.isJsonContent()) {
            return null;
        }

        try {
            JSONObject obj = new JSONObject(res.body);
            String ttml = obj.optString("ttml", "");
            if (ttml.trim().isEmpty()) return null;
            return LyricsFormatParser.parseTtml(
                    ttml, track.trackKey, cand.strictTitle, cand.strictArtist, track.rawAlbum,
                    durationMs, SyncedLyrics.SourceProvider.BETTER_LYRICS, "", "");
        } catch (Throwable ignored) {
            return null;
        }
    }

    // =========================================================================
    // Provider: LRCLIB (Exact /api/get + Folded /api/search, Non-Instrumental Priority)
    // =========================================================================

    private LrclibOutcome fetchFromLrclib(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs,
            long durationSec) {
        Map<String, String> headers = new HashMap<>(2);
        headers.put("Lrclib-Client", USER_AGENT);

        if (!cand.strictArtist.isEmpty() && !cand.strictTitle.isEmpty()) {
            StringBuilder exactUrl = new StringBuilder("https://lrclib.net/api/get?artist_name=");
            exactUrl.append(urlEncode(cand.strictArtist));
            exactUrl.append("&track_name=").append(urlEncode(cand.strictTitle));
            if (!track.rawAlbum.isEmpty()) {
                exactUrl.append("&album_name=").append(urlEncode(track.rawAlbum));
            }
            if (durationSec > 0L && !track.isLikelyMusicVideo) {
                exactUrl.append("&duration=").append(durationSec);
            }
            HttpResult exactRes = httpGet(exactUrl.toString(), headers, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
            if (!exactRes.isNetworkError() && exactRes.statusCode == 200 && exactRes.isJsonContent()) {
                try {
                    JSONObject rec = new JSONObject(exactRes.body);
                    LrclibOutcome parsed = extractLrclibRecord(rec, track, cand, durationMs);
                    if (parsed != null && parsed.syncedOrInstrumental != null && !parsed.syncedOrInstrumental.isInstrumental) {
                        return parsed;
                    }
                    // If exact record was plain or instrumental, check /api/search for a real synced version
                    LrclibOutcome searchFallback = searchLrclib(track, cand, durationMs, headers);
                    if (searchFallback != null && searchFallback.syncedOrInstrumental != null
                            && !searchFallback.syncedOrInstrumental.isInstrumental) {
                        return searchFallback;
                    }
                    if (parsed != null) return parsed;
                    if (searchFallback != null) return searchFallback;
                } catch (Throwable ignored) {}
            }
        }

        return searchLrclib(track, cand, durationMs, headers);
    }

    private LrclibOutcome searchLrclib(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs,
            Map<String, String> headers) {
        String query = (cand.cleanArtist.isEmpty()
                ? cand.cleanTitle
                : (cand.cleanArtist + " " + cand.cleanTitle)).trim();
        if (query.isEmpty()) return null;

        String url = "https://lrclib.net/api/search?q=" + urlEncode(query);
        HttpResult res = httpGet(url, headers, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
        if (res.isNetworkError() || res.statusCode != 200 || !res.isJsonContent()) {
            return null;
        }

        try {
            JSONArray arr = new JSONArray(res.body);
            if (arr.length() == 0) return null;

            int limit = Math.min(arr.length(), 20);
            String normTargetTitle = LyricsTrackSanitizer.foldForMatching(cand.cleanTitle);
            String normTargetArtist = LyricsTrackSanitizer.extractPrimaryArtistNormalized(cand.cleanArtist);

            // CRITICAL RULE: Never pick an instrumental candidate if ANY candidate has synced/plain lyrics!
            boolean anyHasLyrics = false;
            for (int i = 0; i < limit; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                boolean hasSynced = !item.isNull("syncedLyrics")
                        && !item.optString("syncedLyrics", "").trim().isEmpty();
                boolean hasPlain = !item.isNull("plainLyrics")
                        && !item.optString("plainLyrics", "").trim().isEmpty();
                boolean hasWord = item.optBoolean("hasWordSync", false)
                        && !item.optString("lyricsfile", "").trim().isEmpty();
                if (hasWord || hasSynced || hasPlain) {
                    anyHasLyrics = true;
                    break;
                }
            }

            JSONObject bestRecord = null;
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < limit; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;

                boolean hasWordSync = item.optBoolean("hasWordSync", false)
                        && !item.optString("lyricsfile", "").trim().isEmpty();
                boolean hasSynced = !item.isNull("syncedLyrics")
                        && !item.optString("syncedLyrics", "").trim().isEmpty();
                boolean isInst = item.optBoolean("instrumental", false);
                boolean hasPlain = !item.isNull("plainLyrics")
                        && !item.optString("plainLyrics", "").trim().isEmpty();

                if (isInst && !hasWordSync && !hasSynced && !hasPlain && anyHasLyrics) {
                    continue;
                }

                double candDurSec = item.optDouble("duration", -1.0);
                long candDurMs = candDurSec > 0.0 ? Math.round(candDurSec * 1000.0) : 0L;
                int durBonus = scoreDurationBonus(durationMs, candDurMs, track.isLikelyMusicVideo);
                if (durBonus == Integer.MIN_VALUE) continue;

                String candTitle = LyricsTrackSanitizer.foldForMatching(item.optString("trackName", ""));
                String candArtist = LyricsTrackSanitizer.foldForMatching(item.optString("artistName", ""));
                int matchScore = scoreMetadataMatch(normTargetTitle, normTargetArtist, candTitle, candArtist);
                if (matchScore < 0) continue;

                int qualityScore;
                if (hasWordSync) qualityScore = 500;
                else if (hasSynced) qualityScore = 400;
                else if (hasPlain) qualityScore = 200;
                else if (isInst) qualityScore = 100;
                else continue;

                int totalScore = qualityScore + matchScore + durBonus;
                if (totalScore > bestScore) {
                    bestScore = totalScore;
                    bestRecord = item;
                }
            }

            if (bestRecord == null) return null;
            return extractLrclibRecord(bestRecord, track, cand, durationMs);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private LrclibOutcome extractLrclibRecord(
            JSONObject rec,
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs) {
        if (rec == null) return null;

        double recDurSec = rec.optDouble("duration", 0.0);
        long studioDurMs = recDurSec > 0.0 ? Math.round(recDurSec * 1000.0) : durationMs;

        boolean hasWordSync = rec.optBoolean("hasWordSync", false);
        String lyricsfile = rec.isNull("lyricsfile") ? "" : rec.optString("lyricsfile", "");
        String syncedLrc = rec.isNull("syncedLyrics") ? "" : rec.optString("syncedLyrics", "");
        String plainLyrics = rec.isNull("plainLyrics") ? "" : rec.optString("plainLyrics", "");

        if (hasWordSync && !lyricsfile.trim().isEmpty()) {
            SyncedLyrics yamlParsed = LyricsFormatParser.parseLrclibLyricsfileYaml(
                    lyricsfile, track.trackKey, cand.strictTitle, cand.strictArtist,
                    track.rawAlbum, studioDurMs);
            if (yamlParsed != null && !yamlParsed.lines.isEmpty()) {
                return new LrclibOutcome(yamlParsed, plainLyrics);
            }
        }

        if (!syncedLrc.trim().isEmpty()) {
            SyncedLyrics lrcParsed = LyricsFormatParser.parseLrc(
                    syncedLrc, studioDurMs, track.trackKey, cand.strictTitle,
                    cand.strictArtist, track.rawAlbum, SyncedLyrics.SourceProvider.LRCLIB);
            if (lrcParsed != null && !lrcParsed.lines.isEmpty()) {
                return new LrclibOutcome(lrcParsed, plainLyrics);
            }
        }

        if (!plainLyrics.trim().isEmpty()) {
            return new LrclibOutcome(null, plainLyrics);
        }

        if (rec.optBoolean("instrumental", false)) {
            SyncedLyrics inst = new SyncedLyrics(
                    track.trackKey, cand.strictTitle, cand.strictArtist, track.rawAlbum,
                    studioDurMs, SyncedLyrics.SyncLevel.LINE,
                    SyncedLyrics.SourceProvider.LRCLIB, true, null);
            return new LrclibOutcome(inst, null);
        }
        return null;
    }

    // =========================================================================
    // Provider: KuGou KRC Word-Karaoke + LRC Fallback
    // =========================================================================

    private SyncedLyrics fetchFromKuGou(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs) {
        return fetchFromKuGou(track, cand, durationMs, false, 0L);
    }

    private SyncedLyrics fetchFromKuGou(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs,
            boolean krcWordOnly,
            long referenceLineDurationMs) {
        String keyword = (cand.cleanArtist.isEmpty()
                ? cand.cleanTitle
                : (cand.cleanArtist + " - " + cand.cleanTitle)).trim();
        if (keyword.isEmpty()) return null;

        StringBuilder searchUrl = new StringBuilder(
                "https://lyrics.kugou.com/search?ver=1&man=yes&client=mobi&keyword=");
        searchUrl.append(urlEncode(keyword));
        if (durationMs > 0L) {
            searchUrl.append("&duration=").append(durationMs);
        }

        HttpResult searchRes = httpGet(searchUrl.toString(), null, KUGOU_CONNECT_TIMEOUT_MS, KUGOU_READ_TIMEOUT_MS);
        if (searchRes.isNetworkError() || searchRes.statusCode != 200 || !searchRes.isJsonContent()) {
            return null;
        }

        String bestId = null;
        String bestAccessKey = null;
        long bestDurMs = durationMs;

        try {
            JSONObject root = new JSONObject(searchRes.body);
            JSONArray candidatesArr = root.optJSONArray("candidates");
            if (candidatesArr == null || candidatesArr.length() == 0) return null;

            String normTargetTitle = LyricsTrackSanitizer.foldForMatching(cand.cleanTitle);
            String normTargetArtist = LyricsTrackSanitizer.extractPrimaryArtistNormalized(cand.cleanArtist);
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < Math.min(candidatesArr.length(), 10); i++) {
                JSONObject item = candidatesArr.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", "").trim();
                String accessKey = item.optString("accesskey", "").trim();
                if (id.isEmpty() || accessKey.isEmpty()) continue;

                long candDurMs = item.optLong("duration", 0L);
                int durBonus = scoreDurationBonus(durationMs, candDurMs, track.isLikelyMusicVideo);
                if (durBonus == Integer.MIN_VALUE) continue;

                String cSong = LyricsTrackSanitizer.foldForMatching(item.optString("song", ""));
                String cSinger = LyricsTrackSanitizer.foldForMatching(item.optString("singer", ""));
                int matchScore = scoreMetadataMatch(normTargetTitle, normTargetArtist, cSong, cSinger);
                if (matchScore < 0) continue;

                int kugouScore = item.optInt("score", 0);
                int total = matchScore + durBonus + Math.min(kugouScore, 60);
                if (total > bestScore) {
                    bestScore = total;
                    bestId = id;
                    bestAccessKey = accessKey;
                    if (candDurMs > 0L) bestDurMs = candDurMs;
                }
            }
        } catch (Throwable ignored) {
            return null;
        }

        if (bestId == null || bestAccessKey == null) {
            return null;
        }

        // Try fmt=krc (word-level karaoke) first, then fmt=lrc fallback unless krcWordOnly is requested
        String[] formats = krcWordOnly ? new String[]{"krc"} : new String[]{"krc", "lrc"};
        for (int f = 0; f < formats.length; f++) {
            String dlUrl = "https://lyrics.kugou.com/download?ver=1&client=pc&id="
                    + urlEncode(bestId)
                    + "&accesskey=" + urlEncode(bestAccessKey)
                    + "&fmt=" + formats[f]
                    + "&charset=utf8";
            HttpResult dlRes = httpGet(dlUrl, null, KUGOU_CONNECT_TIMEOUT_MS, KUGOU_READ_TIMEOUT_MS);
            if (!dlRes.isNetworkError() && dlRes.statusCode == 200 && dlRes.isJsonContent()) {
                SyncedLyrics parsed = LyricsFormatParser.decodeKuGouDownloadJson(
                        dlRes.body, track.trackKey, cand.strictTitle, cand.strictArtist, track.rawAlbum, bestDurMs);
                if (parsed != null && !parsed.lines.isEmpty()) {
                    if (!isAcceptableKuGouResult(cand.cleanArtist, cand.cleanTitle, parsed, referenceLineDurationMs)) {
                        continue;
                    }
                    if (krcWordOnly) {
                        return isTrueWordSynced(parsed) ? parsed : null;
                    }
                    return parsed;
                }
            }
        }
        return null;
    }

    static boolean isAcceptableKuGouResult(
            String queryArtist,
            String queryTitle,
            SyncedLyrics kugouResult,
            long referenceLineDurationMs) {
        if (kugouResult == null || kugouResult.lines.isEmpty()) {
            return false;
        }
        // Non-CJK tracks must never accept Chinese-annotated/mistimed KuGou tracks
        boolean queryHasCjk = SyncedLyrics.containsCjkScript(queryArtist)
                || SyncedLyrics.containsCjkScript(queryTitle);
        if (!queryHasCjk && kugouResult.hasCjkLines()) {
            return false;
        }
        // When upgrading an existing Stage A LINE track, reject wrong-edit/live-version duration drift > 8s
        if (referenceLineDurationMs > 0L && kugouResult.durationMs > 0L
                && Math.abs(kugouResult.durationMs - referenceLineDurationMs) > KUGOU_UPGRADE_MAX_DURATION_DRIFT_MS) {
            return false;
        }
        return true;
    }

    // =========================================================================
    // Provider: NetEase Cloud Music (FIXED POST /api/cloudsearch/pc)
    // =========================================================================

    private SyncedLyrics fetchFromNetEase(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs) {
        String query = (cand.cleanArtist.isEmpty()
                ? cand.cleanTitle
                : (cand.cleanArtist + " " + cand.cleanTitle)).trim();
        if (query.isEmpty()) return null;

        Map<String, String> headers = new HashMap<>(2);
        headers.put("Referer", "https://music.163.com/");

        String postBody = "s=" + urlEncode(query) + "&type=1&limit=5&offset=0";
        HttpResult searchRes = httpPostForm(
                "https://music.163.com/api/cloudsearch/pc",
                postBody,
                headers,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_READ_TIMEOUT_MS);
        if (searchRes.isNetworkError() || searchRes.statusCode != 200 || !searchRes.isJsonContent()) {
            return null;
        }

        long bestSongId = -1L;
        long bestSongDurationMs = durationMs;
        try {
            JSONObject root = new JSONObject(searchRes.body);
            JSONObject result = root.optJSONObject("result");
            JSONArray songs = (result != null) ? result.optJSONArray("songs") : null;
            if (songs == null || songs.length() == 0) return null;

            String normTargetTitle = LyricsTrackSanitizer.foldForMatching(cand.cleanTitle);
            String normTargetArtist = LyricsTrackSanitizer.extractPrimaryArtistNormalized(cand.cleanArtist);
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < songs.length(); i++) {
                JSONObject song = songs.optJSONObject(i);
                if (song == null) continue;
                long songId = song.optLong("id", -1L);
                if (songId <= 0L) continue;

                // cloudsearch/pc uses `dt` for duration in ms (fallback `duration`)
                long songDurMs = song.optLong("dt", song.optLong("duration", 0L));
                int durBonus = scoreDurationBonus(durationMs, songDurMs, track.isLikelyMusicVideo);
                if (durBonus == Integer.MIN_VALUE) continue;

                StringBuilder titleBuf = new StringBuilder(song.optString("name", ""));
                JSONArray tns = song.optJSONArray("tns");
                if (tns != null) {
                    for (int t = 0; t < tns.length(); t++) {
                        String tn = tns.optString(t, "");
                        if (!tn.isEmpty()) titleBuf.append(' ').append(tn);
                    }
                }
                JSONArray alia = song.optJSONArray("alia");
                if (alia != null) {
                    for (int a = 0; a < alia.length(); a++) {
                        String al = alia.optString(a, "");
                        if (!al.isEmpty()) titleBuf.append(' ').append(al);
                    }
                }

                StringBuilder artistBuf = new StringBuilder();
                JSONArray arArr = song.optJSONArray("ar");
                if (arArr == null) arArr = song.optJSONArray("artists");
                if (arArr != null) {
                    for (int a = 0; a < arArr.length(); a++) {
                        JSONObject aObj = arArr.optJSONObject(a);
                        if (aObj == null) continue;
                        String aName = aObj.optString("name", "");
                        if (!aName.isEmpty()) {
                            if (artistBuf.length() > 0) artistBuf.append(' ');
                            artistBuf.append(aName);
                        }
                        JSONArray aliases = aObj.optJSONArray("alias");
                        if (aliases != null) {
                            for (int k = 0; k < aliases.length(); k++) {
                                String al = aliases.optString(k, "");
                                if (!al.isEmpty()) artistBuf.append(' ').append(al);
                            }
                        }
                    }
                }

                String candTitle = LyricsTrackSanitizer.foldForMatching(titleBuf.toString());
                String candArtist = LyricsTrackSanitizer.foldForMatching(artistBuf.toString());
                int matchScore = scoreMetadataMatch(normTargetTitle, normTargetArtist, candTitle, candArtist);
                if (matchScore >= 0) {
                    int totalScore = matchScore + durBonus;
                    if (totalScore > bestScore) {
                        bestScore = totalScore;
                        bestSongId = songId;
                        if (songDurMs > 0L) bestSongDurationMs = songDurMs;
                    }
                }
            }
        } catch (Throwable ignored) {
            return null;
        }

        if (bestSongId <= 0L) {
            return null;
        }

        String lyricUrl = "https://music.163.com/api/song/lyric?os=pc&id=" + bestSongId
                + "&lv=-1&kv=-1&tv=-1&yv=-1";
        HttpResult lyricRes = httpGet(lyricUrl, headers, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
        if (lyricRes.isNetworkError() || lyricRes.statusCode != 200 || !lyricRes.isJsonContent()) {
            return null;
        }

        try {
            JSONObject root = new JSONObject(lyricRes.body);
            if (root.optBoolean("nolyric", false)) {
                return new SyncedLyrics(
                        track.trackKey, cand.strictTitle, cand.strictArtist, track.rawAlbum,
                        bestSongDurationMs, SyncedLyrics.SyncLevel.LINE,
                        SyncedLyrics.SourceProvider.NETEASE, true, null);
            }

            JSONObject yrcObj = root.optJSONObject("yrc");
            String yrcStr = (yrcObj != null) ? yrcObj.optString("lyric", "") : "";
            if (!yrcStr.trim().isEmpty()) {
                SyncedLyrics yrcParsed = LyricsFormatParser.parseNetEaseYrc(
                        yrcStr, track.trackKey, cand.strictTitle, cand.strictArtist,
                        track.rawAlbum, bestSongDurationMs);
                if (yrcParsed != null && !yrcParsed.lines.isEmpty()) {
                    return yrcParsed;
                }
            }

            JSONObject lrcObj = root.optJSONObject("lrc");
            String lrcStr = (lrcObj != null) ? lrcObj.optString("lyric", "") : "";
            if (!lrcStr.trim().isEmpty()) {
                SyncedLyrics lrcParsed = LyricsFormatParser.parseLrc(
                        lrcStr, bestSongDurationMs, track.trackKey, cand.strictTitle,
                        cand.strictArtist, track.rawAlbum, SyncedLyrics.SourceProvider.NETEASE);
                if (lrcParsed != null && !lrcParsed.lines.isEmpty()) {
                    return lrcParsed;
                }
            }
        } catch (Throwable ignored) {}

        return null;
    }

    // =========================================================================
    // Provider: lyrics.ovh (Stage C Plain-Text Safety Net)
    // =========================================================================

    private SyncedLyrics fetchFromLyricsOvh(
            LyricsTrackSanitizer.SanitizedTrack track,
            LyricsTrackSanitizer.QueryCandidate cand,
            long durationMs) {
        if (cand.cleanArtist.isEmpty() || cand.cleanTitle.isEmpty()) {
            return null;
        }
        String url = "https://api.lyrics.ovh/v1/"
                + urlEncodePath(cand.cleanArtist) + "/"
                + urlEncodePath(cand.cleanTitle);
        HttpResult res = httpGet(url, null, LYRICS_OVH_CONNECT_TIMEOUT_MS, LYRICS_OVH_READ_TIMEOUT_MS);
        if (res.isNetworkError() || res.statusCode != 200 || !res.isJsonContent()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(res.body);
            String plain = obj.optString("lyrics", "");
            if (plain.trim().isEmpty()) return null;
            return LyricsFormatParser.parsePlainText(
                    plain, durationMs, track.trackKey, cand.strictTitle, cand.strictArtist,
                    track.rawAlbum, SyncedLyrics.SourceProvider.LYRICS_OVH);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // =========================================================================
    // Scoring, Selection & HTTP Helpers
    // =========================================================================

    static int scoreDurationBonus(long targetDurationMs, long candDurationMs, boolean isLikelyMusicVideo) {
        if (targetDurationMs <= 0L || candDurationMs <= 0L) {
            return 0;
        }
        double diffSec = Math.abs(candDurationMs - targetDurationMs) / 1000.0;
        double hardLimit = isLikelyMusicVideo ? 120.0 : 90.0;
        if (diffSec > hardLimit) {
            return Integer.MIN_VALUE;
        }
        if (diffSec <= 5.0) {
            return 50;
        }
        if (diffSec <= 25.0) {
            return 25;
        }
        double mildLimit = isLikelyMusicVideo ? 90.0 : 60.0;
        if (diffSec <= mildLimit) {
            return 5;
        }
        return 0;
    }

    static SyncedLyrics pickBestStageA(
            SyncedLyrics stage0Res,
            SyncedLyrics binimumRes,
            SyncedLyrics betterLyricsRes,
            SyncedLyrics lrclibRes) {
        return pickBestStageA(stage0Res, binimumRes, betterLyricsRes, lrclibRes, null);
    }

    static SyncedLyrics pickBestStageA(
            SyncedLyrics stage0Res,
            SyncedLyrics binimumRes,
            SyncedLyrics betterLyricsRes,
            SyncedLyrics lrclibRes,
            SyncedLyrics kugouKrcRes) {
        // Priority for WORD: direct ISRC lrc.red > Binimum lrc.red > BetterLyrics > LRCLIB YAML > KuGou KRC (true WORD)
        if (isTrueWordSynced(stage0Res)) return stage0Res;
        if (isTrueWordSynced(binimumRes)) return binimumRes;
        if (isTrueWordSynced(betterLyricsRes)) return betterLyricsRes;
        if (isTrueWordSynced(lrclibRes)) return lrclibRes;
        if (isTrueWordSynced(kugouKrcRes)) return kugouKrcRes;
        // Priority for LINE: LRCLIB > Binimum > Stage0 > BetterLyrics (never downgrade to KuGou LRC)
        if (isLineSynced(lrclibRes)) return lrclibRes;
        if (isLineSynced(binimumRes)) return binimumRes;
        if (isLineSynced(stage0Res)) return stage0Res;
        if (isLineSynced(betterLyricsRes)) return betterLyricsRes;
        // Instrumental only when no lyrics exist
        if (lrclibRes != null && lrclibRes.isInstrumental) return lrclibRes;
        return null;
    }

    static SyncedLyrics selectWordUpgrade(SyncedLyrics currentBest, SyncedLyrics candidate) {
        if (isTrueWordSynced(currentBest)) {
            return currentBest;
        }
        if (isTrueWordSynced(candidate)) {
            return candidate;
        }
        return currentBest;
    }

    private static SyncedLyrics pickBestLineOnly(
            SyncedLyrics lrclibRes,
            SyncedLyrics binimumRes,
            SyncedLyrics stage0Res,
            SyncedLyrics betterLyricsRes) {
        if (isLineSynced(lrclibRes)) return lrclibRes;
        if (isLineSynced(binimumRes)) return binimumRes;
        if (isLineSynced(stage0Res)) return stage0Res;
        if (isLineSynced(betterLyricsRes)) return betterLyricsRes;
        return null;
    }

    private static boolean isDifferentCanonical(
            LyricsTrackSanitizer.QueryCandidate orig,
            TrackIdentityResolver.CanonicalTrack canonical) {
        if (canonical == null || canonical.title.isEmpty()) return false;
        String origTitle = LyricsTrackSanitizer.foldForMatching(orig.cleanTitle);
        String canonTitle = LyricsTrackSanitizer.foldForMatching(canonical.title);
        String origArtist = LyricsTrackSanitizer.foldForMatching(orig.cleanArtist);
        String canonArtist = LyricsTrackSanitizer.foldForMatching(canonical.artist);
        return !origTitle.equals(canonTitle) || !origArtist.equals(canonArtist);
    }

    private static HttpResult httpGet(
            String urlStr,
            Map<String, String> extraHeaders,
            int connectTimeoutMs,
            int readTimeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json, text/plain, application/xml, */*");
            conn.setRequestProperty("Accept-Charset", StandardCharsets.UTF_8.name());
            if (extraHeaders != null) {
                for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                    conn.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
            return readHttpResponse(conn);
        } catch (SSLException e) {
            return new HttpResult(0, "", "", null, "ssl");
        } catch (SocketTimeoutException e) {
            return new HttpResult(0, "", "", null, "timeout");
        } catch (Throwable ignored) {
            return new HttpResult(0, "", "", null, "io");
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {}
            }
        }
    }

    private static HttpResult httpPostForm(
            String urlStr,
            String formBody,
            Map<String, String> extraHeaders,
            int connectTimeoutMs,
            int readTimeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            conn.setRequestProperty("Accept", "application/json, */*");
            conn.setRequestProperty("Accept-Charset", StandardCharsets.UTF_8.name());
            if (extraHeaders != null) {
                for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                    conn.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
            byte[] payload = formBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
                os.flush();
            }
            return readHttpResponse(conn);
        } catch (SSLException e) {
            return new HttpResult(0, "", "", null, "ssl");
        } catch (SocketTimeoutException e) {
            return new HttpResult(0, "", "", null, "timeout");
        } catch (Throwable ignored) {
            return new HttpResult(0, "", "", null, "io");
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {}
            }
        }
    }

    private static HttpResult readHttpResponse(HttpURLConnection conn) throws Exception {
        int status = conn.getResponseCode();
        String contentType = conn.getContentType();
        String retryAfter = conn.getHeaderField("Retry-After");
        InputStream stream = (status >= 200 && status < 400)
                ? conn.getInputStream()
                : conn.getErrorStream();
        String body = readStreamUtf8(stream);
        return new HttpResult(status, contentType, body, retryAfter, null);
    }

    private static String readStreamUtf8(InputStream is) {
        if (is == null) return "";
        try (InputStream in = is; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            final int maxBytes = 2 * 1024 * 1024;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) break;
                bos.write(buf, 0, n);
            }
            String text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            return (!text.isEmpty() && text.charAt(0) == '\uFEFF') ? text.substring(1) : text;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readUtf8File(File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            return readStreamUtf8(fis);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static int scoreMetadataMatch(
            String targetTitle, String targetArtist, String candTitle, String candArtist) {
        if (targetTitle == null || candTitle == null) {
            return -1;
        }
        String coreTargetTitle = stripFeaturedFromFoldedTitle(targetTitle);
        String coreCandTitle = stripFeaturedFromFoldedTitle(candTitle);
        if (coreTargetTitle.isEmpty() || coreCandTitle.isEmpty()) {
            return -1;
        }

        int score = 0;
        if (coreCandTitle.equals(coreTargetTitle)) {
            score += 60;
        } else if ((coreCandTitle.contains(coreTargetTitle) || coreTargetTitle.contains(coreCandTitle))
                && hasMeaningfulTitleOverlap(coreTargetTitle, coreCandTitle, targetArtist)) {
            score += 35;
        } else {
            int overlap = tokenOverlapScore(coreTargetTitle, coreCandTitle);
            if (overlap < 20 || !hasMeaningfulTitleOverlap(coreTargetTitle, coreCandTitle, targetArtist)) {
                return -1;
            }
            score += overlap;
        }

        if (targetArtist != null && !targetArtist.isEmpty() && candArtist != null && !candArtist.isEmpty()) {
            if (candArtist.equals(targetArtist)) {
                score += 40;
            } else if (candArtist.contains(targetArtist) || targetArtist.contains(candArtist)) {
                score += 25;
            } else {
                int artistOverlap = tokenOverlapScore(targetArtist, candArtist);
                if (artistOverlap == 0) {
                    return -1;
                }
                score += artistOverlap;
            }
        }
        return score;
    }

    private static String stripFeaturedFromFoldedTitle(String foldedTitle) {
        if (foldedTitle == null || foldedTitle.isEmpty()) return "";
        String stripped = FOLDED_FEAT_TAIL_PATTERN.matcher(foldedTitle).replaceAll("").trim();
        return stripped.isEmpty() ? foldedTitle.trim() : stripped;
    }

    /**
     * Ensures title matching is not satisfied purely by artist-name tokens or trivial 1-2 char noise.
     */
    private static boolean hasMeaningfulTitleOverlap(
            String coreTargetTitle, String coreCandTitle, String targetArtist) {
        String[] ta = coreTargetTitle.split("\\s+");
        String[] tb = coreCandTitle.split("\\s+");
        String artistFolded = targetArtist != null ? targetArtist.trim() : "";

        int meaningfulMatches = 0;
        int nonArtistMatches = 0;
        for (int i = 0; i < ta.length; i++) {
            String tok = ta[i];
            if (tok.isEmpty()) continue;
            for (int j = 0; j < tb.length; j++) {
                if (tok.equals(tb[j])) {
                    meaningfulMatches++;
                    if (artistFolded.isEmpty() || !containsWholeToken(artistFolded, tok)) {
                        nonArtistMatches++;
                    }
                    break;
                }
            }
        }
        if (meaningfulMatches == 0) {
            return false;
        }
        // If targetArtist is known and title differs from artist, require at least one non-artist title token match
        if (!artistFolded.isEmpty() && !coreTargetTitle.equals(artistFolded) && nonArtistMatches == 0) {
            return false;
        }
        return true;
    }

    private static boolean containsWholeToken(String haystack, String needle) {
        String[] parts = haystack.split("\\s+");
        for (int i = 0; i < parts.length; i++) {
            if (needle.equals(parts[i])) {
                return true;
            }
        }
        return false;
    }

    private static int tokenOverlapScore(String a, String b) {
        String[] ta = a.split("\\s+");
        String[] tb = b.split("\\s+");
        if (ta.length == 0 || tb.length == 0) return 0;
        int matched = 0;
        for (int i = 0; i < ta.length; i++) {
            if (ta[i].isEmpty()) continue;
            for (int j = 0; j < tb.length; j++) {
                if (ta[i].equals(tb[j])) {
                    matched++;
                    break;
                }
            }
        }
        return Math.round((matched * 30f) / Math.max(ta.length, tb.length));
    }

    private static long parseFlexibleDurationMs(double raw) {
        if (raw <= 0.0 || Double.isNaN(raw) || Double.isInfinite(raw)) {
            return 0L;
        }
        // Values > 3600 are already in milliseconds; values <= 3600 are seconds
        return raw > 3600.0 ? Math.round(raw) : Math.round(raw * 1000.0);
    }

    private static String firstNonEmpty(String... values) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null && !values[i].trim().isEmpty()) {
                return values[i].trim();
            }
        }
        return "";
    }

    private static boolean isWordSynced(SyncedLyrics l) {
        return l != null && !l.isInstrumental && l.syncLevel == SyncedLyrics.SyncLevel.WORD && !l.lines.isEmpty();
    }

    static boolean isTrueWordSynced(SyncedLyrics l) {
        if (!isWordSynced(l)) {
            return false;
        }
        for (int i = 0; i < l.lines.size(); i++) {
            List<SyncedLyrics.WordSpan> words = l.lines.get(i).words;
            for (int j = 0; j < words.size(); j++) {
                if (!words.get(j).isEstimated) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLineSynced(SyncedLyrics l) {
        return l != null && !l.isInstrumental && l.syncLevel == SyncedLyrics.SyncLevel.LINE && !l.lines.isEmpty();
    }

    private static boolean hasUsableSyncedLyrics(SyncedLyrics l) {
        return isWordSynced(l) || isLineSynced(l);
    }

    private static long parseRetryAfterMs(String header) {
        if (header == null || header.trim().isEmpty()) return 0L;
        try {
            long secs = Long.parseLong(header.trim());
            return Math.max(0L, secs * 1000L);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static String urlEncode(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (Throwable ignored) {
            return s;
        }
    }

    private static String urlEncodePath(String s) {
        return urlEncode(s).replace("+", "%20");
    }

    private static void logResolved(SyncedLyrics lyrics, boolean isFinal, long latencyMs) {
        String msg = "Lyrics resolved: title=\"" + lyrics.title + "\""
                + " sync=" + lyrics.syncLevel.name()
                + " source=" + lyrics.source.name()
                + " isrc=" + (lyrics.isrc.isEmpty() ? "-" : lyrics.isrc)
                + " attribution=" + (lyrics.attribution.isEmpty() ? "-" : lyrics.attribution)
                + " lines=" + lyrics.lines.size()
                + " rtl=" + lyrics.hasRtlLines()
                + " cjk=" + lyrics.hasCjkLines()
                + " final=" + isFinal
                + " latency=" + latencyMs + "ms";
        logSafeD(msg);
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

    private static long monotonicNowMs() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            return System.currentTimeMillis();
        }
    }
}
