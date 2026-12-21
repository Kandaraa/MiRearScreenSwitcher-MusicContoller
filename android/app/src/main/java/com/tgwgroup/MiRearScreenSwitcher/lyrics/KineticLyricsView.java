package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import com.tgwgroup.MiRearScreenSwitcher.BuildConfig;

import java.util.Locale;

/**
 * COTODAMA-inspired 60-120fps kinetic typography & ambient edge glow Canvas view
 * engineered for the Xiaomi 17 Pro's rear OLED Display 1.
 *
 * Guarantees:
 * - Pure #000000 OLED background
 * - Zero heap allocations inside {@link #onDraw(Canvas)} and {@link Choreographer.FrameCallback#doFrame(long)}
 * - Hardware-acceleration-safe multi-layer perimeter Ambient Edge Glow
 * - 4 distinct {@link KineticMood} visual presets (NEON_IMPACT, EDITORIAL_STAGGER, CYBER_PULSE, VELVET_DRIFT)
 * - Automatic Choreographer teardown on detach, hide, pause, or Display 1 STATE_OFF
 */
public final class KineticLyricsView extends View {
    private static final long AUTO_OFFSET_PILL_VISIBLE_MS = 6000L;
    private static final long MANUAL_SYNC_PILL_VISIBLE_MS = 3500L;
    private static final long AUTO_OFFSET_PILL_FADE_MS = 900L;
    private static final long PLAY_PAUSE_FLASH_DURATION_MS = 450L;
    private static final long CORNER_NAV_TAP_FLASH_MS = 220L;
    private static final long HOLD_SEEK_TRIGGER_DELAY_MS = 280L;
    private static final float SIDE_SEEK_ZONE_FRACTION = 0.25f;
    private static final float CORNER_NAV_HIT_HEIGHT_FRACTION = 0.18f;
    private static final float CORNER_NAV_HIT_WIDTH_FRACTION = 0.22f;
    private static final float PAUSED_IDLE_ENERGY_EPSILON = 0.002f;
    private static final float DISPLAY1_CORNER_RATIO = 97f / 572f;

    // Clearly named Xiaomi 17 Pro Display 1 (904x572, 296px camera cutout) dual-lens ring constants
    static final float CAMERA_RING_CENTER_X_RATIO = 0.50f;
    static final float CAMERA_TOP_LENS_CENTER_Y_RATIO = 0.242f;
    static final float CAMERA_BOTTOM_LENS_CENTER_Y_RATIO = 0.758f;
    static final float CAMERA_TOP_LENS_CUTOUT_Y_SHIFT_PX = -14f;
    static final float CAMERA_BOTTOM_LENS_CUTOUT_Y_SHIFT_PX = 14f;
    static final float CAMERA_RING_RADIUS_RATIO_OF_CUTOUT = 0.465f;
    static final float CAMERA_RING_STROKE_DP = 4.5f;
    static final float CAMERA_RING_HALO_STROKE_DP = 11.5f;
    static final float CAMERA_RING_CUTOUT_PAD_PX = 28f;

    // Hardware-verified Xiaomi 17 Pro (904x572) perfected base calibration baked into 0px slider defaults
    static final float CAMERA_TOP_DEFAULT_DX_PX = 0f;
    static final float CAMERA_TOP_DEFAULT_DY_PX = 8f;
    static final float CAMERA_TOP_DEFAULT_DR_PX = 6f;
    static final float CAMERA_BOTTOM_DEFAULT_DX_PX = 1f;
    static final float CAMERA_BOTTOM_DEFAULT_DY_PX = -11f;
    static final float CAMERA_BOTTOM_DEFAULT_DR_PX = 6f;

    public interface OnSyncOffsetChangedListener {
        void onSyncOffsetCommitted(long newOffsetMs);
    }

    public interface OnSeekCommittedListener {
        void onSeekCommitted(long targetPositionMs);
    }

    // Reusable layout, mood, and audio state (zero allocations per frame)
    private final KineticLyricsLayoutEngine layoutEngine = new KineticLyricsLayoutEngine();
    private final KineticLyricsLayoutEngine.FrameState frameState = new KineticLyricsLayoutEngine.FrameState();
    private final KineticLyricsLayoutEngine.WrappedLineLayout activeLayout =
            new KineticLyricsLayoutEngine.WrappedLineLayout();
    private final KineticLyricsLayoutEngine.WrappedLineLayout prevLayout =
            new KineticLyricsLayoutEngine.WrappedLineLayout();
    private final KineticLyricsLayoutEngine.WrappedLineLayout nextLayout =
            new KineticLyricsLayoutEngine.WrappedLineLayout();
    private final LyricsMoodClassifier moodClassifier = new LyricsMoodClassifier();
    private final AudioEnergySnapshot frameSnapshot = new AudioEnergySnapshot();

    // Pre-allocated Paints, RectFs, Matrix, and Typefaces
    private final Paint edgeGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeWordPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeWordHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgVocalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint contextLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint artistPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint attributionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint loadingDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cameraRingTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cameraRingHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cameraRingProgressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerNavShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerNavPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF edgeRect = new RectF();
    private final Path edgeClipPath = new Path();
    private final RectF topCameraRingRect = new RectF();
    private final RectF bottomCameraRingRect = new RectF();
    private final RectF pillRect = new RectF();
    private final RectF sweepClipRect = new RectF();
    private final RectF introTrackRect = new RectF();
    private final RectF introFillRect = new RectF();
    private final RectF pauseBarRect = new RectF();
    private final Path playIconPath = new Path();
    private final Path prevIconPath = new Path();
    private final Path nextIconPath = new Path();
    private final RectF prevHitRect = new RectF();
    private final RectF nextHitRect = new RectF();
    private final Matrix glowMatrix = new Matrix();

    private final Typeface boldSansTypeface;
    private final Typeface condensedBoldTypeface;
    private final Typeface editorialSerifTypeface;
    private final Typeface italicTypeface;
    private final Typeface lightSansTypeface;
    private final KineticPosterRenderer posterRenderer;

    // Pre-allocated width measurers
    private final KineticLyricsLayoutEngine.TextWidthMeasurer activeMeasurer = activeWordPaint::measureText;
    private final KineticLyricsLayoutEngine.TextWidthMeasurer bgVocalMeasurer = bgVocalPaint::measureText;
    private final KineticLyricsLayoutEngine.TextWidthMeasurer contextMeasurer = contextLinePaint::measureText;

    // Geometry & density metrics
    private final float density;
    private final float scaledDensity;
    private final int touchSlopPx;
    private int safeLeftPx = 0;
    private int safeTopPx = 0;
    private int safeRightPx = 0;
    private int safeBottomPx = 0;
    private boolean cameraOnLeft = true;
    private int cameraCutoutPx = 0;
    private Rect systemTopLensRect = null;
    private Rect systemBottomLensRect = null;
    private boolean cameraRingsValid = false;
    private boolean cameraRingsEnabled = true;
    private float topRingOffsetX = 0f;
    private float topRingOffsetY = 0f;
    private float topRingSizeDelta = 0f;
    private float bottomRingOffsetX = 0f;
    private float bottomRingOffsetY = 0f;
    private float bottomRingSizeDelta = 0f;
    private LyricsPreferences.EdgeGlowStyle edgeGlowStyle = LyricsPreferences.EdgeGlowStyle.BOLD;
    private float ringClearanceLeftPx = 0f;
    private float ringClearanceRightInsetPx = 0f;
    private float cornerRadiusPx;
    private SweepGradient edgeSweepGradient;
    private final int[] edgeGradientColors = new int[5];

    // Bound media, lyrics, palette, and audio analyzer
    private AudioEnergyAnalyzer audioEnergyAnalyzer;
    private SyncedLyrics lyrics;
    private LyricsOffsetStore.OffsetResolution offsetResolution;
    private long activeOffsetMs = 0L;
    private LyricsColorPalette palette = LyricsPaletteExtractor.fromFallbackColor(0xFF4ADE80);
    private KineticMood activeMood = KineticMood.EDITORIAL_STAGGER;
    private String trackTitle = "";
    private String trackArtist = "";
    private String fallbackTitleLine1 = "";
    private String fallbackTitleLine2 = "";
    private int cachedFallbackTitleWidth = -1;
    private String rawFooterText = "";
    private String cachedEllipsizedFooterText = "";
    private int cachedFooterWidth = -1;
    private boolean isLoading = false;

    // Cached sync/seek pill text, visibility timer, and touch gesture state
    private String autoOffsetPillText = "";
    private long autoOffsetShownAtMs = -1L;
    private long syncPillVisibleDurationMs = AUTO_OFFSET_PILL_VISIBLE_MS;
    private boolean autoOffsetPillVisibleThisFrame = false;
    private long lastFormattedManualOffsetMs = Long.MIN_VALUE;
    private float downX = 0f;
    private float downY = 0f;
    private long dragStartOffsetMs = 0L;
    private boolean isScrubbingSync = false;

    // Press-and-hold side-zone song seeking state (Option A: left 25% rewind, right 25% fast-forward)
    private boolean isHoldSeeking = false;
    private int pendingHoldSeekDirection = 0; // -1 = rewind, +1 = fast-forward, 0 = none
    private int activeHoldSeekDirection = 0;
    private long holdSeekStartedAtMs = -1L;
    private long holdSeekStartPosMs = 0L;
    private long holdSeekPreviewMs = 0L;
    private long lastFormattedSeekSec = -1L;
    private String activeSeekPillText = "";

    // Center single-tap Play/Pause translucent flash state & bottom-corner Prev/Next tap state
    private long playPauseFlashAtMs = -1L;
    private boolean flashShowsPauseIcon = false;
    private float cornerNavShadowOffsetY = 0f;
    private boolean cornerNavGeometryValid = false;
    private long prevTapFlashAtMs = -1L;
    private long nextTapFlashAtMs = -1L;

    // Playback clock state
    private long lastKnownPositionMs = 0L;
    private long trackDurationMs = 0L;
    private long lastUpdateElapsedMs = 0L;
    private float playbackSpeed = 1.0f;
    private boolean isPlaying = false;
    private float targetVolumeLevel = 0.5f;
    private float displayedVolumeLevel = 0.5f;

    // Cached layout invalidation keys
    private int cachedActiveLineIdx = -2;
    private int cachedPrevLineIdx = -2;
    private int cachedNextLineIdx = -2;
    private KineticMood cachedLayoutMood = null;
    private int cachedLayoutWidth = -1;

    // Animation & Choreographer loop state
    private boolean renderingRequested = false;
    private boolean choreographerPosted = false;
    private float glowRotationDeg = 0f;
    private long lastAnimFrameMs = -1L;
    private Runnable onAutoOffsetPillClickListener;
    private OnSyncOffsetChangedListener onSyncOffsetChangedListener;
    private Runnable onPlayPauseTapListener;
    private Runnable onPreviousTrackTapListener;
    private Runnable onNextTrackTapListener;
    private OnSeekCommittedListener onSeekCommittedListener;

