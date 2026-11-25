package com.tgwgroup.MiRearScreenSwitcher.lyrics;

import android.graphics.Bitmap;

/**
 * Pure-Java, zero-dependency multi-stop OLED color palette extractor.
 *
 * Uses 12 HSV hue buckets (30 degrees each) weighted by saturation * value, detects
 * intentional monochrome/grayscale artwork, synthesizes complementary/analogous accents,
 * and clamps all foreground lyric colors for crisp legibility on pure #000000 OLED screens.
 */
public final class LyricsPaletteExtractor {
    private static final int HUE_BUCKETS = 12;
    private static final int MAX_SAMPLE_DIM = 48;
    private static final int MIN_ALPHA = 128;
    private static final float MIN_VALID_VALUE = 0.12f;
    private static final float NEUTRAL_SAT_THRESHOLD = 0.14f;
    private static final float MIN_SECONDARY_HUE_SEP_DEG = 60f;
    private static final float MIN_OLED_VALUE = 0.84f;
    private static final float MIN_OLED_LUMINANCE = 0.28f;

    private static final int MONO_PRIMARY = 0xFFF5F7FA;
    private static final int MONO_SECONDARY = 0xFFD4DCE8;
    private static final int MONO_TERTIARY = 0xFFE6EEF8;
    private static final int MONO_GLOW_START = 0xFFAAB8CC;
    private static final int MONO_GLOW_END = 0xFF6B7B94;

    private LyricsPaletteExtractor() {}

    /**
     * Extracts a harmonized OLED color palette from an album art {@link Bitmap}.
     * Falls back cleanly to {@link #fromFallbackColor(int)} when {@code albumArt} is null or empty.
     */
    public static LyricsColorPalette extract(Bitmap albumArt, int fallbackAccentColor) {
        if (albumArt == null) {
            return fromFallbackColor(fallbackAccentColor);
        }
        try {
            if (albumArt.isRecycled()) {
                return fromFallbackColor(fallbackAccentColor);
            }
            int origW = albumArt.getWidth();
            int origH = albumArt.getHeight();
            if (origW <= 0 || origH <= 0) {
                return fromFallbackColor(fallbackAccentColor);
            }

            Bitmap sampleBmp = albumArt;
            boolean createdScaled = false;
            if (origW > MAX_SAMPLE_DIM || origH > MAX_SAMPLE_DIM) {
                float scale = Math.min((float) MAX_SAMPLE_DIM / origW, (float) MAX_SAMPLE_DIM / origH);
                int sw = Math.max(1, Math.round(origW * scale));
                int sh = Math.max(1, Math.round(origH * scale));
                sampleBmp = Bitmap.createScaledBitmap(albumArt, sw, sh, true);
                createdScaled = (sampleBmp != albumArt);
            }

            int w = sampleBmp.getWidth();
            int h = sampleBmp.getHeight();
            int[] pixels = new int[w * h];
            sampleBmp.getPixels(pixels, 0, w, 0, 0, w, h);
            if (createdScaled) {
                sampleBmp.recycle();
            }
            return extractFromArgbPixels(pixels, w, h, fallbackAccentColor);
        } catch (Throwable ignored) {
            return fromFallbackColor(fallbackAccentColor);
        }
    }

