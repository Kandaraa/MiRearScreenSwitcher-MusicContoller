package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-candidate international metadata sanitizer with Arabic orthography folding,
 * global Latin diacritic folding, mixed-script left/right splitting, same-script
 * `Artist / Title` handling, channel-name detection, and canonical `trackKey` generation.
 */
public final class LyricsTrackSanitizer {
    private static final int MAX_CANDIDATES = 4;

    public static final class QueryCandidate {
        public final String strictArtist;
        public final String strictTitle;
        public final String cleanArtist;
        public final String cleanTitle;
        public final boolean isSwapped;

        public QueryCandidate(
                String strictArtist,
                String strictTitle,
                String cleanArtist,
                String cleanTitle) {
            this(strictArtist, strictTitle, cleanArtist, cleanTitle, false);
        }

        public QueryCandidate(
                String strictArtist,
                String strictTitle,
                String cleanArtist,
                String cleanTitle,
                boolean isSwapped) {
            this.strictArtist = strictArtist != null ? strictArtist : "";
            this.strictTitle = strictTitle != null ? strictTitle : "";
            this.cleanArtist = cleanArtist != null ? cleanArtist : "";
            this.cleanTitle = cleanTitle != null ? cleanTitle : "";
            this.isSwapped = isSwapped;
        }
    }

    public static final class SanitizedTrack {
        public final String rawTitle;
        public final String rawArtist;
        public final String rawAlbum;
        public final String strictTitle;
        public final String strictArtist;
        public final String cleanTitle;
        public final String cleanArtist;
        public final String trackKey;
        public final boolean isLikelyMusicVideo;
        public final List<QueryCandidate> candidates;

        SanitizedTrack(
                String rawTitle,
                String rawArtist,
                String rawAlbum,
                String strictTitle,
                String strictArtist,
                String cleanTitle,
                String cleanArtist,
                String trackKey,
                boolean isLikelyMusicVideo,
                List<QueryCandidate> candidates) {
            this.rawTitle = rawTitle;
            this.rawArtist = rawArtist;
            this.rawAlbum = rawAlbum;
            this.strictTitle = strictTitle;
            this.strictArtist = strictArtist;
            this.cleanTitle = cleanTitle;
            this.cleanArtist = cleanArtist;
            this.trackKey = trackKey;
            this.isLikelyMusicVideo = isLikelyMusicVideo;
            this.candidates = Collections.unmodifiableList(new ArrayList<>(candidates));
        }
    }

    private static final class SegmentCandidates {
        final List<QueryCandidate> primaries;
        final List<QueryCandidate> fallbacks;

        SegmentCandidates(List<QueryCandidate> primaries, List<QueryCandidate> fallbacks) {
            this.primaries = primaries != null ? primaries : Collections.emptyList();
            this.fallbacks = fallbacks != null ? fallbacks : Collections.emptyList();
        }
    }

    // Music video indicator detection (evaluated on raw title before stripping)
    private static final Pattern MUSIC_VIDEO_SIGNAL_PATTERN = Pattern.compile(
            "(?i)(?:\\bclip\\b|\\bvid[eé]o\\b|\\bofficiel(?:le)?\\b|\\bofficial\\b|\\b4k\\b|\\b8k\\b|\\bmv\\b|كليب)");

    // "Lyrics" / "Paroles" / "كلمات" indicator on one side of "Title Lyrics - Artist"
    private static final Pattern LYRICS_KEYWORD_PATTERN = Pattern.compile(
            "(?i)(?:\\blyric(?:s)?(?:\\s+video)?\\b|\\bparoles\\b|كلمات)");

    // Placeholder / missing artist or album metadata values
    private static final Pattern PLACEHOLDER_ARTIST_PATTERN = Pattern.compile(
            "(?i)^(?:unknown(?:\\s+artist)?|<unknown>|various(?:\\s+artists?)?|v\\.?a\\.?|n/?a|none|null|untitled|no\\s+artist|-)$");

    // Channel/uploader/label suffix or pattern detection (handles trailing digits like MaxMusic1, MusicTV2, Records2024)
    private static final Pattern TOPIC_SUFFIX_PATTERN =
            Pattern.compile("\\s+-\\s+Topic$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHANNEL_OR_LABEL_PATTERN = Pattern.compile(
            "(?i)(?:^$|\\s-\\s*topic$|vevo\\d*$|\\bmaxmusic\\d*\\b|\\bmusic(?:tv)?\\d*\\b|"
                    + "\\brecords?\\d*\\b|\\bofficial\\d*\\b|\\bofficiel(?:le)?\\d*\\b|"
                    + "\\btv\\d*\\b|\\bchannel\\d*\\b|\\blyrics?\\d*\\b|\\blyrically\\w*|"
                    + "do\\s+it\\s+yourself|universal\\s+music|\\buniversal\\b|\\bsony\\b|\\bwarner\\b|"
                    + "\\bproduction(?:s)?\\b|\\bmedia\\d*\\b|\\bnetwork\\d*\\b)");

