package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.util.Base64;
import android.util.Xml;

import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;

/**
 * Spec-compliant multi-format lyrics parser supporting:
 * 1. Apple Music / lrc.red / Binimum / Better Lyrics TTML XML
 *    (strictly ignores <head>, parses lrc:songPart/itunes:songPart Chorus flags,
 *     script-aware CJK vs Latin/Arabic syllable-to-word merging)
 * 2. KuGou KRC binary karaoke (Base64 -> "krc1" XOR -> zlib inflate -> relative word offsets)
 * 3. LRCLIB lyricsfile YAML 1.0 (lines[].words[])
 * 4. Standard LRC & Enhanced LRC ([offset:], multi-timestamps, <mm:ss.xx>, [bg:...], <600ms credit cleanup)
 * 5. NetEase YRC ([lineStart,lineDur](absWordStart,wordDur,0)text)
 * 6. Plain text distribution (SyncLevel.PLAIN)
 */
public final class LyricsFormatParser {
    private static final long DEFAULT_FINAL_LINE_DURATION_MS = 5000L;
    private static final long DEFAULT_PLAIN_LINE_DURATION_MS = 4000L;

    // KuGou KRC 16-byte XOR key (after 4-byte "krc1" magic header)
    static final byte[] KUGOU_KRC_KEY = new byte[]{
            64, 71, 97, 119, 94, 50, 116, 71,
            81, 54, 49, 45, (byte) 206, (byte) 210, 110, 105
    };