    /**
     * Extracts an OLED palette directly from an ARGB pixel buffer (pure Java, host-JVM testable).
     */
    public static LyricsColorPalette extractFromArgbPixels(
            int[] pixels, int width, int height, int fallbackAccentColor) {
        if (pixels == null || pixels.length == 0 || width <= 0 || height <= 0) {
            return fromFallbackColor(fallbackAccentColor);
        }

        int totalCount = Math.min(pixels.length, width * height);
        if (totalCount <= 0) {
            return fromFallbackColor(fallbackAccentColor);
        }

        int stride = 1;
        if (totalCount > 2500) {
            stride = Math.max(1, (int) Math.sqrt(totalCount / 2500.0));
        }

        float[] bucketWeight = new float[HUE_BUCKETS];
        float[] bucketHueSin = new float[HUE_BUCKETS];
        float[] bucketHueCos = new float[HUE_BUCKETS];
        float[] bucketSatSum = new float[HUE_BUCKETS];
        float[] bucketValSum = new float[HUE_BUCKETS];
        float[] hsv = new float[3];

        int validPixels = 0;
        int chromaticPixels = 0;
        float totalChromaticWeight = 0f;
        float totalVibrancySum = 0f;

        for (int y = 0; y < height; y += stride) {
            int rowOffset = y * width;
            if (rowOffset >= totalCount) break;
            int rowEnd = Math.min(rowOffset + width, totalCount);
            for (int idx = rowOffset; idx < rowEnd; idx += stride) {
                int argb = pixels[idx];
                int alpha = (argb >>> 24) & 0xFF;
                if (alpha < MIN_ALPHA) {
                    continue;
                }

                rgbToHsv(argb, hsv);
                float h = hsv[0];
                float s = hsv[1];
                float v = hsv[2];
                if (v < MIN_VALID_VALUE) {
                    continue;
                }

                validPixels++;
                totalVibrancySum += s * v;

                if (s >= NEUTRAL_SAT_THRESHOLD) {
                    chromaticPixels++;
                    float weight = s * v;
                    int bucket = ((int) (h / 30f)) % HUE_BUCKETS;
                    if (bucket < 0) bucket += HUE_BUCKETS;
                    double rad = h * (Math.PI / 180.0);
                    bucketWeight[bucket] += weight;
                    bucketHueSin[bucket] += (float) (Math.sin(rad) * weight);
                    bucketHueCos[bucket] += (float) (Math.cos(rad) * weight);
                    bucketSatSum[bucket] += s * weight;
                    bucketValSum[bucket] += v * weight;
                    totalChromaticWeight += weight;
                }
            }
        }

        if (validPixels == 0) {
            return fromFallbackColor(fallbackAccentColor);
        }

        float avgVibrancy = clamp01(totalVibrancySum / validPixels);
        float chromaticRatio = (float) chromaticPixels / (float) validPixels;

        if (chromaticPixels == 0
                || (chromaticRatio < 0.08f && totalChromaticWeight < validPixels * 0.025f)) {
            return buildMonochromePalette(fallbackAccentColor, avgVibrancy);
        }

        // 1. Select strongest hue bucket for primaryColor
        int bestBucket = -1;
        float bestWeight = 0f;
        for (int b = 0; b < HUE_BUCKETS; b++) {
            if (bucketWeight[b] > bestWeight) {
                bestWeight = bucketWeight[b];
                bestBucket = b;
            }
        }
        if (bestBucket < 0 || bestWeight <= 0f) {
            return buildMonochromePalette(fallbackAccentColor, avgVibrancy);
        }

        float primaryHue = bucketMeanHue(bucketHueSin[bestBucket], bucketHueCos[bestBucket], bestBucket);
        float primarySat = clamp01(bucketSatSum[bestBucket] / bestWeight);
        float primaryVal = clamp01(bucketValSum[bestBucket] / bestWeight);

        // 2. Select strongest secondary bucket separated by >= 60 degrees hue
        int secondBucket = -1;
        float secondWeight = 0f;
        float minSecondWeight = bestWeight * 0.08f;
        for (int b = 0; b < HUE_BUCKETS; b++) {
            if (b == bestBucket || bucketWeight[b] < minSecondWeight) continue;
            float candHue = bucketMeanHue(bucketHueSin[b], bucketHueCos[b], b);
            if (hueDistanceDeg(primaryHue, candHue) >= MIN_SECONDARY_HUE_SEP_DEG
                    && bucketWeight[b] > secondWeight) {
                secondWeight = bucketWeight[b];
                secondBucket = b;
            }
        }

        float secondaryHue;
        float secondarySat;
        float secondaryVal;
        if (secondBucket >= 0) {
            secondaryHue = bucketMeanHue(bucketHueSin[secondBucket], bucketHueCos[secondBucket], secondBucket);
            secondarySat = clamp01(bucketSatSum[secondBucket] / secondWeight);
            secondaryVal = clamp01(bucketValSum[secondBucket] / secondWeight);
        } else {
            // Synthesize analogous (+45 deg) or triadic (+140 deg) companion hue
            float shift = primarySat >= 0.55f ? 140f : 45f;
            secondaryHue = wrapHue(primaryHue + shift);
            secondarySat = clampRange(primarySat * 0.85f, 0.38f, 0.88f);
            secondaryVal = 0.92f;
        }

        // 3. Select tertiary accent (third distinct bucket if present, otherwise clean high-value highlight)
        int thirdBucket = -1;
        float thirdWeight = 0f;
        float minThirdWeight = bestWeight * 0.06f;
        for (int b = 0; b < HUE_BUCKETS; b++) {
            if (b == bestBucket || b == secondBucket || bucketWeight[b] < minThirdWeight) continue;
            float candHue = bucketMeanHue(bucketHueSin[b], bucketHueCos[b], b);
            if (hueDistanceDeg(primaryHue, candHue) >= 48f
                    && hueDistanceDeg(secondaryHue, candHue) >= 48f
                    && bucketWeight[b] > thirdWeight) {
                thirdWeight = bucketWeight[b];
                thirdBucket = b;
            }
        }

        int primaryColor = clampForOled(primaryHue, Math.max(primarySat, 0.30f), primaryVal);
        int secondaryColor = clampForOled(secondaryHue, Math.max(secondarySat, 0.30f), secondaryVal);
        int tertiaryColor;
        if (thirdBucket >= 0) {
            float tHue = bucketMeanHue(bucketHueSin[thirdBucket], bucketHueCos[thirdBucket], thirdBucket);
            float tSat = clamp01(bucketSatSum[thirdBucket] / thirdWeight);
            float tVal = clamp01(bucketValSum[thirdBucket] / thirdWeight);
            tertiaryColor = clampForOled(tHue, clampRange(tSat, 0.25f, 0.82f), Math.max(tVal, 0.90f));
        } else {
            float highlightHue = wrapHue(primaryHue + 30f);
            tertiaryColor = clampForOled(highlightHue, clampRange(primarySat * 0.42f, 0.18f, 0.48f), 0.96f);
        }

        int glowStart = hsvToArgb(0xFF, primaryHue, clampRange(primarySat, 0.62f, 0.94f), 0.88f);
        int glowEnd = hsvToArgb(0xFF, secondaryHue, clampRange(secondarySat, 0.58f, 0.92f), 0.82f);

        return new LyricsColorPalette(
                primaryColor,
                secondaryColor,
                tertiaryColor,
                glowStart,
                glowEnd,
                false,
                avgVibrancy);
    }