    // Strong song-title-only markers used to detect reversed metadata (e.g. title="50 Cent", artist="In Da Club ft. ... (Keefer Remix)")
    private static final Pattern TITLE_ONLY_REMIX_OR_EDIT_SIGNAL = Pattern.compile(
            "(?i)(?:\\bremix\\b|\\bbootleg\\b|\\bmashup\\b|\\brework\\b|\\bradio\\s+edit\\b|"
                    + "\\bclub\\s+mix\\b|\\bextended\\s+mix\\b|\\bnightcore\\b|\\bslowed\\b|\\bsped\\s+up\\b|"
                    + "\\blyric(?:s)?\\b|\\bparoles\\b|\\bofficial\\s+(?:video|audio|mv)\\b)");

    // Delimiters inside a segment
    private static final Pattern DASH_SPLIT_PATTERN =
            Pattern.compile("^(.{1,90}?)\\s+[\\-–—]\\s+(.+)$");
    private static final Pattern SLASH_SPLIT_PATTERN =
            Pattern.compile("^(.{1,90}?)\\s+/\\s+(.+)$");

    // Trailing subtitle suffixes that should NOT trigger Artist - Title splitting
    private static final Pattern SUBTITLE_SUFFIX_PATTERN = Pattern.compile(
            "(?i)^(?:(?:\\d{4}\\s*)?remaster(?:ed)?(?:\\s+\\d{4})?|live(?:\\s+.*)?|acoustic(?:\\s+.*)?|"
                    + "radio\\s+edit|remix(?:\\s+.*)?|instrumental|karaoke|demo|bonus\\s+track|"
                    + "extended(?:\\s+.*)?|slowed(?:\\s+.*)?|sped\\s+up|version(?:\\s+.*)?|"
                    + "from\\s+.*|feat\\.?\\s+.*|ft\\.?\\s+.*|\\d{4})$");

    // Bracketed or parenthetical international noise (EN / FR / AR / years / fluff)
    private static final Pattern BRACKETED_NOISE_PATTERN = Pattern.compile(
            "(?i)\\s*[\\(\\[【（]\\s*(?:"
                    + "(?:official|exclusive)\\s*(?:4k\\s*|8k\\s*|hd\\s*)?(?:music\\s*)?(?:video|audio|lyric(?:s)?\\s*video|visualizer|mv|hd|4k|8k)"
                    + "|exclusive(?:\\s*(?:music\\s*)?(?:video|audio|mv))?"
                    + "|music\\s*video|lyric(?:s)?(?:\\s*video)?|visualizer|audio(?:\\s*only)?|full\\s*(?:song|audio|video)"
                    + "|hd|4k|8k|uhd|hq|mv|explicit|clean"
                    + "|(?:\\d{4}\\s*)?remaster(?:ed)?(?:\\s*(?:\\d{4}|version|edition))?"
                    + "|prod\\.?\\s*(?:by)?\\s+[^\\)\\]】）]+"
                    + "|clip(?:\\s*(?:vid[eé]o\\s*)?officiel(?:le)?)?"
                    + "|audio\\s*officiel(?:\\s*\\+?\\s*paroles)?"
                    + "|paroles(?:\\s*\\+?\\s*audio(?:\\s*officiel)?)?"
                    + "|version\\s*officielle|vid[eé]o\\s*officielle|officiel(?:le)?"
                    + "|الكليب\\s*الرسمي|فيديو\\s*كليب(?:\\s*رسمي)?|الفيديو\\s*الرسمي"
                    + "|(?:أ|ا)وديو\\s*رسمي|كلمات|حصريا|حصرياً|بدون\\s*موسيقى"
                    + "|\\d{4}"
                    + "|[a-zÀ-ÿ\\s]{2,24}\\s+\\d{4}"
                    + "|salsa\\s+music|a\\s+summer\\s+song|summer\\s+song"
                    + ")\\s*[\\)\\]】）]");

    // Standalone / trailing noise phrases outside brackets
    private static final Pattern STANDALONE_NOISE_PATTERN = Pattern.compile(
            "(?i)(?:^|\\s+)(?:"
                    + "(?:official|exclusive)\\s*(?:4k\\s*|8k\\s*|hd\\s*)?(?:music\\s*)?(?:video|audio|lyric(?:s)?\\s*video|visualizer|mv)"
                    + "|music\\s*video|lyric(?:s)?\\s*video|full\\s*(?:song|audio|video)"
                    + "|clip\\s*(?:vid[eé]o\\s*)?officiel(?:le)?"
                    + "|audio\\s*officiel(?:\\s*\\+\\s*paroles)?"
                    + "|version\\s*officielle|vid[eé]o\\s*officielle"
                    + "|(?:\\d{4}\\s*)?remaster(?:ed)?(?:\\s+\\d{4})?"
                    + "|\\blyrics\\b|\\bparoles\\b|\\bvisualizer\\b|\\bofficiel(?:le)?\\b|\\bofficial\\b|\\bexclusive\\b|\\b4k\\b|\\b8k\\b|\\bhd\\b"
                    + "|الكليب\\s*الرسمي|فيديو\\s*كليب(?:\\s*رسمي)?|الفيديو\\s*الرسمي"
                    + "|(?:أ|ا)وديو\\s*رسمي|كلمات|حصريا|حصرياً|بدون\\s*موسيقى"
                    + ")(?=$|\\s+|[\\-–—])");

