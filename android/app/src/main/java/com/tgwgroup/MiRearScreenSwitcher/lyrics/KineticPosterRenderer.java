package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * High-energy, zero-allocation Swiss / Editorial Kinetic Poster renderer for KandaVerso's
 * 5th selectable Mood Preset ({@link KineticMood#KINETIC_POSTER}).
 *
 * Combines 2.5D spring-camera choreography (whip-pans, punch zooms, 90-degree snap rolls),
 * dramatic hero-word scale contrast, clip-mask word slams, vibrant multi-stop scrolling gradients,
 * knockout ribbon bars, split-horizon compositions, and vertical spine anchors — while staying
 * OLED-smart (pure #000000 canvas base with brief energetic wipes) and 100% isolated from the
 * other 4 moods.
 *
 * Guarantees:
 * - Zero heap allocations inside {@link #draw} and {@link #stepSpringCamera}
 * - Safe clipping strictly inside Display 1's camera-cleared safe zone
 * - Script-aware handling for Latin (ALL-CAPS display), RTL Arabic/Hebrew (preserves ligatures,
 *   horizontal-only), and CJK (no uppercase transform)
 */
public final class KineticPosterRenderer {
    static final int SCENE_COUNT = 5;
    static final int SCENE_GRADIENT_SLAM = 0;
    static final int SCENE_KNOCKOUT_RIBBON = 1;
    static final int SCENE_SPLIT_HORIZON = 2;
    static final int SCENE_STACCATO_PUNCH = 3;
    static final int SCENE_VERTICAL_SPINE = 4;

    private static final int MAX_POSTER_WORDS = 24;
    private static final int MAX_POSTER_ROWS = 4;
    private static final long WIPE_DURATION_MS = 260L;

    private static final Set<String> CONNECTOR_WORDS = new HashSet<>(Arrays.asList(
            "a", "an", "the", "to", "in", "on", "of", "at", "by", "as", "up",
            "is", "it", "my", "we", "me", "be", "or", "so", "do", "go", "no", "if",
            "and", "for", "but", "you", "she", "his", "her", "are", "was", "not", "all",
            "de", "la", "le", "les", "un", "une", "et", "en", "du", "des", "el", "y"
    ));

    static final class PosterWord {
        int wordIndex = 0;
        String displayText = "";
        boolean isHero = false;
        boolean isConnector = false;
        boolean isBackgroundVocal = false;
        float textSizePx = 0f;
        float widthPx = 0f;
        float x = 0f;
        int rowIndex = 0;
    }

    static final class PosterRow {
        int startWordSlot = 0;
        int wordCount = 0;
        float totalWidth = 0f;
        float maxTextSize = 0f;
        float ascent = 0f;
        float height = 0f;
        float topY = 0f;
        boolean hasHero = false;
    }

    // Metrics & reusable typefaces
    private final float density;
    private final float scaledDensity;
    private final Typeface posterHeavyTypeface;
    private final Typeface posterBoldTypeface;
    private final Typeface posterItalicTypeface;

    // Pre-allocated Paints, RectFs, and Matrices (zero allocations in draw)
    private final Paint wordFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wordEchoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ghostOutlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ribbonPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint contextTickerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashWipePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF safeClipRect = new RectF();
    private final RectF wordClipRect = new RectF();
    private final RectF ribbonRect = new RectF();
    private final RectF wipeRect = new RectF();
    private final Matrix gradientMatrix = new Matrix();

    // Pre-allocated multi-stop gradient shaders (rebuilt ONLY on palette or safe-zone resize)
    private LinearGradient heroGradient;
    private LinearGradient ribbonGradient;
    private LinearGradient accentWordGradient;
    private LinearGradient flashGradient;
    private final int[] heroGradColors = new int[4];
    private final int[] ribbonGradColors = new int[4];
    private final int[] accentGradColors = new int[3];
    private int cachedShaderPrimary = 0;
    private int cachedShaderSecondary = 0;
    private int cachedShaderTertiary = 0;
    private float cachedShaderWidth = -1f;
    private float cachedShaderHeight = -1f;
    private float gradientScrollPhase = 0f;

    // Pre-allocated poster layout pools (reused on every line change, zero GC)
    private final PosterWord[] wordPool = new PosterWord[MAX_POSTER_WORDS];
    private final PosterRow[] rowPool = new PosterRow[MAX_POSTER_ROWS];
    private int activeWordCount = 0;
    private int activeRowCount = 0;
    private boolean layoutIsRtl = false;
    private boolean layoutIsCjk = false;
    private boolean layoutHasTrueWordSync = false;
    private int heroWordSlot = 0;
    private int spineWordSlot = -1;
    private float packedBlockWidth = 0f;
    private float packedBlockHeight = 0f;
    private String ghostHeroText = "";
    private String cachedLineTicker = "";

    // Cache invalidation keys
    private SyncedLyrics cachedLyricsRef = null;
    private int cachedLineIdx = -2;
    private int cachedSceneStyle = -1;
    private int cachedSafeW = -1;
    private int cachedSafeH = -1;

    // 2D Critically-damped Spring Camera state
    private int lastCameraLineIdx = -2;
    private int lastPunchWordIdx = -2;
    private float camX = 0f;
    private float camY = 0f;
    private float camZoom = 1f;
    private float camRotDeg = 0f;
    private float velX = 0f;
    private float velY = 0f;
    private float velZoom = 0f;
    private float velRotDeg = 0f;
    private float wordPunchScale = 1f;
    private float wordPunchVel = 0f;
    private long lineEnteredAtMs = -10_000L;
    private long wordEnteredAtMs = -10_000L;
    private boolean wipeActiveForLine = false;
    private int wipeDirection = 1;

    public KineticPosterRenderer(
            float density,
            float scaledDensity,
            Typeface condensedBoldTypeface,
            Typeface boldSansTypeface,
            Typeface italicTypeface) {
        this.density = density > 0f ? density : 2.0f;
        this.scaledDensity = scaledDensity > 0f ? scaledDensity : 2.0f;
        this.posterHeavyTypeface = condensedBoldTypeface != null
                ? condensedBoldTypeface
                : Typeface.DEFAULT_BOLD;
        this.posterBoldTypeface = boldSansTypeface != null
                ? boldSansTypeface
                : Typeface.DEFAULT_BOLD;
        this.posterItalicTypeface = italicTypeface != null
                ? italicTypeface
                : Typeface.DEFAULT;

        for (int i = 0; i < MAX_POSTER_WORDS; i++) {
            wordPool[i] = new PosterWord();
        }
        for (int i = 0; i < MAX_POSTER_ROWS; i++) {
            rowPool[i] = new PosterRow();
        }

        wordFillPaint.setStyle(Paint.Style.FILL);
        wordFillPaint.setTypeface(posterHeavyTypeface);
        wordFillPaint.setFakeBoldText(true);
        wordFillPaint.setSubpixelText(true);

        wordEchoPaint.setStyle(Paint.Style.FILL);
        wordEchoPaint.setTypeface(posterHeavyTypeface);
        wordEchoPaint.setFakeBoldText(true);
        wordEchoPaint.setSubpixelText(true);

        ghostOutlinePaint.setStyle(Paint.Style.STROKE);
        ghostOutlinePaint.setStrokeWidth(dp(1.6f));
        ghostOutlinePaint.setTypeface(posterHeavyTypeface);
        ghostOutlinePaint.setFakeBoldText(true);
        ghostOutlinePaint.setTextAlign(Paint.Align.CENTER);

        ribbonPaint.setStyle(Paint.Style.FILL);
        accentBarPaint.setStyle(Paint.Style.FILL);
        flashWipePaint.setStyle(Paint.Style.FILL);

        contextTickerPaint.setStyle(Paint.Style.FILL);
        contextTickerPaint.setTypeface(posterBoldTypeface);
        contextTickerPaint.setTextSize(sp(10.5f));
        contextTickerPaint.setTextAlign(Paint.Align.CENTER);
        contextTickerPaint.setSubpixelText(true);
    }

    public void reset() {
        cachedLyricsRef = null;
        cachedLineIdx = -2;
        lastCameraLineIdx = -2;
        lastPunchWordIdx = -2;
        camX = 0f;
        camY = 0f;
        camZoom = 1f;
        camRotDeg = 0f;
        velX = 0f;
        velY = 0f;
        velZoom = 0f;
        velRotDeg = 0f;
        wordPunchScale = 1f;
        wordPunchVel = 0f;
        lineEnteredAtMs = -10_000L;
        wordEnteredAtMs = -10_000L;
        wipeActiveForLine = false;
    }

    public boolean isAnimating(long nowMs) {
        boolean cameraMoving = Math.abs(camX) > 0.4f
                || Math.abs(camY) > 0.4f
                || Math.abs(camZoom - 1f) > 0.003f
                || Math.abs(camRotDeg) > 0.15f
                || Math.abs(wordPunchScale - 1f) > 0.004f;
        boolean wipeRunning = wipeActiveForLine
                && lineEnteredAtMs >= 0L
                && (nowMs - lineEnteredAtMs) < WIPE_DURATION_MS;
        return cameraMoving || wipeRunning;
    }

    /**
     * Advances the 2D spring camera, word punch physics, and gradient scroll phase.
     * Guaranteed zero heap allocations.
     */
    public void stepSpringCamera(
            long dtMs,
            KineticLyricsLayoutEngine.FrameState frameState,
            AudioEnergySnapshot energy,
            long nowMs) {
        float dtSec = Math.max(0.001f, Math.min(0.050f, dtMs / 1000f));
        int lineIdx = frameState.activeLineIndex;
        int wordIdx = frameState.activeWordIndex;

        // Trigger fresh energetic camera whip cut whenever active line changes
        if (lineIdx >= 0 && lineIdx != lastCameraLineIdx) {
            boolean sequential = (lastCameraLineIdx >= 0 && lineIdx == lastCameraLineIdx + 1);
            lastCameraLineIdx = lineIdx;
            lastPunchWordIdx = wordIdx;
            lineEnteredAtMs = nowMs;
            wordEnteredAtMs = nowMs;

            int scene = selectSceneStyle(lineIdx, frameState.isChorus);
            float kickScale = (frameState.isChorus ? 1.24f : 1.0f) * (0.85f + 0.35f * energy.overall);
            switch (scene) {
                case SCENE_GRADIENT_SLAM:
                    camX = ((lineIdx % 2 == 0) ? -dp(62f) : dp(62f)) * kickScale;
                    camY = dp(24f) * kickScale;
                    camZoom = 1.28f;
                    camRotDeg = ((lineIdx % 2 == 0) ? -9f : 9f);
                    wipeActiveForLine = frameState.isChorus || (lineIdx % 3 == 0);
                    wipeDirection = (lineIdx % 2 == 0) ? 1 : -1;
                    break;
                case SCENE_KNOCKOUT_RIBBON:
                    camX = ((lineIdx % 2 == 0) ? dp(78f) : -dp(78f)) * kickScale;
                    camY = -dp(16f);
                    camZoom = 0.80f;
                    camRotDeg = 0f;
                    wipeActiveForLine = true;
                    wipeDirection = (lineIdx % 2 == 0) ? -1 : 1;
                    break;
                case SCENE_SPLIT_HORIZON:
                    camX = 0f;
                    camY = dp(64f) * kickScale;
                    camZoom = 1.20f;
                    camRotDeg = (lineIdx % 2 == 0) ? 6f : -6f;
                    wipeActiveForLine = false;
                    break;
                case SCENE_STACCATO_PUNCH:
                    camX = ((lineIdx % 2 == 0) ? -dp(36f) : dp(36f));
                    camY = -dp(26f);
                    camZoom = 1.36f;
                    camRotDeg = ((lineIdx % 2 == 0) ? -14f : 14f);
                    wipeActiveForLine = frameState.isChorus;
                    wipeDirection = 1;
                    break;
                case SCENE_VERTICAL_SPINE:
                default:
                    // Signature After Effects 90-degree snap roll (only on sequential Latin/CJK lines)
                    camX = dp(42f);
                    camY = dp(28f);
                    camZoom = 1.18f;
                    camRotDeg = (sequential && !layoutIsRtl)
                            ? ((lineIdx % 2 == 0) ? -86f : 86f)
                            : -12f;
                    wipeActiveForLine = true;
                    wipeDirection = -1;
                    break;
            }
            velX = 0f;
            velY = 0f;
            velZoom = 0f;
            velRotDeg = 0f;
            wordPunchScale = 1.22f;
            wordPunchVel = 0f;
        } else if (wordIdx >= 0 && wordIdx != lastPunchWordIdx) {
            lastPunchWordIdx = wordIdx;
            wordEnteredAtMs = nowMs;
            wordPunchScale = 1.16f + energy.beatImpulse * 0.10f;
            wordPunchVel = 0f;
        }

        // Critically-damped / snappy underdamped spring integration (zero allocations)
        float kPos = 260f;
        float cPos = 24f;
        float ax = -kPos * camX - cPos * velX;
        float ay = -kPos * camY - cPos * velY;
        velX += ax * dtSec;
        velY += ay * dtSec;
        camX += velX * dtSec;
        camY += velY * dtSec;

        float kZoom = 280f;
        float cZoom = 25f;
        float aZoom = -kZoom * (camZoom - 1f) - cZoom * velZoom;
        velZoom += aZoom * dtSec;
        camZoom = clampRange(camZoom + velZoom * dtSec, 0.55f, 1.85f);

        float kRot = 220f;
        float cRot = 22f;
        float aRot = -kRot * camRotDeg - cRot * velRotDeg;
        velRotDeg += aRot * dtSec;
        camRotDeg = clampRange(camRotDeg + velRotDeg * dtSec, -110f, 110f);

        float kPunch = 340f;
        float cPunch = 26f;
        float aPunch = -kPunch * (wordPunchScale - 1f) - cPunch * wordPunchVel;
        wordPunchVel += aPunch * dtSec;
        wordPunchScale = clampRange(wordPunchScale + wordPunchVel * dtSec, 0.85f, 1.55f);

        // Snap tiny residuals to rest so paused frames stop Choreographer cleanly
        if (Math.abs(camX) < 0.25f && Math.abs(velX) < 0.5f) { camX = 0f; velX = 0f; }
        if (Math.abs(camY) < 0.25f && Math.abs(velY) < 0.5f) { camY = 0f; velY = 0f; }
        if (Math.abs(camZoom - 1f) < 0.002f && Math.abs(velZoom) < 0.01f) { camZoom = 1f; velZoom = 0f; }
        if (Math.abs(camRotDeg) < 0.1f && Math.abs(velRotDeg) < 0.5f) { camRotDeg = 0f; velRotDeg = 0f; }
        if (Math.abs(wordPunchScale - 1f) < 0.003f && Math.abs(wordPunchVel) < 0.01f) {
            wordPunchScale = 1f;
            wordPunchVel = 0f;
        }

        // Scroll multi-stop gradients smoothly with live music energy
        float speed = 0.28f + energy.overall * 0.65f + energy.beatImpulse * 0.85f;
        gradientScrollPhase = (gradientScrollPhase + speed * dtSec) % 1.0f;
    }

    /**
     * Draws the active KINETIC_POSTER frame strictly inside Display 1's safe zone.
     * Guaranteed zero heap allocations.
     */
    public void draw(
            Canvas canvas,
            SyncedLyrics lyrics,
            KineticLyricsLayoutEngine.FrameState frameState,
            AudioEnergySnapshot energy,
            LyricsColorPalette palette,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom,
            long nowMs) {
        int activeIdx = frameState.activeLineIndex;
        if (lyrics == null || activeIdx < 0 || activeIdx >= lyrics.lines.size()) {
            return;
        }

        float safeWidth = Math.max(dp(40f), safeRight - safeLeft);
        float safeHeight = Math.max(dp(40f), safeBottom - safeTop);
        float cx = (safeLeft + safeRight) * 0.5f;
        float cy = (safeTop + safeBottom) * 0.5f;

        int sceneStyle = selectSceneStyle(activeIdx, frameState.isChorus);
        ensureGradientShaders(palette, safeWidth, safeHeight);
        ensurePosterLayout(lyrics, activeIdx, sceneStyle, safeWidth, safeHeight);

        // Animate gradient scroll matrix without allocating new Shader objects
        float shiftX = (gradientScrollPhase - 0.5f) * safeWidth * 0.85f;
        float shiftY = (float) Math.sin(gradientScrollPhase * Math.PI * 2.0) * safeHeight * 0.18f;
        gradientMatrix.setTranslate(safeLeft + shiftX, safeTop + shiftY);
        if (heroGradient != null) heroGradient.setLocalMatrix(gradientMatrix);
        if (ribbonGradient != null) ribbonGradient.setLocalMatrix(gradientMatrix);
        if (accentWordGradient != null) accentWordGradient.setLocalMatrix(gradientMatrix);
        if (flashGradient != null) flashGradient.setLocalMatrix(gradientMatrix);

        // Strict clip inside Display 1 safe zone so 90-degree camera rolls never touch dual camera rings
        canvas.save();
        safeClipRect.set(safeLeft, safeTop, safeRight, safeBottom);
        canvas.clipRect(safeClipRect);

        // 1. Subtle 2.5D parallax outlined ghost watermark of hero word (low-power OLED depth)
        drawGhostParallaxWatermark(canvas, cx, cy, safeWidth, palette, energy);

        // 2. Brief OLED-safe gradient diagonal/horizontal energy wipe on cut transitions (260ms)
        drawKineticCutWipe(canvas, safeLeft, safeTop, safeWidth, safeHeight, nowMs);

        // 3. Apply 2D Spring Camera transform (whip-pan + bass-pumped zoom + snap rotation)
        float liveZoom = camZoom * (1f + energy.beatImpulse * (frameState.isChorus ? 0.095f : 0.065f)
                + energy.bass * 0.03f);
        canvas.save();
        canvas.translate(cx + camX, cy + camY);
        if (Math.abs(camRotDeg) > 0.05f) {
            canvas.rotate(camRotDeg);
        }
        canvas.scale(liveZoom, liveZoom);
        canvas.translate(-cx, -cy);

        // 4. Scene-specific dynamic poster layout
        switch (sceneStyle) {
            case SCENE_STACCATO_PUNCH:
                if (layoutHasTrueWordSync || activeWordCount <= 4) {
                    drawStaccatoCenterPunchScene(
                            canvas, frameState, energy, palette,
                            safeLeft, safeTop, safeRight, safeBottom, cx, cy, nowMs);
                } else {
                    drawPosterBlocksScene(
                            canvas, SCENE_GRADIENT_SLAM, frameState, energy, palette,
                            safeLeft, safeRight, cx, cy, nowMs);
                }
                break;

            case SCENE_VERTICAL_SPINE:
                if (!layoutIsRtl && spineWordSlot >= 0 && activeWordCount >= 3) {
                    drawVerticalSpineScene(
                            canvas, frameState, energy, palette,
                            safeLeft, safeTop, safeRight, safeBottom, cx, cy, nowMs);
                } else {
                    drawPosterBlocksScene(
                            canvas, SCENE_KNOCKOUT_RIBBON, frameState, energy, palette,
                            safeLeft, safeRight, cx, cy, nowMs);
                }
                break;

            case SCENE_KNOCKOUT_RIBBON:
            case SCENE_SPLIT_HORIZON:
            case SCENE_GRADIENT_SLAM:
            default:
                drawPosterBlocksScene(
                        canvas, sceneStyle, frameState, energy, palette,
                        safeLeft, safeRight, cx, cy, nowMs);
                break;
        }

        canvas.restore(); // pop 2D camera

        // 5. Crisp Swiss hi-hat registration accents inside safe zone corners
        drawSwissEnergyAccents(canvas, safeLeft, safeTop, safeRight, safeBottom, energy, palette);

        canvas.restore(); // pop safe clip
    }

    // =========================================================================
    // Scene Renderers (Zero Allocations)
    // =========================================================================

    private void drawGhostParallaxWatermark(
            Canvas canvas,
            float cx,
            float cy,
            float safeWidth,
            LyricsColorPalette palette,
            AudioEnergySnapshot energy) {
        if (ghostHeroText.isEmpty()) return;
        float ghostSize = sp(72f);
        ghostOutlinePaint.setTextSize(ghostSize);
        float w = ghostOutlinePaint.measureText(ghostHeroText);
        if (w > safeWidth * 1.15f && w > 1f) {
            ghostOutlinePaint.setTextSize(ghostSize * ((safeWidth * 1.15f) / w));
        }
        ghostOutlinePaint.setColor(palette.secondaryColor);
        ghostOutlinePaint.setAlpha(Math.round(14f + 22f * energy.bass + 18f * energy.beatImpulse));

        // Counter-parallax movement opposite the spring camera
        float gx = cx - camX * 0.35f;
        float gy = cy - camY * 0.35f - (ghostOutlinePaint.ascent() + ghostOutlinePaint.descent()) * 0.5f;
        canvas.drawText(ghostHeroText, gx, gy, ghostOutlinePaint);
    }

    private void drawKineticCutWipe(
            Canvas canvas,
            float safeLeft,
            float safeTop,
            float safeWidth,
            float safeHeight,
            long nowMs) {
        if (!wipeActiveForLine || lineEnteredAtMs < 0L || flashGradient == null) return;
        long elapsed = nowMs - lineEnteredAtMs;
        if (elapsed < 0L || elapsed >= WIPE_DURATION_MS) return;

        float t = (float) elapsed / (float) WIPE_DURATION_MS;
        float eased = 1f - (1f - t) * (1f - t);
        float bandW = safeWidth * (0.42f * (1f - t) + 0.06f);
        float travel = safeWidth + bandW;
        float left = (wipeDirection > 0)
                ? (safeLeft - bandW + travel * eased)
                : (safeLeft + safeWidth - travel * eased);

        flashWipePaint.setShader(flashGradient);
        flashWipePaint.setAlpha(Math.round(115f * (1f - t) * (1f - t)));
        wipeRect.set(left, safeTop, left + bandW, safeTop + safeHeight);
        canvas.drawRect(wipeRect, flashWipePaint);
    }

    private void drawPosterBlocksScene(
            Canvas canvas,
            int sceneStyle,
            KineticLyricsLayoutEngine.FrameState frameState,
            AudioEnergySnapshot energy,
            LyricsColorPalette palette,
            float safeLeft,
            float safeRight,
            float cx,
            float cy,
            long nowMs) {
        if (activeRowCount <= 0) return;

        float safeWidth = safeRight - safeLeft;
        float blockTopY = cy - packedBlockHeight * 0.5f;
        int activeWordIdx = frameState.activeWordIndex;
        float lineReveal = clamp01(frameState.lineTransition);

        // SCENE_SPLIT_HORIZON: crisp glowing gradient horizon bar between row 0 and row 1
        if (sceneStyle == SCENE_SPLIT_HORIZON && activeRowCount >= 2) {
            PosterRow r0 = rowPool[0];
            float horizonY = blockTopY + r0.topY + r0.height + dp(2f);
            float barW = safeWidth * (0.35f + 0.65f * lineReveal);
            float barH = dp(3.5f + 2.5f * energy.beatImpulse);
            ribbonPaint.setShader(ribbonGradient);
            ribbonPaint.setAlpha(Math.round(220f * lineReveal));
            ribbonRect.set(cx - barW * 0.5f, horizonY - barH * 0.5f, cx + barW * 0.5f, horizonY + barH * 0.5f);
            canvas.drawRoundRect(ribbonRect, barH * 0.5f, barH * 0.5f, ribbonPaint);
        }

        for (int r = 0; r < activeRowCount; r++) {
            PosterRow row = rowPool[r];
            float rowTop = blockTopY + row.topY;
            float baselineY = rowTop + row.ascent;

            // Alignment per scene: split-horizon alternates left/right like the video (00:05-00:06)
            float rowLeft;
            if (sceneStyle == SCENE_SPLIT_HORIZON) {
                boolean alignRight = layoutIsRtl ? (r % 2 == 0) : (r % 2 == 1);
                rowLeft = alignRight
                        ? Math.max(safeLeft, safeRight - row.totalWidth)
                        : safeLeft;
            } else {
                rowLeft = safeLeft + Math.max(0f, (safeWidth - row.totalWidth) * 0.5f);
            }

            // SCENE_KNOCKOUT_RIBBON: vivid gradient ribbon bar behind the hero row (00:24 style)
            boolean isRibbonRow = (sceneStyle == SCENE_KNOCKOUT_RIBBON)
                    && (row.hasHero || r == activeRowCount - 1);
            if (isRibbonRow) {
                float padH = dp(10f);
                float padV = dp(4f);
                float grow = 0.20f + 0.80f * lineReveal;
                float rCenterX = rowLeft + row.totalWidth * 0.5f;
                float halfW = (row.totalWidth * 0.5f + padH) * grow;
                ribbonRect.set(
                        Math.max(safeLeft, rCenterX - halfW),
                        rowTop - padV,
                        Math.min(safeRight, rCenterX + halfW),
                        rowTop + row.height + padV);
                ribbonPaint.setShader(ribbonGradient);
                ribbonPaint.setAlpha(Math.round(238f + 17f * energy.beatImpulse));
                canvas.drawRoundRect(ribbonRect, dp(6f), dp(6f), ribbonPaint);
            }

            for (int i = 0; i < row.wordCount; i++) {
                PosterWord pw = wordPool[row.startWordSlot + i];
                drawPosterWord(
                        canvas, pw, rowLeft + pw.x, baselineY, rowTop, row.height,
                        activeWordIdx, frameState, energy, palette, isRibbonRow, nowMs);
            }
        }
    }

    private void drawPosterWord(
            Canvas canvas,
            PosterWord pw,
            float wordLeft,
            float baselineY,
            float rowTop,
            float rowHeight,
            int activeWordIdx,
            KineticLyricsLayoutEngine.FrameState frameState,
            AudioEnergySnapshot energy,
            LyricsColorPalette palette,
            boolean insideKnockoutRibbon,
            long nowMs) {
        boolean isCurrent = (pw.wordIndex == activeWordIdx);
        boolean isSung = (activeWordIdx >= 0 && pw.wordIndex < activeWordIdx);
        boolean isFuture = (activeWordIdx >= 0 && pw.wordIndex > activeWordIdx);

        // Clip-mask baseline slide-in when a word activates (true word-sync feels ultra-snappy!)
        float revealSlideY = 0f;
        if (isCurrent && wordEnteredAtMs >= 0L) {
            long wordAge = nowMs - wordEnteredAtMs;
            if (wordAge >= 0L && wordAge < 110L) {
                float p = wordAge / 110f;
                float inv = 1f - p;
                revealSlideY = inv * inv * dp(18f);
            }
        }

        wordFillPaint.setTypeface(pw.isBackgroundVocal ? posterItalicTypeface : posterHeavyTypeface);
        wordFillPaint.setFakeBoldText(!pw.isBackgroundVocal);
        wordFillPaint.setTextSize(pw.textSizePx);

        float wordCx = wordLeft + pw.widthPx * 0.5f;
        float wordCy = baselineY - pw.textSizePx * 0.36f;

        canvas.save();
        if (revealSlideY > 0.5f) {
            wordClipRect.set(wordLeft - dp(8f), rowTop - dp(8f), wordLeft + pw.widthPx + dp(8f), rowTop + rowHeight + dp(6f));
            canvas.clipRect(wordClipRect);
        }

        if (isCurrent) {
            float scale = wordPunchScale + energy.beatImpulse * (pw.isHero ? 0.08f : 0.04f);
            canvas.scale(scale, scale, wordCx, wordCy);
        }

        // Risograph chromatic bass-kick echo behind active / hero words (outside knockout ribbons)
        if (!insideKnockoutRibbon && (isCurrent || (pw.isHero && isSung))) {
            float kickPx = dp(2.2f + 4.2f * energy.beatImpulse + (pw.isHero ? 1.2f : 0f));
            wordEchoPaint.setTypeface(wordFillPaint.getTypeface());
            wordEchoPaint.setFakeBoldText(!pw.isBackgroundVocal);
            wordEchoPaint.setTextSize(pw.textSizePx);
            wordEchoPaint.setShader(null);
            wordEchoPaint.setColor(isCurrent ? palette.secondaryColor : palette.primaryColor);
            wordEchoPaint.setAlpha(isCurrent ? Math.round(110f + 95f * energy.beatImpulse) : 55);
            canvas.drawText(pw.displayText, wordLeft + kickPx, baselineY + revealSlideY + kickPx * 0.65f, wordEchoPaint);
        }

        // Foreground fill: knockout pure black inside ribbon, vibrant scrolling gradients on hero/active words
        if (insideKnockoutRibbon) {
            wordFillPaint.setShader(null);
            wordFillPaint.setColor(Color.BLACK);
            wordFillPaint.setAlpha(isFuture && layoutHasTrueWordSync ? 115 : 255);
        } else if (isCurrent) {
            wordFillPaint.setShader(pw.isHero ? heroGradient : accentWordGradient);
            wordFillPaint.setColor(Color.WHITE);
            wordFillPaint.setAlpha(255);
        } else if (pw.isHero && !isFuture) {
            wordFillPaint.setShader(heroGradient);
            wordFillPaint.setColor(Color.WHITE);
            wordFillPaint.setAlpha(235);
        } else if (isSung) {
            wordFillPaint.setShader(null);
            wordFillPaint.setColor(Color.WHITE);
            wordFillPaint.setAlpha(228);
        } else {
            // Upcoming words stay crisp translucent white (higher visibility on LINE-only tracks)
            wordFillPaint.setShader(null);
            wordFillPaint.setColor(Color.WHITE);
            wordFillPaint.setAlpha(layoutHasTrueWordSync ? 82 : 195);
        }

        canvas.drawText(pw.displayText, wordLeft, baselineY + revealSlideY, wordFillPaint);
        wordFillPaint.setShader(null);
        canvas.restore();
    }

    /**
     * Scene 3: Rapid single-word full-stage punch slam (like "PLEASE / DON'T / BE / OFFENDED").
     */
    private void drawStaccatoCenterPunchScene(
            Canvas canvas,
            KineticLyricsLayoutEngine.FrameState frameState,
            AudioEnergySnapshot energy,
            LyricsColorPalette palette,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom,
            float cx,
            float cy,
            long nowMs) {
        if (activeWordCount <= 0) return;

        int activeIdx = frameState.activeWordIndex;
        PosterWord target = wordPool[heroWordSlot];
        for (int i = 0; i < activeWordCount; i++) {
            if (wordPool[i].wordIndex == activeIdx) {
                target = wordPool[i];
                break;
            }
        }

        float safeWidth = safeRight - safeLeft;
        float maxW = safeWidth * 0.90f;
        float desiredSize = sp(54f);
        wordFillPaint.setTypeface(posterHeavyTypeface);
        wordFillPaint.setFakeBoldText(true);
        wordFillPaint.setTextSize(desiredSize);
        float measured = wordFillPaint.measureText(target.displayText);
        if (measured > maxW && measured > 1f) {
            desiredSize = Math.max(sp(24f), desiredSize * (maxW / measured));
            wordFillPaint.setTextSize(desiredSize);
            measured = wordFillPaint.measureText(target.displayText);
        }

        float baselineY = cy - (wordFillPaint.ascent() + wordFillPaint.descent()) * 0.5f;
        float wordLeft = cx - measured * 0.5f;

        // Dynamic gradient accent pill flash behind punch word on beats/choruses
        boolean useRibbonFlash = frameState.isChorus || ((Math.max(0, activeIdx) % 2) == 1);
        float scale = wordPunchScale + energy.beatImpulse * 0.10f;

        canvas.save();
        canvas.scale(scale, scale, cx, cy);

        if (useRibbonFlash) {
            float padH = dp(14f);
            float padV = dp(8f);
            float boxTop = baselineY + wordFillPaint.ascent() - padV;
            float boxBot = baselineY + wordFillPaint.descent() + padV;
            ribbonRect.set(
                    Math.max(safeLeft + dp(4f), wordLeft - padH),
                    boxTop,
                    Math.min(safeRight - dp(4f), wordLeft + measured + padH),
                    boxBot);
            ribbonPaint.setShader(ribbonGradient);
            ribbonPaint.setAlpha(245);
            canvas.drawRoundRect(ribbonRect, dp(8f), dp(8f), ribbonPaint);

            wordFillPaint.setShader(null);
            wordFillPaint.setColor(Color.BLACK);
            wordFillPaint.setAlpha(255);
            canvas.drawText(target.displayText, wordLeft, baselineY, wordFillPaint);
        } else {
            // Vivid risograph chromatic double-echo + gradient hero text
            float kick = dp(3f + 5f * energy.beatImpulse);
            wordEchoPaint.setTypeface(posterHeavyTypeface);
            wordEchoPaint.setFakeBoldText(true);
            wordEchoPaint.setTextSize(desiredSize);
            wordEchoPaint.setShader(null);
            wordEchoPaint.setColor(palette.secondaryColor);
            wordEchoPaint.setAlpha(Math.round(130f + 100f * energy.beatImpulse));
            canvas.drawText(target.displayText, wordLeft + kick, baselineY + kick * 0.7f, wordEchoPaint);

            wordEchoPaint.setColor(palette.tertiaryColor);
            wordEchoPaint.setAlpha(Math.round(70f + 65f * energy.high));
            canvas.drawText(target.displayText, wordLeft - kick * 0.6f, baselineY - kick * 0.45f, wordEchoPaint);

            wordFillPaint.setShader(heroGradient);
            wordFillPaint.setColor(Color.WHITE);
            wordFillPaint.setAlpha(255);
            canvas.drawText(target.displayText, wordLeft, baselineY, wordFillPaint);
            wordFillPaint.setShader(null);
        }
        canvas.restore();

        // Compact full-line context ticker beneath the punch word so meaning is never lost
        if (!cachedLineTicker.isEmpty()) {
            contextTickerPaint.setColor(Color.WHITE);
            contextTickerPaint.setAlpha(130);
            float tickerY = Math.min(safeBottom - dp(26f), cy + desiredSize * 0.72f + dp(18f));
            canvas.drawText(cachedLineTicker, cx, tickerY, contextTickerPaint);
        }
    }

    /**
     * Scene 4: Rotated -90° vertical gradient spine word anchoring stacked horizontal poster blocks.
     */
    private void drawVerticalSpineScene(
            Canvas canvas,
            KineticLyricsLayoutEngine.FrameState frameState,
            AudioEnergySnapshot energy,
            LyricsColorPalette palette,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom,
            float cx,
            float cy,
            long nowMs) {
        PosterWord spine = wordPool[spineWordSlot];
        float spineW = dp(34f);
        boolean spineOnRight = (frameState.activeLineIndex % 2 == 1);
        float spineLeft = spineOnRight ? (safeRight - spineW - dp(4f)) : (safeLeft + dp(4f));
        float spineCx = spineLeft + spineW * 0.5f;
        float spineH = Math.min((safeBottom - safeTop) * 0.78f, Math.max(dp(96f), packedBlockHeight + dp(24f)));
        float spineTop = cy - spineH * 0.5f;

        // Vertical gradient ribbon spine
        ribbonRect.set(spineLeft, spineTop, spineLeft + spineW, spineTop + spineH);
        ribbonPaint.setShader(ribbonGradient);
        ribbonPaint.setAlpha(242);
        canvas.drawRoundRect(ribbonRect, dp(6f), dp(6f), ribbonPaint);

        // Draw spine word rotated -90° inside the ribbon in knockout black
        float spineTextSize = sp(22f);
        wordFillPaint.setTypeface(posterHeavyTypeface);
        wordFillPaint.setFakeBoldText(true);
        wordFillPaint.setShader(null);
        wordFillPaint.setTextSize(spineTextSize);
        float textW = wordFillPaint.measureText(spine.displayText);
        float maxSpineLen = spineH - dp(16f);
        if (textW > maxSpineLen && textW > 1f) {
            spineTextSize = Math.max(sp(12f), spineTextSize * (maxSpineLen / textW));
            wordFillPaint.setTextSize(spineTextSize);
            textW = wordFillPaint.measureText(spine.displayText);
        }
        canvas.save();
        canvas.translate(spineCx, cy);
        canvas.rotate(spineOnRight ? 90f : -90f);
        wordFillPaint.setColor(Color.BLACK);
        wordFillPaint.setAlpha(255);
        float spineBaseline = -(wordFillPaint.ascent() + wordFillPaint.descent()) * 0.5f;
        canvas.drawText(spine.displayText, -textW * 0.5f, spineBaseline, wordFillPaint);
        canvas.restore();

        // Draw the remaining stacked poster rows neatly beside the spine
        float bodyLeft = spineOnRight ? safeLeft : (spineLeft + spineW + dp(10f));
        float bodyRight = spineOnRight ? (spineLeft - dp(10f)) : safeRight;
        float bodyW = Math.max(dp(40f), bodyRight - bodyLeft);
        float bodyScale = (packedBlockWidth > bodyW && packedBlockWidth > 1f)
                ? (bodyW / packedBlockWidth)
                : 1f;
        float bodyCx = (bodyLeft + bodyRight) * 0.5f;

        canvas.save();
        canvas.scale(bodyScale, bodyScale, bodyCx, cy);
        float blockTopY = cy - packedBlockHeight * 0.5f;
        int activeWordIdx = frameState.activeWordIndex;
        for (int r = 0; r < activeRowCount; r++) {
            PosterRow row = rowPool[r];
            float rowTop = blockTopY + row.topY;
            float baselineY = rowTop + row.ascent;
            float rowLeft = bodyCx - row.totalWidth * 0.5f;
            for (int i = 0; i < row.wordCount; i++) {
                PosterWord pw = wordPool[row.startWordSlot + i];
                if (row.startWordSlot + i == spineWordSlot) continue;
                drawPosterWord(
                        canvas, pw, rowLeft + pw.x, baselineY, rowTop, row.height,
                        activeWordIdx, frameState, energy, palette, false, nowMs);
            }
        }
        canvas.restore();
    }

    private void drawSwissEnergyAccents(
            Canvas canvas,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom,
            AudioEnergySnapshot energy,
            LyricsColorPalette palette) {
        if (energy.overall < 0.04f && energy.beatImpulse < 0.04f) return;
        float barLen = dp(18f + 26f * energy.high + 18f * energy.beatImpulse);
        float thickness = dp(2.4f);
        accentBarPaint.setShader(ribbonGradient);
        accentBarPaint.setAlpha(Math.round(95f + 145f * clamp01(energy.beatImpulse + energy.high * 0.5f)));

        // Top-left & bottom-right minimalist kinetic registration marks (safely clear of X and Prev/Next)
        canvas.drawRect(safeLeft + dp(4f), safeTop + dp(4f), safeLeft + dp(4f) + barLen, safeTop + dp(4f) + thickness, accentBarPaint);
        canvas.drawRect(safeLeft + dp(4f), safeTop + dp(4f), safeLeft + dp(4f) + thickness, safeTop + dp(4f) + barLen * 0.55f, accentBarPaint);

        float rx = safeRight - dp(4f);
        float by = safeBottom - dp(36f);
        canvas.drawRect(rx - barLen, by - thickness, rx, by, accentBarPaint);
        accentBarPaint.setShader(null);
    }

    // =========================================================================
    // Layout Packing & Gradient Shader Cache (Runs Only on Line/Palette Change)
    // =========================================================================

    private void ensureGradientShaders(LyricsColorPalette palette, float safeW, float safeH) {
        int p = (palette != null) ? palette.primaryColor : 0xFFFF5500;
        int s = (palette != null) ? palette.secondaryColor : 0xFFFF2E93;
        int t = (palette != null) ? palette.tertiaryColor : 0xFF00F5D4;

        // Boost monochrome palettes with vibrant electric Swiss-poster accents so Kinetic Poster always pops
        if (palette != null && palette.isMonochrome) {
            p = 0xFFFF5E1A; // Electric signal orange
            s = 0xFFFF2E93; // Hot magenta
            t = 0xFF00F5D4; // Cyber cyan
        }

        if (heroGradient != null
                && p == cachedShaderPrimary
                && s == cachedShaderSecondary
                && t == cachedShaderTertiary
                && Math.abs(safeW - cachedShaderWidth) < 2f
                && Math.abs(safeH - cachedShaderHeight) < 2f) {
            return;
        }

        cachedShaderPrimary = p;
        cachedShaderSecondary = s;
        cachedShaderTertiary = t;
        cachedShaderWidth = safeW;
        cachedShaderHeight = safeH;

        int electricBridge = blendArgb(p, 0xFFFF2E93, 0.42f);
        int hotHighlight = blendArgb(t, Color.WHITE, 0.30f);

        heroGradColors[0] = p;
        heroGradColors[1] = electricBridge;
        heroGradColors[2] = s;
        heroGradColors[3] = hotHighlight;
        heroGradient = new LinearGradient(
                0f, 0f, safeW * 1.15f, safeH * 0.55f,
                heroGradColors, null, Shader.TileMode.MIRROR);

        ribbonGradColors[0] = s;
        ribbonGradColors[1] = p;
        ribbonGradColors[2] = electricBridge;
        ribbonGradColors[3] = t;
        ribbonGradient = new LinearGradient(
                0f, 0f, safeW * 1.10f, safeH * 0.35f,
                ribbonGradColors, null, Shader.TileMode.MIRROR);

        accentGradColors[0] = t;
        accentGradColors[1] = s;
        accentGradColors[2] = p;
        accentWordGradient = new LinearGradient(
                0f, 0f, safeW * 0.90f, safeH * 0.40f,
                accentGradColors, null, Shader.TileMode.MIRROR);

        flashGradient = new LinearGradient(
                0f, 0f, safeW * 0.65f, safeH * 0.85f,
                ribbonGradColors, null, Shader.TileMode.MIRROR);
    }

    private void ensurePosterLayout(
            SyncedLyrics lyrics,
            int lineIdx,
            int sceneStyle,
            float safeWidth,
            float safeHeight) {
        int roundedW = Math.round(safeWidth);
        int roundedH = Math.round(safeHeight);
        if (lyrics == cachedLyricsRef
                && lineIdx == cachedLineIdx
                && sceneStyle == cachedSceneStyle
                && roundedW == cachedSafeW
                && roundedH == cachedSafeH) {
            return;
        }
        cachedLyricsRef = lyrics;
        cachedLineIdx = lineIdx;
        cachedSceneStyle = sceneStyle;
        cachedSafeW = roundedW;
        cachedSafeH = roundedH;

        SyncedLyrics.LyricLine line = lyrics.lines.get(lineIdx);
        layoutIsRtl = line.isRtl;
        layoutIsCjk = line.isCjk;
        layoutHasTrueWordSync = false;
        activeWordCount = 0;
        activeRowCount = 0;
        heroWordSlot = 0;
        spineWordSlot = -1;
        ghostHeroText = "";
        cachedLineTicker = "";

        List<SyncedLyrics.WordSpan> spans = line.words;
        if (spans.isEmpty()) {
            if (!line.text.isEmpty()) {
                PosterWord pw = wordPool[0];
                pw.wordIndex = 0;
                pw.displayText = formatPosterToken(line.text, layoutIsRtl, layoutIsCjk);
                pw.isHero = true;
                pw.isConnector = false;
                pw.isBackgroundVocal = line.isBackgroundLine;
                activeWordCount = 1;
            }
        } else {
            int limit = Math.min(spans.size(), MAX_POSTER_WORDS);
            for (int i = 0; i < limit; i++) {
                SyncedLyrics.WordSpan ws = spans.get(i);
                if (ws.text.isEmpty()) continue;
                if (!ws.isEstimated) {
                    layoutHasTrueWordSync = true;
                }
                PosterWord pw = wordPool[activeWordCount++];
                pw.wordIndex = i;
                pw.displayText = formatPosterToken(ws.text, layoutIsRtl, layoutIsCjk);
                pw.isConnector = isConnectorToken(ws.text);
                pw.isBackgroundVocal = ws.isBackgroundVocal || line.isBackgroundLine;
                pw.isHero = false;
            }
        }

        if (activeWordCount == 0) {
            return;
        }

        // Identify the primary hero punch word (longest non-connector word; tie-break toward later word)
        heroWordSlot = pickHeroWordIndex(wordPool, activeWordCount);
        wordPool[heroWordSlot].isHero = true;
        ghostHeroText = wordPool[heroWordSlot].displayText;

        // Pick vertical spine anchor for Scene 4 (non-RTL, >= 3 words: pick slot 0 or last non-hero word)
        if (sceneStyle == SCENE_VERTICAL_SPINE && !layoutIsRtl && activeWordCount >= 3) {
            spineWordSlot = (heroWordSlot == 0) ? (activeWordCount - 1) : 0;
        }

        // Build compact ticker string for Scene 3 (Staccato Center Punch)
        String tickerSrc = formatPosterToken(line.text, layoutIsRtl, layoutIsCjk);
        float maxTickerW = safeWidth * 0.88f;
        if (contextTickerPaint.measureText(tickerSrc) <= maxTickerW) {
            cachedLineTicker = tickerSrc;
        } else {
            int fit = contextTickerPaint.breakText(tickerSrc, true, Math.max(1f, maxTickerW - dp(12f)), null);
            cachedLineTicker = tickerSrc.substring(0, Math.max(1, fit)).trim() + "…";
        }

        // Assign dramatic Swiss poster font sizes (Hero 1.65x, Normal 1.0x, Connector 0.72x)
        float baseSp = (activeWordCount <= 3) ? 31f : (activeWordCount <= 6 ? 26f : 22f);
        float basePx = sp(baseSp);
        float maxRowW = Math.max(dp(60f), safeWidth - dp(16f));

        for (int i = 0; i < activeWordCount; i++) {
            PosterWord pw = wordPool[i];
            float mult;
            if (pw.isBackgroundVocal) {
                mult = 0.74f;
            } else if (pw.isHero) {
                mult = (activeWordCount <= 4) ? 1.62f : 1.48f;
            } else if (pw.isConnector) {
                mult = 0.74f;
            } else {
                mult = 1.02f;
            }
            float sz = basePx * mult;
            wordFillPaint.setTypeface(pw.isBackgroundVocal ? posterItalicTypeface : posterHeavyTypeface);
            wordFillPaint.setFakeBoldText(!pw.isBackgroundVocal);
            wordFillPaint.setTextSize(sz);
            float w = wordFillPaint.measureText(pw.displayText);
            if (w > maxRowW && w > 1f) {
                sz *= (maxRowW / w);
                wordFillPaint.setTextSize(sz);
                w = wordFillPaint.measureText(pw.displayText);
            }
            pw.textSizePx = sz;
            pw.widthPx = w;
        }

        // Greedy row packing into up to MAX_POSTER_ROWS (skipping spineWordSlot when in Scene 4)
        float spaceGap = layoutIsCjk ? dp(2f) : dp(7f);
        packIntoRows(maxRowW, spaceGap);

        // Shrink uniformly if vertical height exceeds 74% of safeHeight so block never clips top/bottom
        float maxBlockH = safeHeight * 0.72f;
        if (packedBlockHeight > maxBlockH && packedBlockHeight > 1f) {
            float shrink = Math.max(0.55f, maxBlockH / packedBlockHeight);
            for (int i = 0; i < activeWordCount; i++) {
                wordPool[i].textSizePx *= shrink;
                wordFillPaint.setTypeface(wordPool[i].isBackgroundVocal ? posterItalicTypeface : posterHeavyTypeface);
                wordFillPaint.setFakeBoldText(!wordPool[i].isBackgroundVocal);
                wordFillPaint.setTextSize(wordPool[i].textSizePx);
                wordPool[i].widthPx = wordFillPaint.measureText(wordPool[i].displayText);
            }
            packIntoRows(maxRowW, spaceGap * shrink);
        }
    }

    private void packIntoRows(float maxRowW, float spaceGap) {
        activeRowCount = 0;
        PosterRow cur = null;
        float cursorX = 0f;

        for (int i = 0; i < activeWordCount; i++) {
            if (i == spineWordSlot) continue;
            PosterWord pw = wordPool[i];
            float gap = (cur == null || cur.wordCount == 0) ? 0f : spaceGap;

            boolean forceBreak = (cur != null && cur.wordCount > 0)
                    && ((cursorX + gap + pw.widthPx > maxRowW)
                    || (pw.isHero && cur.wordCount >= 2 && activeRowCount < MAX_POSTER_ROWS - 1));

            if (cur == null || (forceBreak && activeRowCount < MAX_POSTER_ROWS)) {
                cur = rowPool[activeRowCount++];
                cur.startWordSlot = i;
                cur.wordCount = 0;
                cur.totalWidth = 0f;
                cur.maxTextSize = 0f;
                cur.ascent = 0f;
                cur.height = 0f;
                cur.hasHero = false;
                cursorX = 0f;
                gap = 0f;
            }

            // Ensure contiguous word indices inside each row (safe because spineWordSlot is 0 or last)
            pw.rowIndex = activeRowCount - 1;
            pw.x = cursorX + gap;
            cursorX += gap + pw.widthPx;
            cur.wordCount++;
            cur.totalWidth = cursorX;
            if (pw.textSizePx > cur.maxTextSize) {
                cur.maxTextSize = pw.textSizePx;
            }
            if (pw.isHero) {
                cur.hasHero = true;
            }
        }

        // Compute tight Swiss poster row vertical heights & RTL horizontal order
        float y = 0f;
        float maxW = 0f;
        for (int r = 0; r < activeRowCount; r++) {
            PosterRow row = rowPool[r];
            wordFillPaint.setTypeface(posterHeavyTypeface);
            wordFillPaint.setFakeBoldText(true);
            wordFillPaint.setTextSize(row.maxTextSize);
            row.ascent = -wordFillPaint.ascent() * 0.94f;
            row.height = (wordFillPaint.descent() - wordFillPaint.ascent()) * 0.92f;
            row.topY = y;
            y += row.height + dp(4f);
            if (row.totalWidth > maxW) {
                maxW = row.totalWidth;
            }
            if (layoutIsRtl) {
                float rightCursor = row.totalWidth;
                for (int i = 0; i < row.wordCount; i++) {
                    PosterWord pw = wordPool[row.startWordSlot + i];
                    rightCursor -= pw.widthPx;
                    pw.x = Math.max(0f, rightCursor);
                    rightCursor -= spaceGap;
                }
            }
        }
        packedBlockHeight = Math.max(0f, y - dp(4f));
        packedBlockWidth = maxW;
    }

    // =========================================================================
    // Pure-Java Helpers (Host-JVM Unit Testable)
    // =========================================================================

    static int selectSceneStyle(int lineIndex, boolean isChorus) {
        int safeIdx = Math.max(0, lineIndex);
        if (isChorus && (safeIdx % 2 == 0)) {
            return SCENE_KNOCKOUT_RIBBON;
        }
        return safeIdx % SCENE_COUNT;
    }

    static String formatPosterToken(String token, boolean isRtl, boolean isCjk) {
        if (token == null) return "";
        String trimmed = token.trim();
        if (trimmed.isEmpty() || isRtl || isCjk) {
            return trimmed;
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    static boolean isConnectorToken(String token) {
        if (token == null) return true;
        String clean = stripPunctuation(token).toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return true;
        return CONNECTOR_WORDS.contains(clean);
    }

    static int pickHeroWordIndex(PosterWord[] words, int count) {
        if (words == null || count <= 0) return 0;
        int bestIdx = 0;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < count; i++) {
            PosterWord pw = words[i];
            if (pw == null || pw.displayText.isEmpty()) continue;
            int len = stripPunctuation(pw.displayText).length();
            int score = len * 10;
            if (pw.isConnector) score -= 40;
            if (pw.isBackgroundVocal) score -= 35;
            if (pw.displayText.endsWith("!") || pw.displayText.endsWith("?")) score += 22;
            // Slight bias toward later punchline words on equal length
            score += i;
            if (score >= bestScore) {
                bestScore = score;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static String stripPunctuation(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && !Character.isLetterOrDigit(s.charAt(start))) start++;
        while (end > start && !Character.isLetterOrDigit(s.charAt(end - 1))) end--;
        return s.substring(start, end);
    }

    private static int blendArgb(int c1, int c2, float ratio) {
        float t = clamp01(ratio);
        float inv = 1f - t;
        int a = Math.round(((c1 >>> 24) & 0xFF) * inv + ((c2 >>> 24) & 0xFF) * t);
        int r = Math.round(((c1 >>> 16) & 0xFF) * inv + ((c2 >>> 16) & 0xFF) * t);
        int g = Math.round(((c1 >>> 8) & 0xFF) * inv + ((c2 >>> 8) & 0xFF) * t);
        int b = Math.round((c1 & 0xFF) * inv + (c2 & 0xFF) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private float dp(float v) {
        return v * density;
    }

    private float sp(float v) {
        return v * scaledDensity;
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