    // LRC & KRC patterns
    private static final Pattern LRC_OFFSET_PATTERN =
            Pattern.compile("^\\[\\s*offset\\s*:\\s*([+-]?\\d+)\\s*\\]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LRC_META_TAG_PATTERN =
            Pattern.compile("^\\[(?:ar|ti|al|au|by|length|re|ve|tool|id|hash|sign|qq|total|language)\\s*:.*\\]$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern LRC_LINE_TIME_PATTERN =
            Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern ENHANCED_WORD_TIME_PATTERN =
            Pattern.compile("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>");
    private static final Pattern ENHANCED_BG_BLOCK_PATTERN =
            Pattern.compile("\\[bg:(.*?)\\]", Pattern.CASE_INSENSITIVE);

    // Leading metadata/credit lines occurring at < 600ms in NetEase/LRC files
    private static final Pattern LEADING_CREDIT_LINE_PATTERN = Pattern.compile(
            "^(?:作词|作曲|编曲|制作人|混音|母带|录音|和声|Lyricist|Composer|Arranger|Producer)\\s*[:：]",
            Pattern.CASE_INSENSITIVE);

    // NetEase YRC patterns (ABSOLUTE wordStartMs)
    private static final Pattern YRC_LINE_PATTERN =
            Pattern.compile("^\\[(\\d+),(\\d+)\\](.*)$");
    private static final Pattern YRC_WORD_PATTERN =
            Pattern.compile("\\((\\d+),(\\d+),\\d+\\)([^\\(]*)");

    // KuGou KRC word token pattern (RELATIVE wordOffsetMs to lineStartMs)
    private static final Pattern KRC_WORD_PATTERN =
            Pattern.compile("<(\\d+),(\\d+),\\d+>([^<]*)");

    private LyricsFormatParser() {}

    // =========================================================================
    // Internal Helper Structures
    // =========================================================================

    private static final class RawToken {
        final String text;
        final long startMs;
        final long endMs;
        final boolean isBackground;
        final boolean isSeparatorOnly;

        RawToken(String text, long startMs, long endMs, boolean isBackground, boolean isSeparatorOnly) {
            this.text = text != null ? text : "";
            this.startMs = Math.max(0L, startMs);
            this.endMs = Math.max(this.startMs, endMs);
            this.isBackground = isBackground;
            this.isSeparatorOnly = isSeparatorOnly;
        }
    }

    private static final class DraftLine {
        long startMs;
        long endMs;
        String text;
        List<SyncedLyrics.WordSpan> words;
        boolean isBackgroundLine;
        boolean isChorus;

        DraftLine(long startMs, long endMs, String text, boolean isBackgroundLine, boolean isChorus) {
            this.startMs = Math.max(0L, startMs);
            this.endMs = endMs;
            this.text = text != null ? text : "";
            this.isBackgroundLine = isBackgroundLine;
            this.isChorus = isChorus;
        }
    }

    // =========================================================================
    // 1. Apple Music / lrc.red / Binimum / Better Lyrics TTML XML Parser
    // =========================================================================

    private static final class SpanFrame {
        final long beginMs;
        final long endMs;
        final boolean hasTiming;
        final boolean isBackground;
        final StringBuilder textBuf = new StringBuilder();
        boolean hadTimedChildSpan = false;

        SpanFrame(long beginMs, long endMs, boolean hasTiming, boolean isBackground) {
            this.beginMs = beginMs;
            this.endMs = endMs;
            this.hasTiming = hasTiming;
            this.isBackground = isBackground;
        }
    }

    public static SyncedLyrics parseTtml(
            String xml,
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs) {
        return parseTtml(xml, trackKey, title, artist, album, durationMs,
                SyncedLyrics.SourceProvider.BETTER_LYRICS, "", "");
    }

    public static SyncedLyrics parseTtml(
            String xml,
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs,
            SyncedLyrics.SourceProvider source,
            String isrc,
            String attribution) {
        if (xml == null || xml.trim().isEmpty()) {
            return null;
        }
        xml = stripUtf8Bom(xml);
        try {
            XmlPullParser parser = createXmlPullParser();
            parser.setInput(new StringReader(xml));

            List<DraftLine> drafts = new ArrayList<>();
            boolean anyWordSynced = false;

            boolean inHead = false;
            boolean inBody = false;
            Deque<Boolean> divChorusStack = new ArrayDeque<>();
            int activeChorusDepth = 0;

            boolean inParagraph = false;
            long pBeginMs = -1L;
            long pEndMs = -1L;
            boolean pIsBg = false;
            boolean pIsChorus = false;
            StringBuilder pFullText = new StringBuilder();
            List<RawToken> pTokens = new ArrayList<>();
            boolean pHasTimedSpan = false;
            Deque<SpanFrame> spanStack = new ArrayDeque<>();

            int eventType = parser.getEventType();
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    String tag = localTagName(parser.getName());
                    if ("head".equals(tag)) {
                        inHead = true;
                    } else if ("body".equals(tag)) {
                        inBody = true;
                    } else if (inBody && !inHead) {
                        if ("div".equals(tag)) {
                            String songPart = getAttributeByLocalName(parser, "songPart");
                            boolean isChorusDiv = isChorusSongPart(songPart);
                            divChorusStack.push(isChorusDiv);
                            if (isChorusDiv) activeChorusDepth++;
                        } else if ("p".equals(tag)) {
                            inParagraph = true;
                            pBeginMs = parseTtmlTimeMs(getAttributeByLocalName(parser, "begin"));
                            pEndMs = parseTtmlTimeMs(getAttributeByLocalName(parser, "end"));
                            String role = getAttributeByLocalName(parser, "role");
                            pIsBg = isTtmlBackgroundRole(role);
                            pIsChorus = activeChorusDepth > 0;
                            pFullText.setLength(0);
                            pTokens.clear();
                            pHasTimedSpan = false;
                            spanStack.clear();
                        } else if (inParagraph && "span".equals(tag)) {
                            long sBegin = parseTtmlTimeMs(getAttributeByLocalName(parser, "begin"));
                            long sEnd = parseTtmlTimeMs(getAttributeByLocalName(parser, "end"));
                            String role = getAttributeByLocalName(parser, "role");
                            boolean parentBg = pIsBg || (!spanStack.isEmpty() && spanStack.peek().isBackground);
                            boolean spanBg = parentBg || isTtmlBackgroundRole(role);
                            boolean hasTiming = sBegin >= 0L;
                            if (hasTiming && !spanStack.isEmpty()) {
                                spanStack.peek().hadTimedChildSpan = true;
                            }
                            if (hasTiming) {
                                pHasTimedSpan = true;
                            }
                            spanStack.push(new SpanFrame(sBegin, sEnd, hasTiming, spanBg));
                        } else if (inParagraph && "br".equals(tag)) {
                            pFullText.append(' ');
                            pTokens.add(new RawToken(" ", Math.max(0L, pBeginMs), Math.max(0L, pBeginMs), pIsBg, true));
                        }
                    }
                } else if (eventType == XmlPullParser.TEXT && inBody && !inHead && inParagraph) {
                    String text = parser.getText();
                    if (text != null && !text.isEmpty()) {
                        pFullText.append(text);
                        if (!spanStack.isEmpty()) {
                            SpanFrame top = spanStack.peek();
                            if (top.hasTiming) {
                                top.textBuf.append(text);
                            } else if (isWhitespaceOnly(text)) {
                                pTokens.add(new RawToken(" ", Math.max(0L, pBeginMs), Math.max(0L, pBeginMs), top.isBackground, true));
                            } else {
                                top.textBuf.append(text);
                            }
                        } else if (isWhitespaceOnly(text)) {
                            pTokens.add(new RawToken(" ", Math.max(0L, pBeginMs), Math.max(0L, pBeginMs), pIsBg, true));
                        }
                    }
                } else if (eventType == XmlPullParser.END_TAG) {
                    String tag = localTagName(parser.getName());
                    if ("head".equals(tag)) {
                        inHead = false;
                    } else if ("body".equals(tag)) {
                        inBody = false;
                    } else if (inBody && !inHead) {
                        if ("div".equals(tag) && !divChorusStack.isEmpty()) {
                            if (Boolean.TRUE.equals(divChorusStack.pop())) {
                                activeChorusDepth = Math.max(0, activeChorusDepth - 1);
                            }
                        } else if (inParagraph && "span".equals(tag) && !spanStack.isEmpty()) {
                            SpanFrame finished = spanStack.pop();
                            String spanText = finished.textBuf.toString();
                            if (!spanText.isEmpty() && !finished.hadTimedChildSpan) {
                                if (finished.hasTiming) {
                                    long end = finished.endMs >= finished.beginMs ? finished.endMs : finished.beginMs;
                                    pTokens.add(new RawToken(spanText, finished.beginMs, end,
                                            finished.isBackground, isWhitespaceOnly(spanText)));
                                } else if (pBeginMs >= 0L) {
                                    long fallbackEnd = pEndMs >= pBeginMs ? pEndMs : pBeginMs;
                                    pTokens.add(new RawToken(spanText, pBeginMs, fallbackEnd,
                                            finished.isBackground, isWhitespaceOnly(spanText)));
                                }
                            }
                        } else if (inParagraph && "p".equals(tag)) {
                            inParagraph = false;
                            String cleanLineText = collapseSpaces(pFullText.toString());
                            if (!cleanLineText.isEmpty() && (pBeginMs >= 0L || pHasTimedSpan)) {
                                long effectiveStart = pBeginMs;
                                long effectiveEnd = pEndMs;
                                boolean lineIsCjk = SyncedLyrics.containsCjkScript(cleanLineText);

                                List<SyncedLyrics.WordSpan> mergedWords = null;
                                if (pHasTimedSpan && !pTokens.isEmpty()) {
                                    inferMissingTokenEnds(pTokens, effectiveEnd);
                                    mergedWords = mergeSyllablesToWords(pTokens, pIsBg, lineIsCjk);
                                    if (!mergedWords.isEmpty()) {
                                        anyWordSynced = true;
                                        if (effectiveStart < 0L) {
                                            effectiveStart = mergedWords.get(0).startTimeMs;
                                        }
                                        if (effectiveEnd <= effectiveStart) {
                                            effectiveEnd = mergedWords.get(mergedWords.size() - 1).endTimeMs;
                                        }
                                    }
                                }

                                if (effectiveStart >= 0L) {
                                    boolean lineIsBg = pIsBg;
                                    if (!lineIsBg && mergedWords != null && !mergedWords.isEmpty()) {
                                        boolean allBg = true;
                                        for (int k = 0; k < mergedWords.size(); k++) {
                                            if (!mergedWords.get(k).isBackgroundVocal) {
                                                allBg = false;
                                                break;
                                            }
                                        }
                                        lineIsBg = allBg;
                                    }
                                    DraftLine draft = new DraftLine(
                                            effectiveStart, effectiveEnd, cleanLineText, lineIsBg, pIsChorus);
                                    if (mergedWords != null && !mergedWords.isEmpty()) {
                                        draft.words = mergedWords;
                                    }
                                    drafts.add(draft);
                                }
                            }
                        }
                    }
                }
                eventType = parser.next();
            }

            if (drafts.isEmpty()) {
                return null;
            }
            List<SyncedLyrics.LyricLine> finalLines = finalizeDraftLines(drafts, durationMs);
            if (finalLines.isEmpty()) {
                return null;
            }
            SyncedLyrics.SyncLevel level = anyWordSynced
                    ? SyncedLyrics.SyncLevel.WORD
                    : SyncedLyrics.SyncLevel.LINE;
            return new SyncedLyrics(
                    trackKey, title, artist, album, durationMs,
                    level,
                    source != null ? source : SyncedLyrics.SourceProvider.BETTER_LYRICS,
                    false,
                    finalLines,
                    isrc,
                    attribution);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Parses TTML time expressions:
     * - `hh:mm:ss.mmm` (`00:05:04.520`)
     * - `m:ss.mmm` / `mm:ss.mmm` (`1:02.810`)
     * - `ss.mmm` (`13.090`)
     * - `12.34s`
     * - `1234ms`
     */
    public static long parseTtmlTimeMs(String raw) {
        if (raw == null) return -1L;
        String s = raw.trim();
        if (s.isEmpty()) return -1L;
        try {
            if (s.endsWith("ms")) {
                double val = Double.parseDouble(s.substring(0, s.length() - 2).trim());
                return Math.max(0L, Math.round(val));
            }
            if (s.endsWith("s")) {
                double val = Double.parseDouble(s.substring(0, s.length() - 1).trim());
                return Math.max(0L, Math.round(val * 1000.0));
            }
            if (s.indexOf(':') >= 0) {
                String[] parts = s.split(":");
                if (parts.length == 3) {
                    long hours = Long.parseLong(parts[0].trim());
                    long mins = Long.parseLong(parts[1].trim());
                    double secs = Double.parseDouble(parts[2].trim());
                    return Math.max(0L, Math.round(((hours * 3600L) + (mins * 60L) + secs) * 1000.0));
                } else if (parts.length == 2) {
                    long mins = Long.parseLong(parts[0].trim());
                    double secs = Double.parseDouble(parts[1].trim());
                    return Math.max(0L, Math.round(((mins * 60L) + secs) * 1000.0));
                }
            }
            double secs = Double.parseDouble(s);
            return Math.max(0L, Math.round(secs * 1000.0));
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static XmlPullParser createXmlPullParser() throws Exception {
        try {
            XmlPullParser androidParser = Xml.newPullParser();
            if (androidParser != null) {
                androidParser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
                return androidParser;
            }
        } catch (Throwable ignored) {}
        try {
            XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
            factory.setNamespaceAware(true);
            return factory.newPullParser();
        } catch (Throwable ignored) {
            Class<?> kxmlClass = Class.forName("org.kxml2.io.KXmlParser");
            XmlPullParser parser = (XmlPullParser) kxmlClass.getDeclaredConstructor().newInstance();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            return parser;
        }
    }

    private static String localTagName(String rawName) {
        if (rawName == null) return "";
        int colon = rawName.lastIndexOf(':');
        String local = (colon >= 0) ? rawName.substring(colon + 1) : rawName;
        return local.toLowerCase(Locale.ROOT);
    }

    private static String getAttributeByLocalName(XmlPullParser parser, String targetLocalName) {
        int count = parser.getAttributeCount();
        for (int i = 0; i < count; i++) {
            String attrName = parser.getAttributeName(i);
            if (attrName == null) continue;
            int colon = attrName.lastIndexOf(':');
            String local = (colon >= 0) ? attrName.substring(colon + 1) : attrName;
            if (targetLocalName.equalsIgnoreCase(local)) {
                return parser.getAttributeValue(i);
            }
        }
        return null;
    }

    private static boolean isTtmlBackgroundRole(String role) {
        return role != null && "x-bg".equalsIgnoreCase(role.trim());
    }

    private static boolean isChorusSongPart(String songPart) {
        if (songPart == null) return false;
        String trimmed = songPart.trim();
        return "Chorus".equalsIgnoreCase(trimmed) || "Pre-Chorus".equalsIgnoreCase(trimmed);
    }

    // =========================================================================
    // 2. KuGou KRC Binary Decoder & Word-Level Karaoke Parser
    // =========================================================================

    public static SyncedLyrics decodeKuGouDownloadJson(
            String json,
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(json);
            String contentB64 = obj.optString("content", "");
            if (contentB64.trim().isEmpty()) {
                return null;
            }
            byte[] rawBytes = decodeBase64Flexible(contentB64);
            if (rawBytes == null || rawBytes.length == 0) {
                return null;
            }

            // Check 4-byte ASCII magic "krc1" (0x6B, 0x72, 0x63, 0x31)
            if (rawBytes.length > 4
                    && rawBytes[0] == 0x6B
                    && rawBytes[1] == 0x72
                    && rawBytes[2] == 0x63
                    && rawBytes[3] == 0x31) {
                int payloadLen = rawBytes.length - 4;
                byte[] xored = new byte[payloadLen];
                for (int i = 0; i < payloadLen; i++) {
                    xored[i] = (byte) (rawBytes[i + 4] ^ KUGOU_KRC_KEY[i % KUGOU_KRC_KEY.length]);
                }
                String krcUtf8 = inflateZlibToUtf8(xored);
                if (krcUtf8 == null || krcUtf8.trim().isEmpty()) {
                    return null;
                }
                return parseKuGouKrc(krcUtf8, trackKey, title, artist, album, durationMs);
            }

            // Non-krc1 (e.g., fmt=lrc fallback) -> decode directly as UTF-8 LRC
            String lrcText = stripUtf8Bom(new String(rawBytes, StandardCharsets.UTF_8));
            return parseLrc(lrcText, durationMs, trackKey, title, artist, album, SyncedLyrics.SourceProvider.KUGOU);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static SyncedLyrics parseKuGouKrc(
            String krcText,
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs) {
        if (krcText == null || krcText.trim().isEmpty()) {
            return null;
        }
        krcText = stripUtf8Bom(krcText);

        long offsetMs = 0L;
        List<DraftLine> drafts = new ArrayList<>();
        boolean anyWordSynced = false;
        String[] rawLines = krcText.split("\\r?\\n");

        for (int i = 0; i < rawLines.length; i++) {
            String trimmed = rawLines[i].trim();
            if (trimmed.isEmpty()) continue;

            Matcher offsetMatcher = LRC_OFFSET_PATTERN.matcher(trimmed);
            if (offsetMatcher.matches()) {
                try {
                    offsetMs = Long.parseLong(offsetMatcher.group(1));
                } catch (NumberFormatException ignored) {}
                continue;
            }
            if (LRC_META_TAG_PATTERN.matcher(trimmed).matches()) {
                continue;
            }

            Matcher lineMatcher = YRC_LINE_PATTERN.matcher(trimmed);
            if (!lineMatcher.matches()) {
                continue;
            }

            long lineStartMs;
            long lineDurMs;
            try {
                lineStartMs = Math.max(0L, Long.parseLong(lineMatcher.group(1)) + offsetMs);
                lineDurMs = Math.max(0L, Long.parseLong(lineMatcher.group(2)));
            } catch (NumberFormatException ignored) {
                continue;
            }
            long lineEndMs = lineStartMs + lineDurMs;
            String body = lineMatcher.group(3);

            Matcher wordMatcher = KRC_WORD_PATTERN.matcher(body);
            List<RawToken> tokens = new ArrayList<>();
            StringBuilder lineTextBuf = new StringBuilder();
            int parenDepth = 0;

            while (wordMatcher.find()) {
                long relOffsetMs;
                long wordDurMs;
                try {
                    // IMPORTANT: KuGou KRC wordOffsetMs is RELATIVE to lineStartMs!
                    relOffsetMs = Long.parseLong(wordMatcher.group(1));
                    wordDurMs = Long.parseLong(wordMatcher.group(2));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                String tokenText = wordMatcher.group(3);
                if (tokenText == null || tokenText.isEmpty()) {
                    continue;
                }
                lineTextBuf.append(tokenText);

                long absWordStart = Math.max(0L, lineStartMs + relOffsetMs);
                long absWordEnd = absWordStart + Math.max(0L, wordDurMs);
                boolean tokenIsBg = parenDepth > 0 || containsOpenParen(tokenText);
                parenDepth = updateParenDepth(parenDepth, tokenText);

                tokens.add(new RawToken(tokenText, absWordStart, absWordEnd, tokenIsBg, isWhitespaceOnly(tokenText)));
            }

            if (!tokens.isEmpty()) {
                String cleanText = collapseSpaces(lineTextBuf.toString());
                if (cleanText.isEmpty() || (lineStartMs < 600L && LEADING_CREDIT_LINE_PATTERN.matcher(cleanText).find())) {
                    continue;
                }
                boolean lineIsCjk = SyncedLyrics.containsCjkScript(cleanText);
                List<SyncedLyrics.WordSpan> merged = mergeSyllablesToWords(tokens, false, lineIsCjk);
                if (!merged.isEmpty()) {
                    anyWordSynced = true;
                    boolean lineBg = isEntirelyParenthetical(cleanText);
                    long effectiveEnd = Math.max(lineEndMs, merged.get(merged.size() - 1).endTimeMs);
                    DraftLine dl = new DraftLine(lineStartMs, effectiveEnd, cleanText, lineBg, false);
                    dl.words = merged;
                    drafts.add(dl);
                    continue;
                }
            }

            String fallbackText = collapseSpaces(body);
            if (!fallbackText.isEmpty()
                    && !(lineStartMs < 600L && LEADING_CREDIT_LINE_PATTERN.matcher(fallbackText).find())) {
                drafts.add(new DraftLine(lineStartMs, lineEndMs, fallbackText, isEntirelyParenthetical(fallbackText), false));
            }
        }

        if (drafts.isEmpty()) {
            return null;
        }
        List<SyncedLyrics.LyricLine> finalLines = finalizeDraftLines(drafts, durationMs);
        if (finalLines.isEmpty()) {
            return null;
        }
        SyncedLyrics.SyncLevel level = anyWordSynced
                ? SyncedLyrics.SyncLevel.WORD
                : SyncedLyrics.SyncLevel.LINE;
        return new SyncedLyrics(
                trackKey, title, artist, album, durationMs,
                level, SyncedLyrics.SourceProvider.KUGOU, false, finalLines);
    }

    private static byte[] decodeBase64Flexible(String b64) {
        byte[] asciiBytes = b64.getBytes(StandardCharsets.UTF_8);
        try {
            return Base64.decode(asciiBytes, Base64.DEFAULT);
        } catch (Throwable ignored) {
            return java.util.Base64.getMimeDecoder().decode(asciiBytes);
        }
    }

    private static String stripUtf8Bom(String s) {
        if (s != null && !s.isEmpty() && s.charAt(0) == '\uFEFF') {
            return s.substring(1);
        }
        return s;
    }

    private static String inflateZlibToUtf8(byte[] compressed) throws Exception {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(compressed.length * 2);
            byte[] buf = new byte[4096];
            while (!inflater.finished()) {
                int count = inflater.inflate(buf);
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        break;
                    }
                } else {
                    bos.write(buf, 0, count);
                }
            }
            return stripUtf8Bom(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            inflater.end();
        }
    }

    // =========================================================================
    // 3. LRCLIB Lyricsfile YAML 1.0 Parser
    // =========================================================================

    private static final class YamlWordDraft {
        String text = "";
        long startMs = -1L;
        long endMs = -1L;
        boolean isBackground = false;
    }

    private static final class YamlLineDraft {
        String text = "";
        long startMs = -1L;
        long endMs = -1L;
        boolean isBackground = false;
        final List<YamlWordDraft> words = new ArrayList<>();
    }

    public static SyncedLyrics parseLrclibLyricsfileYaml(
            String yaml,
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs) {
        if (yaml == null || yaml.trim().isEmpty()) {
            return null;
        }
        yaml = stripUtf8Bom(yaml);

        List<YamlLineDraft> yamlLines = new ArrayList<>();
        boolean inLinesSection = false;
        int wordsIndent = -1;
        boolean inWordsSection = false;

        YamlLineDraft currentLine = null;
        YamlWordDraft currentWord = null;

        String[] rawLines = yaml.split("\\r?\\n");
        for (int i = 0; i < rawLines.length; i++) {
            String raw = rawLines[i];
            int indent = countLeadingSpaces(raw);
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }

            if (indent == 0) {
                if (trimmed.equals("lines:") || trimmed.startsWith("lines:")) {
                    inLinesSection = true;
                    inWordsSection = false;
                    wordsIndent = -1;
                    continue;
                } else {
                    inLinesSection = false;
                    inWordsSection = false;
                    continue;
                }
            }

            if (!inLinesSection) {
                continue;
            }

            if (inWordsSection && wordsIndent >= 0 && indent < wordsIndent) {
                inWordsSection = false;
                wordsIndent = -1;
                currentWord = null;
            }

            if (trimmed.startsWith("- ") || trimmed.equals("-")) {
                String rest = trimmed.length() > 1 ? trimmed.substring(1).trim() : "";
                if (inWordsSection && currentLine != null && (wordsIndent < 0 || indent >= wordsIndent)) {
                    if (wordsIndent < 0) wordsIndent = indent;
                    currentWord = new YamlWordDraft();
                    currentWord.isBackground = currentLine.isBackground;
                    currentLine.words.add(currentWord);
                    if (!rest.isEmpty()) {
                        applyYamlWordField(currentWord, rest);
                    }
                } else {
                    inWordsSection = false;
                    wordsIndent = -1;
                    currentWord = null;
                    currentLine = new YamlLineDraft();
                    yamlLines.add(currentLine);
                    if (!rest.isEmpty()) {
                        applyYamlLineField(currentLine, rest);
                    }
                }
            } else if (inWordsSection && currentWord != null) {
                applyYamlWordField(currentWord, trimmed);
            } else if (currentLine != null) {
                if (trimmed.equals("words:") || trimmed.startsWith("words:")) {
                    inWordsSection = true;
                    wordsIndent = -1;
                    currentWord = null;
                } else {
                    applyYamlLineField(currentLine, trimmed);
                }
            }
        }

        if (yamlLines.isEmpty()) {
            return null;
        }

        List<DraftLine> drafts = new ArrayList<>();
        boolean anyWordSynced = false;

        for (int i = 0; i < yamlLines.size(); i++) {
            YamlLineDraft yl = yamlLines.get(i);
            long lineStart = yl.startMs;
            long lineEnd = yl.endMs;

            List<SyncedLyrics.WordSpan> mergedWords = null;
            StringBuilder rebuilt = new StringBuilder();
            if (!yl.words.isEmpty()) {
                for (int w = 0; w < yl.words.size(); w++) {
                    YamlWordDraft wd = yl.words.get(w);
                    if (wd.startMs < 0L) {
                        wd.startMs = (w > 0 && yl.words.get(w - 1).endMs >= 0L)
                                ? yl.words.get(w - 1).endMs
                                : Math.max(0L, lineStart);
                    }
                    if (wd.endMs < wd.startMs) {
                        if (w + 1 < yl.words.size() && yl.words.get(w + 1).startMs >= wd.startMs) {
                            wd.endMs = yl.words.get(w + 1).startMs;
                        } else if (lineEnd >= wd.startMs) {
                            wd.endMs = lineEnd;
                        } else {
                            wd.endMs = wd.startMs;
                        }
                    }
                }

                List<RawToken> tokens = new ArrayList<>(yl.words.size());
                for (int w = 0; w < yl.words.size(); w++) {
                    YamlWordDraft wd = yl.words.get(w);
                    if (wd.text.isEmpty()) continue;
                    rebuilt.append(wd.text);
                    tokens.add(new RawToken(wd.text, wd.startMs, wd.endMs,
                            wd.isBackground || yl.isBackground, isWhitespaceOnly(wd.text)));
                }
                if (!tokens.isEmpty()) {
                    String previewText = !yl.text.trim().isEmpty() ? yl.text : rebuilt.toString();
                    boolean lineIsCjk = SyncedLyrics.containsCjkScript(previewText);
                    mergedWords = mergeSyllablesToWords(tokens, yl.isBackground, lineIsCjk);
                    if (!mergedWords.isEmpty()) {
                        anyWordSynced = true;
                        if (lineStart < 0L) {
                            lineStart = mergedWords.get(0).startTimeMs;
                        }
                        if (lineEnd < lineStart) {
                            lineEnd = mergedWords.get(mergedWords.size() - 1).endTimeMs;
                        }
                    }
                }
            }

            String lineText = collapseSpaces(!yl.text.trim().isEmpty() ? yl.text : rebuilt.toString());
            if (lineText.isEmpty() || lineStart < 0L) {
                continue;
            }
            DraftLine draft = new DraftLine(lineStart, lineEnd, lineText, yl.isBackground, false);
            if (mergedWords != null && !mergedWords.isEmpty()) {
                draft.words = mergedWords;
            }
            drafts.add(draft);
        }

        if (drafts.isEmpty()) {
            return null;
        }
        List<SyncedLyrics.LyricLine> finalLines = finalizeDraftLines(drafts, durationMs);
        if (finalLines.isEmpty()) {
            return null;
        }
        SyncedLyrics.SyncLevel level = anyWordSynced
                ? SyncedLyrics.SyncLevel.WORD
                : SyncedLyrics.SyncLevel.LINE;
        return new SyncedLyrics(
                trackKey, title, artist, album, durationMs,
                level, SyncedLyrics.SourceProvider.LRCLIB, false, finalLines);
    }

    private static void applyYamlLineField(YamlLineDraft line, String kv) {
        int colon = kv.indexOf(':');
        if (colon <= 0) return;
        String key = kv.substring(0, colon).trim();
        String val = kv.substring(colon + 1).trim();
        if ("text".equals(key)) {
            line.text = parseYamlScalarString(val);
        } else if ("start_ms".equals(key) || "startMs".equals(key)) {
            line.startMs = parseYamlLong(val, -1L);
        } else if ("end_ms".equals(key) || "endMs".equals(key)) {
            line.endMs = parseYamlLong(val, -1L);
        } else if ("is_background".equals(key) || "background".equals(key)) {
            line.isBackground = "true".equalsIgnoreCase(parseYamlScalarString(val));
        }
    }

    private static void applyYamlWordField(YamlWordDraft word, String kv) {
        int colon = kv.indexOf(':');
        if (colon <= 0) return;
        String key = kv.substring(0, colon).trim();
        String val = kv.substring(colon + 1).trim();
        if ("text".equals(key)) {
            word.text = parseYamlScalarString(val);
        } else if ("start_ms".equals(key) || "startMs".equals(key)) {
            word.startMs = parseYamlLong(val, -1L);
        } else if ("end_ms".equals(key) || "endMs".equals(key)) {
            word.endMs = parseYamlLong(val, -1L);
        } else if ("is_background".equals(key) || "background".equals(key)) {
            word.isBackground = "true".equalsIgnoreCase(parseYamlScalarString(val));
        }
    }

    private static String parseYamlScalarString(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            String inner = raw.substring(1, raw.length() - 1);
            StringBuilder out = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(++i);
                    switch (next) {
                        case '"': out.append('"'); break;
                        case '\\': out.append('\\'); break;
                        case 'n': out.append('\n'); break;
                        case 'r': out.append('\r'); break;
                        case 't': out.append('\t'); break;
                        case 'u':
                            if (i + 4 < inner.length()) {
                                String hex = inner.substring(i + 1, i + 5);
                                try {
                                    out.append((char) Integer.parseInt(hex, 16));
                                    i += 4;
                                } catch (NumberFormatException ignored) {
                                    out.append("\\u");
                                }
                            }
                            break;
                        default:
                            out.append(next);
                            break;
                    }
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }
        if (raw.length() >= 2 && raw.startsWith("'") && raw.endsWith("'")) {
            return raw.substring(1, raw.length() - 1).replace("''", "'");
        }
        if ("null".equalsIgnoreCase(raw) || "~".equals(raw)) {
            return "";
        }
        return raw;
    }

    private static long parseYamlLong(String raw, long fallback) {
        if (raw == null || raw.isEmpty() || "null".equalsIgnoreCase(raw) || "~".equals(raw)) {
            return fallback;
        }
        try {
            String cleaned = parseYamlScalarString(raw).trim();
            if (cleaned.indexOf('.') >= 0) {
                return Math.round(Double.parseDouble(cleaned));
            }
            return Long.parseLong(cleaned);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int countLeadingSpaces(String s) {
        int count = 0;
        while (count < s.length()) {
            char c = s.charAt(count);
            if (c == ' ') count++;
            else if (c == '\t') count += 2;
            else break;
        }
        return count;
    }

    // =========================================================================
    // 4. Standard LRC & Enhanced LRC Parser (with <600ms Credit Cleanup)
    // =========================================================================

    private static final class RawLrcEntry {
        final long startMs;
        final String body;
        final boolean isBreakMarker;

        RawLrcEntry(long startMs, String body, boolean isBreakMarker) {
            this.startMs = startMs;
            this.body = body;
            this.isBreakMarker = isBreakMarker;
        }
    }

    public static SyncedLyrics parseLrc(
            String lrc,
            long trackDurationMs,
            String trackKey,
            String title,
            String artist,
            String album,
            SyncedLyrics.SourceProvider source) {
        if (lrc == null || lrc.trim().isEmpty()) {
            return null;
        }
        lrc = stripUtf8Bom(lrc);

        long offsetMs = 0L;
        List<RawLrcEntry> rawEntries = new ArrayList<>();
        String[] lines = lrc.split("\\r?\\n");

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty()) continue;

            Matcher offsetMatcher = LRC_OFFSET_PATTERN.matcher(trimmed);
            if (offsetMatcher.matches()) {
                try {
                    offsetMs = Long.parseLong(offsetMatcher.group(1));
                } catch (NumberFormatException ignored) {}
                continue;
            }
            if (LRC_META_TAG_PATTERN.matcher(trimmed).matches()) {
                continue;
            }

            List<Long> timestamps = new ArrayList<>();
            Matcher m = LRC_LINE_TIME_PATTERN.matcher(trimmed);
            int lastEnd = 0;
            while (m.find()) {
                if (m.start() > lastEnd && !trimmed.substring(lastEnd, m.start()).trim().isEmpty()) {
                    break;
                }
                long ts = parseLrcTimestampMs(m.group(1), m.group(2), m.group(3));
                if (ts >= 0L) {
                    timestamps.add(ts);
                }
                lastEnd = m.end();
            }

            if (timestamps.isEmpty()) {
                continue;
            }

            String body = trimmed.substring(lastEnd).trim();
            boolean isBreak = body.isEmpty();
            for (int t = 0; t < timestamps.size(); t++) {
                long adjusted = Math.max(0L, timestamps.get(t) + offsetMs);
                // Strip leading NetEase/LRC metadata credit lines occurring at < 600ms
                if (!isBreak && adjusted < 600L && LEADING_CREDIT_LINE_PATTERN.matcher(body).find()) {
                    continue;
                }
                rawEntries.add(new RawLrcEntry(adjusted, body, isBreak));
            }
        }

        if (rawEntries.isEmpty()) {
            return null;
        }

        Collections.sort(rawEntries, Comparator.comparingLong(e -> e.startMs));

        List<DraftLine> drafts = new ArrayList<>();
        boolean anyEnhancedWordTiming = false;

        for (int i = 0; i < rawEntries.size(); i++) {
            RawLrcEntry entry = rawEntries.get(i);
            if (entry.isBreakMarker) {
                if (!drafts.isEmpty()) {
                    DraftLine prev = drafts.get(drafts.size() - 1);
                    if (prev.endMs <= prev.startMs && entry.startMs > prev.startMs) {
                        prev.endMs = entry.startMs;
                    }
                }
                continue;
            }

            long nextStartMs = -1L;
            for (int j = i + 1; j < rawEntries.size(); j++) {
                if (rawEntries.get(j).startMs > entry.startMs) {
                    nextStartMs = rawEntries.get(j).startMs;
                    break;
                }
            }
            long estimatedEnd = nextStartMs > entry.startMs
                    ? nextStartMs
                    : ((trackDurationMs > entry.startMs) ? trackDurationMs : (entry.startMs + DEFAULT_FINAL_LINE_DURATION_MS));

            if (ENHANCED_WORD_TIME_PATTERN.matcher(entry.body).find()) {
                List<RawToken> tokens = parseEnhancedLrcTokens(entry.body, entry.startMs, estimatedEnd, offsetMs);
                if (!tokens.isEmpty()) {
                    String plainText = stripEnhancedLrcTags(entry.body);
                    boolean lineIsCjk = SyncedLyrics.containsCjkScript(plainText);
                    List<SyncedLyrics.WordSpan> merged = mergeSyllablesToWords(tokens, false, lineIsCjk);
                    if (!plainText.isEmpty() && !merged.isEmpty()) {
                        anyEnhancedWordTiming = true;
                        long end = Math.max(estimatedEnd, merged.get(merged.size() - 1).endTimeMs);
                        if (nextStartMs > entry.startMs && end > nextStartMs) {
                            end = nextStartMs;
                        }
                        DraftLine dl = new DraftLine(entry.startMs, end, plainText, false, false);
                        dl.words = merged;
                        drafts.add(dl);
                        continue;
                    }
                }
            }

            String cleanText = collapseSpaces(entry.body);
            if (!cleanText.isEmpty()) {
                boolean isBgLine = isEntirelyParenthetical(cleanText);
                DraftLine dl = new DraftLine(
                        entry.startMs, nextStartMs > entry.startMs ? nextStartMs : -1L, cleanText, isBgLine, false);
                drafts.add(dl);
            }
        }

        if (drafts.isEmpty()) {
            return null;
        }

        List<SyncedLyrics.LyricLine> finalLines = finalizeDraftLines(drafts, trackDurationMs);
        if (finalLines.isEmpty()) {
            return null;
        }
        SyncedLyrics.SyncLevel level = anyEnhancedWordTiming
                ? SyncedLyrics.SyncLevel.WORD
                : SyncedLyrics.SyncLevel.LINE;
        return new SyncedLyrics(
                trackKey, title, artist, album, trackDurationMs,
                level, source != null ? source : SyncedLyrics.SourceProvider.LRCLIB, false, finalLines);
    }

    private static List<RawToken> parseEnhancedLrcTokens(
            String body, long lineStartMs, long lineEndMs, long offsetMs) {
        List<RawToken> tokens = new ArrayList<>();
        Matcher bgMatcher = ENHANCED_BG_BLOCK_PATTERN.matcher(body);
        int cursor = 0;
        while (bgMatcher.find()) {
            if (bgMatcher.start() > cursor) {
                extractEnhancedSegmentTokens(body.substring(cursor, bgMatcher.start()),
                        lineStartMs, lineEndMs, offsetMs, false, tokens);
            }
            extractEnhancedSegmentTokens(bgMatcher.group(1),
                    lineStartMs, lineEndMs, offsetMs, true, tokens);
            cursor = bgMatcher.end();
        }
        if (cursor < body.length()) {
            extractEnhancedSegmentTokens(body.substring(cursor),
                    lineStartMs, lineEndMs, offsetMs, false, tokens);
        }
        inferMissingTokenEnds(tokens, lineEndMs);
        return tokens;
    }

    private static void extractEnhancedSegmentTokens(
            String segment,
            long lineStartMs,
            long lineEndMs,
            long offsetMs,
            boolean isBackground,
            List<RawToken> out) {
        if (segment == null || segment.isEmpty()) return;
        Matcher m = ENHANCED_WORD_TIME_PATTERN.matcher(segment);
        List<Long> times = new ArrayList<>();
        List<Integer> tagStarts = new ArrayList<>();
        List<Integer> tagEnds = new ArrayList<>();
        while (m.find()) {
            long ts = parseLrcTimestampMs(m.group(1), m.group(2), m.group(3));
            times.add(Math.max(0L, ts + offsetMs));
            tagStarts.add(m.start());
            tagEnds.add(m.end());
        }
        if (times.isEmpty()) {
            if (!segment.trim().isEmpty()) {
                out.add(new RawToken(segment, lineStartMs, lineEndMs, isBackground, false));
            }
            return;
        }
        if (tagStarts.get(0) > 0) {
            String leading = segment.substring(0, tagStarts.get(0));
            if (!leading.isEmpty()) {
                out.add(new RawToken(leading, lineStartMs, times.get(0), isBackground, isWhitespaceOnly(leading)));
            }
        }
        for (int i = 0; i < times.size(); i++) {
            int textStart = tagEnds.get(i);
            int textEnd = (i + 1 < times.size()) ? tagStarts.get(i + 1) : segment.length();
            String wordText = segment.substring(textStart, textEnd);
            long start = times.get(i);
            long end = (i + 1 < times.size()) ? times.get(i + 1) : lineEndMs;
            if (!wordText.isEmpty()) {
                out.add(new RawToken(wordText, start, Math.max(start, end), isBackground, isWhitespaceOnly(wordText)));
            }
        }
    }

    private static String stripEnhancedLrcTags(String body) {
        String s = ENHANCED_BG_BLOCK_PATTERN.matcher(body).replaceAll(" $1 ");
        s = ENHANCED_WORD_TIME_PATTERN.matcher(s).replaceAll("");
        return collapseSpaces(s);
    }

    private static long parseLrcTimestampMs(String minStr, String secStr, String fracStr) {
        try {
            long mins = Long.parseLong(minStr);
            long secs = Long.parseLong(secStr);
            long ms = 0L;
            if (fracStr != null && !fracStr.isEmpty()) {
                if (fracStr.length() == 1) {
                    ms = Long.parseLong(fracStr) * 100L;
                } else if (fracStr.length() == 2) {
                    ms = Long.parseLong(fracStr) * 10L;
                } else {
                    ms = Long.parseLong(fracStr.substring(0, 3));
                }
            }
            return (mins * 60_000L) + (secs * 1000L) + ms;
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    // =========================================================================
    // 5. NetEase YRC Parser (ABSOLUTE wordStartMs)
    // =========================================================================

    public static SyncedLyrics parseNetEaseYrc(
            String yrc,
            String trackKey,
            String title,
            String artist,
            String album,
            long durationMs) {
        if (yrc == null || yrc.trim().isEmpty()) {
            return null;
        }
        yrc = stripUtf8Bom(yrc);

        List<DraftLine> drafts = new ArrayList<>();
        boolean anyWordSynced = false;
        String[] lines = yrc.split("\\r?\\n");

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("{")) {
                continue;
            }
            Matcher lineMatcher = YRC_LINE_PATTERN.matcher(trimmed);
            if (!lineMatcher.matches()) {
                continue;
            }

            long lineStartMs;
            long lineDurMs;
            try {
                lineStartMs = Long.parseLong(lineMatcher.group(1));
                lineDurMs = Long.parseLong(lineMatcher.group(2));
            } catch (NumberFormatException ignored) {
                continue;
            }
            long lineEndMs = lineStartMs + Math.max(0L, lineDurMs);
            String body = lineMatcher.group(3);

            Matcher wordMatcher = YRC_WORD_PATTERN.matcher(body);
            List<RawToken> tokens = new ArrayList<>();
            StringBuilder lineTextBuf = new StringBuilder();
            int parenDepth = 0;

            while (wordMatcher.find()) {
                long absWordStartMs;
                long wordDurMs;
                try {
                    absWordStartMs = Long.parseLong(wordMatcher.group(1));
                    wordDurMs = Long.parseLong(wordMatcher.group(2));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                String tokenText = wordMatcher.group(3);
                if (tokenText == null || tokenText.isEmpty()) {
                    continue;
                }
                lineTextBuf.append(tokenText);

                boolean opensParen = containsOpenParen(tokenText);
                boolean tokenIsBg = parenDepth > 0 || opensParen;
                parenDepth = updateParenDepth(parenDepth, tokenText);

                tokens.add(new RawToken(
                        tokenText,
                        absWordStartMs,
                        absWordStartMs + Math.max(0L, wordDurMs),
                        tokenIsBg,
                        isWhitespaceOnly(tokenText)));
            }

            if (!tokens.isEmpty()) {
                String cleanText = collapseSpaces(lineTextBuf.toString());
                if (cleanText.isEmpty() || (lineStartMs < 600L && LEADING_CREDIT_LINE_PATTERN.matcher(cleanText).find())) {
                    continue;
                }
                boolean lineIsCjk = SyncedLyrics.containsCjkScript(cleanText);
                List<SyncedLyrics.WordSpan> merged = mergeSyllablesToWords(tokens, false, lineIsCjk);
                if (!merged.isEmpty()) {
                    anyWordSynced = true;
                    boolean lineBg = isEntirelyParenthetical(cleanText);
                    DraftLine dl = new DraftLine(
                            lineStartMs, Math.max(lineEndMs, merged.get(merged.size() - 1).endTimeMs),
                            cleanText, lineBg, false);
                    dl.words = merged;
                    drafts.add(dl);
                    continue;
                }
            }

            String fallbackText = collapseSpaces(body);
            if (!fallbackText.isEmpty()
                    && !(lineStartMs < 600L && LEADING_CREDIT_LINE_PATTERN.matcher(fallbackText).find())) {
                drafts.add(new DraftLine(lineStartMs, lineEndMs, fallbackText, isEntirelyParenthetical(fallbackText), false));
            }
        }

        if (drafts.isEmpty()) {
            return null;
        }
        List<SyncedLyrics.LyricLine> finalLines = finalizeDraftLines(drafts, durationMs);
        if (finalLines.isEmpty()) {
            return null;
        }
        SyncedLyrics.SyncLevel level = anyWordSynced
                ? SyncedLyrics.SyncLevel.WORD
                : SyncedLyrics.SyncLevel.LINE;
        return new SyncedLyrics(
                trackKey, title, artist, album, durationMs,
                level, SyncedLyrics.SourceProvider.NETEASE, false, finalLines);
    }

    // =========================================================================
    // 6. Plain Text Lyrics Parser
    // =========================================================================

    public static SyncedLyrics parsePlainText(
            String plain,
            long trackDurationMs,
            String trackKey,
            String title,
            String artist,
            String album,
            SyncedLyrics.SourceProvider source) {
        if (plain == null || plain.trim().isEmpty()) {
            return null;
        }

        List<String> nonEmpty = new ArrayList<>();
        String[] rawLines = plain.split("\\r?\\n");
        for (int i = 0; i < rawLines.length; i++) {
            String cleaned = collapseSpaces(rawLines[i]);
            if (!cleaned.isEmpty()) {
                nonEmpty.add(cleaned);
            }
        }
        if (nonEmpty.isEmpty()) {
            return null;
        }

        int count = nonEmpty.size();
        long startBaseMs;
        long perLineMs;
        if (trackDurationMs > 0L) {
            startBaseMs = Math.round(trackDurationMs * 0.05);
            long usableSpanMs = Math.max(count * 500L, Math.round(trackDurationMs * 0.90));
            perLineMs = Math.max(500L, usableSpanMs / count);
        } else {
            startBaseMs = 0L;
            perLineMs = DEFAULT_PLAIN_LINE_DURATION_MS;
        }

        List<SyncedLyrics.LyricLine> finalLines = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String text = nonEmpty.get(i);
            long lineStart = startBaseMs + (i * perLineMs);
            long lineEnd = lineStart + perLineMs;
            boolean isBgLine = isEntirelyParenthetical(text);
            List<SyncedLyrics.WordSpan> words = synthesizeWordsFromLine(text, lineStart, lineEnd, isBgLine);
            finalLines.add(new SyncedLyrics.LyricLine(i, lineStart, lineEnd, text, words, isBgLine));
        }

        return new SyncedLyrics(
                trackKey, title, artist, album, trackDurationMs,
                SyncedLyrics.SyncLevel.PLAIN,
                source != null ? source : SyncedLyrics.SourceProvider.NONE,
                false,
                finalLines);
    }

    // =========================================================================
    // Script-Aware Syllable-to-Word Merger & Proportional Word Synthesizer
    // =========================================================================

    /**
     * Script-aware syllable-to-word merger:
     * - When {@code lineIsCjk} is true (Japanese/Chinese/Korean): keeps each timed token as its
     *   own {@link SyncedLyrics.WordSpan} (never merging zero-space CJK spans into one giant blob).
     * - When {@code lineIsCjk} is false (Latin/Romanian/French/English/Arabic): merges contiguous
     *   tokens without intervening whitespace into one whole {@link SyncedLyrics.WordSpan}.
     */
    private static List<SyncedLyrics.WordSpan> mergeSyllablesToWords(
            List<RawToken> tokens, boolean defaultBg, boolean lineIsCjk) {
        List<SyncedLyrics.WordSpan> result = new ArrayList<>();
        if (tokens == null || tokens.isEmpty()) {
            return result;
        }

        StringBuilder buf = new StringBuilder();
        long curStart = 0L;
        long curEnd = 0L;
        boolean curBg = defaultBg;
        boolean prevEndedWithSpace = true;
        int parenDepth = 0;

        for (int i = 0; i < tokens.size(); i++) {
            RawToken tok = tokens.get(i);
            if (tok.text.isEmpty()) continue;

            if (tok.isSeparatorOnly || isWhitespaceOnly(tok.text)) {
                flushWordBuffer(buf, curStart, curEnd, curBg, result);
                prevEndedWithSpace = true;
                continue;
            }

            boolean startsWithSpace = Character.isWhitespace(tok.text.charAt(0));
            boolean endsWithSpace = Character.isWhitespace(tok.text.charAt(tok.text.length() - 1));
            String trimmedTok = tok.text.trim();
            if (trimmedTok.isEmpty()) {
                flushWordBuffer(buf, curStart, curEnd, curBg, result);
                prevEndedWithSpace = true;
                continue;
            }

            boolean tokenBg = tok.isBackground || defaultBg || parenDepth > 0 || containsOpenParen(trimmedTok);

            // CJK mode: preserve every timed <span> / token individually!
            if (lineIsCjk) {
                flushWordBuffer(buf, curStart, curEnd, curBg, result);
                parenDepth = updateParenDepth(parenDepth, trimmedTok);
                result.add(new SyncedLyrics.WordSpan(trimmedTok, tok.startMs, Math.max(tok.startMs, tok.endMs), false, tokenBg));
                prevEndedWithSpace = true;
                continue;
            }

            // Non-CJK token containing internal spaces -> split into individual words
            if (containsInternalWhitespace(trimmedTok)) {
                flushWordBuffer(buf, curStart, curEnd, curBg, result);
                List<SyncedLyrics.WordSpan> split = synthesizeWordsFromLine(
                        trimmedTok, tok.startMs, tok.endMs, tok.isBackground || defaultBg || parenDepth > 0);
                for (int s = 0; s < split.size(); s++) {
                    SyncedLyrics.WordSpan w = split.get(s);
                    boolean wBg = w.isBackgroundVocal || tok.isBackground || defaultBg || parenDepth > 0;
                    parenDepth = updateParenDepth(parenDepth, w.text);
                    result.add(new SyncedLyrics.WordSpan(w.text, w.startTimeMs, w.endTimeMs, false, wBg));
                }
                prevEndedWithSpace = endsWithSpace;
                continue;
            }

            boolean shouldStartNewWord = (buf.length() == 0)
                    || prevEndedWithSpace
                    || startsWithSpace
                    || (tokenBg != curBg);

            if (shouldStartNewWord) {
                flushWordBuffer(buf, curStart, curEnd, curBg, result);
                buf.append(trimmedTok);
                curStart = tok.startMs;
                curEnd = tok.endMs;
                curBg = tokenBg;
            } else {
                buf.append(trimmedTok);
                if (tok.startMs < curStart) curStart = tok.startMs;
                if (tok.endMs > curEnd) curEnd = tok.endMs;
                curBg = curBg || tokenBg;
            }

            parenDepth = updateParenDepth(parenDepth, trimmedTok);
            prevEndedWithSpace = endsWithSpace;
            if (endsWithSpace) {
                flushWordBuffer(buf, curStart, curEnd, curBg, result);
            }
        }

        flushWordBuffer(buf, curStart, curEnd, curBg, result);
        return result;
    }

    private static void flushWordBuffer(
            StringBuilder buf,
            long startMs,
            long endMs,
            boolean isBg,
            List<SyncedLyrics.WordSpan> out) {
        if (buf.length() == 0) return;
        String word = buf.toString().trim();
        buf.setLength(0);
        if (!word.isEmpty()) {
            out.add(new SyncedLyrics.WordSpan(word, startMs, Math.max(startMs, endMs), false, isBg));
        }
    }

    static List<SyncedLyrics.WordSpan> synthesizeWordsFromLine(
            String lineText, long lineStartMs, long lineEndMs, boolean lineIsBackground) {
        List<SyncedLyrics.WordSpan> words = new ArrayList<>();
        if (lineText == null) return words;
        String trimmed = lineText.trim();
        if (trimmed.isEmpty()) return words;

        String[] rawParts = trimmed.split("\\s+");
        List<String> parts = new ArrayList<>(rawParts.length);
        for (int i = 0; i < rawParts.length; i++) {
            String p = rawParts[i].trim();
            if (!p.isEmpty()) {
                parts.add(p);
            }
        }
        if (parts.isEmpty()) return words;

        long safeStart = Math.max(0L, lineStartMs);
        long safeEnd = Math.max(safeStart, lineEndMs);
        long totalSpan = safeEnd - safeStart;

        double[] weights = new double[parts.size()];
        double totalWeight = 0.0;
        for (int i = 0; i < parts.size(); i++) {
            String w = parts.get(i);
            double weight = Math.max(1.0, w.length());
            char last = w.charAt(w.length() - 1);
            if (last == ',' || last == ';' || last == ':' || last == '、' || last == '،') {
                weight += 0.4;
            } else if (last == '.' || last == '!' || last == '?' || last == '…' || last == '。' || last == '！' || last == '？') {
                weight += 0.75;
            }
            weights[i] = weight;
            totalWeight += weight;
        }
        if (totalWeight <= 0.0) totalWeight = parts.size();

        int parenDepth = 0;
        double accWeight = 0.0;
        long prevEnd = safeStart;

        for (int i = 0; i < parts.size(); i++) {
            String w = parts.get(i);
            boolean startsInsideBg = lineIsBackground || parenDepth > 0 || containsOpenParen(w);
            parenDepth = updateParenDepth(parenDepth, w);

            long wStart = (i == 0) ? safeStart : prevEnd;
            accWeight += weights[i];
            long wEnd = (i == parts.size() - 1)
                    ? safeEnd
                    : (safeStart + Math.round((accWeight / totalWeight) * totalSpan));
            if (wEnd < wStart) wEnd = wStart;
            prevEnd = wEnd;

            words.add(new SyncedLyrics.WordSpan(w, wStart, wEnd, true, startsInsideBg));
        }

        return words;
    }

    private static List<SyncedLyrics.LyricLine> finalizeDraftLines(
            List<DraftLine> drafts, long trackDurationMs) {
        Collections.sort(drafts, Comparator.comparingLong(d -> d.startMs));

        List<SyncedLyrics.LyricLine> result = new ArrayList<>(drafts.size());
        for (int i = 0; i < drafts.size(); i++) {
            DraftLine d = drafts.get(i);
            long start = Math.max(0L, d.startMs);
            long end = d.endMs;

            if (end <= start) {
                long nextStart = -1L;
                for (int j = i + 1; j < drafts.size(); j++) {
                    if (drafts.get(j).startMs > start) {
                        nextStart = drafts.get(j).startMs;
                        break;
                    }
                }
                if (nextStart > start) {
                    end = nextStart;
                } else if (trackDurationMs > start) {
                    end = trackDurationMs;
                } else {
                    end = start + DEFAULT_FINAL_LINE_DURATION_MS;
                }
            }

            List<SyncedLyrics.WordSpan> words = d.words;
            if (words == null || words.isEmpty()) {
                words = synthesizeWordsFromLine(d.text, start, end, d.isBackgroundLine);
            }

            boolean rtl = SyncedLyrics.containsRtlScript(d.text);
            boolean cjk = SyncedLyrics.containsCjkScript(d.text);
            result.add(new SyncedLyrics.LyricLine(
                    result.size(), start, end, d.text, words, d.isBackgroundLine, rtl, d.isChorus, cjk));
        }
        return result;
    }

    private static void inferMissingTokenEnds(List<RawToken> tokens, long fallbackLineEndMs) {
        for (int i = 0; i < tokens.size(); i++) {
            RawToken cur = tokens.get(i);
            if (cur.isSeparatorOnly || cur.endMs > cur.startMs) continue;
            long nextStart = fallbackLineEndMs;
            for (int j = i + 1; j < tokens.size(); j++) {
                if (!tokens.get(j).isSeparatorOnly && tokens.get(j).startMs >= cur.startMs) {
                    nextStart = tokens.get(j).startMs;
                    break;
                }
            }
            if (nextStart > cur.startMs) {
                tokens.set(i, new RawToken(cur.text, cur.startMs, nextStart, cur.isBackground, false));
            }
        }
    }

    private static boolean isWhitespaceOnly(String s) {
        if (s == null || s.isEmpty()) return true;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) return false;
        }
        return true;
    }