    private final Runnable holdSeekActivateRunnable = new Runnable() {
        @Override
        public void run() {
            if (pendingHoldSeekDirection == 0 || isScrubbingSync || !isAttachedToWindow()) {
                return;
            }
            long effDur = resolveEffectiveDurationMs();
            if (effDur <= 0L) {
                pendingHoldSeekDirection = 0;
                return;
            }
            isHoldSeeking = true;
            activeHoldSeekDirection = pendingHoldSeekDirection;
            holdSeekStartedAtMs = monotonicNowMs();
            holdSeekStartPosMs = KineticLyricsLayoutEngine.interpolatePositionMs(
                    lastKnownPositionMs, lastUpdateElapsedMs, holdSeekStartedAtMs,
                    playbackSpeed, isPlaying, effDur);
            holdSeekPreviewMs = holdSeekStartPosMs;
            lastFormattedSeekSec = -1L;
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            stepFrame(holdSeekStartedAtMs);
            if (renderingRequested) {
                postNextChoreographerFrame();
            }
            invalidate();
        }
    };

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            choreographerPosted = false;
            if (!renderingRequested || !isAttachedToWindow() || getVisibility() != VISIBLE) {
                return;
            }
            long nowMs = monotonicNowMs();
            stepFrame(nowMs);
            invalidate();

            // Keep animating at 60-120fps while playing, loading, scrubbing, hold-seeking, flashing, or decaying
            boolean pillAnimating = isScrubbingSync || isHoldSeeking || (!autoOffsetPillText.isEmpty()
                    && autoOffsetShownAtMs >= 0L
                    && (nowMs - autoOffsetShownAtMs) < syncPillVisibleDurationMs);
            boolean flashAnimating = (playPauseFlashAtMs >= 0L
                    && (nowMs - playPauseFlashAtMs) < PLAY_PAUSE_FLASH_DURATION_MS)
                    || (prevTapFlashAtMs >= 0L
                    && (nowMs - prevTapFlashAtMs) < CORNER_NAV_TAP_FLASH_MS)
                    || (nextTapFlashAtMs >= 0L
                    && (nowMs - nextTapFlashAtMs) < CORNER_NAV_TAP_FLASH_MS);
            boolean stillDecaying = frameSnapshot.overall > PAUSED_IDLE_ENERGY_EPSILON
                    || frameSnapshot.beatImpulse > PAUSED_IDLE_ENERGY_EPSILON
                    || frameState.lineTransition < 0.999f
                    || Math.abs(targetVolumeLevel - displayedVolumeLevel) > 0.002f
                    || (activeMood == KineticMood.KINETIC_POSTER && posterRenderer.isAnimating(nowMs));

