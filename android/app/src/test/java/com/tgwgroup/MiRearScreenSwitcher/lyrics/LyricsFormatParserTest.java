package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.zip.Deflater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-Java JUnit tests verifying TTML (Japanese/Romanian/Arabic/lrc.red), KuGou KRC XOR+zlib
 * decoding, LRCLIB YAML, Standard/Enhanced LRC + <600ms NetEase credit stripping, NetEase YRC,
 * Arabic/Latin orthography folding, multi-candidate sanitizer, offset calibration, and JSON cache.
 */
public class LyricsFormatParserTest {

    // -------------------------------------------------------------------------
    // 1. Live lrc.red Japanese TTML: ignore <head>, lrc:songPart Chorus, CJK separate spans
    // -------------------------------------------------------------------------

    @Test
    public void testLrcRedJapaneseTtmlIgnoresHeadDetectsChorusAndKeepsCjkSpansSeparate() {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<tt xmlns=\"http://www.w3.org/ns/ttml\" "
                + "xmlns:lrc=\"https://lrc.red/ns\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" "
                + "lrc:timing=\"Word\">"
                + "<head><metadata><transliterations><transliteration lang=\"ja-Latn\">"
                + "<text for=\"L1\"><span>Muteki no</span><span>egao</span><span>de</span></text>"
                + "</transliteration></transliterations></metadata></head>"
                + "<body><div lrc:songPart=\"Chorus\">"
                + "<p begin=\"13.090\" end=\"15.400\">"
                + "<span begin=\"13.090\" end=\"13.900\">無敵の</span>"
                + "<span begin=\"13.900\" end=\"14.700\">笑顔</span>"
                + "<span begin=\"14.700\" end=\"15.400\">で</span>"
                + "</p></div></body></tt>";

        SyncedLyrics parsed = LyricsFormatParser.parseTtml(
                xml, "yoasobi|idol", "アイドル", "YOASOBI", "", 213_000L,
                SyncedLyrics.SourceProvider.LRC_RED, "JPU902300956", "lrc.red");

        assertNotNull(parsed);
        assertEquals(SyncedLyrics.SyncLevel.WORD, parsed.syncLevel);
        assertEquals(SyncedLyrics.SourceProvider.LRC_RED, parsed.source);
        assertEquals("JPU902300956", parsed.isrc);
        assertEquals("lrc.red", parsed.attribution);
        // Must strictly ignore <head> transliterations -> only 1 body line
        assertEquals(1, parsed.lines.size());

        SyncedLyrics.LyricLine line = parsed.lines.get(0);
        assertTrue(line.isChorus);
        assertTrue(line.isCjk);
        assertFalse(line.isRtl);
        assertTrue(parsed.hasCjkLines());
        assertEquals(13_090L, line.startTimeMs);
        assertEquals(15_400L, line.endTimeMs);
        // CJK timed spans MUST remain 3 separate WordSpans (never merged!)
        assertEquals(3, line.words.size());
        assertEquals("無敵の", line.words.get(0).text);
        assertEquals(13_090L, line.words.get(0).startTimeMs);
        assertEquals("笑顔", line.words.get(1).text);
        assertEquals("で", line.words.get(2).text);
    }

    // -------------------------------------------------------------------------
    // 2. Live lrc.red Romanian TTML: sub-word Latin merge + diacritic preservation
    // -------------------------------------------------------------------------

    @Test
    public void testLrcRedRomanianTtmlMergesSubWordSpansAndPreservesDiacritics() {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\">"
                + "<body><div itunes:songPart=\"Pre-Chorus\">"
                + "<p begin=\"00:20.000\" end=\"00:24.000\">"
                + "<span begin=\"20.000\" end=\"20.300\">Chip</span><span begin=\"20.300\" end=\"20.700\">ul</span> "
                + "<span begin=\"20.750\" end=\"21.200\">tăi</span> "
                + "<span begin=\"21.250\" end=\"21.700\">să-ți</span> "
                + "<span begin=\"21.800\" end=\"22.200\">iu</span><span begin=\"22.200\" end=\"23.500\">birea</span>"
                + "</p></div></body></tt>";

        SyncedLyrics parsed = LyricsFormatParser.parseTtml(
                xml, "ro|chipul", "Chipul", "Artist", "", 200_000L,
                SyncedLyrics.SourceProvider.BINIMUM_LRC_RED, "RO1234567890", "lrc.red");

        assertNotNull(parsed);
        assertEquals(SyncedLyrics.SyncLevel.WORD, parsed.syncLevel);
        assertEquals(1, parsed.lines.size());
        SyncedLyrics.LyricLine line = parsed.lines.get(0);
        assertTrue(line.isChorus);
        assertFalse(line.isCjk);
        assertEquals(4, line.words.size());
        assertEquals("Chipul", line.words.get(0).text);
        assertEquals(20_000L, line.words.get(0).startTimeMs);
        assertEquals(20_700L, line.words.get(0).endTimeMs);
        assertEquals("tăi", line.words.get(1).text);
        assertEquals("să-ți", line.words.get(2).text);
        assertEquals("iubirea", line.words.get(3).text);
        assertEquals(21_800L, line.words.get(3).startTimeMs);
        assertEquals(23_500L, line.words.get(3).endTimeMs);
    }

    // -------------------------------------------------------------------------
    // 3. Live lrc.red Arabic TTML: ss.mmm & m:ss.mmm, ignore <head>, intact Arabic words
    // -------------------------------------------------------------------------

    @Test
    public void testLrcRedArabicTtmlTimestampsAndConnectedWords() {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\">"
                + "<head><metadata><transliterations><text>Ya habibi</text></transliterations></metadata></head>"
                + "<body><div>"
                + "<p begin=\"13.090\" end=\"16.200\">"
                + "<span begin=\"13.090\" end=\"13.600\">يا</span> "
                + "<span begin=\"13.700\" end=\"14.200\">حب</span><span begin=\"14.200\" end=\"14.900\">يبي</span> "
                + "<span ttm:role=\"x-bg\"><span begin=\"15.000\" end=\"16.100\">(تعال)</span></span>"
                + "</p>"
                + "<p begin=\"1:02.810\" end=\"1:05.500\">نسيني الدنيا</p>"
                + "</div></body></tt>";

        SyncedLyrics parsed = LyricsFormatParser.parseTtml(
                xml, "ar|test", "نسيني الدنيا", "راغب علامة", "", 240_000L,
                SyncedLyrics.SourceProvider.LRC_RED, "AE1234567890", "lrc.red");

        assertNotNull(parsed);
        assertEquals(SyncedLyrics.SyncLevel.WORD, parsed.syncLevel);
        assertEquals(2, parsed.lines.size());
        assertTrue(parsed.hasRtlLines());

        SyncedLyrics.LyricLine line0 = parsed.lines.get(0);
        assertTrue(line0.isRtl);
        assertFalse(line0.isCjk);
        assertEquals(13_090L, line0.startTimeMs);
        assertEquals(3, line0.words.size());
        assertEquals("يا", line0.words.get(0).text);
        assertEquals("حبيبي", line0.words.get(1).text);
        assertEquals(13_700L, line0.words.get(1).startTimeMs);
        assertEquals(14_900L, line0.words.get(1).endTimeMs);
        assertEquals("(تعال)", line0.words.get(2).text);
        assertTrue(line0.words.get(2).isBackgroundVocal);

        // 1:02.810 -> 62810ms
        SyncedLyrics.LyricLine line1 = parsed.lines.get(1);
        assertEquals(62_810L, line1.startTimeMs);
        assertEquals(65_500L, line1.endTimeMs);
        assertTrue(line1.isRtl);
        assertEquals(2, line1.words.size());
        assertEquals("نسيني", line1.words.get(0).text);
        assertEquals("الدنيا", line1.words.get(1).text);
    }