    private static final Pattern TRAILING_PROD_BY_PATTERN = Pattern.compile(
            "(?i)\\s+prod\\.?\\s*(?:by)?\\s+[^\\-–—|()\\[\\]]+$");
    private static final Pattern QUOTED_SEGMENT_PATTERN = Pattern.compile(
            "^(.*?)[\"“”«»]([^\"“”«»]{2,60})[\"“”«»](.*)$");

    private static final Pattern TRAILING_YEAR_PATTERN = Pattern.compile("\\s*[\\-–—]\\s*(?:19|20)\\d{2}\\s*$");
    private static final Pattern STANDALONE_YEAR_PATTERN = Pattern.compile("^(?:19|20)\\d{2}$");
    private static final Pattern EDGE_DASH_PATTERN = Pattern.compile("^[\\s\\-–—+|/]+|[\\s\\-–—+|/]+$");

    // Featured artist & remix/edit clauses stripped in cleanTitle / cleanArtist
    private static final Pattern PAREN_FEAT_PATTERN = Pattern.compile(
            "(?i)\\s*[\\(\\[【（]\\s*(?:feat\\.?|ft\\.?|featuring|with)\\s+[^\\)\\]】）]+[\\)\\]】）]");
    private static final Pattern TRAILING_FEAT_PATTERN = Pattern.compile(
            "(?i)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$");
    private static final Pattern BRACKETED_REMIX_OR_EDIT_PATTERN = Pattern.compile(
            "(?i)\\s*[\\(\\[【（][^\\)\\]】）]{0,48}\\b(?:remix|mix|edit|bootleg|mashup|rework|vip|flip|radio\\s+edit|club\\s+mix|extended\\s+mix|slowed|sped\\s+up|nightcore)\\b[^\\)\\]】）]{0,24}[\\)\\]】）]");
    private static final Pattern TRAILING_REMIX_OR_EDIT_PATTERN = Pattern.compile(
            "(?i)\\s+(?:[\\-–—]\\s*)?(?:[\\p{L}\\p{N}.'’]+\\s+){0,3}(?:remix|bootleg|mashup|rework|radio\\s+edit|club\\s+mix|extended\\s+mix|slowed|sped\\s+up|nightcore)\\s*$");
    private static final Pattern ARTIST_COLLAB_SPLIT_PATTERN = Pattern.compile(
            "(?i)\\s*(?:,|&|\\bx\\b|feat\\.?|ft\\.?|featuring)\\s*");

    // Preserve apostrophes and intra-word hyphens (e.g. "Emmenez-moi", "să-ți") while cleaning loose punctuation
    private static final Pattern EXTRA_PUNCT_CLEAN_PATTERN =
            Pattern.compile("(?:(?<![\\p{L}\\p{N}])-|-(?![\\p{L}\\p{N}])|[\\p{P}\\p{S}&&[^'’-]])+");
    private static final Pattern PAREN_OR_BRACKET_SUBTITLE_PATTERN =
            Pattern.compile("\\s*[\\(\\[【（][^\\)\\]】）]{2,60}[\\)\\]】）]");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern KEY_NON_WORD_PATTERN = Pattern.compile("[\\p{P}\\p{S}]+");
    private static final Pattern COMBINING_MARKS_PATTERN = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern ARABIC_DIACRITICS_TATWEEL_PATTERN = Pattern.compile("[\\u064B-\\u065F\\u0670\\u0640]");

    private LyricsTrackSanitizer() {}

