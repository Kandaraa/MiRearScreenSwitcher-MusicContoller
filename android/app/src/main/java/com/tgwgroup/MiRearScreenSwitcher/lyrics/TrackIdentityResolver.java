package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stage 0 keyless canonical track identity & cross-script resolver (Deezer primary, iTunes fallback).
 * Resolves clean studio title/artist/album, exact studio duration, and ISRC (for direct lrc.red TTML).
 */
public final class TrackIdentityResolver {
    private static final String USER_AGENT =
            "MiRearScreenSwitcher/2.1 (https://github.com/Kandaraa/MiRearScreenSwitcher-MusicContoller)";
    private static final int CONNECT_TIMEOUT_MS = 1800;
    private static final int READ_TIMEOUT_MS = 2200;
    private static final int MEMORY_LRU_MAX = 100;

    public static final class CanonicalTrack {
        public final String title;
        public final String artist;
        public final String album;
        public final long studioDurationMs;
        public final String isrc;
        public final String source; // "DEEZER" or "ITUNES"

        public CanonicalTrack(
                String title,
                String artist,
                String album,
                long studioDurationMs,
                String isrc,
                String source) {
            this.title = title != null ? title : "";
            this.artist = artist != null ? artist : "";
            this.album = album != null ? album : "";
            this.studioDurationMs = Math.max(0L, studioDurationMs);
            this.isrc = isrc != null ? isrc.trim() : "";
            this.source = source != null ? source : "";
        }
    }

    private static final CanonicalTrack NEGATIVE_SENTINEL =
            new CanonicalTrack("", "", "", 0L, "", "NONE");