    /**
     * Zero-allocation (no scratch arrays or bitmaps) OLED palette synthesis from a single ARGB accent color.
     */
    public static LyricsColorPalette fromFallbackColor(int accentColor) {
        int r = (accentColor >>> 16) & 0xFF;
        int g = (accentColor >>> 8) & 0xFF;
        int b = accentColor & 0xFF;

        float h = scalarHue(r, g, b);
        float s = scalarSat(r, g, b);
        float v = scalarVal(r, g, b);

        if (v < MIN_VALID_VALUE || s < NEUTRAL_SAT_THRESHOLD) {
            return new LyricsColorPalette(
                    MONO_PRIMARY,
                    MONO_SECONDARY,
                    MONO_TERTIARY,
                    MONO_GLOW_START,
                    MONO_GLOW_END,
                    true,
                    clamp01(s * v));
        }

        float secHue = wrapHue(h + (s >= 0.55f ? 140f : 45f));
        float tertHue = wrapHue(h + 30f);

        int primary = clampForOled(h, Math.max(s, 0.35f), v);
        int secondary = clampForOled(secHue, clampRange(s * 0.85f, 0.38f, 0.88f), 0.92f);
        int tertiary = clampForOled(tertHue, clampRange(s * 0.40f, 0.18f, 0.45f), 0.96f);
        int glowStart = hsvToArgb(0xFF, h, clampRange(s, 0.62f, 0.92f), 0.88f);
        int glowEnd = hsvToArgb(0xFF, secHue, clampRange(s * 0.90f, 0.56f, 0.90f), 0.82f);

        return new LyricsColorPalette(
                primary,
                secondary,
                tertiary,
                glowStart,
                glowEnd,
                false,
                clamp01(s * v));
    }

    private static LyricsColorPalette buildMonochromePalette(int fallbackAccentColor, float avgVibrancy) {
        int r = (fallbackAccentColor >>> 16) & 0xFF;
        int g = (fallbackAccentColor >>> 8) & 0xFF;
        int b = fallbackAccentColor & 0xFF;
        float fh = scalarHue(r, g, b);
        float fs = scalarSat(r, g, b);
        float fv = scalarVal(r, g, b);

        int glowStart;
        int glowEnd;
        if (fv >= MIN_VALID_VALUE && fs >= NEUTRAL_SAT_THRESHOLD) {
            glowStart = hsvToArgb(0xFF, fh, clampRange(fs * 0.45f, 0.22f, 0.48f), 0.84f);
            glowEnd = hsvToArgb(0xFF, wrapHue(fh + 35f), clampRange(fs * 0.35f, 0.18f, 0.40f), 0.70f);
        } else {
            glowStart = MONO_GLOW_START;
            glowEnd = MONO_GLOW_END;
        }
        return new LyricsColorPalette(
                MONO_PRIMARY,
                MONO_SECONDARY,
                MONO_TERTIARY,
                glowStart,
                glowEnd,
                true,
                avgVibrancy);
    }