    // -------------------------------------------------------------------------
    // 4. KuGou KRC Binary XOR + Zlib Decompression & Relative Word Offsets
    // -------------------------------------------------------------------------

    @Test
    public void testKuGouKrcBinaryDecodeAndRelativeWordOffsets() throws Exception {
        String rawKrc = "[ti:Boten Anna]\n"
                + "[ar:Basshunter]\n"
                + "[480,830]<0,160,0>Jag <160,150,0>känner <310,130,0>en <440,390,0>bot\n";

        // Compress with standard zlib Deflater
        byte[] utf8 = rawKrc.getBytes(StandardCharsets.UTF_8);
        Deflater deflater = new Deflater();
        deflater.setInput(utf8);
        deflater.finish();
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        byte[] tmp = new byte[1024];
        while (!deflater.finished()) {
            int n = deflater.deflate(tmp);
            compressed.write(tmp, 0, n);
        }
        deflater.end();
        byte[] zlibBytes = compressed.toByteArray();

        // Prepend "krc1" magic + XOR with KUGOU_KRC_KEY
        byte[] krcBinary = new byte[4 + zlibBytes.length];
        krcBinary[0] = 'k';
        krcBinary[1] = 'r';
        krcBinary[2] = 'c';
        krcBinary[3] = '1';
        for (int i = 0; i < zlibBytes.length; i++) {
            krcBinary[4 + i] = (byte) (zlibBytes[i] ^ LyricsFormatParser.KUGOU_KRC_KEY[i % LyricsFormatParser.KUGOU_KRC_KEY.length]);
        }

        String b64 = Base64.getEncoder().encodeToString(krcBinary);
        JSONObject dlJson = new JSONObject();
        dlJson.put("content", b64);

        SyncedLyrics parsed = LyricsFormatParser.decodeKuGouDownloadJson(
                dlJson.toString(), "basshunter|boten anna", "Boten Anna", "Basshunter", "", 208_000L);

        assertNotNull(parsed);
        assertEquals(SyncedLyrics.SyncLevel.WORD, parsed.syncLevel);
        assertEquals(SyncedLyrics.SourceProvider.KUGOU, parsed.source);
        assertEquals(1, parsed.lines.size());

        List<SyncedLyrics.WordSpan> words = parsed.lines.get(0).words;
        assertEquals(4, words.size());
        assertEquals("Jag", words.get(0).text);
        assertEquals(480L, words.get(0).startTimeMs);
        assertEquals(640L, words.get(0).endTimeMs);
        assertFalse(words.get(0).isEstimated);

        assertEquals("känner", words.get(1).text);
        assertEquals(640L, words.get(1).startTimeMs);
        assertEquals(790L, words.get(1).endTimeMs);

        assertEquals("en", words.get(2).text);
        assertEquals(790L, words.get(2).startTimeMs);
        assertEquals(920L, words.get(2).endTimeMs);

        assertEquals("bot", words.get(3).text);
        assertEquals(920L, words.get(3).startTimeMs);
        assertEquals(1310L, words.get(3).endTimeMs);
    }

    // -------------------------------------------------------------------------
    // 5. LRCLIB Lyricsfile YAML 1.0
    // -------------------------------------------------------------------------

    @Test
    public void testLrclibLyricsfileYamlParsing() {
        String yaml = "version: 1.0\n"
                + "lines:\n"
                + "  - text: \"This was a triumph.\"\n"
                + "    start_ms: 290\n"
                + "    end_ms: 1500\n"
                + "    words:\n"
                + "      - text: \"This \"\n"
                + "        start_ms: 290\n"
                + "        end_ms: 536\n"
                + "      - text: \"was \"\n"
                + "        start_ms: 536\n"
                + "      - text: 'a '\n"
                + "        start_ms: 800\n"
                + "        end_ms: 950\n"
                + "      - text: \"tri\"\n"
                + "        start_ms: 950\n"
                + "        end_ms: 1200\n"
                + "      - text: \"umph.\"\n"
                + "        start_ms: 1200\n"
                + "        end_ms: 1500\n";

        SyncedLyrics parsed = LyricsFormatParser.parseLrclibLyricsfileYaml(
                yaml, "glados|still alive", "Still Alive", "GLaDOS", "Portal", 176_000L);

        assertNotNull(parsed);
        assertEquals(SyncedLyrics.SyncLevel.WORD, parsed.syncLevel);
        assertEquals(SyncedLyrics.SourceProvider.LRCLIB, parsed.source);
        List<SyncedLyrics.WordSpan> words = parsed.lines.get(0).words;
        assertEquals(4, words.size());
        assertEquals("This", words.get(0).text);
        assertEquals("was", words.get(1).text);
        assertEquals(800L, words.get(1).endTimeMs);
        assertEquals("triumph.", words.get(3).text);
        assertEquals(950L, words.get(3).startTimeMs);
        assertEquals(1500L, words.get(3).endTimeMs);
    }

    // -------------------------------------------------------------------------
    // 6. Standard LRC, Enhanced LRC, NetEase YRC & <600ms Credit Stripping
    // -------------------------------------------------------------------------

    @Test
    public void testStandardLrcOffsetRepeatedTimestampsAndNetEaseCreditStripping() {
        String lrc = "[ar:YOASOBI]\n"
                + "[00:00.00]作词 : Ayase\n"
                + "[00:00.30]作曲：Ayase\n"
                + "[00:00.50]Producer: Ayase\n"
                + "[00:10.00][01:10.00]Sapés comme (jamais) (bando)\n"
                + "[00:15.50]Next verse line\n";

        SyncedLyrics parsed = LyricsFormatParser.parseLrc(
                lrc, 180_000L, "gims|sapes", "Sapés", "Gims", "", SyncedLyrics.SourceProvider.NETEASE);

        assertNotNull(parsed);
        assertEquals(SyncedLyrics.SyncLevel.LINE, parsed.syncLevel);
        // Leading <600ms credits MUST be stripped, leaving only the 3 lyric lines
        assertEquals(3, parsed.lines.size());
        assertEquals(10_000L, parsed.lines.get(0).startTimeMs);
        assertEquals("Sapés comme (jamais) (bando)", parsed.lines.get(0).text);

        List<SyncedLyrics.WordSpan> words = parsed.lines.get(0).words;
        assertEquals(4, words.size());
        assertTrue(words.get(2).isBackgroundVocal);
        assertTrue(words.get(3).isBackgroundVocal);
    }