    private final Object cacheLock = new Object();
    private final LinkedHashMap<String, CanonicalTrack> cache =
            new LinkedHashMap<String, CanonicalTrack>(MEMORY_LRU_MAX + 2, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CanonicalTrack> eldest) {
                    return size() > MEMORY_LRU_MAX;
                }
            };

    public CanonicalTrack resolve(
            LyricsTrackSanitizer.QueryCandidate candidate, long playerDurationMs) {
        if (candidate == null || candidate.cleanTitle.isEmpty()) {
            return null;
        }
        String cacheKey = LyricsTrackSanitizer.buildTrackKey(candidate.cleanArtist, candidate.cleanTitle);
        synchronized (cacheLock) {
            CanonicalTrack cached = cache.get(cacheKey);
            if (cached != null) {
                return cached == NEGATIVE_SENTINEL ? null : cached;
            }
        }

        CanonicalTrack resolved = resolveViaDeezer(candidate, playerDurationMs);
        if (resolved == null) {
            resolved = resolveViaItunes(candidate, playerDurationMs);
        }

        synchronized (cacheLock) {
            cache.put(cacheKey, resolved != null ? resolved : NEGATIVE_SENTINEL);
        }
        return resolved;
    }

    private CanonicalTrack resolveViaDeezer(
            LyricsTrackSanitizer.QueryCandidate candidate, long playerDurationMs) {
        String query = (candidate.cleanArtist.isEmpty()
                ? candidate.cleanTitle
                : (candidate.cleanArtist + " " + candidate.cleanTitle)).trim();
        if (query.isEmpty()) return null;

        String searchUrl = "https://api.deezer.com/search/track?q=" + urlEncode(query) + "&limit=3";
        String body = httpGetJson(searchUrl);
        if (body == null) return null;

        try {
            JSONObject root = new JSONObject(body);
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() == 0) return null;

            String normTargetTitle = LyricsTrackSanitizer.foldForMatching(candidate.cleanTitle);
            String normTargetArtist = LyricsTrackSanitizer.extractPrimaryArtistNormalized(candidate.cleanArtist);
            boolean targetIsNonLatin = SyncedLyrics.containsRtlScript(candidate.cleanTitle)
                    || SyncedLyrics.containsCjkScript(candidate.cleanTitle);

            long bestId = -1L;
            JSONObject bestItem = null;
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null) continue;
                long id = item.optLong("id", -1L);
                if (id <= 0L) continue;

                String title = item.optString("title_short", "");
                if (title.isEmpty()) title = item.optString("title", "");
                JSONObject artistObj = item.optJSONObject("artist");
                String artistName = artistObj != null ? artistObj.optString("name", "") : "";
                long durMs = Math.max(0L, item.optLong("duration", 0L) * 1000L);

                int score = scoreIdentityCandidate(
                        normTargetTitle, normTargetArtist,
                        LyricsTrackSanitizer.foldForMatching(title),
                        LyricsTrackSanitizer.foldForMatching(artistName),
                        playerDurationMs, durMs, targetIsNonLatin, i == 0);
                if (score > bestScore) {
                    bestScore = score;
                    bestId = id;
                    bestItem = item;
                }
            }

            if (bestId <= 0L || bestItem == null || bestScore < 20) {
                return null;
            }

            // Step 2: Fetch full Deezer track record for exact ISRC + album + duration
            String detailBody = httpGetJson("https://api.deezer.com/track/" + bestId);
            if (detailBody != null) {
                try {
                    JSONObject detail = new JSONObject(detailBody);
                    String title = detail.optString("title_short", "");
                    if (title.isEmpty()) title = detail.optString("title", "");
                    JSONObject artistObj = detail.optJSONObject("artist");
                    String artistName = artistObj != null ? artistObj.optString("name", "") : "";
                    JSONObject albumObj = detail.optJSONObject("album");
                    String albumName = albumObj != null ? albumObj.optString("title", "") : "";
                    long durMs = Math.max(0L, detail.optLong("duration", 0L) * 1000L);
                    String isrc = detail.optString("isrc", "");
                    if (!title.isEmpty()) {
                        return new CanonicalTrack(title, artistName, albumName, durMs, isrc, "DEEZER");
                    }
                } catch (Throwable ignored) {}
            }

            // Fallback to search item fields if detail call timed out
            String title = bestItem.optString("title_short", "");
            if (title.isEmpty()) title = bestItem.optString("title", "");
            JSONObject artistObj = bestItem.optJSONObject("artist");
            String artistName = artistObj != null ? artistObj.optString("name", "") : "";
            JSONObject albumObj = bestItem.optJSONObject("album");
            String albumName = albumObj != null ? albumObj.optString("title", "") : "";
            long durMs = Math.max(0L, bestItem.optLong("duration", 0L) * 1000L);
            return new CanonicalTrack(title, artistName, albumName, durMs, "", "DEEZER");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private CanonicalTrack resolveViaItunes(
            LyricsTrackSanitizer.QueryCandidate candidate, long playerDurationMs) {
        String query = (candidate.cleanArtist.isEmpty()
                ? candidate.cleanTitle
                : (candidate.cleanArtist + " " + candidate.cleanTitle)).trim();
        if (query.isEmpty()) return null;

        String url = "https://itunes.apple.com/search?term=" + urlEncode(query) + "&entity=song&limit=3";
        String body = httpGetJson(url);
        if (body == null) return null;

        try {
            JSONObject root = new JSONObject(body);
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) return null;

            String normTargetTitle = LyricsTrackSanitizer.foldForMatching(candidate.cleanTitle);
            String normTargetArtist = LyricsTrackSanitizer.extractPrimaryArtistNormalized(candidate.cleanArtist);
            boolean targetIsNonLatin = SyncedLyrics.containsRtlScript(candidate.cleanTitle)
                    || SyncedLyrics.containsCjkScript(candidate.cleanTitle);

            JSONObject bestItem = null;
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String title = item.optString("trackName", "");
                String artistName = item.optString("artistName", "");
                long durMs = Math.max(0L, item.optLong("trackTimeMillis", 0L));
                if (title.isEmpty()) continue;

                int score = scoreIdentityCandidate(
                        normTargetTitle, normTargetArtist,
                        LyricsTrackSanitizer.foldForMatching(title),
                        LyricsTrackSanitizer.foldForMatching(artistName),
                        playerDurationMs, durMs, targetIsNonLatin, i == 0);
                if (score > bestScore) {
                    bestScore = score;
                    bestItem = item;
                }
            }

            if (bestItem == null || bestScore < 20) {
                return null;
            }
            return new CanonicalTrack(
                    bestItem.optString("trackName", ""),
                    bestItem.optString("artistName", ""),
                    bestItem.optString("collectionName", ""),
                    Math.max(0L, bestItem.optLong("trackTimeMillis", 0L)),
                    "",
                    "ITUNES");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int scoreIdentityCandidate(
            String normTargetTitle,
            String normTargetArtist,
            String normCandTitle,
            String normCandArtist,
            long playerDurMs,
            long candDurMs,
            boolean targetIsNonLatin,
            boolean isTopRank) {
        if (normCandTitle.isEmpty()) return -100;

        int titleScore = 0;
        if (normCandTitle.equals(normTargetTitle)) {
            titleScore = 60;
        } else if (normCandTitle.contains(normTargetTitle) || normTargetTitle.contains(normCandTitle)) {
            titleScore = 40;
        } else {
            titleScore = tokenOverlap(normTargetTitle, normCandTitle, 30);
        }

        int artistScore = 0;
        if (!normTargetArtist.isEmpty() && !normCandArtist.isEmpty()) {
            if (normCandArtist.equals(normTargetArtist)) {
                artistScore = 40;
            } else if (normCandArtist.contains(normTargetArtist) || normTargetArtist.contains(normCandArtist)) {
                artistScore = 25;
            } else {
                artistScore = tokenOverlap(normTargetArtist, normCandArtist, 20);
            }
        }

        int durScore = 0;
        if (playerDurMs > 0L && candDurMs > 0L) {
            double diffSec = Math.abs(playerDurMs - candDurMs) / 1000.0;
            if (diffSec > 120.0) return -100;
            if (diffSec <= 8.0) durScore = 25;
            else if (diffSec <= 40.0) durScore = 15;
            else durScore = 5;
        }

        // Cross-script tolerance: e.g., Arabic query -> English Deezer/iTunes transliteration
        boolean candIsLatinOnly = !SyncedLyrics.containsRtlScript(normCandTitle)
                && !SyncedLyrics.containsCjkScript(normCandTitle);
        boolean crossScript = (targetIsNonLatin && candIsLatinOnly) || (!targetIsNonLatin && !candIsLatinOnly);
        if (crossScript && isTopRank) {
            if (artistScore >= 20 || (durScore >= 15)) {
                return 30 + artistScore + durScore;
            }
        }

        if (titleScore < 15) {
            return -100;
        }
        return titleScore + artistScore + durScore + (isTopRank ? 5 : 0);
    }

    private static int tokenOverlap(String a, String b, int maxPoints) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        String[] ta = a.split("\\s+");
        String[] tb = b.split("\\s+");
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
        return Math.round((matched * (float) maxPoints) / Math.max(ta.length, tb.length));
    }

    private static String httpGetJson(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Charset", StandardCharsets.UTF_8.name());

            if (conn.getResponseCode() != 200) {
                return null;
            }
            try (InputStream is = conn.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > 512 * 1024) break;
                    bos.write(buf, 0, n);
                }
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {}
            }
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
}