    private static boolean containsInternalWhitespace(String trimmed) {
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) return true;
        }
        return false;
    }

    private static String collapseSpaces(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder out = new StringBuilder(s.length());
        boolean inSpace = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!inSpace) {
                    out.append(' ');
                    inSpace = true;
                }
            } else {
                out.append(c);
                inSpace = false;
            }
        }
        int len = out.length();
        if (len > 0 && out.charAt(len - 1) == ' ') {
            out.setLength(len - 1);
        }
        return out.toString();
    }

    private static boolean containsOpenParen(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '（') return true;
        }
        return false;
    }

    private static int updateParenDepth(int depth, String s) {
        int d = depth;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '（') {
                d++;
            } else if (c == ')' || c == '）') {
                d = Math.max(0, d - 1);
            }
        }
        return d;
    }

    private static boolean isEntirelyParenthetical(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() < 2) return false;
        boolean startsParen = t.charAt(0) == '(' || t.charAt(0) == '（';
        boolean endsParen = t.charAt(t.length() - 1) == ')' || t.charAt(t.length() - 1) == '）';
        if (!startsParen || !endsParen) return false;
        int depth = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '(' || c == '（') depth++;
            else if (c == ')' || c == '）') depth--;
            if (depth == 0 && i < t.length() - 1) {
                return false;
            }
        }
        return depth == 0;
    }
}