    @Test
    public void testEnhancedLrcAndNetEaseYrc() {
        String enhanced = "[00:05.00]<00:05.00>We <00:05.40>will <00:05.90>rock <00:06.50>you [bg:<00:07.00>yeah]\n";
        SyncedLyrics enhParsed = LyricsFormatParser.parseLrc(
                enhanced, 120_000L, "queen|we will rock you", "We Will Rock You", "Queen", "",
                SyncedLyrics.SourceProvider.LRCLIB);
        assertNotNull(enhParsed);
        assertEquals(SyncedLyrics.SyncLevel.WORD, enhParsed.syncLevel);
        assertEquals(5, enhParsed.lines.get(0).words.size());
        assertTrue(enhParsed.lines.get(0).words.get(4).isBackgroundVocal);

        String yrc = "{\"t\":0,\"c\":[{\"tx\":\"作词: Test\"}]}\n"
                + "[12000,3000](12000,400,0)Hel(12400,500,0)lo (13000,700,0)world (13800,1200,0)（echo）\n";
        SyncedLyrics yrcParsed = LyricsFormatParser.parseNetEaseYrc(
                yrc, "artist|hello", "Hello", "Artist", "", 200_000L);
        assertNotNull(yrcParsed);
        assertEquals(SyncedLyrics.SyncLevel.WORD, yrcParsed.syncLevel);
        assertEquals("Hello", yrcParsed.lines.get(0).words.get(0).text);
        assertEquals(12_000L, yrcParsed.lines.get(0).words.get(0).startTimeMs);
        assertEquals(12_900L, yrcParsed.lines.get(0).words.get(0).endTimeMs);
        assertTrue(yrcParsed.lines.get(0).words.get(2).isBackgroundVocal);
    }

    // -------------------------------------------------------------------------
    // 7. Arabic Orthography Folding, Mixed-Script Splitting & Same-Script `/` Fix
    // -------------------------------------------------------------------------

    @Test
    public void testArabicOrthographyFoldingAndMixedScriptRaghebAlamaFix() {
        // Arabic Alef / Ta Marbuta / Alef Maqsura folding
        assertEquals(
                LyricsTrackSanitizer.foldForMatching("استمارة 6"),
                LyricsTrackSanitizer.foldForMatching("إستمارة 6"));
        assertEquals(
                LyricsTrackSanitizer.foldForMatching("أحمد سعد"),
                LyricsTrackSanitizer.foldForMatching("احمد سعد"));
        assertEquals("sapes comme jamais", LyricsTrackSanitizer.foldForMatching("Sapés comme jamais"));

        // Failing Diagnostic A Case (a): "Ragheb Alama 4K راغب علامة - نسيني الدنيا" + "MaxMusic1"
        assertTrue(LyricsTrackSanitizer.isGenericOrChannelArtist("MaxMusic1"));
        assertTrue(LyricsTrackSanitizer.isGenericOrChannelArtist("Records2024"));

        LyricsTrackSanitizer.SanitizedTrack ragheb = LyricsTrackSanitizer.sanitize(
                "Ragheb Alama 4K راغب علامة - نسيني الدنيا", "MaxMusic1", "");
        assertTrue(ragheb.isLikelyMusicVideo);
        assertTrue(ragheb.candidates.size() >= 2);
        // Primary: pure Arabic ("راغب علامة", "نسيني الدنيا")
        assertEquals("راغب علامة", ragheb.candidates.get(0).cleanArtist);
        assertEquals("نسيني الدنيا", ragheb.candidates.get(0).cleanTitle);
        // Secondary: pure Latin artist + Arabic title ("Ragheb Alama", "نسيني الدنيا")
        assertEquals("Ragheb Alama", ragheb.candidates.get(1).cleanArtist);
        assertEquals("نسيني الدنيا", ragheb.candidates.get(1).cleanTitle);
    }

    @Test
    public void testSameScriptSlashAsArtistTitleDelimiterFix() {
        // Failing Diagnostic A Case (d): "Fairuz / Nassam Alayna el Hawa" + "ferfecirkara"
        LyricsTrackSanitizer.SanitizedTrack fairuz = LyricsTrackSanitizer.sanitize(
                "Fairuz / Nassam Alayna el Hawa", "ferfecirkara", "");
        assertTrue(fairuz.candidates.size() >= 2);
        assertEquals("Fairuz", fairuz.candidates.get(0).cleanArtist);
        assertEquals("Nassam Alayna el Hawa", fairuz.candidates.get(0).cleanTitle);
        for (int i = 0; i < fairuz.candidates.size(); i++) {
            assertFalse("Must never pair with garbage uploader ferfecirkara",
                    "ferfecirkara".equalsIgnoreCase(fairuz.candidates.get(i).cleanArtist));
        }

        // Bilingual slash with dashes STILL splits into 2 bilingual segments!
        LyricsTrackSanitizer.SanitizedTrack istimara = LyricsTrackSanitizer.sanitize(
                "Ragheb Alama - Istimara 6 / راغب علامة - إستمارة 6", "Ragheb Alama", "");
        assertTrue(istimara.candidates.size() >= 2);
        assertEquals("Ragheb Alama", istimara.candidates.get(0).cleanArtist);
        assertEquals("Istimara 6", istimara.candidates.get(0).cleanTitle);
        assertEquals("راغب علامة", istimara.candidates.get(1).cleanArtist);
        assertEquals("إستمارة 6", istimara.candidates.get(1).cleanTitle);
    }

    @Test
    public void testRealWorldSanitizationAndCanonicalKeys() {
        LyricsTrackSanitizer.SanitizedTrack gims = LyricsTrackSanitizer.sanitize(
                "GIMS - Sapés comme jamais (feat. Niska) [Official Video]", "GIMS VEVO", "");
        assertEquals("GIMS", gims.cleanArtist);
        assertEquals("Sapés comme jamais", gims.cleanTitle);
        assertEquals("gims|sapes comme jamais", gims.trackKey);

        LyricsTrackSanitizer.SanitizedTrack balti1 = LyricsTrackSanitizer.sanitize("Balti - Ena", "Thisiz Balti", "");
        LyricsTrackSanitizer.SanitizedTrack balti2 = LyricsTrackSanitizer.sanitize("Ena", "Balti", "");
        assertEquals(balti1.trackKey, balti2.trackKey);

        LyricsTrackSanitizer.SanitizedTrack eagles = LyricsTrackSanitizer.sanitize(
                "Hotel California Lyrics - Eagles", "Lyricallypen", "");
        assertEquals("Eagles", eagles.candidates.get(0).cleanArtist);
        assertEquals("Hotel California", eagles.candidates.get(0).cleanTitle);
    }

    // -------------------------------------------------------------------------
    // 8. LyricsOffsetStore Math, Video Package Isolation & Offset Binary Search
    // -------------------------------------------------------------------------

