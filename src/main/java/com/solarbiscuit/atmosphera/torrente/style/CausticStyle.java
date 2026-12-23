package com.solarbiscuit.atmosphera.torrente.style;

import java.util.Locale;

/**
 * 0.10.0 "Caustic styles": the three caustic patterns. The patterns themselves are drawn by {@code CausticMap}; the numbers
 * here go into the frame slots, so terrain reads every pattern with the same one or two fetches.
 * <p>
 * The gains bring each pattern to {@link #ATMOSPHERA}'s mean energy (the mean of the squared pattern, which is what the
 * light is multiplied by), so "Caustic strength" means the same for all three. Measured with
 * {@code tools/Torrente/preview/caustic_preview.py} over four times of the hour; change both together.
 */
public enum CausticStyle {
    /** The pattern of every version before 0.10.0: thin straight edges between moving cells. */
    ATMOSPHERA(1f, 1f, 1f, 0.35f, 0f),
    /** Slow, uneven filaments that swell and fade and are brightest where they meet. */
    NATURALE(0.9f, 1.5f, 2.11f, 0f, 0.6f),
    /** A large, bright net with rounded junctions and a soft halo, livelier. */
    TROPICAL(0.65f, 0.84f, 0.74f, 0.2f, 0f);

    /** Cells per block, times the water style's {@code caustic_scale}. */
    public final float size;
    private final float gainOne;
    private final float gainTwo;
    /** HIGH: the share of the second layer, and of the darker of the two layers; the rest is the first layer. */
    public final float second;
    public final float darker;

    CausticStyle(float size, float gainOne, float gainTwo, float second, float darker) {
        this.size = size;
        this.gainOne = gainOne;
        this.gainTwo = gainTwo;
        this.second = second;
        this.darker = darker;
    }

    /**
     * How wide the pattern's lines are drawn for a water style's {@code caustic_sharpness} (1 / sharpness). The two warped
     * patterns stop at 0.7: thinner lines than that break into dots at the map's 16 texels a cell.
     */
    public float edge(float sharpness) {
        float edge = 1f / Math.max(sharpness, 0.25f);
        return this == ATMOSPHERA ? edge : Math.max(edge, 0.7f);
    }

    /**
     * What the caustic strength is multiplied by: the pattern's gain, less what {@link #edge} drew too wide. One layer's
     * energy goes with the line width; two layers add up only where they cross, so theirs falls faster (measured).
     */
    public float gain(boolean twoLayers, float sharpness) {
        float narrower = 1f / Math.max(sharpness, 0.25f) / edge(sharpness);
        return twoLayers ? gainTwo * (float) Math.pow(narrower, 1.6) : gainOne * narrower;
    }

    /** A style file's {@code caustic_style}, any case; null when it names no pattern. */
    public static CausticStyle byKey(String key) {
        for (CausticStyle style : values()) {
            if (style.name().equals(key.trim().toUpperCase(Locale.ROOT))) {
                return style;
            }
        }
        return null;
    }
}