    public static SanitizedTrack sanitize(String rawTitle, String rawArtist, String rawAlbum) {
        String safeTitle = rawTitle != null ? rawTitle.trim() : "";
        String safeArtist = rawArtist != null ? rawArtist.trim() : "";
        String safeAlbum = rawAlbum != null ? rawAlbum.trim() : "";

        if (isPlaceholderArtist(safeArtist)) {
            safeArtist = "";
        }
        if (isPlaceholderArtist(safeAlbum)) {
            safeAlbum = "";
        }

        boolean isLikelyMusicVideo = MUSIC_VIDEO_SIGNAL_PATTERN.matcher(safeTitle).find();
        boolean artistIsChannelOrEmpty = isGenericOrChannelArtist(safeArtist);

        String cleanedBaseArtist = normalizeSpaces(stripNoiseTags(stripTopicSuffix(safeArtist)));
        if (isPlaceholderArtist(cleanedBaseArtist)) {
            cleanedBaseArtist = "";
        }
        boolean baseArtistMixed = SyncedLyrics.containsRtlScript(cleanedBaseArtist)
                && containsLatinLetters(cleanedBaseArtist);
        String latinArtistPart = baseArtistMixed ? extractScriptPortion(cleanedBaseArtist, false) : "";
        String arabicArtistPart = baseArtistMixed ? extractScriptPortion(cleanedBaseArtist, true) : "";

        // 1. Split true bilingual / multi-part titles on `|` and bilingual/dashed `/`
        List<String> rawSegments = splitBilingualSegments(safeTitle);
        List<SegmentCandidates> parsedSegments = new ArrayList<>();

        for (int i = 0; i < rawSegments.size(); i++) {
            String rawSeg = rawSegments.get(i);
            SegmentCandidates sc = parseSingleSegment(
                    rawSeg, safeArtist, cleanedBaseArtist, latinArtistPart, arabicArtistPart, artistIsChannelOrEmpty);
            if (sc != null) {
                parsedSegments.add(sc);
            }
        }

        // 2. Collect ordered, deduplicated candidates (primaries from each segment first so
        //    both scripts get top slots, then fallbacks up to MAX_CANDIDATES = 4)
        LinkedHashMap<String, QueryCandidate> dedup = new LinkedHashMap<>();
        for (int i = 0; i < parsedSegments.size() && dedup.size() < MAX_CANDIDATES; i++) {
            List<QueryCandidate> prims = parsedSegments.get(i).primaries;
            for (int j = 0; j < prims.size() && dedup.size() < MAX_CANDIDATES; j++) {
                addCandidateIfValid(dedup, prims.get(j));
            }
        }
        for (int i = 0; i < parsedSegments.size() && dedup.size() < MAX_CANDIDATES; i++) {
            List<QueryCandidate> fbs = parsedSegments.get(i).fallbacks;
            for (int j = 0; j < fbs.size() && dedup.size() < MAX_CANDIDATES; j++) {
                addCandidateIfValid(dedup, fbs.get(j));
            }
        }

        if (dedup.isEmpty()) {
            String fallbackTitle = normalizeSpaces(safeTitle);
            String fallbackArtist = isPlaceholderArtist(safeArtist)
                    ? ""
                    : normalizeSpaces(stripTopicSuffix(safeArtist));
            addCandidateIfValid(dedup, buildCandidate(fallbackArtist, fallbackTitle));
        }

        List<QueryCandidate> candidates = new ArrayList<>(dedup.values());
        QueryCandidate primary = candidates.isEmpty()
                ? new QueryCandidate("", "", "", "")
                : candidates.get(0);

        String trackKey = buildTrackKey(primary.cleanArtist, primary.cleanTitle);
        return new SanitizedTrack(
                safeTitle,
                safeArtist,
                safeAlbum,
                primary.strictTitle,
                primary.strictArtist,
                primary.cleanTitle,
                primary.cleanArtist,
                trackKey,
                isLikelyMusicVideo,
                candidates);
    }