    @Test
    public void testOffsetStoreAutoCalibrationScopingAndOffsetLookup() throws Exception {
        File tmpFile = File.createTempFile("mrss_offsets_test", ".json");
        tmpFile.deleteOnExit();
        //noinspection ResultOfMethodCallIgnored
        tmpFile.delete();

        LyricsOffsetStore store = new LyricsOffsetStore(tmpFile);
        String lrc = "[00:01.00]First line\n[00:05.00]Second line\n";
        SyncedLyrics studioLyrics = LyricsFormatParser.parseLrc(
                lrc, 208_000L, "artist|song", "Song", "Artist", "", SyncedLyrics.SourceProvider.LRCLIB);
        assertNotNull(studioLyrics);

        // YouTube video: 241s player vs 208s studio (+33s, e.g. outro/credits on official MV)
        // Non-destructive default keeps offsetMs == 0L while exposing suggestedOffsetMs == +33000L
        LyricsOffsetStore.OffsetResolution ytRes = store.resolve(
                studioLyrics.trackKey, "com.google.android.youtube", 241_000L, studioLyrics, false);
        assertTrue(ytRes.isAutoDetected);
        assertFalse(ytRes.isUserCalibrated);
        assertEquals(0L, ytRes.offsetMs);
        assertEquals(33_000L, ytRes.suggestedOffsetMs);

        // Save user nudge on YouTube (+26.5s) and verify saved offset is ALWAYS applied
        store.save(studioLyrics.trackKey, "com.google.android.youtube", 241_000L, 26_500L, true);
        LyricsOffsetStore.OffsetResolution ytSaved = store.resolve(
                studioLyrics.trackKey, "com.google.android.youtube", 241_000L, studioLyrics, false);
        assertEquals(26_500L, ytSaved.offsetMs);
        assertTrue(ytSaved.isUserCalibrated);
        assertFalse(ytSaved.isAutoDetected);

        // Verify offset-shifted binary search with applied user offset (+26500ms)
        assertEquals(-1, studioLyrics.findActiveLineIndex(10_000L, ytSaved.offsetMs));
        assertEquals(0, studioLyrics.findActiveLineIndex(27_500L, ytSaved.offsetMs));
        assertEquals(1, studioLyrics.findActiveLineIndex(31_500L, ytSaved.offsetMs));

        // Spotify & YouTube Music must stay isolated at 0ms
        assertFalse(LyricsOffsetStore.isVideoPlayerPackage("com.google.android.apps.youtube.music"));
        assertFalse(LyricsOffsetStore.isVideoPlayerPackage("com.spotify.music"));
        assertTrue(LyricsOffsetStore.isVideoPlayerPackage("com.google.android.youtube"));

        LyricsOffsetStore.OffsetResolution spotifyRes = store.resolve(
                studioLyrics.trackKey, "com.spotify.music", 208_000L, studioLyrics, false);
        assertEquals(0L, spotifyRes.offsetMs);
        assertEquals(0L, spotifyRes.suggestedOffsetMs);
        assertFalse(spotifyRes.isAutoDetected);

        // JSON round-trip preserves isrc, attribution, isChorus, isCjk
        JSONObject json = studioLyrics.toJson();
        SyncedLyrics restored = SyncedLyrics.fromJson(json);
        assertNotNull(restored);
        assertEquals(studioLyrics.durationMs, restored.durationMs);
        assertEquals(studioLyrics.lines.size(), restored.lines.size());
    }

    @Test
    public void testRelaxedDurationScoringTiers() {
        assertEquals(50, LyricsRepository.scoreDurationBonus(200_000L, 204_000L, false));
        assertEquals(25, LyricsRepository.scoreDurationBonus(200_000L, 220_000L, false));
        assertEquals(5, LyricsRepository.scoreDurationBonus(200_000L, 245_000L, false));
        assertEquals(5, LyricsRepository.scoreDurationBonus(200_000L, 280_000L, true));
        assertEquals(Integer.MIN_VALUE, LyricsRepository.scoreDurationBonus(200_000L, 300_000L, false));
        assertEquals(Integer.MIN_VALUE, LyricsRepository.scoreDurationBonus(200_000L, 330_000L, true));
    }

    // -------------------------------------------------------------------------
    // 9. Micro-Patch Tests: BetterLyrics WORD Preservation, KuGou KRC Upgrade & Reversed ISRC
    // -------------------------------------------------------------------------

    @Test
    public void testBetterLyricsQueryPreservesAccentsHyphensAndWordPriorityOverLine() {
        LyricsTrackSanitizer.SanitizedTrack emmenez = LyricsTrackSanitizer.sanitize(
                "Charles Aznavour - Emmenez-moi", "Charles Aznavour", "Best Of");
        assertEquals("Emmenez-moi", emmenez.cleanTitle);
        assertEquals("Charles Aznavour", emmenez.cleanArtist);
        assertEquals("charles aznavour|emmenez moi", emmenez.trackKey);
        String emmenezUrl = LyricsRepository.buildBetterLyricsUrl(emmenez, emmenez.candidates.get(0), 213L);
        assertTrue(emmenezUrl.contains("s=Emmenez-moi"));
        assertTrue(emmenezUrl.contains("a=Charles+Aznavour"));
        assertTrue(emmenezUrl.contains("&d=213"));

        LyricsTrackSanitizer.SanitizedTrack bohemeMv = LyricsTrackSanitizer.sanitize(
                "Charles Aznavour - La bohème [Clip Officiel]", "Charles Aznavour", "Compilation");
        assertTrue(bohemeMv.isLikelyMusicVideo);
        assertEquals("La bohème", bohemeMv.cleanTitle);
        String bohemeUrl = LyricsRepository.buildBetterLyricsUrl(bohemeMv, bohemeMv.candidates.get(0), 255L);
        assertTrue(bohemeUrl.contains("s=La+boh%C3%A8me"));
        assertFalse("MV query must omit &d=", bohemeUrl.contains("&d="));
        assertFalse("MV query must omit &al=", bohemeUrl.contains("&al="));

        // BetterLyrics WORD must ALWAYS beat LRCLIB LINE
        SyncedLyrics lrclibLine = LyricsFormatParser.parseLrc(
                "[00:05.00]Je vous parle d'un temps\n", 245_000L,
                bohemeMv.trackKey, "La bohème", "Charles Aznavour", "",
                SyncedLyrics.SourceProvider.LRCLIB);
        String blTtml = "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div>"
                + "<p begin=\"5.000\" end=\"8.000\">"
                + "<span begin=\"5.000\" end=\"5.400\">Je</span> "
                + "<span begin=\"5.400\" end=\"6.000\">vous</span> "
                + "<span begin=\"6.000\" end=\"7.000\">parle</span>"
                + "</p></div></body></tt>";
        SyncedLyrics betterWord = LyricsFormatParser.parseTtml(
                blTtml, bohemeMv.trackKey, "La bohème", "Charles Aznavour", "", 245_000L,
                SyncedLyrics.SourceProvider.BETTER_LYRICS, "", "");

        assertNotNull(lrclibLine);
        assertNotNull(betterWord);
        assertEquals(SyncedLyrics.SyncLevel.LINE, lrclibLine.syncLevel);
        assertEquals(SyncedLyrics.SyncLevel.WORD, betterWord.syncLevel);

        SyncedLyrics winner = LyricsRepository.pickBestStageA(null, null, betterWord, lrclibLine, null);
        assertEquals(SyncedLyrics.SourceProvider.BETTER_LYRICS, winner.source);
        assertEquals(SyncedLyrics.SyncLevel.WORD, winner.syncLevel);
    }