            if (isPlaying || isLoading || stillDecaying || pillAnimating || flashAnimating) {
                postNextChoreographerFrame();
            }
        }
    };

    public KineticLyricsView(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        this.touchSlopPx = ViewConfiguration.get(context).getScaledTouchSlop();
        this.cornerRadiusPx = 97f;
        setFitsSystemWindows(false);

        boldSansTypeface = Typeface.create("sans-serif", Typeface.BOLD);
        condensedBoldTypeface = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        editorialSerifTypeface = Typeface.create(Typeface.SERIF, Typeface.BOLD);
        italicTypeface = Typeface.create("sans-serif", Typeface.ITALIC);
        lightSansTypeface = Typeface.create("sans-serif-light", Typeface.NORMAL);
        posterRenderer = new KineticPosterRenderer(
                density, scaledDensity, condensedBoldTypeface, boldSansTypeface, italicTypeface);

        setClickable(true);
        initPaints();
        applyMoodTypography(activeMood);
        rebuildEdgeGradient();
    }

    private void initPaints() {
        edgeGlowPaint.setStyle(Paint.Style.STROKE);
        edgeGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        edgeGlowPaint.setStrokeJoin(Paint.Join.ROUND);

        activeWordPaint.setStyle(Paint.Style.FILL);
        activeWordPaint.setSubpixelText(true);

        activeWordHaloPaint.setStyle(Paint.Style.STROKE);
        activeWordHaloPaint.setStrokeWidth(dp(2.5f));
        activeWordHaloPaint.setStrokeJoin(Paint.Join.ROUND);

        bgVocalPaint.setStyle(Paint.Style.FILL);
        bgVocalPaint.setTypeface(italicTypeface);
        bgVocalPaint.setSubpixelText(true);

        contextLinePaint.setStyle(Paint.Style.FILL);
        contextLinePaint.setSubpixelText(true);

        titlePaint.setStyle(Paint.Style.FILL);
        titlePaint.setTypeface(boldSansTypeface);
        titlePaint.setTextSize(sp(21f));
        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setSubpixelText(true);

        artistPaint.setStyle(Paint.Style.FILL);
        artistPaint.setTypeface(lightSansTypeface);
        artistPaint.setTextSize(sp(13.5f));
        artistPaint.setTextAlign(Paint.Align.CENTER);
        artistPaint.setSubpixelText(true);

        attributionPaint.setStyle(Paint.Style.FILL);
        attributionPaint.setTypeface(lightSansTypeface);
        attributionPaint.setTextSize(sp(9f));
        attributionPaint.setTextAlign(Paint.Align.CENTER);
        attributionPaint.setColor(0x59FFFFFF);

        pillBgPaint.setStyle(Paint.Style.FILL);
        pillBgPaint.setColor(0xCC121418);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        pillStrokePaint.setStrokeWidth(dp(1f));
        pillStrokePaint.setColor(0x44FFFFFF);

        pillTextPaint.setStyle(Paint.Style.FILL);
        pillTextPaint.setTypeface(boldSansTypeface);
        pillTextPaint.setTextSize(sp(10.5f));
        pillTextPaint.setTextAlign(Paint.Align.CENTER);
        pillTextPaint.setColor(0xE6FFFFFF);

        accentBarPaint.setStyle(Paint.Style.FILL);
        loadingDotPaint.setStyle(Paint.Style.FILL);

        cameraRingTrackPaint.setStyle(Paint.Style.STROKE);
        cameraRingTrackPaint.setStrokeCap(Paint.Cap.ROUND);
        cameraRingTrackPaint.setStrokeWidth(dp(CAMERA_RING_STROKE_DP));
        cameraRingTrackPaint.setColor(0x2EFFFFFF);

        cameraRingHaloPaint.setStyle(Paint.Style.STROKE);
        cameraRingHaloPaint.setStrokeCap(Paint.Cap.ROUND);
        cameraRingHaloPaint.setStrokeWidth(dp(CAMERA_RING_HALO_STROKE_DP));

        cameraRingProgressPaint.setStyle(Paint.Style.STROKE);
        cameraRingProgressPaint.setStrokeCap(Paint.Cap.ROUND);
        cameraRingProgressPaint.setStrokeWidth(dp(CAMERA_RING_STROKE_DP));

        flashBgPaint.setStyle(Paint.Style.FILL);
        flashBgPaint.setColor(0xA6000000);
        flashStrokePaint.setStyle(Paint.Style.STROKE);
        flashStrokePaint.setStrokeWidth(dp(1.5f));
        flashIconPaint.setStyle(Paint.Style.FILL);
        flashIconPaint.setColor(Color.WHITE);

        // Matched to RearMediaShadeController.CloseIconDrawable (17% translucent white + subtle drop shadow)
        float navStroke = Math.max(1.35f, 1.55f * density);
        cornerNavShadowOffsetY = 0.8f * density;
        cornerNavShadowPaint.setColor(0x18000000);
        cornerNavShadowPaint.setStyle(Paint.Style.STROKE);
        cornerNavShadowPaint.setStrokeCap(Paint.Cap.ROUND);
        cornerNavShadowPaint.setStrokeJoin(Paint.Join.ROUND);
        cornerNavShadowPaint.setStrokeWidth(navStroke + 1.2f * density);

        cornerNavPaint.setColor(0x2BFFFFFF);
        cornerNavPaint.setStyle(Paint.Style.STROKE);
        cornerNavPaint.setStrokeCap(Paint.Cap.ROUND);
        cornerNavPaint.setStrokeJoin(Paint.Join.ROUND);
        cornerNavPaint.setStrokeWidth(navStroke);
    }

    // =========================================================================
    // Public API
    // =========================================================================

    public void setAudioEnergyAnalyzer(AudioEnergyAnalyzer analyzer) {
        this.audioEnergyAnalyzer = analyzer;
    }

    public void setSafeInsets(int leftPx, int topPx, int rightPx, int bottomPx) {
        if (safeLeftPx == leftPx && safeTopPx == topPx
                && safeRightPx == rightPx && safeBottomPx == bottomPx) {
            return;
        }
        safeLeftPx = Math.max(0, leftPx);
        safeTopPx = Math.max(0, topPx);
        safeRightPx = Math.max(0, rightPx);
        safeBottomPx = Math.max(0, bottomPx);
        recomputeCornerNavGeometry(getWidth(), getHeight());
        invalidateCachedLayouts();
        invalidate();
    }

    /**
     * Configures the Display 1 dual-camera cutout region so both lens progress rings frame the
     * physical lenses accurately. Optional {@code topLensRect} / {@code bottomLensRect} refine
     * geometry if {@link android.view.DisplayCutout#getBoundingRects()} exposes individual lenses.
     */
    public void setCameraCutoutGeometry(
            boolean cameraOnLeft, int cutoutPx, Rect topLensRect, Rect bottomLensRect) {
        this.cameraOnLeft = cameraOnLeft;
        this.cameraCutoutPx = Math.max(0, cutoutPx);
        this.systemTopLensRect = topLensRect != null ? new Rect(topLensRect) : null;
        this.systemBottomLensRect = bottomLensRect != null ? new Rect(bottomLensRect) : null;
        recomputeCameraRingRects(getWidth(), getHeight());
        invalidate();
    }

    public void setLoading(boolean loading) {
        if (this.isLoading == loading) return;
        this.isLoading = loading;
        if (renderingRequested && loading) {
            postNextChoreographerFrame();
        }
        invalidate();
    }

    public void setLyrics(SyncedLyrics lyrics, LyricsOffsetStore.OffsetResolution offset) {
        this.lyrics = lyrics;
        this.offsetResolution = offset;
        this.activeOffsetMs = (offset != null) ? offset.offsetMs : 0L;
        this.lastFormattedManualOffsetMs = Long.MIN_VALUE;
        this.isScrubbingSync = false;
        this.isLoading = false;
        this.rawFooterText = formatFooterText(lyrics);
        this.cachedFooterWidth = -1;
        this.cachedEllipsizedFooterText = "";
        layoutEngine.resetTiming();
        posterRenderer.reset();
        invalidateCachedLayouts();

        if (offset != null && offset.isAutoDetected) {
            long pillMs = offset.suggestedOffsetMs != 0L ? offset.suggestedOffsetMs : offset.offsetMs;
            if (pillMs != 0L) {
                autoOffsetPillText = formatAutoOffsetPillText(pillMs);
                autoOffsetShownAtMs = monotonicNowMs();
                syncPillVisibleDurationMs = AUTO_OFFSET_PILL_VISIBLE_MS;
            } else {
                autoOffsetPillText = "";
                autoOffsetShownAtMs = -1L;
            }
        } else {
            autoOffsetPillText = "";
            autoOffsetShownAtMs = -1L;
        }

        activeMood = moodClassifier.classifyInitial(lyrics, palette);
        applyMoodTypography(activeMood);

        stepFrame(monotonicNowMs());
        if (renderingRequested) {
            postNextChoreographerFrame();
        }
        invalidate();
    }

    public void setPalette(LyricsColorPalette palette) {
        this.palette = (palette != null)
                ? palette
                : LyricsPaletteExtractor.fromFallbackColor(0xFF4ADE80);
        rebuildEdgeGradient();
        if (lyrics != null) {
            activeMood = moodClassifier.classifyInitial(lyrics, this.palette);
            applyMoodTypography(activeMood);
            invalidateCachedLayouts();
        }
        invalidate();
    }

    public void setPlaybackState(long positionMs, long updateElapsedMs, float speed, boolean isPlaying) {
        long fallbackDur = (trackDurationMs > 0L)
                ? trackDurationMs
                : (lyrics != null ? lyrics.durationMs : 0L);
        setPlaybackState(positionMs, fallbackDur, updateElapsedMs, speed, isPlaying);
    }

    public void setPlaybackState(
            long positionMs, long durationMs, long updateElapsedMs, float speed, boolean isPlaying) {
        this.lastKnownPositionMs = Math.max(0L, positionMs);
        if (durationMs > 0L) {
            this.trackDurationMs = durationMs;
        } else if (lyrics != null && lyrics.durationMs > 0L) {
            this.trackDurationMs = lyrics.durationMs;
        } else {
            this.trackDurationMs = 0L;
        }
        this.lastUpdateElapsedMs = updateElapsedMs;
        this.playbackSpeed = speed > 0f ? speed : 1.0f;
        this.isPlaying = isPlaying;

        stepFrame(monotonicNowMs());
        if (renderingRequested) {
            postNextChoreographerFrame();
        }
        invalidate();
    }

    public void setTrackMetadata(String title, String artist) {
        this.trackTitle = title != null ? title : "";
        this.trackArtist = artist != null ? artist : "";
        this.cachedFallbackTitleWidth = -1;
        invalidate();
    }

    /**
     * Updates the live phone media volume fraction (0.0 .. 1.0) rendered by the bottom camera ring.
     */
    public void setVolumeLevel(float level01) {
        float clamped = clamp01(level01);
        if (Math.abs(clamped - targetVolumeLevel) < 0.001f) {
            return;
        }
        targetVolumeLevel = clamped;
        if (renderingRequested && isAttachedToWindow() && getVisibility() == VISIBLE) {
            postNextChoreographerFrame();
        } else {
            displayedVolumeLevel = clamped;
        }
        invalidate();
    }

    public void setMoodPreference(LyricsMoodClassifier.MoodPreference preference) {
        moodClassifier.setPreference(preference);
        activeMood = moodClassifier.getCurrentMood();
        applyMoodTypography(activeMood);
        posterRenderer.reset();
        invalidateCachedLayouts();
        invalidate();
    }

    public void setEdgeGlowStyle(LyricsPreferences.EdgeGlowStyle style) {
        LyricsPreferences.EdgeGlowStyle next =
                (style != null) ? style : LyricsPreferences.EdgeGlowStyle.BOLD;
        if (this.edgeGlowStyle == next) {
            return;
        }
        this.edgeGlowStyle = next;
        invalidate();
    }

    public void setCameraRingConfig(
            boolean enabled,
            float topOffsetX,
            float topOffsetY,
            float topSizeDelta,
            float bottomOffsetX,
            float bottomOffsetY,
            float bottomSizeDelta) {
        this.cameraRingsEnabled = enabled;
        this.topRingOffsetX = LyricsPreferences.clampRingOffset(topOffsetX);
        this.topRingOffsetY = LyricsPreferences.clampRingOffset(topOffsetY);
        this.topRingSizeDelta = LyricsPreferences.clampRingSizeDelta(topSizeDelta);
        this.bottomRingOffsetX = LyricsPreferences.clampRingOffset(bottomOffsetX);
        this.bottomRingOffsetY = LyricsPreferences.clampRingOffset(bottomOffsetY);
        this.bottomRingSizeDelta = LyricsPreferences.clampRingSizeDelta(bottomSizeDelta);
        recomputeCameraRingRects(getWidth(), getHeight());
        invalidate();
    }

    public KineticMood getActiveMood() {
        return activeMood;
    }

    public void setOnAutoOffsetPillClickListener(Runnable listener) {
        this.onAutoOffsetPillClickListener = listener;
    }

    public void setOnSyncOffsetChangedListener(OnSyncOffsetChangedListener listener) {
        this.onSyncOffsetChangedListener = listener;
    }

    public void setOnPlayPauseTapListener(Runnable listener) {
        this.onPlayPauseTapListener = listener;
    }

    public void setOnPreviousTrackTapListener(Runnable listener) {
        this.onPreviousTrackTapListener = listener;
    }

    public void setOnNextTrackTapListener(Runnable listener) {
        this.onNextTrackTapListener = listener;
    }

    public void setOnSeekCommittedListener(OnSeekCommittedListener listener) {
        this.onSeekCommittedListener = listener;
    }

    public long getActiveOffsetMs() {
        return activeOffsetMs;
    }

    public void startRendering() {
        renderingRequested = true;
        lastAnimFrameMs = monotonicNowMs();
        if (isAttachedToWindow() && getVisibility() == VISIBLE) {
            stepFrame(lastAnimFrameMs);
            postNextChoreographerFrame();
            invalidate();
        }
    }

    public void stopRendering() {
        renderingRequested = false;
        removeChoreographerCallback();
    }

    // =========================================================================
    // View Lifecycle & Touch Handling
    // =========================================================================

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (renderingRequested && getVisibility() == VISIBLE) {
            postNextChoreographerFrame();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelHoldSeek();
        removeChoreographerCallback();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && renderingRequested && isAttachedToWindow()) {
            lastAnimFrameMs = monotonicNowMs();
            postNextChoreographerFrame();
        } else if (visibility != VISIBLE) {
            cancelHoldSeek();
            removeChoreographerCallback();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cornerRadiusPx = Math.max(dp(24f), Math.min(w, h) * DISPLAY1_CORNER_RATIO);
        edgeClipPath.reset();
        edgeRect.set(0f, 0f, w, h);
        edgeClipPath.addRoundRect(edgeRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
        recomputeCameraRingRects(w, h);
        recomputeCornerNavGeometry(w, h);
        rebuildEdgeGradient();
        invalidateCachedLayouts();
    }

    private void cancelHoldSeek() {
        removeCallbacks(holdSeekActivateRunnable);
        pendingHoldSeekDirection = 0;
        if (isHoldSeeking) {
            isHoldSeeking = false;
            activeHoldSeekDirection = 0;
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
        }
    }

    private long resolveEffectiveDurationMs() {
        if (trackDurationMs > 0L) return trackDurationMs;
        return (lyrics != null && lyrics.durationMs > 0L) ? lyrics.durationMs : 0L;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int w = getWidth();
        int h = getHeight();
        if (!cornerNavGeometryValid && w > 0 && h > 0) {
            recomputeCornerNavGeometry(w, h);
        }
        float safeLeft = Math.max(safeLeftPx, ringClearanceLeftPx);
        float safeRight = Math.max(safeLeft + dp(40f), w - Math.max(safeRightPx, ringClearanceRightInsetPx));
        float safeWidth = safeRight - safeLeft;
        float leftZoneEnd = safeLeft + safeWidth * SIDE_SEEK_ZONE_FRACTION;
        float rightZoneStart = safeRight - safeWidth * SIDE_SEEK_ZONE_FRACTION;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                dragStartOffsetMs = activeOffsetMs;
                isScrubbingSync = false;
                cancelHoldSeek();

                boolean inBottomCornerNav = cornerNavGeometryValid
                        && (prevHitRect.contains(downX, downY) || nextHitRect.contains(downX, downY));

                // Arm Option A press-and-hold seek if touch lands inside left 25% or right 25% of safe area
                // (excluding the bottom-left / bottom-right track-skip corner hitboxes)
                if (!inBottomCornerNav
                        && resolveEffectiveDurationMs() > 0L
                        && !(autoOffsetPillVisibleThisFrame && pillRect.contains(downX, downY))) {
                    if (downX >= safeLeft && downX < leftZoneEnd) {
                        pendingHoldSeekDirection = -1;
                        postDelayed(holdSeekActivateRunnable, HOLD_SEEK_TRIGGER_DELAY_MS);
                    } else if (downX > rightZoneStart && downX <= safeRight) {
                        pendingHoldSeekDirection = 1;
                        postDelayed(holdSeekActivateRunnable, HOLD_SEEK_TRIGGER_DELAY_MS);
                    }
                }
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;

                // While actively press-and-hold seeking, hold lock until finger release
                if (isHoldSeeking) {
                    return true;
                }

                // Any finger movement past touchSlop cancels pending hold-seek immediately
                if (pendingHoldSeekDirection != 0
                        && (Math.abs(dx) > touchSlopPx || Math.abs(dy) > touchSlopPx)) {
                    removeCallbacks(holdSeekActivateRunnable);
                    pendingHoldSeekDirection = 0;
                }

                if (!isScrubbingSync && Math.abs(dx) > touchSlopPx && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                    isScrubbingSync = true;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                if (isScrubbingSync) {
                    long nextOffset = KineticLyricsLayoutEngine.applySwipeToOffsetMs(dragStartOffsetMs, dx, density);
                    activeOffsetMs = nextOffset;
                    syncPillVisibleDurationMs = MANUAL_SYNC_PILL_VISIBLE_MS;
                    autoOffsetShownAtMs = monotonicNowMs();
                    if (nextOffset != lastFormattedManualOffsetMs) {
                        lastFormattedManualOffsetMs = nextOffset;
                        autoOffsetPillText = KineticLyricsLayoutEngine.formatManualSyncPillText(nextOffset);
                    }
                    stepFrame(autoOffsetShownAtMs);
                    if (renderingRequested) {
                        postNextChoreographerFrame();
                    }
                    invalidate();
                    return true;
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean isUp = (event.getActionMasked() == MotionEvent.ACTION_UP);
                removeCallbacks(holdSeekActivateRunnable);
                pendingHoldSeekDirection = 0;

                if (isHoldSeeking) {
                    long committedMs = holdSeekPreviewMs;
                    isHoldSeeking = false;
                    activeHoldSeekDirection = 0;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    if (isUp) {
                        long now = monotonicNowMs();
                        lastKnownPositionMs = committedMs;
                        lastUpdateElapsedMs = now;
                        if (onSeekCommittedListener != null) {
                            onSeekCommittedListener.onSeekCommitted(committedMs);
                        }
                        stepFrame(now);
                    }
                    if (renderingRequested) {
                        postNextChoreographerFrame();
                    }
                    invalidate();
                    return true;
                }

                if (isScrubbingSync) {
                    isScrubbingSync = false;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    autoOffsetShownAtMs = monotonicNowMs();
                    syncPillVisibleDurationMs = MANUAL_SYNC_PILL_VISIBLE_MS;
                    if (isUp && onSyncOffsetChangedListener != null) {
                        onSyncOffsetChangedListener.onSyncOffsetCommitted(activeOffsetMs);
                    }
                    if (renderingRequested) {
                        postNextChoreographerFrame();
                    }
                    invalidate();
                    return true;
                }

                float upX = event.getX();
                float upY = event.getY();
                float moveDistSq = (upX - downX) * (upX - downX) + (upY - downY) * (upY - downY);
                if (isUp && moveDistSq <= (float) (touchSlopPx * touchSlopPx)) {
                    // 1. Tap on visible top sync pill resets offset to 0.0s
                    if (autoOffsetPillVisibleThisFrame && pillRect.contains(upX, upY)) {
                        activeOffsetMs = 0L;
                        lastFormattedManualOffsetMs = 0L;
                        autoOffsetPillText = KineticLyricsLayoutEngine.formatManualSyncPillText(0L);
                        syncPillVisibleDurationMs = MANUAL_SYNC_PILL_VISIBLE_MS;
                        autoOffsetShownAtMs = monotonicNowMs();
                        stepFrame(autoOffsetShownAtMs);
                        if (onSyncOffsetChangedListener != null) {
                            onSyncOffsetChangedListener.onSyncOffsetCommitted(0L);
                        }
                        if (onAutoOffsetPillClickListener != null) {
                            onAutoOffsetPillClickListener.run();
                        }
                        if (renderingRequested) {
                            postNextChoreographerFrame();
                        }
                        invalidate();
                        return true;
                    }

                    // 2. Bottom-left corner tap -> Previous track (checked before Play/Pause fallback)
                    if (cornerNavGeometryValid && prevHitRect.contains(upX, upY)) {
                        prevTapFlashAtMs = monotonicNowMs();
                        if (onPreviousTrackTapListener != null) {
                            onPreviousTrackTapListener.run();
                        }
                        if (renderingRequested) {
                            postNextChoreographerFrame();
                        }
                        invalidate();
                        return true;
                    }

                    // 3. Bottom-right corner tap -> Next track (checked before Play/Pause fallback)
                    if (cornerNavGeometryValid && nextHitRect.contains(upX, upY)) {
                        nextTapFlashAtMs = monotonicNowMs();
                        if (onNextTrackTapListener != null) {
                            onNextTrackTapListener.run();
                        }
                        if (renderingRequested) {
                            postNextChoreographerFrame();
                        }
                        invalidate();
                        return true;
                    }

                    // 4. Single tap strictly inside the CENTER 50% zone toggles Play / Pause
                    if (upX >= leftZoneEnd && upX <= rightZoneStart && upY >= safeTopPx + dp(28f)) {
                        long now = monotonicNowMs();
                        // Flash the target action icon (paused -> play triangle; playing -> pause bars)
                        flashShowsPauseIcon = !isPlaying;
                        playPauseFlashAtMs = now;
                        if (onPlayPauseTapListener != null) {
                            onPlayPauseTapListener.run();
                        }
                        if (renderingRequested) {
                            postNextChoreographerFrame();
                        }
                        invalidate();
                        return true;
                    }
                }
                return true;
            }

            default:
                return super.onTouchEvent(event);
        }
    }

    private void postNextChoreographerFrame() {
        if (choreographerPosted || !renderingRequested || !isAttachedToWindow() || getVisibility() != VISIBLE) {
            return;
        }
        choreographerPosted = true;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    private void removeChoreographerCallback() {
        if (choreographerPosted) {
            choreographerPosted = false;
            try {
                Choreographer.getInstance().removeFrameCallback(frameCallback);
            } catch (Throwable ignored) {}
        }
    }

    // =========================================================================
    // Zero-Allocation Per-Frame Update
    // =========================================================================

    private void stepFrame(long nowMs) {
        long dtMs = (lastAnimFrameMs < 0L) ? 16L : Math.max(1L, Math.min(50L, nowMs - lastAnimFrameMs));
        lastAnimFrameMs = nowMs;

        long offsetMs = activeOffsetMs;
        long effDurMs = resolveEffectiveDurationMs();
        long evalPosMs = lastKnownPositionMs;
        long evalUpdateMs = lastUpdateElapsedMs;
        boolean evalPlaying = isPlaying;

        if (isHoldSeeking && effDurMs > 0L) {
            long heldMs = Math.max(0L, nowMs - holdSeekStartedAtMs);
            holdSeekPreviewMs = KineticLyricsLayoutEngine.computeHoldSeekTargetMs(
                    holdSeekStartPosMs, heldMs, activeHoldSeekDirection, effDurMs);
            evalPosMs = holdSeekPreviewMs;
            evalUpdateMs = nowMs;
            evalPlaying = false;

            long wholeSec = holdSeekPreviewMs / 1000L;
            if (wholeSec != lastFormattedSeekSec) {
                lastFormattedSeekSec = wholeSec;
                activeSeekPillText = KineticLyricsLayoutEngine.formatSeekPillText(
                        holdSeekPreviewMs, effDurMs, activeHoldSeekDirection);
            }
        }

        // Compute line/word indices, song progress, and instrumental passage detection
        layoutEngine.updateFrameState(
                lyrics, offsetMs, evalPosMs, effDurMs, evalUpdateMs,
                nowMs, playbackSpeed, evalPlaying, frameSnapshot, frameState);

        if (audioEnergyAnalyzer != null) {
            audioEnergyAnalyzer.updateFrame(
                    nowMs,
                    frameState.interpolatedPositionMs,
                    isPlaying,
                    lyrics,
                    frameState.activeLineIndex,
                    frameState.activeWordIndex,
                    playbackSpeed,
                    frameSnapshot);
        } else if (!isPlaying) {
            frameSnapshot.bass *= 0.90f;
            frameSnapshot.mid *= 0.90f;
            frameSnapshot.high *= 0.90f;
            frameSnapshot.overall *= 0.90f;
            frameSnapshot.beatImpulse *= 0.85f;
        }

        // Refresh beat-driven scale & glow with latest energy snapshot
        float chorusBoost = frameState.isChorus ? 1.22f : 1.0f;
        frameState.beatScale = 1.0f + frameSnapshot.beatImpulse * 0.14f * chorusBoost;
        frameState.glowIntensity = clamp01(
                (0.20f + frameSnapshot.bass * 0.42f + frameSnapshot.beatImpulse * 0.38f)
                        * (frameState.isChorus ? 1.18f : 1.0f));

        // Update mood with live audio energy (>= 8000ms hysteresis in AUTO mode)
        KineticMood updatedMood = moodClassifier.updateWithLiveEnergy(frameSnapshot, nowMs);
        if (updatedMood != activeMood) {
            activeMood = updatedMood;
            applyMoodTypography(activeMood);
            invalidateCachedLayouts();
        }

        // Advance perimeter gradient rotation smoothly
        float degPerSec = 14f + frameSnapshot.overall * 36f + frameSnapshot.beatImpulse * 28f;
        glowRotationDeg = (glowRotationDeg + degPerSec * (dtMs / 1000f)) % 360f;

        if (activeMood == KineticMood.KINETIC_POSTER) {
            posterRenderer.stepSpringCamera(dtMs, frameState, frameSnapshot, nowMs);
        }

        // Smoothly interpolate bottom camera ring toward live phone media volume
        float volDiff = targetVolumeLevel - displayedVolumeLevel;
        if (Math.abs(volDiff) <= 0.002f) {
            displayedVolumeLevel = targetVolumeLevel;
        } else {
            float volAlpha = Math.min(1f, dtMs / 90f);
            displayedVolumeLevel += volDiff * volAlpha;
        }
    }

    // =========================================================================
    // Zero-Allocation Hardware-Accelerated Canvas Rendering
    // =========================================================================

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 1. Pure #000000 OLED black backdrop
        canvas.drawColor(Color.BLACK);

        // 2. Perimeter Ambient Edge Glow hugging Display 1 bezel
        drawAmbientEdgeGlow(canvas, w, h);

        // 2b. Dual rear camera lens progress rings inside Display 1's 296px cutout zone
        drawDualCameraProgressRings(canvas);

        float safeLeft = Math.max(safeLeftPx, ringClearanceLeftPx);
        float safeTop = safeTopPx;
        float safeRight = Math.max(safeLeft + dp(40f), w - Math.max(safeRightPx, ringClearanceRightInsetPx));
        float safeBottom = Math.max(safeTop + dp(40f), h - safeBottomPx);
        float safeWidth = safeRight - safeLeft;
        float safeCenterX = (safeLeft + safeRight) * 0.5f;
        float safeCenterY = (safeTop + safeBottom) * 0.5f;

        // 3. Content layer: Loading -> Beat-Reactive Song Title (intro/interlude/instrumental) -> Synced Lyrics
        if (isLoading && lyrics == null) {
            drawLoadingState(canvas, safeCenterX, safeCenterY);
        } else if (lyrics == null || lyrics.isInstrumental || lyrics.lines.isEmpty()) {
            drawBeatReactiveSongTitle(canvas, safeLeft, safeRight, safeBottom, safeCenterX, safeCenterY, false);
        } else {
            ensureWrappedLayouts(safeWidth);
            if (frameState.isInstrumentalPassage || frameState.activeLineIndex < 0) {
                drawBeatReactiveSongTitle(canvas, safeLeft, safeRight, safeBottom, safeCenterX, safeCenterY, true);
            } else {
                drawKineticLyrics(canvas, safeLeft, safeTop, safeRight, safeBottom, safeWidth, safeCenterX, safeCenterY);
            }
        }

        // 4. Subtle bottom grey footer (ellipsized with clearance for bottom-corner Prev/Next icons)
        if (!rawFooterText.isEmpty()) {
            ensureEllipsizedFooter(Math.max(dp(40f), safeWidth - dp(76f)));
            if (!cachedEllipsizedFooterText.isEmpty()) {
                canvas.drawText(cachedEllipsizedFooterText, safeCenterX, safeBottom - dp(2f), attributionPaint);
            }
        }

        // 4b. Subtle bottom-left (Previous |<) & bottom-right (Next >|) corner icons
        drawBottomCornerTrackControls(canvas);

        // 5. Top transient pill (active Hold-Seek time preview OR Sync offset pill)
        if (isHoldSeeking && !activeSeekPillText.isEmpty()) {
            drawTransientPill(canvas, activeSeekPillText, safeCenterX, safeTop, 1f, true);
            autoOffsetPillVisibleThisFrame = false;
        } else {
            drawAutoOffsetPillIfVisible(canvas, safeCenterX, safeTop);
        }

        // 6. Center single-tap translucent Play/Pause flash confirmation
        drawPlayPauseFlashIfVisible(canvas, safeCenterX, safeCenterY);
    }

    private void drawDualCameraProgressRings(Canvas canvas) {
        if (!cameraRingsEnabled || !cameraRingsValid) return;
        long effDur = resolveEffectiveDurationMs();
        boolean hasDuration = effDur > 0L;
        float songSweepDeg = hasDuration ? (360f * frameState.songProgress) : 0f;
        float volumeSweepDeg = 360f * clamp01(displayedVolumeLevel);

        // Top camera ring tracks live song progress; bottom camera ring tracks phone media volume
        drawSingleCameraRing(canvas, topCameraRingRect, palette.primaryColor, songSweepDeg, hasDuration);
        drawSingleCameraRing(canvas, bottomCameraRingRect, palette.secondaryColor, volumeSweepDeg, true);
    }

    private void drawSingleCameraRing(
            Canvas canvas, RectF ringRect, int ringColor, float sweepDeg, boolean hasDuration) {
        cameraRingTrackPaint.setColor(hasDuration ? 0x2EFFFFFF : 0x1AFFFFFF);
        canvas.drawArc(ringRect, 0f, 360f, false, cameraRingTrackPaint);

        if (!hasDuration || sweepDeg <= 0.3f) {
            return;
        }
        float breath = clamp01(0.35f + frameSnapshot.beatImpulse * 0.45f + frameSnapshot.bass * 0.25f);

        cameraRingHaloPaint.setColor(ringColor);
        cameraRingHaloPaint.setAlpha(Math.round(32f + breath * 64f));
        canvas.drawArc(ringRect, -90f, sweepDeg, false, cameraRingHaloPaint);

        cameraRingProgressPaint.setColor(ringColor);
        cameraRingProgressPaint.setAlpha(Math.round(210f + frameSnapshot.beatImpulse * 45f));
        canvas.drawArc(ringRect, -90f, sweepDeg, false, cameraRingProgressPaint);
    }

    private void recomputeCameraRingRects(int w, int h) {
        if (w <= 0 || h <= 0 || cameraCutoutPx <= 0) {
            cameraRingsValid = false;
            updateRingSafeClearance(w);
            return;
        }

        float strokePx = dp(CAMERA_RING_STROKE_DP);
        float bakedTopDx = LyricsPreferences.effectiveRingOffsetX(CAMERA_TOP_DEFAULT_DX_PX, cameraOnLeft);
        float bakedBotDx = LyricsPreferences.effectiveRingOffsetX(CAMERA_BOTTOM_DEFAULT_DX_PX, cameraOnLeft);
        float effTopDx = LyricsPreferences.effectiveRingOffsetX(topRingOffsetX, cameraOnLeft);
        float effBotDx = LyricsPreferences.effectiveRingOffsetX(bottomRingOffsetX, cameraOnLeft);

        if (systemTopLensRect != null && systemBottomLensRect != null) {
            float topBaseCx = systemTopLensRect.exactCenterX();
            float topBaseCy = systemTopLensRect.exactCenterY() + CAMERA_TOP_LENS_CUTOUT_Y_SHIFT_PX;
            float botBaseCx = systemBottomLensRect.exactCenterX();
            float botBaseCy = systemBottomLensRect.exactCenterY() + CAMERA_BOTTOM_LENS_CUTOUT_Y_SHIFT_PX;
            float halfLensCenterSpacing = (float) Math.hypot(botBaseCx - topBaseCx, botBaseCy - topBaseCy) * 0.5f;

            float topBaseR = computeBaseLensRadius(
                    systemTopLensRect, topBaseCx, topBaseCy, w, h, halfLensCenterSpacing, strokePx)
                    + CAMERA_TOP_DEFAULT_DR_PX;
            float botBaseR = computeBaseLensRadius(
                    systemBottomLensRect, botBaseCx, botBaseCy, w, h, halfLensCenterSpacing, strokePx)
                    + CAMERA_BOTTOM_DEFAULT_DR_PX;

            float finalTopCx = topBaseCx + bakedTopDx + effTopDx;
            float finalTopCy = topBaseCy + CAMERA_TOP_DEFAULT_DY_PX + topRingOffsetY;
            float finalTopR = LyricsPreferences.applyRingSizeDelta(topBaseR, topRingSizeDelta);

            float finalBotCx = botBaseCx + bakedBotDx + effBotDx;
            float finalBotCy = botBaseCy + CAMERA_BOTTOM_DEFAULT_DY_PX + bottomRingOffsetY;
            float finalBotR = LyricsPreferences.applyRingSizeDelta(botBaseR, bottomRingSizeDelta);

            topCameraRingRect.set(
                    finalTopCx - finalTopR, finalTopCy - finalTopR,
                    finalTopCx + finalTopR, finalTopCy + finalTopR);
            bottomCameraRingRect.set(
                    finalBotCx - finalBotR, finalBotCy - finalBotR,
                    finalBotCx + finalBotR, finalBotCy + finalBotR);
            cameraRingsValid = true;
            updateRingSafeClearance(w);
            logCameraRingGeometry("CUTOUT_RECTS", w, h);
            return;
        }

        float cutoutW = cameraCutoutPx;
        float baseCx = cameraOnLeft
                ? (cutoutW * CAMERA_RING_CENTER_X_RATIO)
                : (w - cutoutW * CAMERA_RING_CENTER_X_RATIO);
        float topBaseCy = h * CAMERA_TOP_LENS_CENTER_Y_RATIO;
        float bottomBaseCy = h * CAMERA_BOTTOM_LENS_CENTER_Y_RATIO;

        float halfLensCenterSpacing = Math.abs(bottomBaseCy - topBaseCy) * 0.5f;
        float maxMidRadius = halfLensCenterSpacing - strokePx * 0.6f;
        float maxHorizRadius = Math.min(baseCx, w - baseCx) - strokePx * 0.5f;
        float maxVertRadius = Math.min(topBaseCy, h - bottomBaseCy) - strokePx * 0.5f;
        float maxBaseRadius = Math.min(maxMidRadius, Math.min(maxHorizRadius, maxVertRadius));
        float baseR = Math.min(cutoutW * CAMERA_RING_RADIUS_RATIO_OF_CUTOUT, maxBaseRadius);
        if (baseR < dp(12f)) {
            cameraRingsValid = false;
            updateRingSafeClearance(w);
            return;
        }

        float finalTopCx = baseCx + bakedTopDx + effTopDx;
        float finalTopCy = topBaseCy + CAMERA_TOP_DEFAULT_DY_PX + topRingOffsetY;
        float finalTopR = LyricsPreferences.applyRingSizeDelta(baseR + CAMERA_TOP_DEFAULT_DR_PX, topRingSizeDelta);

        float finalBotCx = baseCx + bakedBotDx + effBotDx;
        float finalBotCy = bottomBaseCy + CAMERA_BOTTOM_DEFAULT_DY_PX + bottomRingOffsetY;
        float finalBotR = LyricsPreferences.applyRingSizeDelta(baseR + CAMERA_BOTTOM_DEFAULT_DR_PX, bottomRingSizeDelta);

        topCameraRingRect.set(
                finalTopCx - finalTopR, finalTopCy - finalTopR,
                finalTopCx + finalTopR, finalTopCy + finalTopR);
        bottomCameraRingRect.set(
                finalBotCx - finalBotR, finalBotCy - finalBotR,
                finalBotCx + finalBotR, finalBotCy + finalBotR);
        cameraRingsValid = true;
        updateRingSafeClearance(w);
        logCameraRingGeometry("FALLBACK_RATIOS", w, h);
    }

    private float computeBaseLensRadius(
            Rect lens,
            float cx,
            float cy,
            int viewW,
            int viewH,
            float halfLensCenterSpacing,
            float strokePx) {
        float desiredR = Math.max(lens.width(), lens.height()) * 0.5f + CAMERA_RING_CUTOUT_PAD_PX;
        float maxMidRadius = halfLensCenterSpacing - strokePx * 0.6f;
        float maxHorizRadius = Math.min(cx, viewW - cx) - strokePx * 0.5f;
        float maxVertRadius = Math.min(cy, viewH - cy) - strokePx * 0.5f;
        float maxRadius = Math.min(maxMidRadius, Math.min(maxHorizRadius, maxVertRadius));
        return Math.max(dp(12f), Math.min(desiredR, maxRadius));
    }

    private void logCameraRingGeometry(String source, int viewW, int viewH) {
        if (!BuildConfig.DEBUG) return;
        try {
            Log.d(LyricsRepository.LOG_TAG, String.format(
                    Locale.US,
                    "CameraRings[%s] enabled=%s view=(%d,%d) top=(%.1f,%.1f,%.1f) bot=(%.1f,%.1f,%.1f)",
                    source,
                    cameraRingsEnabled,
                    viewW,
                    viewH,
                    topCameraRingRect.centerX(),
                    topCameraRingRect.centerY(),
                    topCameraRingRect.width() * 0.5f,
                    bottomCameraRingRect.centerX(),
                    bottomCameraRingRect.centerY(),
                    bottomCameraRingRect.width() * 0.5f));
        } catch (Throwable ignored) {
            // Safe under host-JVM unit tests where android.util.Log is stubbed
        }
    }

    private void updateRingSafeClearance(int viewW) {
        float nextLeft = 0f;
        float nextRightInset = 0f;
        if (cameraRingsEnabled && cameraRingsValid && viewW > 0) {
            float ringPad = dp(CAMERA_RING_HALO_STROKE_DP) * 0.5f + dp(4f);
            float maxClearance = Math.max(0f, viewW - safeRightPx - dp(120f));
            if (cameraOnLeft) {
                float raw = Math.max(topCameraRingRect.right, bottomCameraRingRect.right) + ringPad;
                nextLeft = Math.max(0f, Math.min(raw, maxClearance));
            } else {
                float maxRightClearance = Math.max(0f, viewW - safeLeftPx - dp(120f));
                float minLeftEdge = Math.min(topCameraRingRect.left, bottomCameraRingRect.left) - ringPad;
                nextRightInset = Math.max(0f, Math.min(viewW - minLeftEdge, maxRightClearance));
            }
        }
        if (Math.abs(nextLeft - ringClearanceLeftPx) > 0.5f
                || Math.abs(nextRightInset - ringClearanceRightInsetPx) > 0.5f) {
            ringClearanceLeftPx = nextLeft;
            ringClearanceRightInsetPx = nextRightInset;
            recomputeCornerNavGeometry(viewW, getHeight());
            invalidateCachedLayouts();
        } else if (viewW > 0 && getHeight() > 0) {
            recomputeCornerNavGeometry(viewW, getHeight());
        }
    }

    /**
     * Computes bottom-left (Previous |<) and bottom-right (Next >|) corner icon paths and touch hitboxes.
     * Pre-builds reusable {@link Path} and {@link RectF} fields so {@link #onDraw(Canvas)} allocates zero objects.
     * Honors 180° orientation mirroring ({@code cameraOnLeft == false}) so Previous always stays visual bottom-left
     * and Next always stays visual bottom-right, clear of both the dual-camera cutout and the 97px curved bezel.
     */
    private void recomputeCornerNavGeometry(int w, int h) {
        if (w <= 0 || h <= 0) {
            cornerNavGeometryValid = false;
            return;
        }
        float safeLeft = Math.max(safeLeftPx, ringClearanceLeftPx);
        float safeRight = Math.max(safeLeft + dp(40f), w - Math.max(safeRightPx, ringClearanceRightInsetPx));
        float safeWidth = safeRight - safeLeft;

        // Visual icon centers sit cleanly inside the bottom ~10% band, mirroring the top X close button inset
        float iconCenterY = h - dp(24f);
        float prevCx = cameraOnLeft ? (safeLeft + dp(14f)) : dp(28f);
        float nextCx = cameraOnLeft ? (w - dp(28f)) : (safeRight - dp(14f));

        // Comfortable thumb hitboxes: bottom 18% height x 22% usable width (clamped <24% so never overlapping center 50%)
        float hitTop = h * (1f - CORNER_NAV_HIT_HEIGHT_FRACTION);
        float cornerHitW = Math.min(safeWidth * 0.24f, Math.max(dp(64f), safeWidth * CORNER_NAV_HIT_WIDTH_FRACTION));
        if (cameraOnLeft) {
            prevHitRect.set(Math.max(0f, safeLeft - dp(12f)), hitTop, safeLeft + cornerHitW, h);
            nextHitRect.set(safeRight - cornerHitW, hitTop, w, h);
        } else {
            prevHitRect.set(0f, hitTop, safeLeft + cornerHitW, h);
            nextHitRect.set(safeRight - cornerHitW, hitTop, Math.min(w, safeRight + dp(12f)), h);
        }

        // Pre-build crisp minimal geometric paths matching CloseIconDrawable's ~10dp glyph scale
        float halfW = dp(5.2f);
        float halfH = dp(4.6f);

        prevIconPath.reset();
        prevIconPath.moveTo(prevCx - halfW, iconCenterY - halfH);
        prevIconPath.lineTo(prevCx - halfW, iconCenterY + halfH);
        prevIconPath.moveTo(prevCx + halfW, iconCenterY - halfH);
        prevIconPath.lineTo(prevCx - halfW * 0.22f, iconCenterY);
        prevIconPath.lineTo(prevCx + halfW, iconCenterY + halfH);
        prevIconPath.close();

        nextIconPath.reset();
        nextIconPath.moveTo(nextCx - halfW, iconCenterY - halfH);
        nextIconPath.lineTo(nextCx + halfW * 0.22f, iconCenterY);
        nextIconPath.lineTo(nextCx - halfW, iconCenterY + halfH);
        nextIconPath.close();
        nextIconPath.moveTo(nextCx + halfW, iconCenterY - halfH);
        nextIconPath.lineTo(nextCx + halfW, iconCenterY + halfH);

        cornerNavGeometryValid = true;
    }

    private void drawBottomCornerTrackControls(Canvas canvas) {
        if (!cornerNavGeometryValid) return;
        long nowMs = monotonicNowMs();
        drawCornerNavIcon(canvas, prevIconPath, prevTapFlashAtMs, nowMs);
        drawCornerNavIcon(canvas, nextIconPath, nextTapFlashAtMs, nowMs);
    }

    private void drawCornerNavIcon(Canvas canvas, Path iconPath, long tapFlashAtMs, long nowMs) {
        float boost = 0f;
        if (tapFlashAtMs >= 0L) {
            long elapsed = nowMs - tapFlashAtMs;
            if (elapsed >= 0L && elapsed < CORNER_NAV_TAP_FLASH_MS) {
                float inv = 1f - ((float) elapsed / (float) CORNER_NAV_TAP_FLASH_MS);
                boost = inv * inv;
            }
        }
        // Base 17% opacity (0x2B = 43/255) matching top-right X button; gentle pulse on tap
        int fgAlpha = Math.round(43f + 135f * boost);
        int shAlpha = Math.round(24f + 40f * boost);
        cornerNavShadowPaint.setAlpha(shAlpha);
        cornerNavPaint.setAlpha(fgAlpha);

        canvas.save();
        canvas.translate(0f, cornerNavShadowOffsetY);
        canvas.drawPath(iconPath, cornerNavShadowPaint);
        canvas.restore();
        canvas.drawPath(iconPath, cornerNavPaint);
    }

    private void drawAmbientEdgeGlow(Canvas canvas, int w, int h) {
        if (edgeSweepGradient == null || edgeGlowStyle == LyricsPreferences.EdgeGlowStyle.OFF) {
            return;
        }
        glowMatrix.setRotate(glowRotationDeg, w * 0.5f, h * 0.5f);
        edgeSweepGradient.setLocalMatrix(glowMatrix);
        edgeGlowPaint.setShader(edgeSweepGradient);

        float styleScale = (edgeGlowStyle == LyricsPreferences.EdgeGlowStyle.SUBTLE) ? 0.55f : 1.0f;
        float intensity = (lyrics == null && isLoading)
                ? (0.38f + 0.24f * (float) Math.sin(monotonicNowMs() * 0.004))
                : frameState.glowIntensity;
        float pulseExpand = (1f + frameSnapshot.beatImpulse * 0.34f + (frameState.isChorus ? 0.16f : 0f))
                * styleScale;

        // Anchor strokes flush to (0, 0, w, h) along the 97px rounded Display 1 bezel with lush inward feather
        canvas.save();
        canvas.clipPath(edgeClipPath);
        edgeRect.set(0f, 0f, w, h);
        drawFlushGlowStroke(canvas, dp(54f) * pulseExpand, Math.round(intensity * 24f * styleScale));
        drawFlushGlowStroke(canvas, dp(36f) * pulseExpand, Math.round(intensity * 44f * styleScale));
        drawFlushGlowStroke(canvas, dp(22f) * pulseExpand, Math.round(intensity * 78f * styleScale));
        drawFlushGlowStroke(canvas, dp(11.5f) * pulseExpand, Math.round(intensity * 138f * styleScale));
        drawFlushGlowStroke(
                canvas,
                dp(4.6f) * pulseExpand,
                Math.round(Math.min(245f, (92f + intensity * 153f) * styleScale)));
        canvas.restore();
    }

    private void drawFlushGlowStroke(Canvas canvas, float strokeWidth, int alpha) {
        int clampedAlpha = Math.max(0, Math.min(255, alpha));
        if (clampedAlpha <= 0) return;
        edgeGlowPaint.setStrokeWidth(strokeWidth);
        edgeGlowPaint.setAlpha(clampedAlpha);
        canvas.drawRoundRect(edgeRect, cornerRadiusPx, cornerRadiusPx, edgeGlowPaint);
    }

    private void drawLoadingState(Canvas canvas, float cx, float cy) {
        long now = monotonicNowMs();
        float dotR = dp(4f);
        float spacing = dp(16f);
        for (int i = -1; i <= 1; i++) {
            float phase = (float) Math.sin(now * 0.006 - i * 0.9);
            float scale = 0.72f + 0.40f * Math.max(0f, phase);
            int alpha = Math.round(90f + 150f * Math.max(0f, phase));
            loadingDotPaint.setColor(i == 0 ? palette.primaryColor : palette.secondaryColor);
            loadingDotPaint.setAlpha(alpha);
            canvas.drawCircle(cx + i * spacing, cy, dotR * scale, loadingDotPaint);
        }
    }

    private void drawBeatReactiveSongTitle(
            Canvas canvas,
            float safeLeft,
            float safeRight,
            float safeBottom,
            float cx,
            float cy,
            boolean showCountdownAndPreview) {
        float maxW = Math.max(dp(40f), (safeRight - safeLeft) - dp(12f));
        ensureFallbackTitleLines(maxW);

        float transitionAlpha = 0.35f + 0.65f * frameState.lineTransition;
        float beatPulse = 1.0f + frameSnapshot.beatImpulse * 0.11f + frameSnapshot.bass * 0.045f;
        float lineStep = titlePaint.getFontSpacing() * 1.05f;
        boolean hasTwoLines = !fallbackTitleLine2.isEmpty();
        boolean hasPreview = showCountdownAndPreview && frameState.nextLineIndex >= 0;
        float titleCenterY = hasPreview ? (cy - dp(14f)) : cy;

        canvas.save();
        canvas.scale(beatPulse, beatPulse, cx, titleCenterY);

        // Luminous halo behind the beating song title
        activeWordHaloPaint.setTypeface(titlePaint.getTypeface());
        activeWordHaloPaint.setTextSize(titlePaint.getTextSize());
        activeWordHaloPaint.setTextAlign(Paint.Align.CENTER);
        activeWordHaloPaint.setColor(palette.primaryColor);
        activeWordHaloPaint.setAlpha(Math.round((42f + 88f * frameSnapshot.beatImpulse + 35f * frameSnapshot.bass) * transitionAlpha));

        titlePaint.setColor(palette.primaryColor);
        titlePaint.setAlpha(Math.round(244f * transitionAlpha));

        if (!fallbackTitleLine1.isEmpty()) {
            if (hasTwoLines) {
                float y1 = titleCenterY - lineStep * 0.45f;
                float y2 = titleCenterY + lineStep * 0.55f;
                canvas.drawText(fallbackTitleLine1, cx, y1, activeWordHaloPaint);
                canvas.drawText(fallbackTitleLine2, cx, y2, activeWordHaloPaint);
                canvas.drawText(fallbackTitleLine1, cx, y1, titlePaint);
                canvas.drawText(fallbackTitleLine2, cx, y2, titlePaint);
            } else {
                float y1 = titleCenterY + dp(4f);
                canvas.drawText(fallbackTitleLine1, cx, y1, activeWordHaloPaint);
                canvas.drawText(fallbackTitleLine1, cx, y1, titlePaint);
            }
        }
        // Reset halo align back to LEFT for active word rendering
        activeWordHaloPaint.setTextAlign(Paint.Align.LEFT);

        if (!trackArtist.isEmpty()) {
            artistPaint.setColor(palette.secondaryColor);
            artistPaint.setAlpha(Math.round(190f * transitionAlpha));
            float artistY = hasTwoLines ? (titleCenterY + lineStep * 1.28f) : (titleCenterY + dp(24f));
            drawScaledCenteredText(canvas, trackArtist, cx, artistY, maxW, artistPaint);
        }
        canvas.restore();

        // Minimalist countdown hairline + dimmed upcoming vocal preview during intros & breaks
        if (hasPreview) {
            float barTop = titleCenterY + (hasTwoLines ? (lineStep * 1.55f) : dp(34f));
            if (frameState.passageCountdownProgress > 0f && barTop < safeBottom - dp(26f)) {
                float barW = Math.min(dp(92f), (safeRight - safeLeft) * 0.40f);
                float barH = dp(2.5f);
                float barLeft = cx - barW * 0.5f;

                introTrackRect.set(barLeft, barTop, barLeft + barW, barTop + barH);
                accentBarPaint.setColor(0x30FFFFFF);
                canvas.drawRoundRect(introTrackRect, barH * 0.5f, barH * 0.5f, accentBarPaint);

                float fillW = Math.max(barH, barW * frameState.passageCountdownProgress);
                introFillRect.set(barLeft, barTop, barLeft + fillW, barTop + barH);
                accentBarPaint.setColor(palette.primaryColor);
                accentBarPaint.setAlpha(Math.round(205f * transitionAlpha));
                canvas.drawRoundRect(introFillRect, barH * 0.5f, barH * 0.5f, accentBarPaint);
            }
            if (nextLayout.activeRowCount > 0) {
                float previewY = Math.min(safeBottom - dp(16f), barTop + dp(20f));
                drawContextLayout(canvas, nextLayout, safeLeft, safeRight, previewY, 0.36f * transitionAlpha, 0);
            }
        }
    }

    private void drawPlayPauseFlashIfVisible(Canvas canvas, float cx, float cy) {
        if (playPauseFlashAtMs < 0L) return;
        long elapsed = monotonicNowMs() - playPauseFlashAtMs;
        if (elapsed < 0L || elapsed >= PLAY_PAUSE_FLASH_DURATION_MS) {
            return;
        }
        float t = (float) elapsed / (float) PLAY_PAUSE_FLASH_DURATION_MS;
        float inv = 1f - t;
        float alpha = inv * inv; // smooth quadratic fade-out
        float scale = 0.85f + 0.30f * (1f - inv * inv * inv);

        float radius = dp(26f);
        canvas.save();
        canvas.scale(scale, scale, cx, cy);

        flashBgPaint.setAlpha(Math.round(168f * alpha));
        flashStrokePaint.setColor(palette.primaryColor);
        flashStrokePaint.setAlpha(Math.round(160f * alpha));
        canvas.drawCircle(cx, cy, radius, flashBgPaint);
        canvas.drawCircle(cx, cy, radius, flashStrokePaint);

        flashIconPaint.setAlpha(Math.round(245f * alpha));
        if (flashShowsPauseIcon) {
            float barW = dp(5f);
            float barH = dp(17f);
            float gap = dp(4f);
            float r = dp(1.8f);
            pauseBarRect.set(cx - gap * 0.5f - barW, cy - barH * 0.5f, cx - gap * 0.5f, cy + barH * 0.5f);
            canvas.drawRoundRect(pauseBarRect, r, r, flashIconPaint);
            pauseBarRect.set(cx + gap * 0.5f, cy - barH * 0.5f, cx + gap * 0.5f + barW, cy + barH * 0.5f);
            canvas.drawRoundRect(pauseBarRect, r, r, flashIconPaint);
        } else {
            float triHalfH = dp(9.5f);
            float triW = dp(15f);
            float left = cx - triW * 0.42f;
            playIconPath.reset();
            playIconPath.moveTo(left, cy - triHalfH);
            playIconPath.lineTo(left + triW, cy);
            playIconPath.lineTo(left, cy + triHalfH);
            playIconPath.close();
            canvas.drawPath(playIconPath, flashIconPaint);
        }
        canvas.restore();
    }

    private void drawKineticLyrics(
            Canvas canvas,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom,
            float safeWidth,
            float cx,
            float cy) {
        int activeIdx = frameState.activeLineIndex;
        if (activeIdx < 0) {
            drawBeatReactiveSongTitle(canvas, safeLeft, safeRight, safeBottom, cx, cy, true);
            return;
        }

        if (activeMood == KineticMood.KINETIC_POSTER) {
            posterRenderer.draw(
                    canvas, lyrics, frameState, frameSnapshot, palette,
                    safeLeft, safeTop, safeRight, safeBottom, monotonicNowMs());
            return;
        }

        float transition = frameState.lineTransition;
        float rowHeight = activeWordPaint.getFontSpacing() * 1.08f;
        int activeRows = Math.max(1, activeLayout.activeRowCount);
        float activeBlockHeight = activeRows * rowHeight;

        // Compute mood-specific vertical motion & alignment
        float activeBlockTopY = cy - activeBlockHeight * 0.5f;
        int alignmentMode = 0; // 0 = center, -1 = left, 1 = right
        float translateX = 0f;
        float translateY = 0f;
        float lineBreathScale = 1.0f;

        switch (activeMood) {
            case NEON_IMPACT:
                translateY = (1f - transition) * dp(18f);
                alignmentMode = activeLayout.isRtl ? 1 : 0;
                break;
            case EDITORIAL_STAGGER:
                // Alternating left/right editorial rhythm (respecting RTL polarity)
                boolean even = (activeIdx % 2 == 0);
                alignmentMode = activeLayout.isRtl ? (even ? 1 : -1) : (even ? -1 : 1);
                translateX = (1f - transition) * (alignmentMode < 0 ? -dp(16f) : dp(16f));
                translateY = (1f - transition) * dp(10f);
                break;
            case CYBER_PULSE:
                alignmentMode = activeLayout.isRtl ? 1 : -1;
                translateX = (1f - transition) * (activeLayout.isRtl ? -dp(22f) : dp(22f));
                break;
            case VELVET_DRIFT:
            default:
                alignmentMode = 0;
                float floatWave = (float) Math.sin(monotonicNowMs() * 0.0018) * dp(3.5f);
                translateY = (1f - transition) * dp(14f) + floatWave;
                lineBreathScale = 1.0f + frameSnapshot.overall * 0.055f;
                break;
        }

        // Draw dimmed previous context line above active block
        if (frameState.previousLineIndex >= 0 && prevLayout.activeRowCount > 0) {
            float prevY = activeBlockTopY - dp(16f);
            if (prevY > safeTop + dp(14f)) {
                float prevAlpha = (activeMood == KineticMood.VELVET_DRIFT) ? 0.30f : 0.24f;
                drawContextLayout(canvas, prevLayout, safeLeft, safeRight, prevY, prevAlpha, alignmentMode);
            }
        }

        // Draw dimmed upcoming context line below active block
        if (frameState.nextLineIndex >= 0 && nextLayout.activeRowCount > 0) {
            float nextY = activeBlockTopY + activeBlockHeight + dp(20f);
            if (nextY < safeBottom - dp(16f)) {
                float nextAlpha = (activeMood == KineticMood.VELVET_DRIFT) ? 0.34f : 0.28f;
                drawContextLayout(canvas, nextLayout, safeLeft, safeRight, nextY, nextAlpha, alignmentMode);
            }
        }

        // Subtle CYBER_PULSE high-frequency shimmer accent bar
        if (activeMood == KineticMood.CYBER_PULSE && frameSnapshot.high > 0.05f) {
            float barW = safeWidth * (0.18f + 0.52f * frameState.lineProgress);
            float barY = activeBlockTopY + activeBlockHeight + dp(4f);
            accentBarPaint.setColor(palette.tertiaryColor);
            accentBarPaint.setAlpha(Math.round(55f + 165f * frameSnapshot.high));
            float barLeft = activeLayout.isRtl ? (safeRight - barW) : safeLeft;
            canvas.drawRect(barLeft, barY, barLeft + barW, barY + dp(1.8f), accentBarPaint);
        }

        // Draw active kinetic line
        canvas.save();
        canvas.translate(translateX, translateY);
        if (Math.abs(lineBreathScale - 1f) > 0.001f) {
            canvas.scale(lineBreathScale, lineBreathScale, cx, cy);
        }

        float baseAlphaFactor = (activeMood == KineticMood.VELVET_DRIFT)
                ? (0.35f + 0.65f * transition)
                : (0.60f + 0.40f * transition);
        float ascent = -activeWordPaint.ascent();

        for (int r = 0; r < activeLayout.activeRowCount; r++) {
            KineticLyricsLayoutEngine.WrappedRow row = activeLayout.rows.get(r);
            float rowLeft = computeRowLeft(safeLeft, safeRight, row.totalWidth, alignmentMode);
            float baselineY = activeBlockTopY + r * rowHeight + ascent;

            for (int wIdx = 0; wIdx < row.words.size(); wIdx++) {
                KineticLyricsLayoutEngine.PositionedWord pw = row.words.get(wIdx);
                drawPositionedActiveWord(canvas, pw, rowLeft + pw.x, baselineY, baseAlphaFactor, activeLayout.isRtl);
            }
        }
        canvas.restore();
    }

    private void drawPositionedActiveWord(
            Canvas canvas,
            KineticLyricsLayoutEngine.PositionedWord pw,
            float wordLeft,
            float baselineY,
            float lineAlphaFactor,
            boolean isRtl) {
        int activeWordIdx = frameState.activeWordIndex;
        boolean isCurrent = (pw.wordIndex == activeWordIdx);
        boolean isSung = (activeWordIdx >= 0 && pw.wordIndex < activeWordIdx);

        Paint paint = pw.isBackgroundVocal ? bgVocalPaint : activeWordPaint;
        int heroColor = frameState.isChorus ? palette.secondaryColor : palette.primaryColor;

        // Background vocals / ad-libs (e.g. "(jamais)") in refined translucent italic secondary color
        if (pw.isBackgroundVocal) {
            paint.setColor(palette.secondaryColor);
            float bgAlpha = isCurrent ? 0.90f : (isSung ? 0.68f : 0.42f);
            paint.setAlpha(Math.round(255f * bgAlpha * lineAlphaFactor));
            float bgOffsetY = (activeMood == KineticMood.EDITORIAL_STAGGER) ? -dp(2.5f) : 0f;
            canvas.drawText(pw.text, wordLeft, baselineY + bgOffsetY, paint);
            return;
        }

        // CYBER_PULSE: Smooth LTR / RTL clip-sweep fill synced to wordProgress
        if (activeMood == KineticMood.CYBER_PULSE && isCurrent) {
            float prog = frameState.wordProgress;
            float top = baselineY + paint.ascent() - dp(3f);
            float bottom = baselineY + paint.descent() + dp(3f);

            // Base dimmed word
            paint.setColor(Color.WHITE);
            paint.setAlpha(Math.round(95f * lineAlphaFactor));
            canvas.drawText(pw.text, wordLeft, baselineY, paint);

            // Swept bright fill clip (RTL sweeps right-to-left; LTR sweeps left-to-right)
            float clipL = isRtl ? (wordLeft + pw.width * (1f - prog)) : wordLeft;
            float clipR = isRtl ? (wordLeft + pw.width) : (wordLeft + pw.width * prog);
            if (clipR > clipL + 0.5f) {
                canvas.save();
                sweepClipRect.set(clipL, top, clipR, bottom);
                canvas.clipRect(sweepClipRect);
                paint.setColor(heroColor);
                paint.setAlpha(Math.round(255f * lineAlphaFactor));
                canvas.drawText(pw.text, wordLeft, baselineY, paint);
                canvas.restore();
            }
            return;
        }

        // NEON_IMPACT: Punchy beat-reactive scale pop & subtle halo on active hero word
        if (activeMood == KineticMood.NEON_IMPACT && isCurrent) {
            float wordCx = wordLeft + pw.width * 0.5f;
            float wordCy = baselineY + paint.ascent() * 0.45f;
            float popCurve = (float) Math.sin(Math.min(1f, frameState.wordProgress * 1.4f) * Math.PI);
            float scale = frameState.beatScale + popCurve * 0.05f;

            canvas.save();
            canvas.scale(scale, scale, wordCx, wordCy);

            activeWordHaloPaint.setTypeface(paint.getTypeface());
            activeWordHaloPaint.setTextSize(paint.getTextSize());
            activeWordHaloPaint.setColor(heroColor);
            activeWordHaloPaint.setAlpha(Math.round((55f + 95f * frameSnapshot.beatImpulse) * lineAlphaFactor));
            canvas.drawText(pw.text, wordLeft, baselineY, activeWordHaloPaint);

            paint.setColor(heroColor);
            paint.setAlpha(Math.round(255f * lineAlphaFactor));
            canvas.drawText(pw.text, wordLeft, baselineY, paint);
            canvas.restore();
            return;
        }

        // EDITORIAL_STAGGER & VELVET_DRIFT & non-current words
        if (isCurrent) {
            float wordCx = wordLeft + pw.width * 0.5f;
            float wordCy = baselineY + paint.ascent() * 0.45f;
            float subtleScale = 1.0f + frameSnapshot.beatImpulse * 0.06f;
            canvas.save();
            canvas.scale(subtleScale, subtleScale, wordCx, wordCy);
            paint.setColor(heroColor);
            paint.setAlpha(Math.round(255f * lineAlphaFactor));
            canvas.drawText(pw.text, wordLeft, baselineY, paint);
            canvas.restore();
        } else if (isSung) {
            paint.setColor(palette.isMonochrome ? Color.WHITE : palette.tertiaryColor);
            paint.setAlpha(Math.round(220f * lineAlphaFactor));
            canvas.drawText(pw.text, wordLeft, baselineY, paint);
        } else {
            paint.setColor(Color.WHITE);
            float upcomingAlpha = (lyrics != null && lyrics.syncLevel == SyncedLyrics.SyncLevel.LINE) ? 0.88f : 0.38f;
            paint.setAlpha(Math.round(255f * upcomingAlpha * lineAlphaFactor));
            canvas.drawText(pw.text, wordLeft, baselineY, paint);
        }
    }

    private void drawContextLayout(
            Canvas canvas,
            KineticLyricsLayoutEngine.WrappedLineLayout layout,
            float safeLeft,
            float safeRight,
            float baselineY,
            float alpha,
            int alignmentMode) {
        if (layout.activeRowCount <= 0) return;
        KineticLyricsLayoutEngine.WrappedRow row = layout.rows.get(0);
        float rowLeft = computeRowLeft(safeLeft, safeRight, row.totalWidth, alignmentMode);
        contextLinePaint.setColor(Color.WHITE);
        contextLinePaint.setAlpha(Math.round(255f * clamp01(alpha)));
        for (int i = 0; i < row.words.size(); i++) {
            KineticLyricsLayoutEngine.PositionedWord pw = row.words.get(i);
            canvas.drawText(pw.text, rowLeft + pw.x, baselineY, contextLinePaint);
        }
    }

    private void drawAutoOffsetPillIfVisible(Canvas canvas, float safeCenterX, float safeTop) {
        autoOffsetPillVisibleThisFrame = false;
        if (autoOffsetPillText.isEmpty() || autoOffsetShownAtMs < 0L) {
            return;
        }
        float alpha = 1f;
        if (!isScrubbingSync) {
            long elapsed = monotonicNowMs() - autoOffsetShownAtMs;
            if (elapsed >= syncPillVisibleDurationMs) {
                return;
            }
            long fadeStart = Math.max(0L, syncPillVisibleDurationMs - AUTO_OFFSET_PILL_FADE_MS);
            if (elapsed > fadeStart) {
                alpha = clamp01(1f - (float) (elapsed - fadeStart) / (float) AUTO_OFFSET_PILL_FADE_MS);
            }
        }
        if (alpha <= 0.01f) return;
        drawTransientPill(canvas, autoOffsetPillText, safeCenterX, safeTop, alpha, isScrubbingSync);
        autoOffsetPillVisibleThisFrame = true;
    }

    private void drawTransientPill(
            Canvas canvas,
            String text,
            float safeCenterX,
            float safeTop,
            float alpha,
            boolean activeHighlight) {
        float textW = pillTextPaint.measureText(text);
        float padH = dp(11f);
        float pillH = dp(24f);
        float pillW = textW + padH * 2f;
        float top = safeTop + dp(2f);
        pillRect.set(safeCenterX - pillW * 0.5f, top, safeCenterX + pillW * 0.5f, top + pillH);

        pillBgPaint.setAlpha(Math.round((activeHighlight ? 230f : 204f) * alpha));
        pillStrokePaint.setColor(palette.primaryColor);
        pillStrokePaint.setStrokeWidth(activeHighlight ? dp(1.6f) : dp(1f));
        pillStrokePaint.setAlpha(Math.round((activeHighlight ? 235f : 120f) * alpha));
        pillTextPaint.setAlpha(Math.round(242f * alpha));

        float r = pillH * 0.5f;
        canvas.drawRoundRect(pillRect, r, r, pillBgPaint);
        canvas.drawRoundRect(pillRect, r, r, pillStrokePaint);

        float textBaseline = pillRect.centerY() - (pillTextPaint.ascent() + pillTextPaint.descent()) * 0.5f;
        canvas.drawText(text, safeCenterX, textBaseline, pillTextPaint);
    }

    // =========================================================================
    // Layout Caching & Mood Typography Setup
    // =========================================================================

    private void ensureWrappedLayouts(float safeWidth) {
        int roundedW = Math.round(safeWidth);
        boolean geometryOrMoodChanged = (roundedW != cachedLayoutWidth || activeMood != cachedLayoutMood);

        int activeIdx = frameState.activeLineIndex;
        int prevIdx = frameState.previousLineIndex;
        int nextIdx = frameState.nextLineIndex;

        if (geometryOrMoodChanged || activeIdx != cachedActiveLineIdx) {
            SyncedLyrics.LyricLine line = getLineSafe(activeIdx);
            KineticLyricsLayoutEngine.wrapLine(line, safeWidth - dp(8f), activeMeasurer, bgVocalMeasurer, activeLayout);
            cachedActiveLineIdx = activeIdx;
        }
        if (geometryOrMoodChanged || prevIdx != cachedPrevLineIdx) {
            SyncedLyrics.LyricLine line = getLineSafe(prevIdx);
            KineticLyricsLayoutEngine.wrapLine(line, safeWidth - dp(12f), contextMeasurer, contextMeasurer, prevLayout);
            cachedPrevLineIdx = prevIdx;
        }
        if (geometryOrMoodChanged || nextIdx != cachedNextLineIdx) {
            SyncedLyrics.LyricLine line = getLineSafe(nextIdx);
            KineticLyricsLayoutEngine.wrapLine(line, safeWidth - dp(12f), contextMeasurer, contextMeasurer, nextLayout);
            cachedNextLineIdx = nextIdx;
        }

        cachedLayoutWidth = roundedW;
        cachedLayoutMood = activeMood;
    }

    private SyncedLyrics.LyricLine getLineSafe(int idx) {
        if (lyrics == null || idx < 0 || idx >= lyrics.lines.size()) return null;
        return lyrics.lines.get(idx);
    }

    private void invalidateCachedLayouts() {
        cachedActiveLineIdx = -2;
        cachedPrevLineIdx = -2;
        cachedNextLineIdx = -2;
        cachedLayoutWidth = -1;
        cachedFallbackTitleWidth = -1;
        cachedFooterWidth = -1;
    }

    private void ensureEllipsizedFooter(float maxWidthPx) {
        int roundedW = Math.round(maxWidthPx);
        if (roundedW == cachedFooterWidth) {
            return;
        }
        cachedFooterWidth = roundedW;
        if (rawFooterText.isEmpty() || maxWidthPx <= 1f) {
            cachedEllipsizedFooterText = "";
            return;
        }
        if (attributionPaint.measureText(rawFooterText) <= maxWidthPx) {
            cachedEllipsizedFooterText = rawFooterText;
            return;
        }
        float ellipsisW = attributionPaint.measureText("…");
        int count = attributionPaint.breakText(
                rawFooterText, true, Math.max(1f, maxWidthPx - ellipsisW), null);
        cachedEllipsizedFooterText = rawFooterText.substring(0, Math.max(1, count)).trim() + "…";
    }

    static String formatFooterText(SyncedLyrics lyrics) {
        if (lyrics == null) {
            return "";
        }
        String resolvedTitle = lyrics.title != null ? lyrics.title.trim() : "";
        String resolvedArtist = lyrics.artist != null ? lyrics.artist.trim() : "";
        String attr = lyrics.attribution != null ? lyrics.attribution.trim() : "";

        if (!resolvedTitle.isEmpty()) {
            if (!attr.isEmpty()) {
                return resolvedTitle + " · " + attr;
            }
            if (!resolvedArtist.isEmpty() && (resolvedTitle.length() + resolvedArtist.length() <= 38)) {
                return resolvedTitle + " — " + resolvedArtist;
            }
            return resolvedTitle;
        }
        return attr;
    }

    private void ensureFallbackTitleLines(float maxWidthPx) {
        int roundedW = Math.round(maxWidthPx);
        if (roundedW == cachedFallbackTitleWidth) {
            return;
        }
        cachedFallbackTitleWidth = roundedW;
        String src = trackTitle.trim();
        if (src.isEmpty()) {
            fallbackTitleLine1 = "";
            fallbackTitleLine2 = "";
            return;
        }
        if (titlePaint.measureText(src) <= maxWidthPx) {
            fallbackTitleLine1 = src;
            fallbackTitleLine2 = "";
            return;
        }
        int breakCount = titlePaint.breakText(src, true, maxWidthPx, null);
        if (breakCount <= 0) {
            fallbackTitleLine1 = src;
            fallbackTitleLine2 = "";
            return;
        }
        int splitAt = breakCount;
        int lastSpace = src.lastIndexOf(' ', Math.min(breakCount, src.length() - 1));
        if (lastSpace > breakCount / 3) {
            splitAt = lastSpace;
        }
        fallbackTitleLine1 = src.substring(0, splitAt).trim();
        String rest = src.substring(splitAt).trim();
        if (rest.isEmpty()) {
            fallbackTitleLine2 = "";
            return;
        }
        if (titlePaint.measureText(rest) <= maxWidthPx) {
            fallbackTitleLine2 = rest;
        } else {
            float ellipsisW = titlePaint.measureText("…");
            int line2Count = titlePaint.breakText(rest, true, Math.max(1f, maxWidthPx - ellipsisW), null);
            fallbackTitleLine2 = rest.substring(0, Math.max(1, line2Count)).trim() + "…";
        }
    }

    private void applyMoodTypography(KineticMood mood) {
        switch (mood) {
            case NEON_IMPACT:
            case KINETIC_POSTER:
                activeWordPaint.setTypeface(condensedBoldTypeface);
                activeWordPaint.setTextSize(sp(25f));
                bgVocalPaint.setTypeface(italicTypeface);
                bgVocalPaint.setTextSize(sp(17f));
                contextLinePaint.setTypeface(boldSansTypeface);
                contextLinePaint.setTextSize(sp(12.5f));
                break;
            case EDITORIAL_STAGGER:
                activeWordPaint.setTypeface(editorialSerifTypeface);
                activeWordPaint.setTextSize(sp(23.5f));
                bgVocalPaint.setTypeface(italicTypeface);
                bgVocalPaint.setTextSize(sp(16f));
                contextLinePaint.setTypeface(italicTypeface);
                contextLinePaint.setTextSize(sp(12f));
                break;
            case CYBER_PULSE:
                activeWordPaint.setTypeface(boldSansTypeface);
                activeWordPaint.setTextSize(sp(23.5f));
                bgVocalPaint.setTypeface(italicTypeface);
                bgVocalPaint.setTextSize(sp(16.5f));
                contextLinePaint.setTypeface(lightSansTypeface);
                contextLinePaint.setTextSize(sp(12f));
                break;
            case VELVET_DRIFT:
            default:
                activeWordPaint.setTypeface(lightSansTypeface);
                activeWordPaint.setTextSize(sp(22.5f));
                bgVocalPaint.setTypeface(italicTypeface);
                bgVocalPaint.setTextSize(sp(16f));
                contextLinePaint.setTypeface(lightSansTypeface);
                contextLinePaint.setTextSize(sp(12f));
                break;
        }
    }

    private void rebuildEdgeGradient() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        edgeGradientColors[0] = palette.glowStartColor;
        edgeGradientColors[1] = palette.glowEndColor;
        edgeGradientColors[2] = palette.tertiaryColor;
        edgeGradientColors[3] = palette.glowEndColor;
        edgeGradientColors[4] = palette.glowStartColor;
        edgeSweepGradient = new SweepGradient(w * 0.5f, h * 0.5f, edgeGradientColors, null);
        edgeGlowPaint.setShader(edgeSweepGradient);
    }

    private static float computeRowLeft(float safeLeft, float safeRight, float rowWidth, int alignmentMode) {
        if (alignmentMode < 0) {
            return safeLeft;
        }
        if (alignmentMode > 0) {
            return Math.max(safeLeft, safeRight - rowWidth);
        }
        return safeLeft + Math.max(0f, (safeRight - safeLeft - rowWidth) * 0.5f);
    }

    private static void drawScaledCenteredText(
            Canvas canvas, String text, float cx, float baselineY, float maxW, Paint paint) {
        float measured = paint.measureText(text);
        if (measured <= maxW || measured <= 1f) {
            canvas.drawText(text, cx, baselineY, paint);
            return;
        }
        float scale = Math.max(0.60f, maxW / measured);
        canvas.save();
        canvas.scale(scale, scale, cx, baselineY);
        canvas.drawText(text, cx, baselineY, paint);
        canvas.restore();
    }

    static String formatAutoOffsetPillText(long offsetMs) {
        String sign = offsetMs >= 0L ? "+" : "-";
        long absMs = Math.abs(offsetMs);
        if (absMs % 1000L == 0L) {
            return String.format(Locale.US, "Video %s%ds · Sync", sign, absMs / 1000L);
        }
        return String.format(Locale.US, "Video %s%.1fs · Sync", sign, absMs / 1000.0);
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

    private static long monotonicNowMs() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            return System.nanoTime() / 1_000_000L;
        }
    }
}