    private static SegmentCandidates parseSingleSegment(
            String rawSeg,
            String rawArtist,
            String cleanedBaseArtist,
            String latinArtistPart,
            String arabicArtistPart,
            boolean artistIsChannelOrEmpty) {
        if (rawSeg == null || rawSeg.trim().isEmpty()) {
            return null;
        }

        String fullyCleaned = stripAllNoiseFromTitle(rawSeg);
        if (fullyCleaned.isEmpty() || STANDALONE_YEAR_PATTERN.matcher(fullyCleaned).matches()) {
            return null;
        }

        boolean segHasArabic = SyncedLyrics.containsRtlScript(fullyCleaned);
        boolean segHasLatin = containsLatinLetters(fullyCleaned);
        String matchedScriptArtist = cleanedBaseArtist;
        if (segHasArabic && !segHasLatin && !arabicArtistPart.isEmpty()) {
            matchedScriptArtist = arabicArtistPart;
        } else if (segHasLatin && !segHasArabic && !latinArtistPart.isEmpty()) {
            matchedScriptArtist = latinArtistPart;
        }

        String preSplit = normalizeSpaces(TRAILING_YEAR_PATTERN.matcher(
                stripNoiseTags(rawSeg)).replaceAll(""));
        preSplit = EDGE_DASH_PATTERN.matcher(preSplit).replaceAll("").trim();

        // Try "Left - Right" first; if no dash, try same-script "Artist / Title"
        Matcher pairMatcher = DASH_SPLIT_PATTERN.matcher(preSplit);
        boolean matchedPair = pairMatcher.matches();
        if (!matchedPair) {
            pairMatcher = SLASH_SPLIT_PATTERN.matcher(preSplit);
            matchedPair = pairMatcher.matches();
        }

        if (matchedPair) {
            String rawLeft = pairMatcher.group(1).trim();
            String rawRight = pairMatcher.group(2).trim();

            boolean leftHadLyricsKeyword = LYRICS_KEYWORD_PATTERN.matcher(rawLeft).find();
            boolean rightHadLyricsKeyword = LYRICS_KEYWORD_PATTERN.matcher(rawRight).find();

            String left = stripAllNoiseFromTitle(rawLeft);
            String right = stripAllNoiseFromTitle(rawRight);

            if (left.isEmpty() && !right.isEmpty()) {
                return buildSingleSideSegment(artistIsChannelOrEmpty ? "" : matchedScriptArtist, right);
            }
            if (right.isEmpty() && !left.isEmpty()) {
                return buildSingleSideSegment(artistIsChannelOrEmpty ? "" : matchedScriptArtist, left);
            }

            if (!left.isEmpty() && !right.isEmpty() && !SUBTITLE_SUFFIX_PATTERN.matcher(right).matches()) {
                boolean leftMatchesArtist = artistsOverlap(left, matchedScriptArtist)
                        || artistsOverlap(left, cleanedBaseArtist)
                        || artistsOverlap(left, rawArtist);
                boolean rightMatchesArtist = artistsOverlap(right, matchedScriptArtist)
                        || artistsOverlap(right, cleanedBaseArtist)
                        || artistsOverlap(right, rawArtist);

                if (leftHadLyricsKeyword && !rightHadLyricsKeyword) {
                    return buildOrientedPairCandidates(right, left, true);
                }
                if (rightMatchesArtist && !leftMatchesArtist) {
                    return buildOrientedPairCandidates(right, left, true);
                }
                // Standard "Artist - Title" or "Artist / Title"
                return buildOrientedPairCandidates(left, right, !leftMatchesArtist);
            }
        }

        // Detect quoted artist/title forms when no dash/slash split matched (e.g. GHALTANA "Saad Lamjarred")
        Matcher quotedMatcher = QUOTED_SEGMENT_PATTERN.matcher(preSplit);
        if (quotedMatcher.matches()) {
            String quotedInner = stripAllNoiseFromTitle(quotedMatcher.group(2));
            String outside = stripAllNoiseFromTitle(
                    normalizeSpaces(quotedMatcher.group(1) + " " + quotedMatcher.group(3)));
            if (!quotedInner.isEmpty() && !outside.isEmpty()) {
                return buildOrientedPairCandidates(quotedInner, outside, true);
            }
        }

        return buildSingleSideSegment(matchedScriptArtist, fullyCleaned);
    }

    /**
     * Builds script-pure candidates from an (artistSide, titleSide) pair, splitting mixed
     * Arabic+Latin strings on either side (e.g. "Ragheb Alama راغب علامة" + "نسيني الدنيا"
     * -> primary ("راغب علامة", "نسيني الدنيا"), secondary ("Ragheb Alama", "نسيني الدنيا")).
     */
    private static SegmentCandidates buildOrientedPairCandidates(
            String artistSide, String titleSide, boolean includeSwappedFallback) {
        List<QueryCandidate> primaries = new ArrayList<>();
        List<QueryCandidate> fallbacks = new ArrayList<>();

        boolean artistMixed = SyncedLyrics.containsRtlScript(artistSide) && containsLatinLetters(artistSide);
        boolean titleMixed = SyncedLyrics.containsRtlScript(titleSide) && containsLatinLetters(titleSide);

        if (artistMixed && !titleMixed) {
            String artistAr = extractScriptPortion(artistSide, true);
            String artistLat = extractScriptPortion(artistSide, false);
            boolean titleIsAr = SyncedLyrics.containsRtlScript(titleSide);
            if (titleIsAr) {
                if (!artistAr.isEmpty()) primaries.add(buildCandidate(artistAr, titleSide));
                if (!artistLat.isEmpty()) fallbacks.add(buildCandidate(artistLat, titleSide));
            } else {
                if (!artistLat.isEmpty()) primaries.add(buildCandidate(artistLat, titleSide));
                if (!artistAr.isEmpty()) fallbacks.add(buildCandidate(artistAr, titleSide));
            }
        } else if (titleMixed && !artistMixed) {
            String titleAr = extractScriptPortion(titleSide, true);
            String titleLat = extractScriptPortion(titleSide, false);
            boolean artistIsAr = SyncedLyrics.containsRtlScript(artistSide);
            if (artistIsAr) {
                if (!titleAr.isEmpty()) primaries.add(buildCandidate(artistSide, titleAr));
                if (!titleLat.isEmpty()) fallbacks.add(buildCandidate(artistSide, titleLat));
            } else {
                if (!titleLat.isEmpty()) primaries.add(buildCandidate(artistSide, titleLat));
                if (!titleAr.isEmpty()) fallbacks.add(buildCandidate(artistSide, titleAr));
            }
        } else {
            primaries.add(buildCandidate(artistSide, titleSide, false));
            String coreTitle = stripParentheticalSubtitles(titleSide);
            if (!coreTitle.isEmpty() && !foldForMatching(coreTitle).equals(foldForMatching(titleSide))) {
                fallbacks.add(buildCandidate(artistSide, coreTitle, false));
            }
            addCommaPrimaryArtistFallback(fallbacks, artistSide, !coreTitle.isEmpty() ? coreTitle : titleSide);
            if (includeSwappedFallback) {
                fallbacks.add(buildCandidate(titleSide, artistSide, true));
                String coreSwappedTitle = stripParentheticalSubtitles(artistSide);
                if (!coreSwappedTitle.isEmpty()
                        && !foldForMatching(coreSwappedTitle).equals(foldForMatching(artistSide))) {
                    fallbacks.add(buildCandidate(titleSide, coreSwappedTitle, true));
                }
            }
        }

        return new SegmentCandidates(primaries, fallbacks);
    }