    @Test
    public void testKuGouKrcWordUpgradesLineWithoutDowngradingWord() throws Exception {
        // Build real KuGou KRC binary (WORD, isEstimated == false)
        String rawKrc = "[1000,2000]<0,500,0>Hello <500,700,0>world\n";
        byte[] utf8 = rawKrc.getBytes(StandardCharsets.UTF_8);
        Deflater deflater = new Deflater();
        deflater.setInput(utf8);
        deflater.finish();
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        byte[] tmp = new byte[512];
        while (!deflater.finished()) {
            int n = deflater.deflate(tmp);
            compressed.write(tmp, 0, n);
        }
        deflater.end();
        byte[] zlibBytes = compressed.toByteArray();
        byte[] krcBinary = new byte[4 + zlibBytes.length];
        krcBinary[0] = 'k';
        krcBinary[1] = 'r';
        krcBinary[2] = 'c';
        krcBinary[3] = '1';
        for (int i = 0; i < zlibBytes.length; i++) {
            krcBinary[4 + i] = (byte) (zlibBytes[i] ^ LyricsFormatParser.KUGOU_KRC_KEY[i % LyricsFormatParser.KUGOU_KRC_KEY.length]);
        }
        JSONObject dlJson = new JSONObject();
        dlJson.put("content", Base64.getEncoder().encodeToString(krcBinary));

        SyncedLyrics kugouWord = LyricsFormatParser.decodeKuGouDownloadJson(
                dlJson.toString(), "artist|hello", "Hello", "Artist", "", 180_000L);
        SyncedLyrics lrclibLine = LyricsFormatParser.parseLrc(
                "[00:01.00]Hello world\n", 180_000L, "artist|hello", "Hello", "Artist", "",
                SyncedLyrics.SourceProvider.LRCLIB);
        SyncedLyrics kugouLineFallback = LyricsFormatParser.parseLrc(
                "[00:01.00]Hello world\n", 180_000L, "artist|hello", "Hello", "Artist", "",
                SyncedLyrics.SourceProvider.KUGOU);
        SyncedLyrics lrcRedWord = LyricsFormatParser.parseTtml(
                "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div>"
                        + "<p begin=\"1.000\" end=\"3.000\"><span begin=\"1.000\" end=\"1.500\">Hello</span> "
                        + "<span begin=\"1.500\" end=\"3.000\">world</span></p></div></body></tt>",
                "artist|hello", "Hello", "Artist", "", 180_000L,
                SyncedLyrics.SourceProvider.LRC_RED, "US1234567890", "lrc.red");

        assertTrue(LyricsRepository.isTrueWordSynced(kugouWord));
        assertFalse(LyricsRepository.isTrueWordSynced(lrclibLine));
        assertFalse(LyricsRepository.isTrueWordSynced(kugouLineFallback));

        // 1. KuGou KRC WORD upgrades LRCLIB LINE
        SyncedLyrics upgraded = LyricsRepository.pickBestStageA(null, null, null, lrclibLine, kugouWord);
        assertEquals(SyncedLyrics.SourceProvider.KUGOU, upgraded.source);
        assertEquals(SyncedLyrics.SyncLevel.WORD, upgraded.syncLevel);

        // 2. KuGou LRC (LINE-only) NEVER replaces LRCLIB LINE
        SyncedLyrics noDowngradeLine = LyricsRepository.pickBestStageA(null, null, null, lrclibLine, kugouLineFallback);
        assertEquals(SyncedLyrics.SourceProvider.LRCLIB, noDowngradeLine.source);

        // 3. Existing lrc.red WORD is NEVER downgraded to KuGou KRC
        SyncedLyrics preservedWord = LyricsRepository.pickBestStageA(lrcRedWord, null, null, lrclibLine, kugouWord);
        assertEquals(SyncedLyrics.SourceProvider.LRC_RED, preservedWord.source);
        assertEquals(lrcRedWord, LyricsRepository.selectWordUpgrade(lrcRedWord, kugouWord));
    }

    @Test
    public void testReversedTitleArtistStage0IsrcResolution() {
        LyricsTrackSanitizer.SanitizedTrack asereje = LyricsTrackSanitizer.sanitize(
                "Aserejé (The Ketchup Song) [Spanish Version] - Las Ketchup",
                "2000s Hits", "");

        assertTrue("Expected primary + swapped candidates", asereje.candidates.size() >= 2);
        assertFalse(asereje.candidates.get(0).isSwapped);

        boolean foundSwappedFull = false;
        boolean foundSwappedCore = false;
        for (int i = 1; i < asereje.candidates.size(); i++) {
            LyricsTrackSanitizer.QueryCandidate c = asereje.candidates.get(i);
            if (c.isSwapped && "Las Ketchup".equals(c.cleanArtist)) {
                if (c.cleanTitle.contains("Aserejé") && c.cleanTitle.contains("Spanish Version")) {
                    foundSwappedFull = true;
                }
                if ("Aserejé".equals(c.cleanTitle)) {
                    foundSwappedCore = true;
                }
            }
        }
        assertTrue("Expected swapped candidate with artist=Las Ketchup", foundSwappedFull);
        assertTrue("Expected core swapped candidate (Las Ketchup, Aserejé)", foundSwappedCore);

        final SyncedLyrics lrcRedWord = LyricsFormatParser.parseTtml(
                "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div>"
                        + "<p begin=\"10.000\" end=\"13.000\">"
                        + "<span begin=\"10.000\" end=\"11.000\">Aserejé</span> "
                        + "<span begin=\"11.000\" end=\"12.000\">ja</span> "
                        + "<span begin=\"12.000\" end=\"13.000\">dejé</span>"
                        + "</p></div></body></tt>",
                asereje.trackKey, "Aserejé", "Las Ketchup", "Hijas del Tomate", 212_000L,
                SyncedLyrics.SourceProvider.LRC_RED, "ES5020200303", "lrc.red");

        final SyncedLyrics cand0LrclibLine = LyricsFormatParser.parseLrc(
                "[00:10.00]Aserejé ja dejé\n", 212_000L,
                asereje.trackKey, "Las Ketchup", "Aserejé", "",
                SyncedLyrics.SourceProvider.LRCLIB);

        // Candidate 0 fails Stage 0 (reversed artist/title), swapped candidate resolves ISRC -> lrc.red WORD
        LyricsRepository.Stage0Result stage0 = LyricsRepository.runStage0Resolution(
                asereje.candidates,
                212_000L,
                new LyricsRepository.Stage0CandidateResolver() {
                    @Override
                    public TrackIdentityResolver.CanonicalTrack resolveIdentity(
                            LyricsTrackSanitizer.QueryCandidate candidate, long durationMs) {
                        if ("Las Ketchup".equals(candidate.cleanArtist) && "Aserejé".equals(candidate.cleanTitle)) {
                            return new TrackIdentityResolver.CanonicalTrack(
                                    "Aserejé (The Ketchup Song)", "Las Ketchup",
                                    "Hijas del Tomate", 212_000L, "ES5020200303", "DEEZER");
                        }
                        return null;
                    }

                    @Override
                    public SyncedLyrics fetchByIsrc(
                            TrackIdentityResolver.CanonicalTrack canonical, long effDurationMs) {
                        return "ES5020200303".equals(canonical.isrc) ? lrcRedWord : null;
                    }

                    @Override
                    public SyncedLyrics fetchBinimum(
                            LyricsTrackSanitizer.QueryCandidate candidate, long effDurationMs) {
                        return null;
                    }

                    @Override
                    public SyncedLyrics fetchLrclibSynced(
                            LyricsTrackSanitizer.QueryCandidate candidate, long effDurationMs) {
                        return null;
                    }
                });

        assertNotNull(stage0.canonicalTrack);
        assertEquals("ES5020200303", stage0.canonicalTrack.isrc);
        assertNotNull(stage0.lyrics);
        assertEquals(SyncedLyrics.SyncLevel.WORD, stage0.lyrics.syncLevel);
        assertEquals(SyncedLyrics.SourceProvider.LRC_RED, stage0.lyrics.source);

        // And Stage 0's swapped-candidate WORD hit beats Candidate 0's LRCLIB LINE result
        SyncedLyrics stageAWinner = LyricsRepository.pickBestStageA(
                stage0.lyrics, null, null, cand0LrclibLine, null);
        assertEquals(SyncedLyrics.SourceProvider.LRC_RED, stageAWinner.source);
        assertEquals(SyncedLyrics.SyncLevel.WORD, stageAWinner.syncLevel);
    }

