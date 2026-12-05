package com.tgwgroup.MiRearScreenSwitcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TouchDelegate;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.tgwgroup.MiRearScreenSwitcher.lyrics.AudioEnergyAnalyzer;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.KineticLyricsView;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.LyricsColorPalette;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.LyricsOffsetStore;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.LyricsPaletteExtractor;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.LyricsPreferences;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.LyricsRepository;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.LyricsTrackSanitizer;
import com.tgwgroup.MiRearScreenSwitcher.lyrics.SyncedLyrics;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure native UI & sticky OLED-safe AOD presenter bound directly to RearMediaActivity on Display 1.
 *
 * Uses zero TYPE_APPLICATION_OVERLAY windows (HyperOS 4 blocks type=2038 for non-system apps on Display 1).
 * Renders inside RearMediaActivity's translucent full-screen window so slide-down open and live 1:1
 * swipe-up dismiss reveal SubScreenLauncher cleanly underneath.
 */
public class RearMediaShadeController {
    private static final String TAG = "RearMediaShadeCtrl";

    // Hardware geometry defaults for Xiaomi 17 Pro Display 1 (904x572, 296px left cutout, 97px corner radius)
    private static final int DEFAULT_DISPLAY_WIDTH = 904;
    private static final int DEFAULT_DISPLAY_HEIGHT = 572;
    private static final int DEFAULT_CAMERA_CUTOUT_PX = 296;
    private static final int CUTOUT_BREATHING_MARGIN_PX = 20;
    private static final int OUTER_CORNER_SAFE_MARGIN_PX = 48;
    private static final int TOP_SAFE_PADDING_PX = 28;
    private static final int BOTTOM_SAFE_PADDING_PX = 20;

    // Gesture & animation thresholds
    private static final float COMMIT_FRACTION = 0.22f;
    private static final float COMMIT_VELOCITY_PX_PER_SEC = 600f;
    private static final long SHADE_OPEN_DURATION_MS = 360L;
    private static final long SHADE_DISMISS_DURATION_MS = 300L;
    private static final long SHADE_CANCEL_DURATION_MS = 240L;
    private static final long ARTWORK_CROSSFADE_MS = 300L;
    private static final long AOD_FADE_IN_MS = 500L;
    private static final long AOD_WAKE_MS = 250L;
    private static final float AOD_SCREEN_BRIGHTNESS = 0.04f;

    // Timers
    private static final long ACTIVE_IDLE_TIMEOUT_MS = 10_000L;
    private static final long PAUSED_LYRICS_AOD_TIMEOUT_MS = 18_000L;
    private static final long AOD_TRACK_CHANGE_WAKE_MS = 6_000L;
    private static final long PAUSED_AOD_SAFETY_TIMEOUT_MS = 300_000L;
    private static final long PROGRESS_TICK_MS = 500L;
    private static final long AOD_BURN_IN_TICK_MS = 60_000L;