    private static SegmentCandidates buildSingleSideSegment(String artist, String title) {
        List<QueryCandidate> primaries = new ArrayList<>(1);
        List<QueryCandidate> fallbacks = new ArrayList<>(4);

        String safeArtist = isPlaceholderArtist(artist) ? "" : artist;
        boolean artistLooksLikeClutteredTitle = !safeArtist.isEmpty()
                && !title.isEmpty()
                && TITLE_ONLY_REMIX_OR_EDIT_SIGNAL.matcher(safeArtist).find()
                && !TITLE_ONLY_REMIX_OR_EDIT_SIGNAL.matcher(title).find();

        if (artistLooksLikeClutteredTitle) {
            // Reversed metadata: title holds artist (e.g. "50 Cent") and artist holds cluttered song title
            // (e.g. "In Da Club ft. 2Pac, Eminem, ... (Keefer Remix)")
            String cleanedSwappedTitle = stripAllNoiseFromTitle(safeArtist);
            primaries.add(buildCandidate(title, cleanedSwappedTitle, true));
            String coreSwappedTitle = stripParentheticalSubtitles(cleanedSwappedTitle);
            if (!coreSwappedTitle.isEmpty()
                    && !foldForMatching(coreSwappedTitle).equals(foldForMatching(cleanedSwappedTitle))) {
                fallbacks.add(buildCandidate(title, coreSwappedTitle, true));
            }
            fallbacks.add(buildCandidate(safeArtist, title, false));
        } else {
            primaries.add(buildCandidate(safeArtist, title, false));
            String coreTitle = stripParentheticalSubtitles(title);
            if (!coreTitle.isEmpty() && !foldForMatching(coreTitle).equals(foldForMatching(title))) {
                fallbacks.add(buildCandidate(safeArtist, coreTitle, false));
            }
            addCommaPrimaryArtistFallback(fallbacks, safeArtist, !coreTitle.isEmpty() ? coreTitle : title);
            if (!safeArtist.isEmpty() && !title.isEmpty() && !isGenericOrChannelArtist(safeArtist)) {
                String cleanedSwappedTitle = stripAllNoiseFromTitle(safeArtist);
                if (!cleanedSwappedTitle.isEmpty()) {
                    fallbacks.add(buildCandidate(title, cleanedSwappedTitle, true));
                }
            }
        }
        return new SegmentCandidates(primaries, fallbacks);
    }

    private static void addCommaPrimaryArtistFallback(
            List<QueryCandidate> fallbacks, String artist, String title) {
        if (artist == null || title == null || title.isEmpty()) return;
        int commaIdx = artist.indexOf(',');
        if (commaIdx <= 0) return;
        String firstArtist = normalizeSpaces(artist.substring(0, commaIdx));
        if (!firstArtist.isEmpty() && !isPlaceholderArtist(firstArtist)) {
            fallbacks.add(buildCandidate(firstArtist, title, false));
        }
    }

    private static List<String> splitBilingualSegments(String rawTitle) {
        List<String> segments = new ArrayList<>();
        if (rawTitle == null || rawTitle.trim().isEmpty()) {
            return segments;
        }

        String[] pipeParts = rawTitle.split("\\s*[|｜]\\s*");
        for (int i = 0; i < pipeParts.length; i++) {
            String part = pipeParts[i].trim();
            if (part.isEmpty()) continue;

            // ONLY split `/` as bilingual alternatives when (a) scripts differ (e.g. Latin vs Arabic)
            // OR (b) at least one side already contains " - " / " – " / " — ".
            // Same-script "Fairuz / Nassam Alayna el Hawa" stays intact for Artist / Title parsing!
            int slashIdx = findBilingualOrSpacedSlash(part);
            if (slashIdx >= 0) {
                String a = part.substring(0, slashIdx).trim();
                String b = part.substring(slashIdx + 1).trim();
                if (!a.isEmpty()) segments.add(a);
                if (!b.isEmpty()) segments.add(b);
            } else {
                segments.add(part);
            }
        }
        return segments;
    }