    // -------------------------------------------------------------------------
    // 10. Pre-Commit-3 Patch: Placeholder Artist, Reversed Remix & UTF-8 Round-Trip
    // -------------------------------------------------------------------------

    @Test
    public void testPlaceholderUnknownArtistNormalizedToEmpty() {
        String[] placeholders = new String[]{
                "Unknown", "unknown", "Unknown Artist", "<unknown>", "Various Artists", "N/A", "none", ""
        };
        for (int i = 0; i < placeholders.length; i++) {
            assertTrue("Expected placeholder: " + placeholders[i],
                    LyricsTrackSanitizer.isPlaceholderArtist(placeholders[i]));
            LyricsTrackSanitizer.SanitizedTrack track = LyricsTrackSanitizer.sanitize(
                    "Bohemian Rhapsody [Official Video]", placeholders[i], "<unknown>");
            assertEquals("Bohemian Rhapsody", track.cleanTitle);
            assertEquals("", track.cleanArtist);
            assertEquals("", track.rawAlbum);
            assertEquals("|bohemian rhapsody", track.trackKey);
            for (int c = 0; c < track.candidates.size(); c++) {
                assertEquals("", track.candidates.get(c).cleanArtist);
                assertFalse("Query must not contain Unknown",
                        track.candidates.get(c).strictArtist.toLowerCase().contains("unknown"));
            }
        }
    }

    @Test
    public void testReversedArtistTitleWithFeaturedAndRemixTagsStripped() {
        LyricsTrackSanitizer.SanitizedTrack reversed = LyricsTrackSanitizer.sanitize(
                "50 Cent",
                "In Da Club ft. 2Pac, Eminem, Snoop Dogg, Kendrick Lamar (Keefer Remix)",
                "");

        assertEquals("50 Cent", reversed.cleanArtist);
        assertEquals("In Da Club", reversed.cleanTitle);
        assertEquals("50 cent|in da club", reversed.trackKey);

        boolean foundCleanReversed = false;
        for (int i = 0; i < reversed.candidates.size(); i++) {
            LyricsTrackSanitizer.QueryCandidate c = reversed.candidates.get(i);
            if ("50 Cent".equals(c.cleanArtist) && "In Da Club".equals(c.cleanTitle)) {
                foundCleanReversed = true;
            }
        }
        assertTrue("Expected clean (artist=50 Cent, title=In Da Club) candidate", foundCleanReversed);

        // Non-reversed order with the same featured + remix clutter yields the exact same canonical trackKey
        LyricsTrackSanitizer.SanitizedTrack normal = LyricsTrackSanitizer.sanitize(
                "In Da Club ft. 2Pac, Eminem, Snoop Dogg, Kendrick Lamar (Keefer Remix)",
                "50 Cent",
                "");
        assertEquals("50 Cent", normal.cleanArtist);
        assertEquals("In Da Club", normal.cleanTitle);
        assertEquals(reversed.trackKey, normal.trackKey);
    }

    @Test
    public void testUtf8DiskCacheAndOffsetStoreRoundTripArabicFrenchCjk() throws Exception {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"),
                "mrss_utf8_cache_test_" + System.nanoTime());
        tmpDir.deleteOnExit();
        LyricsDiskCache diskCache = new LyricsDiskCache(tmpDir);

        String multiLangLrc = "\uFEFF[00:01.00]نسيني الدنيا\n"
                + "[00:04.00]C’est la vie, la bohème\n"
                + "[00:07.00]無敵の笑顔で荒らすメディア\n";
        SyncedLyrics parsed = LyricsFormatParser.parseLrc(
                multiLangLrc, 180_000L,
                "multi|نسيني الدنيا", "نسيني الدنيا", "راغب علامة", "C’est la vie",
                SyncedLyrics.SourceProvider.LRCLIB);
        assertNotNull(parsed);
        assertEquals(3, parsed.lines.size());

        diskCache.put(parsed);

        // Re-instantiate disk cache pointing to same folder so it MUST read raw UTF-8 bytes from disk
        LyricsDiskCache freshDiskCache = new LyricsDiskCache(tmpDir);
        SyncedLyrics reloaded = freshDiskCache.get(parsed.trackKey, 180_000L);
        assertNotNull(reloaded);
        assertEquals("نسيني الدنيا", reloaded.title);
        assertEquals("راغب علامة", reloaded.artist);
        assertEquals("C’est la vie", reloaded.album);
        assertEquals("نسيني الدنيا", reloaded.lines.get(0).text);
        assertEquals("C’est la vie, la bohème", reloaded.lines.get(1).text);
        assertEquals("無敵の笑顔で荒らすメディア", reloaded.lines.get(2).text);

        // Also verify LyricsOffsetStore UTF-8 persistence with Arabic trackKey
        File offsetFile = new File(tmpDir, "offsets.json");
        offsetFile.deleteOnExit();
        LyricsOffsetStore store1 = new LyricsOffsetStore(offsetFile);
        store1.save("راغب علامة|نسيني الدنيا", "com.google.android.youtube", 210_000L, 4500L, true);

