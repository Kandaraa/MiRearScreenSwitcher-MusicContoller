package com.tgwgroup.MiRearScreenSwitcher.lyrics;

/**
 * Immutable OLED-optimized multi-stop color palette extracted from album artwork.
 * All foreground lyric colors are legibility-clamped against pure #000000 OLED black.
 */
public final class LyricsColorPalette {
    public final int primaryColor;
    public final int secondaryColor;
    public final int tertiaryColor;
    public final int glowStartColor;
    public final int glowEndColor;
    public final boolean isMonochrome;
    public final float avgVibrancy;

    public LyricsColorPalette(
            int primaryColor,
            int secondaryColor,
            int tertiaryColor,
            int glowStartColor,
            int glowEndColor,
            boolean isMonochrome,
            float avgVibrancy) {
        this.primaryColor = primaryColor;
        this.secondaryColor = secondaryColor;
        this.tertiaryColor = tertiaryColor;
        this.glowStartColor = glowStartColor;
        this.glowEndColor = glowEndColor;
        this.isMonochrome = isMonochrome;
        this.avgVibrancy = clamp01(avgVibrancy);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v) || v < 0f) return 0f;
        return Math.min(v, 1f);
    }
}