    private static int findBilingualOrSpacedSlash(String s) {
        for (int i = 1; i < s.length() - 1; i++) {
            if (s.charAt(i) != '/') continue;
            String left = s.substring(0, i).trim();
            String right = s.substring(i + 1).trim();
            if (left.isEmpty() || right.isEmpty()) continue;

            boolean leftAr = SyncedLyrics.containsRtlScript(left);
            boolean rightAr = SyncedLyrics.containsRtlScript(right);
            boolean leftCjk = SyncedLyrics.containsCjkScript(left);
            boolean rightCjk = SyncedLyrics.containsCjkScript(right);
            boolean leftLat = containsLatinLetters(left);
            boolean rightLat = containsLatinLetters(right);

            boolean differentScripts = (leftAr != rightAr)
                    || (leftCjk != rightCjk)
                    || ((leftAr || leftCjk) && rightLat)
                    || (leftLat && (rightAr || rightCjk));

            boolean eitherHasDash = DASH_SPLIT_PATTERN.matcher(left).matches()
                    || DASH_SPLIT_PATTERN.matcher(right).matches();

            if (differentScripts || eitherHasDash) {
                return i;
            }
        }
        return -1;
    }

    private static QueryCandidate buildCandidate(String strictArtistRaw, String strictTitleRaw) {
        return buildCandidate(strictArtistRaw, strictTitleRaw, false);
    }

    private static QueryCandidate buildCandidate(
            String strictArtistRaw, String strictTitleRaw, boolean isSwapped) {
        String strictTitle = normalizeSpaces(strictTitleRaw);
        String strictArtist = isPlaceholderArtist(strictArtistRaw) ? "" : normalizeSpaces(strictArtistRaw);

        String cleanTitle = stripRemixAndEditTags(strictTitle);
        cleanTitle = stripFeatClauses(cleanTitle);
        cleanTitle = stripRemixAndEditTags(cleanTitle);
        cleanTitle = normalizeSpaces(EXTRA_PUNCT_CLEAN_PATTERN.matcher(cleanTitle).replaceAll(" "));
        if (cleanTitle.isEmpty()) {
            cleanTitle = strictTitle;
        }

        String cleanArtist = stripRemixAndEditTags(strictArtist);
        cleanArtist = stripFeatClauses(cleanArtist);
        cleanArtist = stripRemixAndEditTags(cleanArtist);
        cleanArtist = normalizeSpaces(EXTRA_PUNCT_CLEAN_PATTERN.matcher(cleanArtist).replaceAll(" "));
        if (cleanArtist.isEmpty()) {
            cleanArtist = strictArtist;
        }
        if (isPlaceholderArtist(cleanArtist)) {
            cleanArtist = "";
            strictArtist = "";
        }

        return new QueryCandidate(strictArtist, strictTitle, cleanArtist, cleanTitle, isSwapped);
    }

    private static String stripParentheticalSubtitles(String value) {
        if (value == null || value.isEmpty()) return "";
        String current = value;
        for (int pass = 0; pass < 4; pass++) {
            String next = PAREN_OR_BRACKET_SUBTITLE_PATTERN.matcher(current).replaceAll(" ");
            if (next.equals(current)) {
                break;
            }
            current = next;
        }
        return normalizeSpaces(EDGE_DASH_PATTERN.matcher(current).replaceAll(""));
    }

    private static void addCandidateIfValid(
            Map<String, QueryCandidate> dedup, QueryCandidate candidate) {
        if (candidate == null || candidate.cleanTitle.isEmpty() || dedup.size() >= MAX_CANDIDATES) {
            return;
        }
        String key = buildTrackKey(candidate.cleanArtist, candidate.cleanTitle);
        if (!dedup.containsKey(key)) {
            dedup.put(key, candidate);
        }
    }

    /**
     * Generates a stable, script-safe canonical cache key using Arabic & Latin diacritic folding.
     */
    public static String buildTrackKey(String cleanArtist, String cleanTitle) {
        String a = normalizeKeySegment(cleanArtist);
        String t = normalizeKeySegment(cleanTitle);
        return a + "|" + t;
    }

