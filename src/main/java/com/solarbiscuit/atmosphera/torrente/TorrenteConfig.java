package com.solarbiscuit.atmosphera.torrente;

import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import com.solarbiscuit.atmosphera.lib.options.ChangeTier;

/** {@code config/Atmosphera/torrente-client.toml} and the Torrente group in Video Settings > Atmosphera. */
public final class TorrenteConfig {
    /**
     * 0.5.0: Unbound became ATMOSPHERA, Aurora CELESTIAL, Reimagined VANILLA_PLUS; the old Vanilla Plus became VANILLA
     * (vanilla water outright: Torrente's water shading, waves, caustics and underwater fog stay off) and Glimmer was
     * replaced by LAGOON. Saved values are converted once ({@link TorrenteClient}). 0.8.0: VANILLA_PLUS retired (saved values
     * become VANILLA; its file is in LegacyCode/Torrente/0.7.0-vanilla-plus/).
     */
    public enum Style { ATMOSPHERA, LAGOON, CELESTIAL, NAUTICUS, VANILLA, CUSTOM }

    public enum Quality { LOW, HIGH }

    /** 0.10.0: the caustic pattern; AUTO takes the water style's own ({@code caustic_style} in its file). */
    public enum CausticPattern { AUTO, ATMOSPHERA, NATURALE, TROPICAL }

    /** 0.6.0: the planar reflection's size; FULL is what HIGH quality always drew. */
    public enum MirrorResolution { HALF, FULL }

    /** AUTO: Bathymetry's depth tint when it is installed, otherwise Torrente's own. */
    public enum DepthMode { AUTO, TORRENTE, BATHYMETRY, OFF }

    public enum DebugChannel { OFF, TINT, LIGHT, LUMA, THICKNESS, KEEP }

    public static AtmosConfig.FeatureSwitch shading;
    public static AtmosOption<Style> style;
    /** 0.5.0: marks a file whose style value uses the 0.5.0 names (written by Forge; see TorrenteClient.convertStyleNames). */
    public static AtmosOption<Integer> styleNames;
    public static AtmosOption<Quality> quality;
    public static AtmosOption<DepthMode> depthMode;
    public static AtmosOption<Boolean> refraction;
    public static AtmosOption<Boolean> foam;
    public static AtmosOption<Boolean> lodWater;
    public static AtmosOption<DebugChannel> debugChannel;
    public static AtmosConfig.FeatureSwitch waves;
    public static AtmosOption<Double> waveHeight;
    public static AtmosOption<Boolean> windAligned;
    public static AtmosOption<Double> crestGlow;
    /** 0.5.8 (T-3): the sun and moon glint on the water, for every style. 0.5.9 (T-5): off by default. */
    public static AtmosOption<Double> sunGlint;
    public static AtmosOption<Boolean> colorSplit;
    /** 0.6.0 (T-9): the sun's disc in the reflection. */
    public static AtmosOption<Double> sunReflection;
    public static AtmosOption<Boolean> rainRipples;
    public static AtmosOption<Boolean> mirror;
    public static AtmosOption<MirrorResolution> mirrorResolution;
    public static AtmosOption<Boolean> ripples;
    public static AtmosOption<Boolean> rippleBreachParticles;
    public static AtmosOption<Boolean> waterline;
    public static AtmosOption<Boolean> causticDispersion;
    public static AtmosConfig.FeatureSwitch caustics;
    /** 0.10.0 "Caustic styles". */
    public static AtmosOption<CausticPattern> causticPattern;
    public static AtmosOption<Double> causticStrength;
    /** causticStrength slider value to shader strength: 50% on the slider = 0.2, the old 20%. */
    public static final float CAUSTIC_SCALE = 0.4f;
    public static AtmosConfig.FeatureSwitch underwaterFog;
    public static AtmosOption<Double> visibility;
    /** 0.9.0 "Puddles". */
    public static AtmosConfig.FeatureSwitch puddles;
    public static AtmosOption<Double> puddleAmount;

    // Custom style (used while style = CUSTOM); same meaning as the keys in assets/torrente/styles/*.json.
    public static AtmosOption<Integer> colorR;
    public static AtmosOption<Integer> colorG;
    public static AtmosOption<Integer> colorB;
    public static AtmosOption<Double> biomeTint;
    public static AtmosOption<Double> opacity;
    public static AtmosOption<Double> absorbR;
    public static AtmosOption<Double> absorbG;
    public static AtmosOption<Double> absorbB;
    public static AtmosOption<Double> reflection;
    public static AtmosOption<Double> specular;
    public static AtmosOption<Double> waveNormals;
    public static AtmosOption<Double> texture;
    public static AtmosOption<Double> refractionStrength;
    public static AtmosOption<Double> foamStrength;
    public static AtmosOption<Double> causticsStyle;
    public static AtmosOption<Double> causticScale;
    public static AtmosOption<Integer> causticFade;
    public static AtmosOption<Integer> fogR;
    public static AtmosOption<Integer> fogG;
    public static AtmosOption<Integer> fogB;
    public static AtmosOption<Double> fogMix;
    public static AtmosOption<Double> fogDistance;

