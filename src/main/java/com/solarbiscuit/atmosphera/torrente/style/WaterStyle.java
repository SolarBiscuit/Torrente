package com.solarbiscuit.atmosphera.torrente.style;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.solarbiscuit.atmosphera.lib.util.AtmosJson;
import com.solarbiscuit.atmosphera.lib.util.JsonPresets;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One water look. Every value is a live uniform (no recompile, no remesh). Colours are 0..1 sRGB, as Minecraft
 * shades. The JSON keys in {@code assets/torrente/styles/*.json} are the field names in snake_case; missing keys keep
 * the {@link #FALLBACK} value.
 *
 * @param waterColor   colour of deep water in full daylight (the in-scatter colour)
 * @param biomeTint    0..1, how much the biome water colour steers {@code waterColor}
 * @param opacity      opacity of very shallow water
 * @param absorption   Beer-Lambert coefficient per block, per channel
 * @param reflection   Fresnel sky reflection strength
 * @param specular     sun and moon glint strength
 * @param waveNormals  ripple strength in shading and refraction
 * @param texture      0..1, how much of the water texture's pattern stays visible
 * @param refraction   screen-space bend strength (1.0 = about 2 % of the screen at full ripple)
 * @param foam         shore foam strength
 * @param caustics     caustic strength
 * @param causticScale caustic cells per block
 * @param causticFade  depth in blocks at which caustics are gone
 * @param fogColor     underwater fog colour
 * @param fogMix       0..1, how much {@code fogColor} replaces the biome's water fog colour
 * @param fogDistance  underwater visibility relative to vanilla
 * @param shallowColor     0.5.0: the colour shallow water takes (turquoise in Lagoon)
 * @param shallowMix       0.5.0: 0..1, how much shallow water takes {@code shallowColor} (0: none)
 * @param skyBlend         0.5.0: 0..1, how much the water's colour follows the sky and fog colour (sunsets, overcast, night)
 * @param causticSharpness 0.5.0: caustic edge sharpness (1: the soft edges of 0.4)
 * @param causticTint      0.5.0: caustic light colour (white: none)
 * @param scattering       0.8.0: sunlight scattered inside the water towards the eye (0: none, as before 0.8.0)
 * @param deepColor        0.8.0: the color of the deepest band (cel bands; Celestial)
 * @param celBands         0.8.0: 0 or 1, water in three depth bands (shallow, water and deep color) instead of a smooth
 *                         blend (Celestial)
 * @param dither           0.8.0: 0..1, ordered (4 x 4 Bayer) dithering across the band edges (0.10.1: none in Celestial,
 *                         where it read as pixelated water)
 * @param highlightSteps   0.8.0: 0 smooth highlights; 2-8: the sky reflection and a capped sun and moon ribbon in that many
 *                         steps
 * @param ink              0.8.0: 0..1, a dark ink rim at the waterline and rings in shallow water (cel bands only)
 * @param colorSplit       0.8.0: 0..2, what lies under the water splits into red, green and blue at the waves' edges,
 *                         only while the water.color_split option is on
 * @param swellSlope       0.8.0: 0.5..4, how steeply the swell's surface tilts (1: as before; Nauticus); its height and
 *                         so the water's movement stay capped
 * @param swellPeak        0.8.0: 0..3, sharper crests and wider troughs (0: plain sines, as before)
 * @param swellLength      0.8.0: 0.5..3, how long the swell's waves are (1: as before; Nauticus: longer, open sea)
 * @param whitecaps        0.8.0: 0..2, foam streaks along the wind and foam on the swell's crests, out on open water,
 *                         more in wind, rain and thunder (0: none)
 * @param crestColor       0.8.0: the color of the light through the crests
 * @param crestMix         0.8.0: 0..1, how much the crests' light takes {@code crestColor} (0: the water color, as before)
 * @param crest            0.8.0: 0..3, strength of the light through the crests (1: as before)
 * @param causticStyle     0.10.0: the caustic pattern while the caustics.style option is AUTO
 * @param bandSoftness     0.10.1: 0..1, how softly the bands, the highlight steps and the shore rings blend at their edges
 *                         (0: hard edges, as before)
 */
public record WaterStyle(float[] waterColor, float biomeTint, float opacity, float[] absorption, float reflection,
                         float specular, float waveNormals, float texture, float refraction, float foam,
                         float caustics, float causticScale, float causticFade, float[] fogColor, float fogMix,
                         float fogDistance, float[] shallowColor, float shallowMix, float skyBlend,
                         float causticSharpness, float[] causticTint, float scattering, float[] deepColor,
                         float celBands, float dither, float highlightSteps, float ink, float colorSplit,
                         float swellSlope, float swellPeak, float swellLength, float whitecaps, float[] crestColor,
                         float crestMix, float crest, CausticStyle causticStyle, float bandSoftness) {

    /** 0.10.0: the arrays are copied, so no two styles (nor {@link #FALLBACK}) share one. Readers must not write to them. */
    public WaterStyle {
        waterColor = waterColor.clone();
        absorption = absorption.clone();
        fogColor = fogColor.clone();
        shallowColor = shallowColor.clone();
        causticTint = causticTint.clone();
        deepColor = deepColor.clone();
        crestColor = crestColor.clone();
    }

    /** Neutral clear blue, used for any value a style file leaves out or gets wrong. */
    public static final WaterStyle FALLBACK = new WaterStyle(rgb(0x2E6EB8), 0.6f, 0.35f,
            new float[]{0.25f, 0.09f, 0.06f}, 1f, 1f, 0.6f, 0.2f, 1f, 0.5f, 1f, 1f, 10f, rgb(0x14467F), 0.7f, 1.2f,
            rgb(0x2E6EB8), 0f, 0f, 1f, new float[]{1f, 1f, 1f}, 0f, rgb(0x14467F), 0f, 0f, 0f, 0f, 0f,
            1f, 0f, 1f, 0f, rgb(0x2E6EB8), 0f, 1f, CausticStyle.ATMOSPHERA, 0f);

    /**
     * 0.5.0: the VANILLA style's values. Its water features are off, so only what other mods read matters: no
     * absorption (Lumis then uses its own underwater colour), no fog colour, vanilla's visibility.
     */
    public static final WaterStyle NEUTRAL = new WaterStyle(rgb(0x3F76E4), 1f, 0.6f, new float[]{0f, 0f, 0f}, 0f, 0f, 0f,
            1f, 0f, 0f, 0f, 1f, 10f, rgb(0x3F76E4), 0f, 1f, rgb(0x3F76E4), 0f, 0f, 1f, new float[]{1f, 1f, 1f}, 0f,
            rgb(0x3F76E4), 0f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, rgb(0x3F76E4), 0f, 1f, CausticStyle.ATMOSPHERA, 0f);

    /**
     * A style file. A key that is missing keeps {@code base}'s value; one that is misspelled or holds the wrong kind of value
     * does too, and is named in {@code ignored} (0.10.0; it was dropped without a word).
     */
    public static WaterStyle fromJson(JsonObject json, WaterStyle base, List<String> ignored) {
        Keys keys = new Keys(json, ignored);
        WaterStyle style = new WaterStyle(
                keys.color("water_color", base.waterColor),
                keys.num("biome_tint", base.biomeTint, 0f, 1f),
                keys.num("opacity", base.opacity, 0f, 1f),
                keys.vec3("absorption", base.absorption),
                keys.num("reflection", base.reflection, 0f, 1f),
                keys.num("specular", base.specular, 0f, 4f),
                keys.num("wave_normals", base.waveNormals, 0f, 4f),
                keys.num("texture", base.texture, 0f, 1f),
                keys.num("refraction", base.refraction, 0f, 4f),
                keys.num("foam", base.foam, 0f, 1f),
                keys.num("caustics", base.caustics, 0f, 4f),
                keys.num("caustic_scale", base.causticScale, 0.1f, 4f),
                keys.num("caustic_fade", base.causticFade, 1f, 15f),
                keys.color("fog_color", base.fogColor),
                keys.num("fog_mix", base.fogMix, 0f, 1f),
                keys.num("fog_distance", base.fogDistance, 0.1f, 4f),
                keys.color("shallow_color", base.shallowColor),
                keys.num("shallow_mix", base.shallowMix, 0f, 1f),
                keys.num("sky_blend", base.skyBlend, 0f, 1f),
                keys.num("caustic_sharpness", base.causticSharpness, 0.25f, 4f),
                keys.color("caustic_tint", base.causticTint),
                keys.num("scattering", base.scattering, 0f, 2f),
                keys.color("deep_color", base.deepColor),
                keys.num("cel_bands", base.celBands, 0f, 1f),
                keys.num("dither", base.dither, 0f, 1f),
                keys.num("highlight_steps", base.highlightSteps, 0f, 8f),
                keys.num("ink", base.ink, 0f, 1f),
                keys.num("color_split", base.colorSplit, 0f, 2f),
                keys.num("swell_slope", base.swellSlope, 0.5f, 4f),
                keys.num("swell_peak", base.swellPeak, 0f, 3f),
                keys.num("swell_length", base.swellLength, 0.5f, 3f),
                keys.num("whitecaps", base.whitecaps, 0f, 2f),
                keys.color("crest_color", base.crestColor),
                keys.num("crest_mix", base.crestMix, 0f, 1f),
                keys.num("crest", base.crest, 0f, 3f),
                keys.causticStyle("caustic_style", base.causticStyle),
                keys.num("band_softness", base.bandSoftness, 0f, 1f));
        keys.finish();
        return style;
    }

    /** The CUSTOM style, from the {@code [custom]} TOML section. */
    public static WaterStyle fromConfig() {
        return new WaterStyle(
                new float[]{TorrenteConfig.colorR.get() / 255f, TorrenteConfig.colorG.get() / 255f, TorrenteConfig.colorB.get() / 255f},
                TorrenteConfig.biomeTint.get().floatValue(),
                TorrenteConfig.opacity.get().floatValue(),
                new float[]{TorrenteConfig.absorbR.get().floatValue(), TorrenteConfig.absorbG.get().floatValue(),
                        TorrenteConfig.absorbB.get().floatValue()},
                TorrenteConfig.reflection.get().floatValue(),
                TorrenteConfig.specular.get().floatValue(),
                TorrenteConfig.waveNormals.get().floatValue(),
                TorrenteConfig.texture.get().floatValue(),
                TorrenteConfig.refractionStrength.get().floatValue(),
                TorrenteConfig.foamStrength.get().floatValue(),
                TorrenteConfig.causticsStyle.get().floatValue(),
                TorrenteConfig.causticScale.get().floatValue(),
                TorrenteConfig.causticFade.get(),
                new float[]{TorrenteConfig.fogR.get() / 255f, TorrenteConfig.fogG.get() / 255f, TorrenteConfig.fogB.get() / 255f},
                TorrenteConfig.fogMix.get().floatValue(),
                TorrenteConfig.fogDistance.get().floatValue(),
                FALLBACK.shallowColor, FALLBACK.shallowMix, FALLBACK.skyBlend, FALLBACK.causticSharpness,
                FALLBACK.causticTint, FALLBACK.scattering, FALLBACK.deepColor, FALLBACK.celBands, FALLBACK.dither,
                FALLBACK.highlightSteps, FALLBACK.ink, FALLBACK.colorSplit, FALLBACK.swellSlope, FALLBACK.swellPeak,
                FALLBACK.swellLength, FALLBACK.whitecaps, FALLBACK.crestColor, FALLBACK.crestMix, FALLBACK.crest,
                FALLBACK.causticStyle, FALLBACK.bandSoftness);
    }

    private static float[] rgb(int hex) {
        return com.solarbiscuit.atmosphera.lib.util.Colors.toFloats(hex);
    }

    /** Reads one style file and remembers which keys it asked for and which held something it could not use. */
    private static final class Keys {
        private final JsonObject json;
        private final List<String> ignored;
        private final Set<String> known = new HashSet<>();

        Keys(JsonObject json, List<String> ignored) {
            this.json = json;
            this.ignored = ignored;
        }

        // 0.5.1: the readers are AtmospheraLib's (0.11.0); colours also take "#RGB" and "0xRRGGBB" now.
        float num(String key, float fallback, float min, float max) {
            check(key, Float.isFinite(JsonPresets.f(json, key, Float.NaN)));
            return JsonPresets.f(json, key, fallback, min, max);
        }

        float[] color(String key, float[] fallback) {
            float[] read = JsonPresets.color(json, key, null);
            check(key, read != null);
            return read != null ? read : fallback;
        }

        /** {@code [r, g, b]}, each 0 to 4. */
        float[] vec3(String key, float[] fallback) {
            float[] read = new float[3];
            boolean usable = AtmosJson.floats(json, key, 0f, 4f, read);
            check(key, usable);
            return usable ? read : fallback;
        }

        CausticStyle causticStyle(String key, CausticStyle fallback) {
            CausticStyle read = json.get(key) instanceof JsonPrimitive p && p.isString() ? CausticStyle.byKey(p.getAsString()) : null;
            check(key, read != null);
            return read != null ? read : fallback;
        }

        private void check(String key, boolean usable) {
            known.add(key);
            if (!usable && json.has(key)) {
                ignored.add(key);
            }
        }

        /** Names the keys no reader asked for; those that start with an underscore are comments. */
        void finish() {
            for (String key : json.keySet()) {
                if (!known.contains(key) && !key.startsWith("_")) {
                    ignored.add(key);
                }
            }
        }
    }
}