    /**
     * Arabic orthography folding:
     * - Alef variants (آ أ إ ٱ) -> ا
     * - Ta Marbuta (ة) -> ه
     * - Alef Maqsura (ى) -> ي
     * - Strips Tashkeel diacritics (U+064B..U+065F, U+0670) and Tatweel (U+0640)
     */
    public static String foldArabic(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        String stripped = ARABIC_DIACRITICS_TATWEEL_PATTERN.matcher(s).replaceAll("");
        StringBuilder sb = new StringBuilder(stripped.length());
        for (int i = 0; i < stripped.length(); i++) {
            char c = stripped.charAt(i);
            switch (c) {
                case '\u0622': // آ
                case '\u0623': // أ
                case '\u0625': // إ
                case '\u0671': // ٱ
                    sb.append('\u0627'); // ا
                    break;
                case '\u0629': // ة
                    sb.append('\u0647'); // ه
                    break;
                case '\u0649': // ى
                    sb.append('\u064A'); // ي
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

    /**
     * Global Latin diacritic + Arabic orthography folding for fuzzy matching, scoring, and keys.
     * Preserves non-Latin scripts (Arabic, CJK, Cyrillic, Hangul) while folding accents & orthography.
     */
    public static String foldForMatching(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        // Fold Arabic first before NFD decomposition so Arabic hamzas don't leave stray marks
        String folded = foldArabic(s);
        folded = Normalizer.normalize(folded, Normalizer.Form.NFD);
        folded = COMBINING_MARKS_PATTERN.matcher(folded).replaceAll("");
        folded = folded.toLowerCase(Locale.ROOT)
                .replace("ß", "ss")
                .replace("ø", "o")
                .replace("ł", "l")
                .replace("æ", "ae")
                .replace("œ", "oe");
        folded = foldArabic(folded);
        folded = KEY_NON_WORD_PATTERN.matcher(folded).replaceAll(" ");
        return normalizeSpaces(folded);
    }

    public static String normalizeKeySegment(String input) {
        return foldForMatching(input);
    }

    public static String extractPrimaryArtistNormalized(String artist) {
        if (artist == null || artist.trim().isEmpty()) {
            return "";
        }
        String[] parts = ARTIST_COLLAB_SPLIT_PATTERN.split(artist.trim(), 2);
        return foldForMatching(parts.length > 0 ? parts[0] : artist);
    }

    private static boolean artistsOverlap(String candidateSide, String rawOrCleanArtist) {
        String a = foldForMatching(candidateSide);
        String b = foldForMatching(rawOrCleanArtist);
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        if (a.length() >= 3 && b.contains(a)) return true;
        if (b.length() >= 3 && a.contains(b)) return true;
        return false;
    }

    public static boolean isPlaceholderArtist(String rawArtist) {
        if (rawArtist == null) {
            return true;
        }
        String trimmed = rawArtist.trim();
        return trimmed.isEmpty() || PLACEHOLDER_ARTIST_PATTERN.matcher(trimmed).matches();
    }

    public static boolean isGenericOrChannelArtist(String rawArtist) {
        if (isPlaceholderArtist(rawArtist)) {
            return true;
        }
        return CHANNEL_OR_LABEL_PATTERN.matcher(rawArtist.trim()).find();
    }

    private static String stripTopicSuffix(String artist) {
        if (artist == null) return "";
        return TOPIC_SUFFIX_PATTERN.matcher(artist.trim()).replaceAll("").trim();
    }

    private static String stripNoiseTags(String value) {
        if (value == null || value.isEmpty()) return "";
        String current = value;
        for (int pass = 0; pass < 5; pass++) {
            String next = BRACKETED_NOISE_PATTERN.matcher(current).replaceAll(" ");
            if (next.equals(current)) {
                break;
            }
            current = next;
        }
        return current.trim();
    }

    private static String stripAllNoiseFromTitle(String value) {
        if (value == null || value.isEmpty()) return "";
        String s = stripNoiseTags(value);
        for (int pass = 0; pass < 4; pass++) {
            String next = STANDALONE_NOISE_PATTERN.matcher(s).replaceAll(" ");
            next = TRAILING_PROD_BY_PATTERN.matcher(next).replaceAll("");
            next = TRAILING_YEAR_PATTERN.matcher(next).replaceAll("");
            next = EDGE_DASH_PATTERN.matcher(next).replaceAll("").trim();
            if (next.equals(s)) {
                break;
            }
            s = next;
        }
        return normalizeSpaces(s);
    }

    private static String stripFeatClauses(String value) {
        if (value == null || value.isEmpty()) return "";
        String s = PAREN_FEAT_PATTERN.matcher(value).replaceAll(" ");
        s = TRAILING_FEAT_PATTERN.matcher(s).replaceAll("");
        return s.trim();
    }

    private static String stripRemixAndEditTags(String value) {
        if (value == null || value.isEmpty()) return "";
        String current = value;
        for (int pass = 0; pass < 3; pass++) {
            String next = BRACKETED_REMIX_OR_EDIT_PATTERN.matcher(current).replaceAll(" ");
            next = TRAILING_PROD_BY_PATTERN.matcher(next).replaceAll("");
            next = TRAILING_REMIX_OR_EDIT_PATTERN.matcher(next).replaceAll("");
            next = EDGE_DASH_PATTERN.matcher(next).replaceAll("").trim();
            if (next.equals(current)) {
                break;
            }
            current = next;
        }
        return normalizeSpaces(current);
    }

    static String extractScriptPortion(String input, boolean wantArabic) {
        if (input == null || input.isEmpty()) return "";
        String[] tokens = input.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i];
            if (tok.isEmpty()) continue;
            boolean tokAr = SyncedLyrics.containsRtlScript(tok);
            boolean tokLat = containsLatinLetters(tok);
            if (wantArabic && tokAr) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(tok);
            } else if (!wantArabic && tokLat && !tokAr) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(tok);
            }
        }
        return sb.toString().trim();
    }

    private static boolean containsLatinLetters(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= 0x00C0 && c <= 0x024F)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeSpaces(String value) {
        if (value == null || value.isEmpty()) return "";
        return MULTI_SPACE_PATTERN.matcher(value).replaceAll(" ").trim();
    }
}