    private TorrenteConfig() {
    }

    static void register() {
        AtmosConfig config = AtmosConfig.create(Torrente.MOD_ID, "Torrente");
        config.section("water", "Water", "Water surface: color, depth, reflection and glints.");
        config.cost("0.02 to 0.08 ms of GPU time for \"Reflections of the scene\" while water is in view; the rest is part of the "
                + "water's own shader.");
        shading = config.featureSwitch("shading", true, "Water shading",
                "Styled water color that deepens with depth, sky reflection, sun glints, ripples and shore foam.");
        style = config.choice("style", Style.ATMOSPHERA, ChangeTier.LIVE, "Water style",
                "The look of all water.",
                "clear blue.",
                "very clear water, bright blues and turquoise shallows, lively caustics, and a color that follows the sky (sunsets, "
                        + "overcast, night).",
                "stylized night-sky water in hard bands, turquoise to indigo, with stepped highlights.",
                "dark, stormy open sea: steep swell, foam streaks along the wind, green light through the crests.",
                "vanilla water; Torrente's water shading, waves, caustics and underwater fog stay off.",
                "the values in the group \"Custom style\", section [custom] of this file.");
        config.fileOnly(true);
        styleNames = config.slider("style_names", 2, 1, 2, 1, ChangeTier.LIVE, "Style names version",
                "Marks which names the water styles in this file use, so that they are converted only once. Leave it as it is.");
        config.fileOnly(false);
        config.cost("LOW also switches off \"Reflections of the scene\" (0.02 to 0.08 ms of GPU time).");
        quality = config.choice("quality", Quality.HIGH, ChangeTier.LIVE, "Water quality",
                "How much detail the water has.",
                "fewer layers of ripples, one layer of caustics, no reflections of the scene.", "full detail.");
        depthMode = config.choice("depth_mode", DepthMode.AUTO, ChangeTier.LIVE, "Depth color",
                "Who darkens deep water.",
                "the mod Bathymetry when it is installed, otherwise Torrente.", "always Torrente.",
                "keep Bathymetry's tint; Torrente only sets how opaque the water is.", "no depth effect.");
        config.group("surface", "Surface");
        refraction = config.toggle("refraction", true, ChangeTier.LIVE, "Refraction",
                "Bends what lies under the water with the ripples (one extra screen copy).");
        foam = config.toggle("foam", true, ChangeTier.LIVE, "Shore foam",
                "A soft white edge where water meets blocks.");
        config.group("water", "Water");
        lodWater = config.toggle("lod_water", true, ChangeTier.LIVE, "Water on LODs",
                "Distant LOD water (NeoVoxy or Distant Horizons) gets the same shading as the water nearby (color, depth, reflection, "
                        + "glints, waves), so there is no visible ring where the vanilla render distance ends. "
                        + "Needs AtmospheraLib's LOD shading; no shader pack.");
        config.group("surface", "Surface");
        sunReflection = config.percent("sun_reflection", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Sun reflection",
                "The sun mirrored in the water, at its true place and size and broken up by the waves (0% = off). Trees, "
                        + "hills and shadows hide it.");
        // 0.5.9 (T-5): off by default (was 100% in 0.5.8).
        sunGlint = config.percent("sun_glint", 0.0, 0.0, 1.5, ChangeTier.LIVE, "Sun glint",
                "Extra sparkle of the sun (and moon) on the waves, on top of the sun's reflection, for every water style "
                        + "(0% = off).");
        colorSplit = config.toggle("color_split", false, ChangeTier.LIVE, "Color splitting",
                "Celestial only: what lies under the water splits into red, green and blue at the edges of the waves, as "
                        + "through a prism. Styles that do not ask for it are not changed.");
        crestGlow = config.percent("crest_glow", 0.5, 0.0, 1.0, ChangeTier.LIVE, "Crest glow",
                "Looking towards a low sun, light shines through the tops of the waves in the water's color (0% = off). "
                        + "Needs water waves on.");
        rainRipples = config.toggle("rain_ripples", true, ChangeTier.LIVE, "Rain ripples",
                "Rings spread on water open to the sky while it rains.");
        config.cost("0.02 to 0.08 ms of GPU time while water is in view.");
        mirror = config.toggle("mirror", true, ChangeTier.LIVE, "Reflections of the scene",
                "Water mirrors the land, trees and buildings around it, distant LOD terrain too (planar reflections; needs "
                        + "OpenGL 4.3 and HIGH quality). Only what is on the screen can be mirrored; elsewhere water "
                        + "reflects the sky.");
        config.cost("HALF does a quarter of the work of FULL.");
        mirrorResolution = config.choice("mirror_resolution", MirrorResolution.FULL, ChangeTier.LIVE, "Reflection resolution",
                "How sharp the reflections of the scene are.",
                "half the screen's width and height.", "as sharp as the screen.");
        ripples = config.toggle("ripples", true, ChangeTier.LIVE, "Ripples from movement",
                "Players, mobs, boats and items moving through the water send rings across it (within 16 blocks).");
        rippleBreachParticles = config.toggle("ripple_breach_spray", true, ChangeTier.LIVE, "Spray from breaching",
                "Fish, dolphins and players leaping out of the water throw a little spray where they break the surface. "
                        + "Needs ripples from movement on.");
        config.groupAtEnd("debug", "Debug");
        debugChannel = config.choice("debug_channel", DebugChannel.OFF, ChangeTier.LIVE, "Debug: show input",
                "Diagnostics: paints one input of the water shading instead of the water, on near and LOD water "
                        + "alike, so the two can be compared at the LOD transition (NeoVoxy /voxy debug handoff compare).",
                "normal water.", "the tint of the biome or of Bathymetry.", "the light's color.", "the brightness of the texture.",
                "how thick the water is along the line of sight (white = 32 blocks).", "the share of what lies behind.");

        config.section("waves", "Waves", "Waves: the water surface rises and falls with the wind.");
        config.cost("about 0.01 ms of GPU time together with the ripples.");
        waves = config.featureSwitch("enabled", true, "Water waves",
                "Water surfaces move up and down, more in wind and rain.");
        waveHeight = config.percent("height", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Wave height",
                "How high the waves are. Always capped at 0.1 blocks.");
        windAligned = config.toggle("wind_aligned", true, ChangeTier.LIVE, "Waves follow the wind",
                "The swell running downwind grows and the others calm down, so the main waves line up with the wind.");

        config.section("caustics", "Caustics", "Caustics: moving light patterns on blocks under water.");
        config.cost("under 0.01 ms of GPU time for the pattern; reading it is part of the terrain shader.");
        caustics = config.featureSwitch("enabled", true, "Caustics",
                "Light patterns on the floor and walls of shallow sunlit water.");
        causticPattern = config.choice("style", CausticPattern.AUTO, ChangeTier.LIVE, "Caustic style",
                "The pattern of the light. All are equally bright overall.",
                "the one that goes with the water style (Lagoon: Tropical, Nauticus: Naturale, the others: Atmosphera).",
                "a fine net of thin lines.", "slow, uneven threads of light, as in a real pool.",
                "a large, bright net with soft edges.");
        // New key (was strength, 0-200%): 50% here is the old 20%, the look players settled on (2026-11-02).
        causticStrength = config.percent("intensity", 0.5, 0.0, 1.0, ChangeTier.LIVE, "Caustic strength",
                "How bright the caustic pattern is. 100% is twice as bright as the default.");
        config.cost("two to three times the work of the caustics on lit floors.");
        causticDispersion = config.toggle("dispersion", false, ChangeTier.LIVE, "Caustic dispersion",
                "HIGH quality only: rainbow edges on caustics, stronger in deeper water.");

        config.section("underwater", "Underwater", "Underwater view.");
        config.cost("none worth naming.");
        underwaterFog = config.featureSwitch("fog", true, "Underwater fog",
                "Style color and visibility of the fog while your head is under water.");
        visibility = config.percent("visibility", 1.0, 0.25, 3.0, ChangeTier.LIVE, "Underwater visibility",
                "How far you can see under water, on top of the style's own value.");
        waterline = config.toggle("waterline", true, ChangeTier.LIVE, "Waterline",
                "With your eyes right at the surface, the view splits at the water line: tinted below, clear above.");

        config.section("puddles", "Puddles", "Puddles: water on open ground in the rain.");
        config.cost("at most about 0.02 ms of GPU time on a GeForce RTX 2080 Ti, near the limit of what could be measured.");
        puddles = config.featureSwitch("enabled", true, "Puddles",
                "Rain leaves puddles on open ground (stone, grass, paths, planks; not on sand, snow or ice). They grow "
                        + "with the rain, heavier rain fills them faster, and they dry over a few minutes after it. They "
                        + "take the water style's color and mirror the sky and the sun.");
        puddleAmount = config.percent("amount", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Puddle amount",
                "How much of the open ground puddles cover in full rain; 200% floods most of it.");

        // 0.2.6: on the main page (was a page of its own). 0.5.0: a dropdown group with a heading per part; the TOML
        // section and keys are unchanged. 0.10.0: the caustics and fog sliders reach what the shipped styles use (Lagoon:
        // 320% and 350%).
        config.section("custom", "Custom style", "Custom style: the water style used while water.style = CUSTOM.");
        config.subheading("color", "Color");
        colorR = config.slider("color_r", 40, 0, 255, 1, ChangeTier.LIVE, "Water red", "Deep water color, red.");
        colorG = config.slider("color_g", 110, 0, 255, 1, ChangeTier.LIVE, "Water green", "Deep water color, green.");
        colorB = config.slider("color_b", 190, 0, 255, 1, ChangeTier.LIVE, "Water blue", "Deep water color, blue.");
        biomeTint = config.percent("biome_tint", 0.6, 0.0, 1.0, ChangeTier.LIVE, "Biome color",
                "How much the biome's water color (swamps, warm oceans) steers the water color.");
        opacity = config.percent("opacity", 0.35, 0.0, 1.0, ChangeTier.LIVE, "Opacity",
                "Opacity of very shallow water.");
        config.subheading("absorption", "Absorption");
        absorbR = config.percent("absorption_r", 0.25, 0.0, 1.0, ChangeTier.LIVE, "Absorb red",
                "Absorption of red light per block of water (Beer-Lambert coefficient).");
        absorbG = config.percent("absorption_g", 0.09, 0.0, 1.0, ChangeTier.LIVE, "Absorb green",
                "Absorption of green light per block of water (Beer-Lambert coefficient).");
        absorbB = config.percent("absorption_b", 0.06, 0.0, 1.0, ChangeTier.LIVE, "Absorb blue",
                "Absorption of blue light per block of water (Beer-Lambert coefficient).");
        config.subheading("surface", "Surface");
        reflection = config.percent("reflection", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Reflection",
                "Sky reflection strength.");
        specular = config.percent("specular", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Sun glints",
                "Sun and moon glint strength.");
        waveNormals = config.percent("wave_normals", 0.6, 0.0, 2.0, ChangeTier.LIVE, "Ripples",
                "Ripple strength in reflections and refraction.");
        texture = config.percent("texture", 0.2, 0.0, 1.0, ChangeTier.LIVE, "Texture",
                "How much of the water texture's pattern stays visible.");
        refractionStrength = config.percent("refraction", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Refraction strength",
                "How strongly ripples bend what lies under the water.");
        foamStrength = config.percent("foam", 0.5, 0.0, 1.0, ChangeTier.LIVE, "Foam strength", "Shore foam strength.");
        config.subheading("caustics", "Caustics");
        causticsStyle = config.percent("caustics", 1.0, 0.0, 4.0, ChangeTier.LIVE, "Style caustics",
                "Caustic strength of the style.");
        causticScale = config.percent("caustic_scale", 1.0, 0.25, 2.0, ChangeTier.LIVE, "Caustic size",
                "Caustic cells per block (higher = smaller cells).");
        causticFade = config.slider("caustic_fade", 10, 2, 15, 1, ChangeTier.LIVE, "Caustic depth",
                "Depth in blocks at which caustics have faded out.");
        config.subheading("fog", "Underwater fog");
        fogR = config.slider("fog_r", 20, 0, 255, 1, ChangeTier.LIVE, "Fog red", "Underwater fog color, red.");
        fogG = config.slider("fog_g", 70, 0, 255, 1, ChangeTier.LIVE, "Fog green", "Underwater fog color, green.");
        fogB = config.slider("fog_b", 130, 0, 255, 1, ChangeTier.LIVE, "Fog blue", "Underwater fog color, blue.");
        fogMix = config.percent("fog_mix", 0.7, 0.0, 1.0, ChangeTier.LIVE, "Fog color mix",
                "How much the fog color above replaces the biome's water fog color.");
        fogDistance = config.percent("fog_distance", 1.2, 0.25, 4.0, ChangeTier.LIVE, "Fog distance",
                "Underwater visibility of the style, relative to vanilla.");
        config.register();
    }
}