    private static final int DEFAULT_ACCENT_COLOR = 0xFF4ADE80;
    public static final String PREFS_NAME = "mrss_settings";
    public static final String PREF_MEDIA_ALBUM_BLUR = "media_album_blur";
    public static final float MIN_ALBUM_BLUR = 0f;
    public static final float MAX_ALBUM_BLUR = 50f;
    public static final float DEFAULT_ALBUM_BLUR = 20f;
    private static final PathInterpolator HYPEROS_EASE = new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f);

    // Deterministic burn-in shift patterns (pixels: X in [-8..+8], Y in [-6..+6])
    private static final int[] AOD_SHIFT_X = {0, 5, 8, 4, -3, -8, -5, 2, 7, -6};
    private static final int[] AOD_SHIFT_Y = {0, -4, 3, 6, 4, -2, -6, 2, -5, 5};

    public enum Mode {
        ACTIVE,
        AOD
    }

    public interface Host {
        Activity getActivity();
        void onRequestFinishDismissed(String packageName);
        void onRequestFinishAutoTimeout();
        void onPlayPause();
        void onSkipNext();
        void onSkipPrevious();
        void onSeekTo(long positionMs);
        void onWakeRearDisplayRequested();
    }

    public static final class MediaState {
        public final String packageName;
        public final String title;
        public final String artist;
        public final String album;
        public final String appName;
        public final Bitmap albumArt;
        public final Bitmap appIcon;
        public final boolean isPlaying;
        public final long positionMs;
        public final long durationMs;
        public final float playbackSpeed;
        public final long positionUpdateElapsedMs;
        public final long supportedActions;
        public final int accentColor;

        public MediaState(
                String packageName,
                String title,
                String artist,
                String appName,
                Bitmap albumArt,
                Bitmap appIcon,
                boolean isPlaying,
                long positionMs,
                long durationMs,
                float playbackSpeed,
                long positionUpdateElapsedMs,
                long supportedActions,
                int accentColor) {
            this(packageName, title, artist, "", appName, albumArt, appIcon,
                    isPlaying, positionMs, durationMs, playbackSpeed,
                    positionUpdateElapsedMs, supportedActions, accentColor);
        }

        public MediaState(
                String packageName,
                String title,
                String artist,
                String album,
                String appName,
                Bitmap albumArt,
                Bitmap appIcon,
                boolean isPlaying,
                long positionMs,
                long durationMs,
                float playbackSpeed,
                long positionUpdateElapsedMs,
                long supportedActions,
                int accentColor) {
            this.packageName = packageName != null ? packageName : "";
            this.title = (title != null && !title.trim().isEmpty()) ? title : "Unknown";
            this.artist = artist != null ? artist : "";
            this.album = album != null ? album : "";
            this.appName = (appName != null && !appName.trim().isEmpty()) ? appName : "Media";
            this.albumArt = albumArt;
            this.appIcon = appIcon;
            this.isPlaying = isPlaying;
            this.positionMs = Math.max(0L, positionMs);
            this.durationMs = Math.max(0L, durationMs);
            this.playbackSpeed = playbackSpeed > 0f ? playbackSpeed : 1.0f;
            this.positionUpdateElapsedMs = positionUpdateElapsedMs;
            this.supportedActions = supportedActions;
            this.accentColor = accentColor != 0 ? accentColor : DEFAULT_ACCENT_COLOR;
        }

        public long computeCurrentPositionMs() {
            long pos = positionMs;
            if (isPlaying && positionUpdateElapsedMs > 0L) {
                long delta = Math.max(0L, SystemClock.elapsedRealtime() - positionUpdateElapsedMs);
                pos = positionMs + (long) (delta * playbackSpeed);
            }
            if (durationMs > 0L) {
                pos = Math.min(pos, durationMs);
            }
            return Math.max(0L, pos);
        }
    }

    private final Activity activity;
    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat clockFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

    // Display 1 geometry
    private int displayWidth = DEFAULT_DISPLAY_WIDTH;
    private int displayHeight = DEFAULT_DISPLAY_HEIGHT;
    private int cameraInsetPx = DEFAULT_CAMERA_CUTOUT_PX;
    private boolean cameraOnLeft = true;
    private Rect detectedTopLensRect = null;
    private Rect detectedBottomLensRect = null;
    private float density = 2.0f;
    private int touchSlop = 16;

    // State
    private Mode mode = Mode.ACTIVE;
    private MediaState currentMedia;
    private String lastRenderedTitle = "";
    private Bitmap lastRenderedArtwork = null;
    private boolean hostPaused = false;
    private boolean destroyed = false;
    private boolean animating = false;
    private int aodShiftIndex = 0;
    private float albumBlurRadius = DEFAULT_ALBUM_BLUR;

    // Views
    private ShadeContainerView rootView;
    private FrameLayout shadeContentRoot;
    private FrameLayout activeLayer;
    private ImageView bgArtA;
    private ImageView bgArtB;
    private boolean usingArtA = true;
    private LinearLayout safeContentContainer;
    private ImageView appIconView;
    private TextView appNameView;
    private TextView activeClockView;
    private TextView titleView;
    private TextView artistView;
    private MediaScrubBar scrubBar;
    private TextView elapsedTimeView;
    private TextView totalTimeView;
    private ImageView prevButton;
    private ImageView playPauseButton;
    private ImageView nextButton;

    // AOD views
    private FrameLayout aodLayer;
    private LinearLayout aodContentGroup;
    private TextView aodClockView;
    private TextView aodTitleView;
    private ImageView aodStatusIcon;
    private TextView aodArtistView;
    private View aodBottomHandle;

    // COTODAMA Kinetic Lyrics Mode layer & engine
    private final AudioEnergyAnalyzer audioEnergyAnalyzer = new AudioEnergyAnalyzer();
    private final ExecutorService paletteExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MRSS-LyricsPalette");
        t.setDaemon(true);
        return t;
    });
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener rearDisplayListener;
    private AudioManager audioManager;
    private ContentObserver volumeContentObserver;
    private BroadcastReceiver volumeBroadcastReceiver;
    private boolean volumeReceiverRegistered = false;
    private FrameLayout lyricsLayer;
    private KineticLyricsView kineticLyricsView;
    private ImageView lyricsToggleButton;
    private ImageView lyricsCloseButton;
    private boolean lyricsModeActive = false;
    private boolean resumeLyricsAfterAodWake = false;
    private boolean currentTrackHasSyncedLyrics = false;
    private String lastAvailabilityTrackKey = "";
    private boolean lastLyricsPlayingState = false;
    private String lastLyricsTrackKey = "";
    private SyncedLyrics displayedLyrics = null;
    private Bitmap lastPaletteBitmap = null;
    private int lastPaletteAccent = 0;
    private SharedPreferences lyricsSharedPrefs;
    private LyricsPreferences.Snapshot lyricsPrefs = LyricsPreferences.Snapshot.defaults();
    private final SharedPreferences.OnSharedPreferenceChangeListener lyricsPrefsListener =
            (sharedPreferences, key) -> {
                if (destroyed) return;
                if (key == null || LyricsPreferences.isLyricsPrefKey(key)) {
                    mainHandler.post(this::applyLyricsPreferencesLive);
                }
            };

    // Timers
    private final Runnable activeIdleToAodRunnable = this::transitionToAod;
    private final Runnable pausedLyricsToAodRunnable = this::transitionToAod;
    private final Runnable pausedSafetyDismissRunnable = this::handlePausedSafetyTimeout;

    private void handlePausedSafetyTimeout() {
        if (destroyed || hostPaused) return;
        if (currentMedia != null && !currentMedia.isPlaying) {
            Log.d(TAG, "⏱️ Paused for 5 minutes -> auto-dismissing RearMediaActivity");
            host.onRequestFinishAutoTimeout();
        }
    }
    private final Runnable progressTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || hostPaused || mode != Mode.ACTIVE || currentMedia == null) return;
            updateProgressUiOnly();
            updateClockTexts();
            if (currentMedia.isPlaying) {
                mainHandler.postDelayed(this, PROGRESS_TICK_MS);
            }
        }
    };
    private final Runnable aodBurnInTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || hostPaused || mode != Mode.AOD) return;
            updateClockTexts();
            applyNextAodBurnInShift();
            mainHandler.postDelayed(this, AOD_BURN_IN_TICK_MS);
        }
    };

    public RearMediaShadeController(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
        this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        loadAlbumBlurFromPrefs();
        refreshGeometry(null);
        buildViews();
        registerLyricsPreferencesListener();
        applyLyricsPreferencesLive();
        registerVolumeObserver();
        syncMediaVolumeToLyricsView();
        registerRearDisplayListener();
    }

    public static float clampAlbumBlur(float blurRadius) {
        if (Float.isNaN(blurRadius) || Float.isInfinite(blurRadius)) {
            return DEFAULT_ALBUM_BLUR;
        }
        return Math.max(MIN_ALBUM_BLUR, Math.min(MAX_ALBUM_BLUR, blurRadius));
    }

    private void loadAlbumBlurFromPrefs() {
        try {
            android.content.SharedPreferences prefs =
                    activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            albumBlurRadius = clampAlbumBlur(prefs.getFloat(PREF_MEDIA_ALBUM_BLUR, DEFAULT_ALBUM_BLUR));
        } catch (Throwable ignored) {
            albumBlurRadius = DEFAULT_ALBUM_BLUR;
        }
    }

    public void setAlbumBlurRadius(float blurRadius) {
        float clamped = clampAlbumBlur(blurRadius);
        if (Math.abs(clamped - albumBlurRadius) < 0.05f) {
            return;
        }
        albumBlurRadius = clamped;
        applyBlurEffect(bgArtA);
        applyBlurEffect(bgArtB);
    }

    public View getRootView() {
        return rootView;
    }

    public boolean isInAodMode() {
        return mode == Mode.AOD;
    }

    /**
     * Immediately enters pure-black OLED AOD mode without flashing active brightness.
     * Used when restoring RearMediaActivity after the phone locks while already in AOD.
     */
    public void showAodImmediate() {
        if (destroyed || shadeContentRoot == null) return;
        cancelAllTimers();
        exitLyricsMode(false);
        mode = Mode.AOD;
        animating = false;
        shadeContentRoot.animate().cancel();
        shadeContentRoot.setTranslationY(0f);

        if (activeLayer != null) {
            activeLayer.animate().cancel();
            activeLayer.setAlpha(0f);
            activeLayer.setVisibility(View.GONE);
        }
        if (aodLayer != null) {
            aodLayer.animate().cancel();
            aodLayer.setVisibility(View.VISIBLE);
            aodLayer.setAlpha(1f);
        }

        updateClockTexts();
        applyWindowBrightness(AOD_SCREEN_BRIGHTNESS);
        if (!hostPaused) {
            mainHandler.postDelayed(aodBurnInTickRunnable, AOD_BURN_IN_TICK_MS);
            updatePausedSafetyTimer();
        }
    }

    /**
     * Lightweight accent color extraction from an already-scaled Bitmap (safe on worker thread).
     */
    public static int extractAccentColor(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) {
            return DEFAULT_ACCENT_COLOR;
        }
        try {
            Bitmap sample = Bitmap.createScaledBitmap(bitmap, 8, 8, true);
            float[] hsv = new float[3];
            int bestColor = DEFAULT_ACCENT_COLOR;
            float bestScore = -1f;

            for (int y = 0; y < sample.getHeight(); y++) {
                for (int x = 0; x < sample.getWidth(); x++) {
                    int pixel = sample.getPixel(x, y);
                    if (Color.alpha(pixel) < 128) continue;
                    Color.colorToHSV(pixel, hsv);
                    float sat = hsv[1];
                    float val = hsv[2];
                    if (sat < 0.25f || val < 0.25f) continue;
                    float score = sat * 0.7f + val * 0.3f;
                    if (score > bestScore) {
                        bestScore = score;
                        float[] boosted = new float[]{hsv[0], Math.min(1f, sat * 1.1f), Math.max(0.75f, val)};
                        bestColor = Color.HSVToColor(boosted);
                    }
                }
            }
            if (sample != bitmap) {
                sample.recycle();
            }
            return bestColor;
        } catch (Throwable t) {
            return DEFAULT_ACCENT_COLOR;
        }
    }

    // =========================================================================
    // Lifecycle & Public Binding API (Main Thread)
    // =========================================================================

    public void playSlideDownReveal() {
        if (destroyed || shadeContentRoot == null) return;
        mode = Mode.ACTIVE;
        setActiveVisualsImmediate();
        applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);

        animating = true;
        shadeContentRoot.animate().cancel();
        shadeContentRoot.setTranslationY(-displayHeight);
        shadeContentRoot.animate()
                .translationY(0f)
                .setDuration(SHADE_OPEN_DURATION_MS)
                .setInterpolator(HYPEROS_EASE)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        shadeContentRoot.animate().setListener(null);
                        animating = false;
                        if (!destroyed && !hostPaused) {
                            restartProgressTickerIfNeeded();
                            resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
                            updatePausedSafetyTimer();
                        }
                    }
                })
                .start();
    }

    public void bindMediaState(MediaState newState, boolean crossfadeArt) {
        if (destroyed || newState == null) return;
        boolean titleChanged = !TextUtils.isEmpty(lastRenderedTitle)
                && !TextUtils.equals(lastRenderedTitle, newState.title);
        this.currentMedia = newState;

        appNameView.setText(newState.appName);
        if (newState.appIcon != null && !newState.appIcon.isRecycled()) {
            appIconView.setImageBitmap(newState.appIcon);
            appIconView.setVisibility(View.VISIBLE);
        } else {
            appIconView.setVisibility(View.GONE);
        }

        titleView.setText(newState.title);
        if (newState.artist.isEmpty()) {
            artistView.setVisibility(View.GONE);
        } else {
            artistView.setVisibility(View.VISIBLE);
            artistView.setText(newState.artist);
        }

        playPauseButton.setImageResource(newState.isPlaying ? R.drawable.ic_media_pause : R.drawable.ic_media_play);

        long actions = newState.supportedActions;
        boolean canPrev = (actions == 0L) || ((actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L);
        boolean canNext = (actions == 0L) || ((actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0L);
        boolean canSeek = (newState.durationMs > 0L)
                && (actions == 0L || ((actions & PlaybackState.ACTION_SEEK_TO) != 0L));

        prevButton.setEnabled(canPrev);
        prevButton.setAlpha(canPrev ? 1.0f : 0.30f);
        nextButton.setEnabled(canNext);
        nextButton.setAlpha(canNext ? 1.0f : 0.30f);

        scrubBar.setSeekEnabled(canSeek);
        scrubBar.setAccentColor(newState.accentColor);

        aodTitleView.setText(newState.title);
        aodArtistView.setText(newState.artist.isEmpty() ? newState.appName : newState.artist);
        aodStatusIcon.setImageResource(newState.isPlaying ? R.drawable.ic_media_pause : R.drawable.ic_media_play);

        updateClockTexts();
        updateProgressUiOnly();
        updateArtworkBackground(newState.albumArt, crossfadeArt);
        refreshLyricsAvailabilityForTrack(newState);

        if (lyricsModeActive) {
            syncCurrentTrackToLyricsView(false);
        }

        if (!hostPaused) {
            if (mode == Mode.AOD && (titleChanged || (resumeLyricsAfterAodWake && newState.isPlaying))) {
                Log.d(TAG, newState.isPlaying && resumeLyricsAfterAodWake
                        ? "▶️ Playback resumed in AOD -> waking back to KandaVerso: " + newState.title
                        : "🎵 Track changed in AOD -> waking to ACTIVE for 6s: " + newState.title);
                wakeFromAodToActive(resumeLyricsAfterAodWake ? ACTIVE_IDLE_TIMEOUT_MS : AOD_TRACK_CHANGE_WAKE_MS);
            } else if (mode == Mode.ACTIVE) {
                if (!lyricsModeActive) {
                    restartProgressTickerIfNeeded();
                } else {
                    updatePausedLyricsAodTimer();
                }
                updatePausedSafetyTimer();
            } else {
                updatePausedSafetyTimer();
            }
        }

        lastRenderedTitle = newState.title;
    }

    public void onHostPaused() {
        hostPaused = true;
        mainHandler.removeCallbacks(progressTickRunnable);
        mainHandler.removeCallbacks(activeIdleToAodRunnable);
        mainHandler.removeCallbacks(pausedLyricsToAodRunnable);
        mainHandler.removeCallbacks(aodBurnInTickRunnable);
        pauseLyricsEngine();
    }

    public void onHostResumed(MediaState latestState) {
        if (destroyed) return;
        hostPaused = false;
        loadAlbumBlurFromPrefs();
        applyBlurEffect(bgArtA);
        applyBlurEffect(bgArtB);
        applyLyricsPreferencesLive();
        syncMediaVolumeToLyricsView();
        refreshGeometry(null);
        if (latestState != null) {
            bindMediaState(latestState, false);
        }
        if (mode == Mode.AOD) {
            applyWindowBrightness(AOD_SCREEN_BRIGHTNESS);
            updateClockTexts();
            mainHandler.removeCallbacks(aodBurnInTickRunnable);
            mainHandler.postDelayed(aodBurnInTickRunnable, AOD_BURN_IN_TICK_MS);
        } else {
            applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);
            if (lyricsModeActive) {
                resumeLyricsEngineIfVisible();
                updatePausedLyricsAodTimer();
            } else {
                restartProgressTickerIfNeeded();
                resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
            }
        }
        updatePausedSafetyTimer();
    }

    public void destroy() {
        destroyed = true;
        cancelAllTimers();
        unregisterLyricsPreferencesListener();
        unregisterVolumeObserver();
        unregisterRearDisplayListener();
        if (kineticLyricsView != null) {
            kineticLyricsView.stopRendering();
            kineticLyricsView.setAudioEnergyAnalyzer(null);
        }
        audioEnergyAnalyzer.release();
        paletteExecutor.shutdownNow();
        if (shadeContentRoot != null) {
            shadeContentRoot.animate().cancel();
        }
        lastRenderedArtwork = null;
        lastPaletteBitmap = null;
        currentMedia = null;
    }

    // =========================================================================
    // Geometry & Cutout Safe Zone
    // =========================================================================

    @SuppressWarnings("deprecation")
    public void refreshGeometry(WindowInsets insets) {
        Display display = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                display = activity.getDisplay();
            } catch (Throwable ignored) {}
        }
        if (display == null) {
            try {
                display = activity.getWindowManager().getDefaultDisplay();
            } catch (Throwable ignored) {}
        }

        DisplayMetrics dm = new DisplayMetrics();
        if (display != null) {
            try {
                display.getRealMetrics(dm);
            } catch (Throwable ignored) {}
        }
        if (dm.widthPixels <= 0 || dm.heightPixels <= 0) {
            dm = activity.getResources().getDisplayMetrics();
        }

        int w = dm.widthPixels > 0 ? dm.widthPixels : DEFAULT_DISPLAY_WIDTH;
        int h = dm.heightPixels > 0 ? dm.heightPixels : DEFAULT_DISPLAY_HEIGHT;
        density = dm.density > 0f ? dm.density : 2.0f;

        int rotation = Surface.ROTATION_0;
        int displayId = 1;
        if (display != null) {
            try {
                rotation = display.getRotation();
                displayId = display.getDisplayId();
            } catch (Throwable ignored) {}
        }

        int detectedLeft = 0;
        int detectedRight = 0;
        DisplayCutout activeCutout = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && insets != null) {
            DisplayCutout cutout = insets.getDisplayCutout();
            if (cutout != null) {
                activeCutout = cutout;
                detectedLeft = cutout.getSafeInsetLeft();
                detectedRight = cutout.getSafeInsetRight();
            }
        }
        if (detectedLeft == 0 && detectedRight == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && display != null) {
            try {
                DisplayCutout cutout = display.getCutout();
                if (cutout != null) {
                    activeCutout = cutout;
                    detectedLeft = cutout.getSafeInsetLeft();
                    detectedRight = cutout.getSafeInsetRight();
                }
            } catch (Throwable ignored) {}
        }

        // Inspect DisplayCutout.getBoundingRects() for individual dual-camera lens rects when exposed
        detectedTopLensRect = null;
        detectedBottomLensRect = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activeCutout != null) {
            try {
                java.util.List<Rect> rects = activeCutout.getBoundingRects();
                if (rects != null && rects.size() == 2) {
                    Rect a = rects.get(0);
                    Rect b = rects.get(1);
                    if (a.width() > 80 && a.height() > 80 && b.width() > 80 && b.height() > 80) {
                        if (a.centerY() <= b.centerY()) {
                            detectedTopLensRect = new Rect(a);
                            detectedBottomLensRect = new Rect(b);
                        } else {
                            detectedTopLensRect = new Rect(b);
                            detectedBottomLensRect = new Rect(a);
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        displayWidth = w;
        displayHeight = h;

        if (detectedLeft > 0 || detectedRight > 0) {
            cameraOnLeft = detectedLeft >= detectedRight;
            cameraInsetPx = Math.max(detectedLeft, detectedRight);
        } else if (displayId == 1) {
            // Known HyperOS 4 quirk: Display.getCutout() returns null/0 for third-party Activities on Display 1.
            cameraInsetPx = (w == DEFAULT_DISPLAY_WIDTH)
                    ? DEFAULT_CAMERA_CUTOUT_PX
                    : Math.max(DEFAULT_CAMERA_CUTOUT_PX, Math.round(w * 0.328f));
            cameraOnLeft = (rotation != Surface.ROTATION_180 && rotation != Surface.ROTATION_270);
        } else {
            cameraInsetPx = 0;
            cameraOnLeft = true;
        }

        applySafeZonePaddingToViews();
    }

    private void applySafeZonePaddingToViews() {
        int cameraPad = cameraInsetPx > 0
                ? (cameraInsetPx + CUTOUT_BREATHING_MARGIN_PX)
                : OUTER_CORNER_SAFE_MARGIN_PX;
        int leftPad = cameraOnLeft ? cameraPad : OUTER_CORNER_SAFE_MARGIN_PX;
        int rightPad = cameraOnLeft ? OUTER_CORNER_SAFE_MARGIN_PX : cameraPad;

        if (safeContentContainer != null) {
            safeContentContainer.setPadding(leftPad, TOP_SAFE_PADDING_PX, rightPad, BOTTOM_SAFE_PADDING_PX);
        }
        if (aodContentGroup != null) {
            aodContentGroup.setPadding(leftPad, TOP_SAFE_PADDING_PX, rightPad, 34);
        }
        if (aodBottomHandle != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) aodBottomHandle.getLayoutParams();
            if (lp != null) {
                lp.leftMargin = cameraOnLeft ? cameraInsetPx : 0;
                lp.rightMargin = cameraOnLeft ? 0 : cameraInsetPx;
                aodBottomHandle.setLayoutParams(lp);
            }
        }
        if (kineticLyricsView != null) {
            kineticLyricsView.setSafeInsets(leftPad, TOP_SAFE_PADDING_PX, rightPad, BOTTOM_SAFE_PADDING_PX);
            kineticLyricsView.setCameraCutoutGeometry(
                    cameraOnLeft, cameraInsetPx, detectedTopLensRect, detectedBottomLensRect);
        }
        if (lyricsCloseButton != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) lyricsCloseButton.getLayoutParams();
            if (lp != null) {
                // Tucked closely into Display 1's unobstructed outer top corner with a generous 44dp touch zone
                lp.gravity = cameraOnLeft
                        ? (Gravity.TOP | Gravity.END)
                        : (Gravity.TOP | Gravity.START);
                lp.topMargin = dp(2);
                lp.leftMargin = cameraOnLeft ? 0 : dp(6);
                lp.rightMargin = cameraOnLeft ? dp(6) : 0;
                lyricsCloseButton.setLayoutParams(lp);
            }
        }
    }

    // =========================================================================
    // View Hierarchy Construction
    // =========================================================================

    private void buildViews() {
        rootView = new ShadeContainerView(activity);
        rootView.setBackgroundColor(Color.TRANSPARENT);
        rootView.setFitsSystemWindows(false);
        rootView.setPadding(0, 0, 0, 0);
        rootView.setClipToPadding(false);

        shadeContentRoot = new FrameLayout(activity);
        shadeContentRoot.setBackgroundColor(Color.BLACK); // Pure #000000 for OLED AOD
        shadeContentRoot.setFitsSystemWindows(false);
        shadeContentRoot.setPadding(0, 0, 0, 0);
        shadeContentRoot.setClipToPadding(false);
        rootView.addView(shadeContentRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. ACTIVE LAYER (100% full-bleed background; controls padded inside safeContentContainer)
        activeLayer = new FrameLayout(activity);
        activeLayer.setFitsSystemWindows(false);
        activeLayer.setPadding(0, 0, 0, 0);
        activeLayer.setClipToPadding(false);
        shadeContentRoot.addView(activeLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View bgFallbackGradient = new View(activity);
        GradientDrawable fallbackGrad = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF20232E, 0xFF12141B, 0xFF08090D});
        bgFallbackGradient.setBackground(fallbackGrad);
        activeLayer.addView(bgFallbackGradient, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bgArtA = createBlurredBackgroundImageView();
        bgArtB = createBlurredBackgroundImageView();
        bgArtB.setAlpha(0f);
        activeLayer.addView(bgArtA, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        activeLayer.addView(bgArtB, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View vignetteScrim = new View(activity);
        GradientDrawable scrimDrawable = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x73000000, 0x9E000000, 0xCC000000});
        vignetteScrim.setBackground(scrimDrawable);
        activeLayer.addView(vignetteScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        safeContentContainer = new LinearLayout(activity);
        safeContentContainer.setOrientation(LinearLayout.VERTICAL);
        safeContentContainer.setClipChildren(false);
        safeContentContainer.setClipToPadding(false);
        activeLayer.addView(safeContentContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Header row: App icon + App name + borderless glowing Lyrics toggle + HH:mm clock
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setClipChildren(false);
        headerRow.setClipToPadding(false);
        safeContentContainer.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        appIconView = new ImageView(activity);
        appIconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        final float iconRadius = dp(6);
        appIconView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), iconRadius);
            }
        });
        appIconView.setClipToOutline(true);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        iconLp.setMarginEnd(dp(8));
        headerRow.addView(appIconView, iconLp);

        appNameView = new TextView(activity);
        appNameView.setTextColor(0xBFFFFFFF);
        appNameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        appNameView.setSingleLine(true);
        appNameView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams appNameLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        appNameLp.setMarginEnd(dp(8));
        headerRow.addView(appNameView, appNameLp);

        lyricsToggleButton = new ImageView(activity);
        lyricsToggleButton.setImageResource(R.drawable.ic_lyrics_toggle);
        lyricsToggleButton.setScaleType(ImageView.ScaleType.FIT_CENTER);
        lyricsToggleButton.setPadding(dp(6), dp(6), dp(6), dp(6));
        lyricsToggleButton.setBackground(null);
        lyricsToggleButton.setColorFilter(null);
        lyricsToggleButton.setClickable(true);
        lyricsToggleButton.setContentDescription("Lyrics");
        lyricsToggleButton.setAlpha(0.5f);
        lyricsToggleButton.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.animate().cancel();
                    v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(75L).start();
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_UP:
                    v.animate().cancel();
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
                    break;
                default:
                    break;
            }
            return false;
        });
        lyricsToggleButton.setOnClickListener(v -> {
            animateLyricsToggleClick(v);
            enterLyricsMode();
        });
        // 40dp visible disco ball inside a 52dp touch target (6dp internal padding); negative vertical
        // margins reclaim top/bottom padding so headerRow stays compact and never overlaps 2-line titles.
        LinearLayout.LayoutParams lyricsToggleLp = new LinearLayout.LayoutParams(dp(52), dp(52));
        lyricsToggleLp.topMargin = -dp(10);
        lyricsToggleLp.bottomMargin = -dp(6);
        lyricsToggleLp.setMarginEnd(dp(4));
        headerRow.addView(lyricsToggleButton, lyricsToggleLp);

        // Keep full 52dp x 52dp hit zone reachable even across headerRow's reclaimed top/bottom margins
        safeContentContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) ->
                updateLyricsToggleTouchDelegate());

        activeClockView = new TextView(activity);
        activeClockView.setTextColor(0xB3FFFFFF);
        activeClockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        activeClockView.setFontFeatureSettings("tnum");
        headerRow.addView(activeClockView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        safeContentContainer.addView(new View(activity),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.5f));

        // Track title & artist (multi-line up to 2 lines, strictly bounded inside Display 1 safe zone)
        titleView = new TextView(activity);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(false);
        titleView.setMaxLines(2);
        titleView.setHorizontallyScrolling(false);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setLineSpacing(0f, 1.05f);
        titleView.setShadowLayer(4f, 0f, 1.5f, 0x80000000);
        safeContentContainer.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        artistView = new TextView(activity);
        artistView.setTextColor(0xBFFFFFFF);
        artistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        artistView.setSingleLine(true);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams artistLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        artistLp.topMargin = dp(4);
        safeContentContainer.addView(artistView, artistLp);

        safeContentContainer.addView(new View(activity),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // Interactive scrub bar
        scrubBar = new MediaScrubBar(activity);
        scrubBar.setOnSeekListener(new MediaScrubBar.OnSeekListener() {
            @Override
            public void onScrubStart() {
                resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
            }

            @Override
            public void onScrubMove(long positionMs) {
                resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
                if (elapsedTimeView != null) {
                    elapsedTimeView.setText(formatTimeMs(positionMs));
                }
            }

            @Override
            public void onScrubCommit(long positionMs) {
                resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
                if (elapsedTimeView != null) {
                    elapsedTimeView.setText(formatTimeMs(positionMs));
                }
                host.onSeekTo(positionMs);
            }
        });
        safeContentContainer.addView(scrubBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        LinearLayout timeRow = new LinearLayout(activity);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        safeContentContainer.addView(timeRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        elapsedTimeView = new TextView(activity);
        elapsedTimeView.setTextColor(0xA6FFFFFF);
        elapsedTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        elapsedTimeView.setFontFeatureSettings("tnum");
        timeRow.addView(elapsedTimeView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        totalTimeView = new TextView(activity);
        totalTimeView.setTextColor(0xA6FFFFFF);
        totalTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        totalTimeView.setFontFeatureSettings("tnum");
        totalTimeView.setGravity(Gravity.END);
        timeRow.addView(totalTimeView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Transport controls row
        LinearLayout controlsRow = new LinearLayout(activity);
        controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams controlsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        controlsLp.topMargin = dp(4);
        safeContentContainer.addView(controlsRow, controlsLp);

        prevButton = createTransportButton(dp(42), dp(9), R.drawable.ic_media_prev, false);
        prevButton.setOnClickListener(v -> {
            animateButtonTap(v);
            resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
            host.onSkipPrevious();
        });
        controlsRow.addView(prevButton);

        playPauseButton = createTransportButton(dp(56), dp(14), R.drawable.ic_media_play, true);
        LinearLayout.LayoutParams playLp = (LinearLayout.LayoutParams) playPauseButton.getLayoutParams();
        playLp.setMarginStart(dp(24));
        playLp.setMarginEnd(dp(24));
        playPauseButton.setOnClickListener(v -> {
            animateButtonTap(v);
            resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
            host.onPlayPause();
        });
        controlsRow.addView(playPauseButton);

        nextButton = createTransportButton(dp(42), dp(9), R.drawable.ic_media_next, false);
        nextButton.setOnClickListener(v -> {
            animateButtonTap(v);
            resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
            host.onSkipNext();
        });
        controlsRow.addView(nextButton);

        // Bottom 51x4 px swipe-up handle pill
        View activeBottomHandle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setShape(GradientDrawable.RECTANGLE);
        handleBg.setCornerRadius(2f);
        handleBg.setColor(0x73FFFFFF);
        activeBottomHandle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(51, 4);
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.topMargin = dp(6);
        safeContentContainer.addView(activeBottomHandle, handleLp);

        // 2. OLED-SAFE AOD LAYER (pure #000000 backdrop + dimmed clock/title)
        aodLayer = new FrameLayout(activity);
        aodLayer.setBackgroundColor(Color.TRANSPARENT);
        aodLayer.setVisibility(View.GONE);
        aodLayer.setAlpha(0f);
        shadeContentRoot.addView(aodLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        aodContentGroup = new LinearLayout(activity);
        aodContentGroup.setOrientation(LinearLayout.VERTICAL);
        aodContentGroup.setGravity(Gravity.CENTER_VERTICAL);
        aodLayer.addView(aodContentGroup, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        aodClockView = new TextView(activity);
        aodClockView.setTextColor(0xB3FFFFFF);
        aodClockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f);
        aodClockView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        aodClockView.setFontFeatureSettings("tnum");
        aodContentGroup.addView(aodClockView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        aodTitleView = new TextView(activity);
        aodTitleView.setTextColor(0x99FFFFFF);
        aodTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        aodTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        aodTitleView.setSingleLine(false);
        aodTitleView.setMaxLines(2);
        aodTitleView.setHorizontallyScrolling(false);
        aodTitleView.setEllipsize(TextUtils.TruncateAt.END);
        aodTitleView.setLineSpacing(0f, 1.05f);
        LinearLayout.LayoutParams aodTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aodTitleLp.topMargin = dp(10);
        aodContentGroup.addView(aodTitleView, aodTitleLp);

        LinearLayout aodSubRow = new LinearLayout(activity);
        aodSubRow.setOrientation(LinearLayout.HORIZONTAL);
        aodSubRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams aodSubLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aodSubLp.topMargin = dp(4);
        aodContentGroup.addView(aodSubRow, aodSubLp);

        aodStatusIcon = new ImageView(activity);
        aodStatusIcon.setColorFilter(0x88FFFFFF);
        LinearLayout.LayoutParams aodIconLp = new LinearLayout.LayoutParams(dp(14), dp(14));
        aodIconLp.setMarginEnd(dp(6));
        aodSubRow.addView(aodStatusIcon, aodIconLp);

        aodArtistView = new TextView(activity);
        aodArtistView.setTextColor(0x80FFFFFF);
        aodArtistView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        aodArtistView.setSingleLine(true);
        aodArtistView.setEllipsize(TextUtils.TruncateAt.END);
        aodSubRow.addView(aodArtistView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        aodBottomHandle = new View(activity);
        GradientDrawable aodHandleBg = new GradientDrawable();
        aodHandleBg.setShape(GradientDrawable.RECTANGLE);
        aodHandleBg.setCornerRadius(2f);
        aodHandleBg.setColor(0x40FFFFFF);
        aodBottomHandle.setBackground(aodHandleBg);
        FrameLayout.LayoutParams aodHandleLp = new FrameLayout.LayoutParams(51, 4);
        aodHandleLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        aodHandleLp.bottomMargin = 20;
        aodLayer.addView(aodBottomHandle, aodHandleLp);

        // 3. FULL-BLEED COTODAMA KINETIC LYRICS LAYER (pure #000000 OLED canvas, X-only exit)
        lyricsLayer = new FrameLayout(activity);
        lyricsLayer.setBackgroundColor(Color.BLACK);
        lyricsLayer.setFitsSystemWindows(false);
        lyricsLayer.setPadding(0, 0, 0, 0);
        lyricsLayer.setClipToPadding(false);
        lyricsLayer.setVisibility(View.GONE);
        lyricsLayer.setAlpha(0f);
        shadeContentRoot.addView(lyricsLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        kineticLyricsView = new KineticLyricsView(activity);
        kineticLyricsView.setFitsSystemWindows(false);
        kineticLyricsView.setAudioEnergyAnalyzer(audioEnergyAnalyzer);
        kineticLyricsView.setOnSyncOffsetChangedListener(newOffsetMs -> {
            MediaState media = currentMedia;
            if (media == null || lastLyricsTrackKey.isEmpty()) return;
            LyricsOffsetStore.saveOffset(
                    activity,
                    lastLyricsTrackKey,
                    media.packageName,
                    media.durationMs,
                    newOffsetMs,
                    true);
        });
        kineticLyricsView.setOnPlayPauseTapListener(() -> {
            if (!destroyed && host != null) {
                host.onPlayPause();
            }
        });
        kineticLyricsView.setOnPreviousTrackTapListener(() -> {
            if (!destroyed && host != null) {
                host.onSkipPrevious();
            }
        });
        kineticLyricsView.setOnNextTrackTapListener(() -> {
            if (!destroyed && host != null) {
                host.onSkipNext();
            }
        });
        kineticLyricsView.setOnSeekCommittedListener(targetMs -> {
            if (destroyed || host == null) return;
            host.onSeekTo(targetMs);
            MediaState media = currentMedia;
            if (media != null && kineticLyricsView != null) {
                kineticLyricsView.setPlaybackState(
                        targetMs,
                        media.durationMs,
                        SystemClock.elapsedRealtime(),
                        media.playbackSpeed,
                        media.isPlaying);
            }
        });
        lyricsLayer.addView(kineticLyricsView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Elevated 44dp borderless top-right X button (14dp sleek minimalist glyph; sole exit from Lyrics Mode)
        lyricsCloseButton = new ImageView(activity);
        lyricsCloseButton.setImageDrawable(new CloseIconDrawable(density));
        lyricsCloseButton.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        lyricsCloseButton.setPadding(dp(15), dp(15), dp(15), dp(15));
        lyricsCloseButton.setBackground(null);
        lyricsCloseButton.setClickable(true);
        lyricsCloseButton.setElevation(dp(8));
        lyricsCloseButton.setContentDescription("Back to controls");
        lyricsCloseButton.setOnClickListener(v -> {
            animateButtonTap(v);
            exitLyricsMode(true);
        });
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(dp(44), dp(44));
        closeLp.gravity = Gravity.TOP | Gravity.END;
        lyricsLayer.addView(lyricsCloseButton, closeLp);

        applySafeZonePaddingToViews();
    }

    private ImageView createBlurredBackgroundImageView() {
        ImageView iv = new ImageView(activity);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        applyBlurEffect(iv);
        return iv;
    }

    private void applyBlurEffect(ImageView iv) {
        if (iv == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (albumBlurRadius <= 0.1f) {
                iv.setRenderEffect(null);
            } else {
                iv.setRenderEffect(RenderEffect.createBlurEffect(
                        albumBlurRadius, albumBlurRadius, Shader.TileMode.CLAMP));
            }
        }
    }

    private ImageView createTransportButton(int sizePx, int paddingPx, int drawableRes, boolean circularGlass) {
        ImageView btn = new ImageView(activity);
        btn.setImageResource(drawableRes);
        btn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        btn.setPadding(paddingPx, paddingPx, paddingPx, paddingPx);
        btn.setClickable(true);

        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        if (circularGlass) {
            circle.setColor(0x36FFFFFF);
            circle.setStroke(1, 0x52FFFFFF);
        } else {
            circle.setColor(0x18FFFFFF);
        }
        btn.setBackground(circle);
        btn.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return btn;
    }

    private void animateButtonTap(View v) {
        v.animate().cancel();
        v.setScaleX(0.88f);
        v.setScaleY(0.88f);
        v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start();
    }

    private void animateLyricsToggleClick(View v) {
        v.animate().cancel();
        v.setScaleX(0.90f);
        v.setScaleY(0.90f);
        v.animate()
                .scaleX(1.08f)
                .scaleY(1.08f)
                .setDuration(90L)
                .withEndAction(() -> {
                    if (!destroyed) {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
                    }
                })
                .start();
    }

    private void updateLyricsToggleTouchDelegate() {
        if (safeContentContainer == null || lyricsToggleButton == null) return;
        int iconW = lyricsToggleButton.getWidth();
        int iconH = lyricsToggleButton.getHeight();
        if (iconW <= 0 || iconH <= 0) return;

        Rect hitRect = new Rect();
        lyricsToggleButton.getDrawingRect(hitRect);
        safeContentContainer.offsetDescendantRectToMyCoords(lyricsToggleButton, hitRect);
        int targetSize = dp(52);
        int extraX = Math.max(0, (targetSize - hitRect.width()) / 2);
        int extraY = Math.max(0, (targetSize - hitRect.height()) / 2);
        hitRect.inset(-extraX, -extraY);
        safeContentContainer.setTouchDelegate(new TouchDelegate(hitRect, lyricsToggleButton));
    }

    private static boolean hasSyncedLyrics(SyncedLyrics l) {
        return l != null
                && !l.isInstrumental
                && !l.lines.isEmpty()
                && (l.syncLevel == SyncedLyrics.SyncLevel.WORD
                        || l.syncLevel == SyncedLyrics.SyncLevel.LINE);
    }

    private void updateLyricsToggleVisualState(boolean animate) {
        if (lyricsToggleButton == null) return;
        float targetAlpha = (lyricsModeActive || currentTrackHasSyncedLyrics) ? 1.0f : 0.5f;
        lyricsToggleButton.setColorFilter(null);
        if (animate) {
            lyricsToggleButton.animate().alpha(targetAlpha).setDuration(180L).start();
        } else {
            lyricsToggleButton.setAlpha(targetAlpha);
        }
    }

    private void registerLyricsPreferencesListener() {
        try {
            lyricsSharedPrefs = LyricsPreferences.getPrefs(activity);
            lyricsSharedPrefs.registerOnSharedPreferenceChangeListener(lyricsPrefsListener);
        } catch (Throwable ignored) {}
    }

    private void unregisterLyricsPreferencesListener() {
        try {
            if (lyricsSharedPrefs != null) {
                lyricsSharedPrefs.unregisterOnSharedPreferenceChangeListener(lyricsPrefsListener);
            }
        } catch (Throwable ignored) {}
        lyricsSharedPrefs = null;
    }

    private void applyLyricsPreferencesLive() {
        if (destroyed) return;
        LyricsPreferences.Snapshot next = LyricsPreferences.load(activity);
        lyricsPrefs = next;

        audioEnergyAnalyzer.setLiveAudioEnabled(activity, next.liveAudioBeatEnabled);

        if (kineticLyricsView != null) {
            kineticLyricsView.setMoodPreference(next.moodPreference);
            kineticLyricsView.setEdgeGlowStyle(next.edgeGlowStyle);
            kineticLyricsView.setCameraRingConfig(
                    next.cameraRingsEnabled,
                    next.topRingOffsetX,
                    next.topRingOffsetY,
                    next.topRingSizeDelta,
                    next.bottomRingOffsetX,
                    next.bottomRingOffsetY,
                    next.bottomRingSizeDelta);
        }

        if (lyricsToggleButton != null) {
            lyricsToggleButton.setVisibility(next.lyricsEnabled ? View.VISIBLE : View.GONE);
            if (!next.lyricsEnabled && safeContentContainer != null) {
                safeContentContainer.setTouchDelegate(null);
            } else {
                updateLyricsToggleTouchDelegate();
            }
        }

        if (!next.lyricsEnabled && lyricsModeActive) {
            exitLyricsMode(true);
        } else if (next.lyricsEnabled && currentMedia != null) {
            refreshLyricsAvailabilityForTrack(currentMedia);
        }
    }

    private void refreshLyricsAvailabilityForTrack(MediaState media) {
        if (destroyed || media == null || !lyricsPrefs.lyricsEnabled) return;
        final LyricsTrackSanitizer.SanitizedTrack sanitized =
                LyricsTrackSanitizer.sanitize(media.title, media.artist, media.album);
        final String trackKey = sanitized.trackKey;
        if (trackKey.equals(lastAvailabilityTrackKey)) {
            return;
        }
        lastAvailabilityTrackKey = trackKey;

        LyricsRepository repo = LyricsRepository.getInstance(activity);
        SyncedLyrics cached = repo.getCachedLyrics(media.title, media.artist, media.album, media.durationMs);
        if (cached != null) {
            currentTrackHasSyncedLyrics = hasSyncedLyrics(cached);
            updateLyricsToggleVisualState(true);
            if (cached.syncLevel == SyncedLyrics.SyncLevel.WORD) {
                return;
            }
        } else {
            currentTrackHasSyncedLyrics = false;
            updateLyricsToggleVisualState(false);
        }

        // Coalesces onto NotificationService's in-flight prefetch when already running (zero duplicate HTTP)
        repo.fetchLyricsAsync(
                media.title,
                media.artist,
                media.album,
                media.durationMs,
                lyricsPrefs.fetchMode,
                (resolvedKey, resolvedLyrics, isFinal) -> mainHandler.post(() -> {
                    if (destroyed || !trackKey.equals(lastAvailabilityTrackKey)) {
                        return;
                    }
                    if (hasSyncedLyrics(resolvedLyrics)) {
                        if (!currentTrackHasSyncedLyrics) {
                            currentTrackHasSyncedLyrics = true;
                            updateLyricsToggleVisualState(true);
                        }
                    } else if (isFinal && !currentTrackHasSyncedLyrics) {
                        updateLyricsToggleVisualState(true);
                    }
                }));
    }

    private void updateArtworkBackground(Bitmap newArt, boolean animate) {
        if (bgArtA == null || bgArtB == null) return;
        if (newArt == lastRenderedArtwork) return;
        lastRenderedArtwork = newArt;

        if (newArt == null || newArt.isRecycled()) {
            bgArtA.animate().cancel();
            bgArtB.animate().cancel();
            bgArtA.setAlpha(0f);
            bgArtB.setAlpha(0f);
            bgArtA.setImageBitmap(null);
            bgArtB.setImageBitmap(null);
            return;
        }

        ImageView incoming = usingArtA ? bgArtB : bgArtA;
        ImageView outgoing = usingArtA ? bgArtA : bgArtB;
        usingArtA = !usingArtA;

        incoming.setImageBitmap(newArt);
        incoming.animate().cancel();
        outgoing.animate().cancel();

        if (animate) {
            incoming.setAlpha(0f);
            incoming.animate().alpha(1f).setDuration(ARTWORK_CROSSFADE_MS).start();
            outgoing.animate().alpha(0f).setDuration(ARTWORK_CROSSFADE_MS).start();
        } else {
            incoming.setAlpha(1f);
            outgoing.setAlpha(0f);
        }
    }

    private void updateProgressUiOnly() {
        if (currentMedia == null || scrubBar == null) return;
        long duration = currentMedia.durationMs;
        long pos = currentMedia.computeCurrentPositionMs();

        if (!scrubBar.isScrubbing()) {
            scrubBar.setProgress(pos, duration);
            elapsedTimeView.setText(formatTimeMs(pos));
        }
        totalTimeView.setText(duration > 0L ? formatTimeMs(duration) : "--:--");
    }

    private void updateClockTexts() {
        String now = clockFormat.format(new Date());
        if (activeClockView != null) {
            activeClockView.setText(now);
        }
        if (aodClockView != null) {
            aodClockView.setText(now);
        }
    }

    // =========================================================================
    // OLED-Safe AOD Transitions & Timers
    // =========================================================================

    private void transitionToAod() {
        boolean fromPausedLyrics = lyricsModeActive;
        if (destroyed || hostPaused || mode != Mode.ACTIVE || animating) return;
        if (fromPausedLyrics && (currentMedia == null || currentMedia.isPlaying)) return;

        Log.d(TAG, fromPausedLyrics
                ? "🌙 Paused in KandaVerso for 18s -> OLED AOD"
                : "🌙 Transitioning RearMediaActivity -> OLED AOD");
        pauseLyricsEngine();
        resumeLyricsAfterAodWake = fromPausedLyrics;
        mode = Mode.AOD;
        mainHandler.removeCallbacks(progressTickRunnable);
        mainHandler.removeCallbacks(activeIdleToAodRunnable);
        mainHandler.removeCallbacks(pausedLyricsToAodRunnable);

        updateClockTexts();
        aodLayer.animate().cancel();
        activeLayer.animate().cancel();
        if (lyricsLayer != null) {
            lyricsLayer.animate().cancel();
        }

        final View outgoingLayer = (fromPausedLyrics && lyricsLayer != null) ? lyricsLayer : activeLayer;
        aodLayer.setVisibility(View.VISIBLE);
        aodLayer.setAlpha(0f);
        aodLayer.animate().alpha(1f).setDuration(AOD_FADE_IN_MS).setListener(null).start();

        outgoingLayer.animate()
                .alpha(0f)
                .setDuration(AOD_FADE_IN_MS)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        outgoingLayer.animate().setListener(null);
                        if (mode == Mode.AOD) {
                            outgoingLayer.setVisibility(View.GONE);
                        }
                    }
                })
                .start();

        applyWindowBrightness(AOD_SCREEN_BRIGHTNESS);
        applyNextAodBurnInShift();
        mainHandler.removeCallbacks(aodBurnInTickRunnable);
        mainHandler.postDelayed(aodBurnInTickRunnable, AOD_BURN_IN_TICK_MS);
        updatePausedSafetyTimer();
    }

    private void wakeFromAodToActive(long idleTimeoutMs) {
        if (destroyed || hostPaused) return;

        boolean restoreLyrics = resumeLyricsAfterAodWake
                && lyricsModeActive
                && lyricsPrefs.lyricsEnabled
                && lyricsLayer != null
                && kineticLyricsView != null;
        resumeLyricsAfterAodWake = false;

        Log.d(TAG, restoreLyrics
                ? "☀️ Waking RearMediaActivity from OLED AOD -> KandaVerso"
                : "☀️ Waking RearMediaActivity from OLED AOD -> ACTIVE");
        mode = Mode.ACTIVE;
        mainHandler.removeCallbacks(aodBurnInTickRunnable);

        applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);
        host.onWakeRearDisplayRequested();

        updateClockTexts();
        updateProgressUiOnly();

        activeLayer.animate().cancel();
        aodLayer.animate().cancel();
        if (lyricsLayer != null) {
            lyricsLayer.animate().cancel();
        }

        if (restoreLyrics) {
            activeLayer.setVisibility(View.GONE);
            activeLayer.setAlpha(0f);
            lyricsLayer.setVisibility(View.VISIBLE);
            lyricsLayer.setAlpha(0f);
            lyricsLayer.animate().alpha(1f).setDuration(AOD_WAKE_MS).setListener(null).start();
        } else {
            lyricsModeActive = false;
            updateLyricsToggleVisualState(false);
            if (lyricsLayer != null) {
                lyricsLayer.setVisibility(View.GONE);
                lyricsLayer.setAlpha(0f);
            }
            activeLayer.setVisibility(View.VISIBLE);
            activeLayer.setAlpha(0f);
            activeLayer.animate().alpha(1f).setDuration(AOD_WAKE_MS).setListener(null).start();
        }

        aodLayer.animate()
                .alpha(0f)
                .setDuration(AOD_WAKE_MS)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        aodLayer.animate().setListener(null);
                        if (mode == Mode.ACTIVE) {
                            aodLayer.setVisibility(View.GONE);
                        }
                    }
                })
                .start();

        if (restoreLyrics) {
            syncCurrentTrackToLyricsView(false);
            syncMediaVolumeToLyricsView();
            resumeLyricsEngineIfVisible();
            updatePausedLyricsAodTimer();
        } else {
            restartProgressTickerIfNeeded();
            resetActiveIdleTimer(idleTimeoutMs);
        }
        updatePausedSafetyTimer();
    }

    private void setActiveVisualsImmediate() {
        lyricsModeActive = false;
        resumeLyricsAfterAodWake = false;
        mainHandler.removeCallbacks(pausedLyricsToAodRunnable);
        pauseLyricsEngine();
        updateLyricsToggleVisualState(false);
        if (lyricsLayer != null) {
            lyricsLayer.animate().cancel();
            lyricsLayer.setVisibility(View.GONE);
            lyricsLayer.setAlpha(0f);
        }
        if (activeLayer != null) {
            activeLayer.animate().cancel();
            activeLayer.setVisibility(View.VISIBLE);
            activeLayer.setAlpha(1f);
        }
        if (aodLayer != null) {
            aodLayer.animate().cancel();
            aodLayer.setVisibility(View.GONE);
            aodLayer.setAlpha(0f);
        }
    }

    private void applyNextAodBurnInShift() {
        if (aodContentGroup == null) return;
        aodShiftIndex = (aodShiftIndex + 1) % AOD_SHIFT_X.length;
        aodContentGroup.animate()
                .translationX(AOD_SHIFT_X[aodShiftIndex])
                .translationY(AOD_SHIFT_Y[aodShiftIndex])
                .setDuration(350L)
                .start();
    }

    private void applyWindowBrightness(float brightness) {
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp.screenBrightness != brightness) {
                lp.screenBrightness = brightness;
                window.setAttributes(lp);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed updating Activity screenBrightness: " + t.getMessage());
        }
    }

    private void resetActiveIdleTimer(long delayMs) {
        mainHandler.removeCallbacks(activeIdleToAodRunnable);
        if (!hostPaused && mode == Mode.ACTIVE && !lyricsModeActive) {
            mainHandler.postDelayed(activeIdleToAodRunnable, delayMs);
        }
    }

    private void restartProgressTickerIfNeeded() {
        mainHandler.removeCallbacks(progressTickRunnable);
        if (!hostPaused && mode == Mode.ACTIVE && currentMedia != null && currentMedia.isPlaying) {
            mainHandler.postDelayed(progressTickRunnable, PROGRESS_TICK_MS);
        }
    }

    private void updatePausedSafetyTimer() {
        mainHandler.removeCallbacks(pausedSafetyDismissRunnable);
        if (!hostPaused && currentMedia != null && !currentMedia.isPlaying) {
            mainHandler.postDelayed(pausedSafetyDismissRunnable, PAUSED_AOD_SAFETY_TIMEOUT_MS);
        }
    }

    private void updatePausedLyricsAodTimer() {
        mainHandler.removeCallbacks(pausedLyricsToAodRunnable);
        if (!destroyed && !hostPaused && mode == Mode.ACTIVE
                && lyricsModeActive && currentMedia != null && !currentMedia.isPlaying) {
            mainHandler.postDelayed(pausedLyricsToAodRunnable, PAUSED_LYRICS_AOD_TIMEOUT_MS);
        }
    }

    private void cancelAllTimers() {
        mainHandler.removeCallbacks(activeIdleToAodRunnable);
        mainHandler.removeCallbacks(pausedLyricsToAodRunnable);
        mainHandler.removeCallbacks(pausedSafetyDismissRunnable);
        mainHandler.removeCallbacks(progressTickRunnable);
        mainHandler.removeCallbacks(aodBurnInTickRunnable);
    }

    private void commitSwipeUpDismiss() {
        if (destroyed || shadeContentRoot == null) return;
        final String dismissedPkg = (currentMedia != null) ? currentMedia.packageName : "";
        cancelAllTimers();
        pauseLyricsEngine();
        lyricsModeActive = false;
        resumeLyricsAfterAodWake = false;
        animating = true;
        shadeContentRoot.animate().cancel();
        shadeContentRoot.animate()
                .translationY(-displayHeight)
                .setDuration(SHADE_DISMISS_DURATION_MS)
                .setInterpolator(HYPEROS_EASE)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        shadeContentRoot.animate().setListener(null);
                        animating = false;
                        host.onRequestFinishDismissed(dismissedPkg);
                    }
                })
                .start();
    }

    // =========================================================================
    // COTODAMA Kinetic Lyrics Mode Integration & Display 1 Battery Safety
    // =========================================================================

    public boolean isInLyricsMode() {
        return lyricsModeActive;
    }

    public void enterLyricsMode() {
        if (destroyed || !lyricsPrefs.lyricsEnabled || mode != Mode.ACTIVE
                || lyricsModeActive || lyricsLayer == null || kineticLyricsView == null) {
            return;
        }
        lyricsModeActive = true;
        updateLyricsToggleVisualState(false);
        mainHandler.removeCallbacks(activeIdleToAodRunnable);
        mainHandler.removeCallbacks(progressTickRunnable);

        lyricsLayer.animate().cancel();
        activeLayer.animate().cancel();

        lyricsLayer.setVisibility(View.VISIBLE);
        lyricsLayer.setAlpha(0f);
        lyricsLayer.animate()
                .alpha(1f)
                .setDuration(200L)
                .setListener(null)
                .start();

        activeLayer.animate()
                .alpha(0f)
                .setDuration(180L)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        activeLayer.animate().setListener(null);
                        if (lyricsModeActive && mode == Mode.ACTIVE) {
                            activeLayer.setVisibility(View.GONE);
                        }
                    }
                })
                .start();

        syncCurrentTrackToLyricsView(true);
        syncMediaVolumeToLyricsView();
        resumeLyricsEngineIfVisible();
        updatePausedLyricsAodTimer();
    }

    public void exitLyricsMode(boolean animate) {
        resumeLyricsAfterAodWake = false;
        mainHandler.removeCallbacks(pausedLyricsToAodRunnable);
        if (!lyricsModeActive) {
            pauseLyricsEngine();
            return;
        }
        lyricsModeActive = false;
        pauseLyricsEngine();
        updateLyricsToggleVisualState(false);

        if (lyricsLayer != null) {
            lyricsLayer.animate().cancel();
            if (animate) {
                lyricsLayer.animate()
                        .alpha(0f)
                        .setDuration(180L)
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                lyricsLayer.animate().setListener(null);
                                if (!lyricsModeActive) {
                                    lyricsLayer.setVisibility(View.GONE);
                                }
                            }
                        })
                        .start();
            } else {
                lyricsLayer.setAlpha(0f);
                lyricsLayer.setVisibility(View.GONE);
            }
        }

        if (mode == Mode.ACTIVE && activeLayer != null) {
            activeLayer.animate().cancel();
            activeLayer.setVisibility(View.VISIBLE);
            if (animate) {
                activeLayer.setAlpha(0f);
                activeLayer.animate().alpha(1f).setDuration(200L).setListener(null).start();
            } else {
                activeLayer.setAlpha(1f);
            }
            if (!destroyed && !hostPaused) {
                updateProgressUiOnly();
                restartProgressTickerIfNeeded();
                resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
            }
        }
    }

    private void syncCurrentTrackToLyricsView(boolean forceReload) {
        if (destroyed || kineticLyricsView == null) return;
        final MediaState media = currentMedia;
        if (media == null) {
            kineticLyricsView.setTrackMetadata("", "");
            kineticLyricsView.setPlaybackState(0L, 0L, 1.0f, false);
            kineticLyricsView.setLyrics(null, null);
            return;
        }

        kineticLyricsView.setTrackMetadata(media.title, media.artist);
        kineticLyricsView.setPlaybackState(
                media.positionMs,
                media.durationMs,
                media.positionUpdateElapsedMs,
                media.playbackSpeed,
                media.isPlaying);

        if (lyricsModeActive && !hostPaused && isRearDisplayOn()) {
            // Only transition AudioEnergyAnalyzer on actual playing-state change (never spam start() on broadcasts)
            if (media.isPlaying != lastLyricsPlayingState) {
                lastLyricsPlayingState = media.isPlaying;
                if (media.isPlaying) {
                    audioEnergyAnalyzer.start(activity);
                } else {
                    audioEnergyAnalyzer.pause();
                }
            }
            kineticLyricsView.startRendering();
        }

        // Extract OLED palette off the UI thread whenever album art or accent changes
        if (media.albumArt != lastPaletteBitmap || media.accentColor != lastPaletteAccent) {
            lastPaletteBitmap = media.albumArt;
            lastPaletteAccent = media.accentColor;
            final Bitmap artSnapshot = media.albumArt;
            final int fallbackAccent = media.accentColor;
            try {
                paletteExecutor.execute(() -> {
                    final LyricsColorPalette extracted =
                            LyricsPaletteExtractor.extract(artSnapshot, fallbackAccent);
                    mainHandler.post(() -> {
                        if (!destroyed && kineticLyricsView != null
                                && currentMedia != null && currentMedia.albumArt == artSnapshot) {
                            kineticLyricsView.setPalette(extracted);
                        }
                    });
                });
            } catch (Throwable ignored) {
                kineticLyricsView.setPalette(LyricsPaletteExtractor.fromFallbackColor(fallbackAccent));
            }
        }

        final LyricsTrackSanitizer.SanitizedTrack sanitized =
                LyricsTrackSanitizer.sanitize(media.title, media.artist, media.album);
        final String trackKey = sanitized.trackKey;
        if (!forceReload && trackKey.equals(lastLyricsTrackKey)) {
            return;
        }
        lastLyricsTrackKey = trackKey;
        displayedLyrics = null;

        LyricsRepository repo = LyricsRepository.getInstance(activity);
        SyncedLyrics cached = repo.getCachedLyrics(media.title, media.artist, media.album, media.durationMs);
        if (cached != null) {
            displayedLyrics = cached;
            if (hasSyncedLyrics(cached) && !currentTrackHasSyncedLyrics) {
                currentTrackHasSyncedLyrics = true;
                updateLyricsToggleVisualState(false);
            }
            LyricsOffsetStore.OffsetResolution offset = LyricsOffsetStore.resolveOffset(
                    activity, trackKey, media.packageName, media.durationMs,
                    cached, sanitized.isLikelyMusicVideo);
            kineticLyricsView.setLyrics(cached, offset);
            if (cached.syncLevel == SyncedLyrics.SyncLevel.WORD) {
                return;
            }
        } else {
            kineticLyricsView.setLyrics(null, null);
            kineticLyricsView.setLoading(true);
        }

        repo.fetchLyricsAsync(
                media.title,
                media.artist,
                media.album,
                media.durationMs,
                lyricsPrefs.fetchMode,
                (resolvedKey, resolvedLyrics, isFinal) -> mainHandler.post(() -> {
                    if (destroyed || kineticLyricsView == null || !trackKey.equals(lastLyricsTrackKey)) {
                        return;
                    }
                    if (resolvedLyrics != null) {
                        // Never downgrade an already-displayed WORD track to LINE/PLAIN for the same track
                        if (shouldAcceptIncomingLyrics(displayedLyrics, resolvedLyrics)) {
                            displayedLyrics = resolvedLyrics;
                            if (hasSyncedLyrics(resolvedLyrics) && !currentTrackHasSyncedLyrics) {
                                currentTrackHasSyncedLyrics = true;
                                updateLyricsToggleVisualState(false);
                            }
                            LyricsOffsetStore.OffsetResolution offset = LyricsOffsetStore.resolveOffset(
                                    activity, resolvedKey, media.packageName, media.durationMs,
                                    resolvedLyrics, sanitized.isLikelyMusicVideo);
                            kineticLyricsView.setLyrics(resolvedLyrics, offset);
                        } else {
                            kineticLyricsView.setLoading(false);
                        }
                    } else if (isFinal) {
                        kineticLyricsView.setLoading(false);
                    }
                }));
    }

    private static boolean shouldAcceptIncomingLyrics(SyncedLyrics current, SyncedLyrics incoming) {
        if (incoming == null) return false;
        if (current == null) return true;
        int curRank = lyricsSyncQualityRank(current);
        int newRank = lyricsSyncQualityRank(incoming);
        return newRank >= curRank;
    }

    private static int lyricsSyncQualityRank(SyncedLyrics l) {
        if (l == null) return 0;
        if (l.source == SyncedLyrics.SourceProvider.CUSTOM_LOCAL) return 4;
        if (l.isInstrumental) return 2;
        if (l.syncLevel == SyncedLyrics.SyncLevel.WORD) return 3;
        if (l.syncLevel == SyncedLyrics.SyncLevel.LINE) return 2;
        return 1;
    }

    private void resumeLyricsEngineIfVisible() {
        if (destroyed || hostPaused || !lyricsModeActive || mode != Mode.ACTIVE || !isRearDisplayOn()) {
            return;
        }
        boolean playing = (currentMedia != null && currentMedia.isPlaying);
        lastLyricsPlayingState = playing;
        if (playing) {
            audioEnergyAnalyzer.start(activity);
        }
        if (kineticLyricsView != null) {
            kineticLyricsView.startRendering();
        }
    }

    private void pauseLyricsEngine() {
        lastLyricsPlayingState = false;
        if (kineticLyricsView != null) {
            kineticLyricsView.stopRendering();
        }
        audioEnergyAnalyzer.pause();
    }

    private boolean isRearDisplayOn() {
        try {
            Display d = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                d = activity.getDisplay();
            }
            if (d == null && displayManager != null) {
                d = displayManager.getDisplay(1);
            }
            if (d != null) {
                int state = d.getState();
                return state == Display.STATE_ON || state == Display.STATE_UNKNOWN;
            }
        } catch (Throwable ignored) {}
        return true;
    }

    private void registerRearDisplayListener() {
        try {
            displayManager = (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE);
            if (displayManager == null) return;
            rearDisplayListener = new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) {}

                @Override
                public void onDisplayRemoved(int displayId) {
                    if (displayId == 1) {
                        pauseLyricsEngine();
                    }
                }

                @Override
                public void onDisplayChanged(int displayId) {
                    if (displayId != 1 || destroyed) return;
                    if (!isRearDisplayOn()) {
                        pauseLyricsEngine();
                    } else if (lyricsModeActive && !hostPaused && mode == Mode.ACTIVE) {
                        resumeLyricsEngineIfVisible();
                    }
                }
            };
            displayManager.registerDisplayListener(rearDisplayListener, mainHandler);
        } catch (Throwable ignored) {}
    }

    private void unregisterRearDisplayListener() {
        try {
            if (displayManager != null && rearDisplayListener != null) {
                displayManager.unregisterDisplayListener(rearDisplayListener);
            }
        } catch (Throwable ignored) {}
        rearDisplayListener = null;
    }

    private void registerVolumeObserver() {
        try {
            audioManager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        } catch (Throwable ignored) {}
        try {
            volumeContentObserver = new ContentObserver(mainHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    syncMediaVolumeToLyricsView();
                }
            };
            activity.getContentResolver().registerContentObserver(
                    Settings.System.CONTENT_URI, true, volumeContentObserver);
        } catch (Throwable ignored) {}
        try {
            volumeBroadcastReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    syncMediaVolumeToLyricsView();
                }
            };
            IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.registerReceiver(volumeBroadcastReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                activity.registerReceiver(volumeBroadcastReceiver, filter);
            }
            volumeReceiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void unregisterVolumeObserver() {
        try {
            if (volumeContentObserver != null) {
                activity.getContentResolver().unregisterContentObserver(volumeContentObserver);
            }
        } catch (Throwable ignored) {}
        volumeContentObserver = null;
        try {
            if (volumeReceiverRegistered && volumeBroadcastReceiver != null) {
                activity.unregisterReceiver(volumeBroadcastReceiver);
            }
        } catch (Throwable ignored) {}
        volumeReceiverRegistered = false;
        volumeBroadcastReceiver = null;
    }

    private void syncMediaVolumeToLyricsView() {
        if (destroyed || hostPaused || !lyricsModeActive || kineticLyricsView == null) return;
        try {
            AudioManager am = audioManager != null
                    ? audioManager
                    : (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            float level = (max > 0) ? ((float) cur / (float) max) : 0f;
            kineticLyricsView.setVolumeLevel(level);
        } catch (Throwable ignored) {}
    }

    private static final class CloseIconDrawable extends Drawable {
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float shadowOffsetY;

        CloseIconDrawable(float density) {
            float stroke = Math.max(1.35f, 1.55f * density);
            this.shadowOffsetY = 0.8f * density;

            shadowPaint.setColor(0x18000000);
            shadowPaint.setStyle(Paint.Style.STROKE);
            shadowPaint.setStrokeCap(Paint.Cap.ROUND);
            shadowPaint.setStrokeWidth(stroke + 1.2f * density);

            // 17% opacity translucent white (0x2B = 43 / 255)
            paint.setColor(0x2BFFFFFF);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(stroke);
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0f || h <= 0f) return;
            float padX = w * 0.14f;
            float padY = h * 0.14f;
            float l = b.left + padX;
            float t = b.top + padY;
            float r = b.right - padX;
            float bt = b.bottom - padY;
            canvas.drawLine(l, t + shadowOffsetY, r, bt + shadowOffsetY, shadowPaint);
            canvas.drawLine(r, t + shadowOffsetY, l, bt + shadowOffsetY, shadowPaint);
            canvas.drawLine(l, t, r, bt, paint);
            canvas.drawLine(r, t, l, bt, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            shadowPaint.setAlpha(Math.round(alpha * 0.4f));
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // =========================================================================
    // Custom Shade Container (Live 1:1 Swipe-Up Dismiss + AOD Tap-to-Wake)
    // =========================================================================

    private class ShadeContainerView extends FrameLayout {
        private float downRawX;
        private float downRawY;
        private boolean draggingUp;
        private VelocityTracker velocityTracker;

        ShadeContainerView(Context context) {
            super(context);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (destroyed || animating) return true;

            if (mode == Mode.AOD) {
                return true;
            }

            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
                    updatePausedLyricsAodTimer();
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    draggingUp = false;
                    if (velocityTracker != null) {
                        velocityTracker.recycle();
                    }
                    velocityTracker = VelocityTracker.obtain();
                    addRawVelocityEvent(velocityTracker, ev);
                    return false;

                case MotionEvent.ACTION_MOVE:
                    if (velocityTracker != null) {
                        addRawVelocityEvent(velocityTracker, ev);
                    }
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    if (dy < 0f && Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                        draggingUp = true;
                        return true;
                    }
                    return false;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (velocityTracker != null) {
                        velocityTracker.recycle();
                        velocityTracker = null;
                    }
                    draggingUp = false;
                    return false;

                default:
                    return false;
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (destroyed || animating || shadeContentRoot == null) return true;

            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    draggingUp = false;
                    if (velocityTracker != null) {
                        velocityTracker.recycle();
                    }
                    velocityTracker = VelocityTracker.obtain();
                    addRawVelocityEvent(velocityTracker, ev);
                    if (mode == Mode.ACTIVE) {
                        resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
                        updatePausedLyricsAodTimer();
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (velocityTracker != null) {
                        addRawVelocityEvent(velocityTracker, ev);
                    }
                    float dx = ev.getRawX() - downRawX;
                    float dy = ev.getRawY() - downRawY;
                    if (!draggingUp && dy < 0f && Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                        draggingUp = true;
                    }
                    if (draggingUp) {
                        shadeContentRoot.setTranslationY(clamp(dy, -displayHeight, 0f));
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float upDx = ev.getRawX() - downRawX;
                    float upDy = ev.getRawY() - downRawY;
                    float velocityY = 0f;
                    if (velocityTracker != null) {
                        addRawVelocityEvent(velocityTracker, ev);
                        velocityTracker.computeCurrentVelocity(1000);
                        velocityY = velocityTracker.getYVelocity();
                        velocityTracker.recycle();
                        velocityTracker = null;
                    }

                    boolean isUp = (ev.getActionMasked() == MotionEvent.ACTION_UP);
                    if (draggingUp) {
                        draggingUp = false;
                        boolean shouldDismiss = isUp
                                && (-upDy > displayHeight * COMMIT_FRACTION || velocityY < -COMMIT_VELOCITY_PX_PER_SEC);
                        if (shouldDismiss) {
                            commitSwipeUpDismiss();
                        } else {
                            animating = true;
                            shadeContentRoot.animate()
                                    .translationY(0f)
                                    .setDuration(SHADE_CANCEL_DURATION_MS)
                                    .setInterpolator(HYPEROS_EASE)
                                    .setListener(new AnimatorListenerAdapter() {
                                        @Override
                                        public void onAnimationEnd(Animator animation) {
                                            shadeContentRoot.animate().setListener(null);
                                            animating = false;
                                        }
                                    })
                                    .start();
                        }
                        return true;
                    }

                    if (mode == Mode.AOD && isUp
                            && Math.abs(upDx) < touchSlop && Math.abs(upDy) < touchSlop) {
                        wakeFromAodToActive(ACTIVE_IDLE_TIMEOUT_MS);
                    } else if (mode == Mode.ACTIVE) {
                        resetActiveIdleTimer(ACTIVE_IDLE_TIMEOUT_MS);
                    }
                    return true;

                default:
                    return true;
            }
        }
    }

    // =========================================================================
    // Custom Interactive Progress Scrubber View (Zero Material Dependencies)
    // =========================================================================

    private static class MediaScrubBar extends View {
        interface OnSeekListener {
            void onScrubStart();
            void onScrubMove(long positionMs);
            void onScrubCommit(long positionMs);
        }

        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final RectF fillRect = new RectF();
        private final float trackHeightPx;
        private final float thumbRadiusNormalPx;
        private final float thumbRadiusActivePx;

        private long positionMs = 0L;
        private long durationMs = 0L;
        private boolean seekEnabled = false;
        private boolean scrubbing = false;
        private OnSeekListener listener;

        MediaScrubBar(Context context) {
            super(context);
            float d = context.getResources().getDisplayMetrics().density;
            trackHeightPx = 4f * d;
            thumbRadiusNormalPx = 5f * d;
            thumbRadiusActivePx = 7f * d;

            trackPaint.setColor(0x40FFFFFF);
            fillPaint.setColor(0xE6FFFFFF);
            thumbPaint.setColor(Color.WHITE);
        }

        void setOnSeekListener(OnSeekListener listener) {
            this.listener = listener;
        }

        void setSeekEnabled(boolean enabled) {
            this.seekEnabled = enabled;
            invalidate();
        }

        void setAccentColor(int color) {
            int blended = Color.argb(
                    235,
                    (Color.red(color) + 255) / 2,
                    (Color.green(color) + 255) / 2,
                    (Color.blue(color) + 255) / 2);
            fillPaint.setColor(blended);
            invalidate();
        }

        void setProgress(long posMs, long durMs) {
            this.positionMs = Math.max(0L, posMs);
            this.durationMs = Math.max(0L, durMs);
            invalidate();
        }

        boolean isScrubbing() {
            return scrubbing;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float pad = thumbRadiusActivePx;
            float usableW = Math.max(1f, w - 2f * pad);
            float cy = h / 2f;
            float halfTrack = trackHeightPx / 2f;

            trackRect.set(pad, cy - halfTrack, pad + usableW, cy + halfTrack);
            canvas.drawRoundRect(trackRect, halfTrack, halfTrack, trackPaint);

            float fraction = (durationMs > 0L) ? clamp((float) positionMs / (float) durationMs, 0f, 1f) : 0f;
            float fillEndX = pad + usableW * fraction;
            fillRect.set(pad, cy - halfTrack, Math.max(pad + trackHeightPx, fillEndX), cy + halfTrack);
            if (fraction > 0f) {
                canvas.drawRoundRect(fillRect, halfTrack, halfTrack, fillPaint);
            }

            if (seekEnabled && durationMs > 0L) {
                float r = scrubbing ? thumbRadiusActivePx : thumbRadiusNormalPx;
                canvas.drawCircle(fillEndX, cy, r, thumbPaint);
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!seekEnabled || durationMs <= 0L) return false;

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    scrubbing = true;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    updatePositionFromTouchX(event.getX());
                    if (listener != null) {
                        listener.onScrubStart();
                        listener.onScrubMove(positionMs);
                    }
                    invalidate();
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (scrubbing) {
                        updatePositionFromTouchX(event.getX());
                        if (listener != null) {
                            listener.onScrubMove(positionMs);
                        }
                        invalidate();
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (scrubbing) {
                        updatePositionFromTouchX(event.getX());
                        scrubbing = false;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        if (event.getActionMasked() == MotionEvent.ACTION_UP && listener != null) {
                            listener.onScrubCommit(positionMs);
                        }
                        invalidate();
                    }
                    return true;

                default:
                    return super.onTouchEvent(event);
            }
        }

        private void updatePositionFromTouchX(float x) {
            float pad = thumbRadiusActivePx;
            float usableW = Math.max(1f, getWidth() - 2f * pad);
            float fraction = clamp((x - pad) / usableW, 0f, 1f);
            positionMs = Math.round(fraction * durationMs);
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private int dp(int value) {
        return Math.round(value * density);
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    private static void addRawVelocityEvent(VelocityTracker tracker, MotionEvent event) {
        MotionEvent copy = MotionEvent.obtain(event);
        copy.setLocation(event.getRawX(), event.getRawY());
        tracker.addMovement(copy);
        copy.recycle();
    }

    private static String formatTimeMs(long ms) {
        long totalSeconds = Math.max(0L, ms / 1000L);
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }
}