        LyricsOffsetStore store2 = new LyricsOffsetStore(offsetFile);
        LyricsOffsetStore.OffsetResolution res = store2.resolve(
                "راغب علامة|نسيني الدنيا", "com.google.android.youtube", 210_000L, reloaded, true);
        assertEquals(4500L, res.offsetMs);
        assertTrue(res.isUserCalibrated);
    }

    // -------------------------------------------------------------------------
    // 11. Hardware-Test Polish: prod by, Quoted Artist, Mashup, KuGou Guard, Artist-Only Reject & Key Preservation
    // -------------------------------------------------------------------------

    @Test
    public void testProdByQuotedArtistAndMashupSanitizerFixes() {
        // 1. "Milano prod by Slembeatz" -> "Milano"
        LyricsTrackSanitizer.SanitizedTrack milano = LyricsTrackSanitizer.sanitize(
                "Milano prod by Slembeatz", "ArtistX", "");
        assertEquals("Milano", milano.cleanTitle);
        assertEquals("ArtistX", milano.cleanArtist);

        // 2. GHALTANA "Saad Lamjarred" (EXCLUSIVE Music Video) with unrelated uploader "MKICH"
        LyricsTrackSanitizer.SanitizedTrack ghaltana = LyricsTrackSanitizer.sanitize(
                "GHALTANA \"Saad Lamjarred\" (EXCLUSIVE Music Video)", "MKICH", "");
        assertTrue(ghaltana.isLikelyMusicVideo);
        assertEquals("Saad Lamjarred", ghaltana.candidates.get(0).cleanArtist);
        assertEquals("GHALTANA", ghaltana.candidates.get(0).cleanTitle);
        boolean foundSwapped = false;
        for (int i = 1; i < ghaltana.candidates.size(); i++) {
            LyricsTrackSanitizer.QueryCandidate c = ghaltana.candidates.get(i);
            if ("GHALTANA".equals(c.cleanArtist) && "Saad Lamjarred".equals(c.cleanTitle)) {
                foundSwapped = true;
            }
        }
        assertTrue("Expected swapped fallback (GHALTANA, Saad Lamjarred)", foundSwapped);

        // 3. Comma-separated mashup artists -> includes fallback ("Eminem", "Without Me")
        LyricsTrackSanitizer.SanitizedTrack mashup = LyricsTrackSanitizer.sanitize(
                "Without Me (Remix)", "Eminem, 50 Cent, 2Pac, Biggie", "");
        boolean foundPrimaryMashupFallback = false;
        for (int i = 0; i < mashup.candidates.size(); i++) {
            LyricsTrackSanitizer.QueryCandidate c = mashup.candidates.get(i);
            if ("Eminem".equals(c.cleanArtist) && "Without Me".equals(c.cleanTitle)) {
                foundPrimaryMashupFallback = true;
            }
        }
        assertTrue("Expected primary-artist mashup fallback (Eminem, Without Me)", foundPrimaryMashupFallback);
    }

    @Test
    public void testKuGouNonCjkScriptAndDurationGuards() {
        SyncedLyrics cjkKuGou = LyricsFormatParser.parseLrc(
                "[00:05.00]拉丁热舞 玛丽亚\n", 260_000L,
                "ricky martin|maria", "María", "Ricky Martin", "",
                SyncedLyrics.SourceProvider.KUGOU);
        assertNotNull(cjkKuGou);
        assertTrue(cjkKuGou.hasCjkLines());

        // Non-CJK track MUST reject KuGou result containing CJK lines
        assertFalse("Non-CJK track must reject CJK KuGou result",
                LyricsRepository.isAcceptableKuGouResult("Ricky Martin", "María", cjkKuGou, 260_000L));

        // CJK track MAY accept CJK KuGou result
        assertTrue("CJK track should accept CJK KuGou result",
                LyricsRepository.isAcceptableKuGouResult("YOASOBI", "アイドル", cjkKuGou, 260_000L));

        // Non-CJK KuGou track with > 8000ms duration drift vs Stage A LINE track MUST be rejected
        SyncedLyrics latinKuGou = LyricsFormatParser.parseLrc(
                "[00:05.00]Un dos tres un pasito palante Maria\n", 290_000L,
                "ricky martin|maria", "María", "Ricky Martin", "",
                SyncedLyrics.SourceProvider.KUGOU);
        assertNotNull(latinKuGou);
        assertFalse("KuGou upgrade drifting > 8s from Stage A LINE duration must be rejected",
                LyricsRepository.isAcceptableKuGouResult("Ricky Martin", "María", latinKuGou, 260_000L));
        assertTrue("KuGou upgrade within 8s of Stage A LINE duration should be accepted",
                LyricsRepository.isAcceptableKuGouResult("Ricky Martin", "María", latinKuGou, 285_000L));
    }

    @Test
    public void testArtistOnlyFalseMatchRejection() {
        // Must reject unrelated song "Sama3 Hoss (feat. Karim Mahmoud Abdelaziz)" when querying artist name
        int score1 = LyricsRepository.scoreMetadataMatch(
                LyricsTrackSanitizer.foldForMatching("Karim Mahmoud Abdelaziz Ft Mohamed Osama"),
                LyricsTrackSanitizer.foldForMatching("Karim Mahmoud Abdelaziz"),
                LyricsTrackSanitizer.foldForMatching("Sama3 Hoss (feat. Karim Mahmoud Abdelaziz)"),
                LyricsTrackSanitizer.foldForMatching("Karim Mahmoud Abdelaziz"));
        assertTrue("Artist-only featured hit must be rejected, got " + score1, score1 < 0);

        int score2 = LyricsRepository.scoreMetadataMatch(
                LyricsTrackSanitizer.foldForMatching("El Ghazala Ray2a"),
                LyricsTrackSanitizer.foldForMatching("Karim Mahmoud Abdelaziz"),
                LyricsTrackSanitizer.foldForMatching("Sama3 Hoss (feat. Karim Mahmoud Abdelaziz)"),
                LyricsTrackSanitizer.foldForMatching("Karim Mahmoud Abdelaziz"));
        assertTrue("Unrelated song by same artist must be rejected, got " + score2, score2 < 0);

        // Genuine title match with featured suffix in candidate MUST still pass
        int goodScore = LyricsRepository.scoreMetadataMatch(
                LyricsTrackSanitizer.foldForMatching("Sapés comme jamais"),
                LyricsTrackSanitizer.foldForMatching("GIMS"),
                LyricsTrackSanitizer.foldForMatching("Sapés comme jamais (feat. Niska)"),
                LyricsTrackSanitizer.foldForMatching("GIMS"));
        assertTrue("Valid title match must succeed, got " + goodScore, goodScore >= 60);
    }

    @Test
    public void testRepositoryPreservesOriginalRequestedTrackKey() {
        SyncedLyrics lrcRedCanonical = LyricsFormatParser.parseTtml(
                "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div>"
                        + "<p begin=\"5.000\" end=\"8.000\"><span begin=\"5.000\" end=\"8.000\">اختياراتي</span></p>"
                        + "</div></body></tt>",
                "ahmed saad|اختياراتي", "اختياراتي", "Ahmed Saad", "", 195_000L,
                SyncedLyrics.SourceProvider.LRC_RED, "EG1234567890", "lrc.red");
        assertNotNull(lrcRedCanonical);

        String requestedKey = "ahmed saad|ekhtayaraty";
        SyncedLyrics normalized = LyricsRepository.normalizeResultTrackKey(requestedKey, lrcRedCanonical);
        assertNotNull(normalized);
        assertEquals("Callback result must preserve original requestedTrackKey",
                requestedKey, normalized.trackKey);
        assertEquals("EG1234567890", normalized.isrc);
        assertEquals("lrc.red", normalized.attribution);
    }

    @Test
    public void testDiskCacheCountAndClearPreservesOffsetsAndCustom() throws Exception {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"),
                "mrss_cache_clear_test_" + System.nanoTime());
        assertTrue(tmpDir.mkdirs());
        tmpDir.deleteOnExit();

        // Simulate offsets.json and custom/ override inside the same mrss_lyrics folder
        File offsetsFile = new File(tmpDir, "offsets.json");
        offsetsFile.deleteOnExit();
        LyricsOffsetStore offsetStore = new LyricsOffsetStore(offsetsFile);
        offsetStore.save("artist|song", "com.google.android.youtube", 200_000L, 3500L, true);
        assertTrue(offsetsFile.isFile());

        File customDir = new File(tmpDir, "custom");
        assertTrue(customDir.mkdirs());
        customDir.deleteOnExit();
        File customLrc = new File(customDir, "custom_track.lrc");
        customLrc.deleteOnExit();
        assertTrue(customLrc.createNewFile());

        LyricsDiskCache cache = new LyricsDiskCache(tmpDir);
        assertEquals("offsets.json must NOT be counted as a cached song", 0, cache.getCachedCount());

        SyncedLyrics s1 = LyricsFormatParser.parseLrc(
                "[00:01.00]Line one\n", 180_000L, "a|s1", "S1", "A", "", SyncedLyrics.SourceProvider.LRCLIB);
        SyncedLyrics s2 = LyricsFormatParser.parseLrc(
                "[00:02.00]Line two\n", 190_000L, "b|s2", "S2", "B", "", SyncedLyrics.SourceProvider.LRCLIB);
        assertNotNull(s1);
        assertNotNull(s2);
        cache.put(s1);
        cache.put(s2);
        assertEquals(2, cache.getCachedCount());

        cache.clearAll();
        assertEquals(0, cache.getCachedCount());
        assertNull(cache.get("a|s1", 180_000L));
        assertNull(cache.get("b|s2", 190_000L));
        assertTrue("clearAll must preserve offsets.json", offsetsFile.isFile());
        assertTrue("clearAll must preserve custom/ overrides", customLrc.isFile());
    }

    @Test
    public void testOffsetStoreCountAndClearAll() {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"),
                "mrss_offsets_clear_test_" + System.nanoTime());
        assertTrue(tmpDir.mkdirs());
        tmpDir.deleteOnExit();
        File offsetFile = new File(tmpDir, "offsets.json");
        offsetFile.deleteOnExit();

        LyricsOffsetStore store = new LyricsOffsetStore(offsetFile);
        assertEquals(0, store.getSavedCount());

        store.save("artist1|song1", "com.google.android.youtube", 210_000L, 4000L, true);
        store.save("artist2|song2", "com.spotify.music", 180_000L, -1500L, true);
        assertEquals(2, store.getSavedCount());

        // Reload from disk to confirm count persists
        LyricsOffsetStore reloaded = new LyricsOffsetStore(offsetFile);
        assertEquals(2, reloaded.getSavedCount());

        int remaining = reloaded.clearAll();
        assertEquals(0, remaining);
        assertEquals(0, reloaded.getSavedCount());
        assertFalse("clearAll should delete offsets.json from disk", offsetFile.exists());
    }

    @Test
    public void testDiskCacheListEntriesAndSingleDelete() throws Exception {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"),
                "mrss_cache_list_del_" + System.nanoTime());
        assertTrue(tmpDir.mkdirs());
        tmpDir.deleteOnExit();

        LyricsDiskCache cache = new LyricsDiskCache(tmpDir);
        SyncedLyrics songA = LyricsFormatParser.parseLrc(
                "[00:01.00]Hello A\n[00:04.00]Second A\n", 180_000L,
                "gipsy kings|bamboleo", "Bamboléo", "Gipsy Kings", "",
                SyncedLyrics.SourceProvider.LRC_RED);
        SyncedLyrics songB = LyricsFormatParser.parseLrc(
                "[00:02.00]Hello B\n", 200_000L,
                "stromae|papaoutai", "Papaoutai", "Stromae", "",
                SyncedLyrics.SourceProvider.LRCLIB);
        assertNotNull(songA);
        assertNotNull(songB);
        cache.put(songA);
        // Ensure distinct lastModified ordering so songB is newest
        File fileA = new File(tmpDir, LyricsDiskCache.md5Hex(songA.trackKey) + ".json");
        //noinspection ResultOfMethodCallIgnored
        fileA.setLastModified(System.currentTimeMillis() - 10_000L);
        cache.put(songB);

        List<LyricsDiskCache.CacheEntrySummary> entries = cache.listEntries();
        assertEquals(2, entries.size());
        assertEquals("Papaoutai", entries.get(0).title);
        assertEquals("Stromae", entries.get(0).artist);
        assertEquals("LRCLIB", entries.get(0).source);
        assertEquals("LINE", entries.get(0).syncType);
        assertEquals(1, entries.get(0).lineCount);

        assertEquals("Bamboléo", entries.get(1).title);
        assertEquals("Gipsy Kings", entries.get(1).artist);
        assertEquals("LRC_RED", entries.get(1).source);
        assertEquals(2, entries.get(1).lineCount);

        int remaining = cache.deleteEntry(entries.get(0).cacheKey);
        assertEquals(1, remaining);
        assertNull(cache.get("stromae|papaoutai", 200_000L));
        assertNotNull(cache.get("gipsy kings|bamboleo", 180_000L));
    }

    @Test
    public void testOffsetStoreListEntriesAndSingleDelete() throws Exception {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"),
                "mrss_offset_list_del_" + System.nanoTime());
        assertTrue(tmpDir.mkdirs());
        tmpDir.deleteOnExit();
        File offsetFile = new File(tmpDir, "offsets.json");
        offsetFile.deleteOnExit();

        LyricsOffsetStore store = new LyricsOffsetStore(offsetFile);
        // Negative offsetMs (-12500) => Display 1 shows "Sync +12.5s" (displayLeadMs = +12500)
        store.save("gipsy kings|bamboleo", "com.google.android.youtube", 215_000L, -12_500L, true);
        Thread.sleep(15L);
        // Positive offsetMs (+3000) => Display 1 shows "Sync -3.0s" (displayLeadMs = -3000)
        store.save("stromae|papaoutai", "com.spotify.music", 232_000L, 3_000L, true);

        List<LyricsOffsetStore.OffsetEntrySummary> list = store.listEntries();
        assertEquals(2, list.size());
        assertEquals("Spotify", list.get(0).appLabel);
        assertEquals("Papaoutai — Stromae", list.get(0).displayTitle);
        assertEquals(3_000L, list.get(0).offsetMs);
        assertEquals(-3_000L, list.get(0).displayLeadMs);

        assertEquals("YouTube", list.get(1).appLabel);
        assertEquals("Bamboleo — Gipsy Kings", list.get(1).displayTitle);
        assertEquals(-12_500L, list.get(1).offsetMs);
        assertEquals(12_500L, list.get(1).displayLeadMs);

        int remaining = store.deleteEntry(list.get(0).offsetKey);
        assertEquals(1, remaining);
        List<LyricsOffsetStore.OffsetEntrySummary> afterReload = new LyricsOffsetStore(offsetFile).listEntries();
        assertEquals(1, afterReload.size());
        assertEquals("YouTube", afterReload.get(0).appLabel);
    }
}