    /**
     * Clamps an HSV color for crisp OLED legibility on pure #000000:
     * guarantees HSV V >= 0.84f and WCAG relative luminance >= 0.28f (>= 6.6:1 contrast on black).
     */
    static int clampForOled(float hueDeg, float sat, float val) {
        float h = wrapHue(hueDeg);
        float s = clamp01(sat);
        float v = Math.max(clamp01(val), MIN_OLED_VALUE);

        int color = hsvToArgb(0xFF, h, s, v);
        if (relativeLuminance(color) >= MIN_OLED_LUMINANCE) {
            return color;
        }

        // Lift value first, then softly desaturate (crucial for deep pure blues/violets on black)
        v = Math.max(v, 0.94f);
        color = hsvToArgb(0xFF, h, s, v);
        for (int step = 0; step < 10 && relativeLuminance(color) < MIN_OLED_LUMINANCE; step++) {
            v = Math.min(1.0f, v + 0.015f);
            s = Math.max(0.18f, s - 0.08f);
            color = hsvToArgb(0xFF, h, s, v);
        }
        return color;
    }

    static void rgbToHsv(int argb, float[] outHsv) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        outHsv[0] = scalarHue(r, g, b);
        outHsv[1] = scalarSat(r, g, b);
        outHsv[2] = scalarVal(r, g, b);
    }

    private static float scalarVal(int r, int g, int b) {
        int max = Math.max(r, Math.max(g, b));
        return max / 255f;
    }

    private static float scalarSat(int r, int g, int b) {
        int max = Math.max(r, Math.max(g, b));
        if (max == 0) return 0f;
        int min = Math.min(r, Math.min(g, b));
        return (float) (max - min) / (float) max;
    }

    private static float scalarHue(int r, int g, int b) {
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        int delta = max - min;
        if (delta == 0) return 0f;

        float hue;
        if (max == r) {
            hue = 60f * (((float) (g - b) / delta) % 6f);
        } else if (max == g) {
            hue = 60f * (((float) (b - r) / delta) + 2f);
        } else {
            hue = 60f * (((float) (r - g) / delta) + 4f);
        }
        return wrapHue(hue);
    }

    static int hsvToArgb(int alpha, float hueDeg, float sat, float val) {
        float h = wrapHue(hueDeg);
        float s = clamp01(sat);
        float v = clamp01(val);

        float c = v * s;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = v - c;

        float rf;
        float gf;
        float bf;
        if (h < 60f) {
            rf = c; gf = x; bf = 0f;
        } else if (h < 120f) {
            rf = x; gf = c; bf = 0f;
        } else if (h < 180f) {
            rf = 0f; gf = c; bf = x;
        } else if (h < 240f) {
            rf = 0f; gf = x; bf = c;
        } else if (h < 300f) {
            rf = x; gf = 0f; bf = c;
        } else {
            rf = c; gf = 0f; bf = x;
        }

        int r = clampByte(Math.round((rf + m) * 255f));
        int g = clampByte(Math.round((gf + m) * 255f));
        int b = clampByte(Math.round((bf + m) * 255f));
        int a = clampByte(alpha);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * WCAG 2.1 relative luminance in [0.0, 1.0].
     */
    static float relativeLuminance(int argb) {
        float r = linearizeChannel(((argb >>> 16) & 0xFF) / 255f);
        float g = linearizeChannel(((argb >>> 8) & 0xFF) / 255f);
        float b = linearizeChannel((argb & 0xFF) / 255f);
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    private static float linearizeChannel(float c) {
        if (c <= 0.03928f) {
            return c / 12.92f;
        }
        return (float) Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static float bucketMeanHue(float sinSum, float cosSum, int bucketIdx) {
        if (Math.abs(sinSum) < 1e-6f && Math.abs(cosSum) < 1e-6f) {
            return bucketIdx * 30f + 15f;
        }
        return wrapHue((float) Math.toDegrees(Math.atan2(sinSum, cosSum)));
    }

    private static float hueDistanceDeg(float h1, float h2) {
        float diff = Math.abs(wrapHue(h1) - wrapHue(h2));
        return diff > 180f ? 360f - diff : diff;
    }

    private static float wrapHue(float h) {
        float wrapped = h % 360f;
        return wrapped < 0f ? wrapped + 360f : wrapped;
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v) || v < 0f) return 0f;
        return Math.min(v, 1f);
    }

    private static float clampRange(float v, float min, float max) {
        if (Float.isNaN(v)) return min;
        return Math.max(min, Math.min(v, max));
    }

    private static int clampByte(int v) {
        if (v < 0) return 0;
        return Math.min(v, 255);
    }
}
