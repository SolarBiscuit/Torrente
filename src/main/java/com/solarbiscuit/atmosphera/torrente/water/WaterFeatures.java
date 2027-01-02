package com.solarbiscuit.atmosphera.torrente.water;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.Capability;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.mesh.BitField;
import com.solarbiscuit.atmosphera.lib.mesh.BlockMeshHook;
import com.solarbiscuit.atmosphera.lib.mesh.FluidMeshHook;
import com.solarbiscuit.atmosphera.lib.mesh.MeshHooks;
import com.solarbiscuit.atmosphera.lib.mesh.VertexBits;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.wind.Wind;
import com.solarbiscuit.atmosphera.lib.wind.WindVector;
import com.solarbiscuit.atmosphera.torrente.Torrente;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;
import com.solarbiscuit.atmosphera.torrente.style.CausticStyle;
import com.solarbiscuit.atmosphera.torrente.style.Styles;
import com.solarbiscuit.atmosphera.torrente.style.WaterStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * Torrente's terrain features and their data:
 * <ul>
 *   <li>material bit {@code torrente:surface} on every water fluid quad (water shading, waves);</li>
 *   <li>material bit {@code torrente:submerged} on blocks under or beside water (caustics);</li>
 *   <li>nine AtmosFrame slots ({@link FrameUniforms}) with the active style, wind and weather, written once per
 *   frame on the render thread.</li>
 * </ul>
 * The underwater fog feature has no terrain part; see {@link UnderwaterFog}.
 */
public final class WaterFeatures {
    /** Swell amplitude per unit of wave energy, and the hard cap (blocks). */
    private static final float SWELL_HEIGHT = 0.035f;
    private static final float SWELL_CAP = 0.1f;

    private static BitField surface;
    private static BitField submerged;
    private static AtmosFeature waves;
    private static WaterStyle frameStyle = WaterStyle.FALLBACK;
    private static final WindVector WIND = new WindVector();
    private static final com.solarbiscuit.atmosphera.lib.world.Weather.Sample WEATHER =
            new com.solarbiscuit.atmosphera.lib.world.Weather.Sample();

    private WaterFeatures() {
    }

    public static void register() {
        surface = VertexBits.material(Torrente.MOD_ID, "surface", 1);
        submerged = VertexBits.material(Torrente.MOD_ID, "submerged", 1);
        registerSlots();

        AtmosFeature shading = AtmosFeature.builder(Torrente.MOD_ID, "water_shading")
                .provides(Capability.WATER_SHADING)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER, AtmosFeature.Uses.MESH_BITS, AtmosFeature.Uses.SCENE_DEPTH,
                        AtmosFeature.Uses.FACE_NORMAL)
                .switchedBy(TorrenteConfig.shading)
                .enabledWhen(() -> TorrenteConfig.shading.enabled().get() && notVanilla())
                .register();
        // Compiled into the shading snippet (its macro gates the refraction branch); it adds the colour copy.
        AtmosFeature refraction = AtmosFeature.builder(Torrente.MOD_ID, "refraction")
                .provides(Capability.WATER_SHADING)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER, AtmosFeature.Uses.SCENE_DEPTH, AtmosFeature.Uses.SCENE_COLOR)
                .switchedBy(TorrenteConfig.shading)
                .enabledWhen(() -> TorrenteConfig.shading.enabled().get() && TorrenteConfig.refraction.get() && notVanilla())
                .register();
        waves = AtmosFeature.builder(Torrente.MOD_ID, "waves")
                .provides(Capability.WATER_WAVES)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER, AtmosFeature.Uses.MESH_BITS)
                .switchedBy(TorrenteConfig.waves)
                .enabledWhen(() -> TorrenteConfig.waves.enabled().get() && notVanilla())
                .register();
        AtmosFeature caustics = AtmosFeature.builder(Torrente.MOD_ID, "caustics")
                .provides(Capability.CAUSTICS)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER, AtmosFeature.Uses.MESH_BITS, AtmosFeature.Uses.FACE_NORMAL,
                        AtmosFeature.Uses.WORLD_PASS)
                .switchedBy(TorrenteConfig.caustics)
                .enabledWhen(() -> TorrenteConfig.caustics.enabled().get() && notVanilla())
                .register();
        causticsFeature = caustics;
        shadingFeature = shading;
        // 0.7.0 (T-16): the caustic pattern drawn once a frame into a tiling texture.
        CausticMap.register(caustics);
        // 0.7.0 (T-16): the water reads the scene copies only on its own surface: none are taken while no water is on screen.
        com.solarbiscuit.atmosphera.lib.gpu.SceneTextures.fluidOnly(shading);
        com.solarbiscuit.atmosphera.lib.gpu.SceneTextures.fluidOnly(refraction);
        // 0.2.1: exact water depth from the lib's column field (lib 0.5.0); kept running while caustics are active.
        com.solarbiscuit.atmosphera.lib.world.ColumnFieldShader.requireInTerrain(caustics);
        // 0.2.5: the drawn sky in the reflection (lib 0.8.0 SkyView; Atmosphera 0.4.0 "Mirror").
        com.solarbiscuit.atmosphera.lib.world.SkyView.requireInTerrain(shading);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.event.TickEvent.RenderTickEvent e) -> {
                    if (e.phase == net.minecraftforge.event.TickEvent.Phase.START) {
                        keepColumnField();
                        keepLodTerrain();
                        // 0.5.2: the reflection and ripple targets are freed while their feature is off.
                        Mirror.update();
                        Ripples.update();
                        CausticMap.update();
                        Puddles.update(); // 0.9.0
                    }
                });
        UnderwaterFog.feature = AtmosFeature.builder(Torrente.MOD_ID, "underwater_fog")
                .provides(Capability.UNDERWATER_FOG)
                .uses(AtmosFeature.Uses.OTHER, AtmosFeature.Uses.WORLD_PASS)
                .switchedBy(TorrenteConfig.underwaterFog)
                .enabledWhen(() -> TorrenteConfig.underwaterFog.enabled().get() && notVanilla())
                .register();
        // 0.3.0 "Mirror": planar reflections; 0.4.0 "Contact": ripples from movement and the waterline.
        Mirror.register(shading);
        Ripples.register();
        Waterline.register(UnderwaterFog.feature);
        // 0.9.0 "Puddles": water films on open ground in the rain (a light bit of its own, see Puddles).
        Puddles.register();

        FluidMeshHook waterSurface = surfaceHook();
        MeshHooks.registerFluid(shading, waterSurface);
        MeshHooks.registerFluid(waves, waterSurface);
        MeshHooks.registerBlock(caustics, submergedHook());

        // 0.6.0: each pass declares what it uses (every pass had all of it): the water surface in the translucent pass,
        // the caustics' skylight and cells in the opaque ones.
        int opaque = ShaderSnippets.PASS_SOLID | ShaderSnippets.PASS_CUTOUT;
        ShaderSnippets.register(shading, ShaderHook.VERT_DECL, ShaderSnippets.PASS_TRANSLUCENT, 10, WaterGlsl.VERT_DECL);
        ShaderSnippets.register(shading, ShaderHook.VERT_POST_LIGHT, ShaderSnippets.PASS_TRANSLUCENT, 10, WaterGlsl.VERT_POST_LIGHT);
        ShaderSnippets.register(shading, ShaderHook.FRAG_DECL, ShaderSnippets.PASS_TRANSLUCENT, 10, WaterGlsl.FRAG_DECL);
        ShaderSnippets.register(waves, ShaderHook.VERT_DECL, ShaderSnippets.PASS_TRANSLUCENT, 10, WaterGlsl.VERT_DECL_WAVES);
        ShaderSnippets.register(caustics, ShaderHook.VERT_DECL, opaque, 10, WaterGlsl.VERT_DECL_CAUSTICS);
        ShaderSnippets.register(caustics, ShaderHook.VERT_POST_LIGHT, opaque, 10, WaterGlsl.VERT_POST_LIGHT_CAUSTICS);
        ShaderSnippets.register(caustics, ShaderHook.FRAG_DECL, opaque, 10, WaterGlsl.FRAG_DECL_CAUSTICS);
        ShaderSnippets.register(shading, ShaderHook.FRAG_PRE_FOG, ShaderSnippets.PASS_TRANSLUCENT, 10,
                WaterGlsl.surface(surface.glslMacro(), refraction.macro(), Mirror.macro(), Ripples.macro()));
        ShaderSnippets.register(waves, ShaderHook.VERT_POSITION, ShaderSnippets.PASS_TRANSLUCENT, 10,
                WaterGlsl.waves(surface.glslMacro()));
        // 0.11.9: after Lumis's sun shading (9 since Lumis 0.20.14), whose shadow it reads
        ShaderSnippets.register(caustics, ShaderHook.FRAG_PRE_FOG, opaque, 10,
                WaterGlsl.caustics(submerged.glslMacro()));

        // Voxy LOD terrain (AtmospheraLib compat.voxy): the same surface shading and swell on distant water
        for (AtmosFeature feature : new AtmosFeature[]{shading, waves}) {
            ShaderSnippets.register(feature, ShaderHook.LOD_DECL, ShaderSnippets.PASS_ALL, 10, WaterGlsl.LOD_DECL);
        }
        ShaderSnippets.register(shading, ShaderHook.LOD_FRAGMENT, ShaderSnippets.PASS_TRANSLUCENT, 10,
                WaterGlsl.lodSurface(surface.glslMacro(), refraction.macro()));
        ShaderSnippets.register(waves, ShaderHook.LOD_VERTEX, ShaderSnippets.PASS_TRANSLUCENT, 10,
                WaterGlsl.lodWaves(surface.glslMacro()));
    }

    /** Water fluid quads (sources, flows, waterlogged blocks): one tag test per fluid block. Same bit on Voxy LODs. */
    private static FluidMeshHook surfaceHook() {
        int bit = surface.set(0, 1);
        return new FluidMeshHook() {
            @Override
            public int materialBits(FluidState fluid, BlockPos pos, BlockAndTintGetter level) {
                return isWater(fluid) ? bit : 0;
            }

            @Override
            public int lodMaterialBits(FluidState fluid) {
                return isWater(fluid) ? bit : 0;
            }
        };
    }

    /**
     * Blocks that can show caustics: the block holds water, or water is right above, or a horizontal neighbour is
     * water while the block above is not air (dry shore tops stay out, trench walls are in). At most six slice reads,
     * through the lib's {@link MeshHooks#blockAt} (Xenon's int-coordinate WorldSlice read, no BlockPos, no
     * ThreadLocal: this runs for every meshed block; the fast path moved into the lib in 0.1.10).
     */
    private static BlockMeshHook submergedHook() {
        int bit = submerged.set(0, 1);
        return new BlockMeshHook() {
            @Override
            public int materialBits(BlockState state, BlockPos pos, BlockAndTintGetter level) {
                if (isWater(state.getFluidState())) {
                    return bit;
                }
                int x = pos.getX();
                int y = pos.getY();
                int z = pos.getZ();
                BlockState above = MeshHooks.blockAt(level, x, y + 1, z);
                if (isWater(above.getFluidState())) {
                    return bit;
                }
                return !above.isAir() && (isWater(MeshHooks.blockAt(level, x + 1, y, z).getFluidState())
                        || isWater(MeshHooks.blockAt(level, x - 1, y, z).getFluidState())
                        || isWater(MeshHooks.blockAt(level, x, y, z + 1).getFluidState())
                        || isWater(MeshHooks.blockAt(level, x, y, z - 1).getFluidState())) ? bit : 0;
            }
        };
    }

    /** 0.5.10: vanilla water and empty by identity, other fluids by the water tag (0.6.0: the lib's, 0.15.0). */
    private static boolean isWater(FluidState fluid) {
        return com.solarbiscuit.atmosphera.lib.world.WaterColumn.isWater(fluid);
    }

    /** False for the VANILLA style (0.5.0): vanilla water outright, every Torrente water feature off. */
    public static boolean notVanilla() {
        return TorrenteConfig.style.get() != TorrenteConfig.Style.VANILLA;
    }

    private static void registerSlots() {
        // Written in this order every frame; the first one picks the frame's style.
        FrameUniforms.vec4("torrente_Color", "rgb: water colour, a: shallow opacity", out -> {
            frameStyle = Styles.active(AtmosClient.frame());
            WaterStyle s = frameStyle;
            out[0] = s.waterColor()[0];
            out[1] = s.waterColor()[1];
            out[2] = s.waterColor()[2];
            out[3] = s.opacity();
        });
        FrameUniforms.vec4("torrente_Absorb", "rgb: absorption per block, a: biome tint share", out -> {
            if (!com.solarbiscuit.atmosphera.lib.feature.AtmosModules.enabled(Torrente.MOD_ID)) {
                return; // 0.6.0 (T-11): zeros, so Lumis tints its light under water without Torrente's style
            }
            WaterStyle s = frameStyle;
            out[0] = s.absorption()[0];
            out[1] = s.absorption()[1];
            out[2] = s.absorption()[2];
            out[3] = s.biomeTint();
        });
        FrameUniforms.vec4("torrente_Surface", "x: reflection, y: specular, z: ripples, w: texture", out -> {
            WaterStyle s = frameStyle;
            out[0] = s.reflection();
            // 0.5.8 (T-3): the style's glint times the water.sun_glint option.
            out[1] = s.specular() * TorrenteConfig.sunGlint.get().floatValue();
            out[2] = s.waveNormals();
            out[3] = s.texture();
        });
        FrameUniforms.vec4("torrente_Waves", "x: swell height, y: foam, z: refraction, w: ripple octaves",
                WaterFeatures::writeWaves);
        FrameUniforms.vec4("torrente_Caustics", "x: strength, y: cells per block, z: fade depth, w: layers", out -> {
            WaterStyle s = frameStyle;
            // 0.10.0: the caustic style's own size and gain go in here, so the shader knows nothing of styles.
            CausticStyle pattern = Styles.causticStyle(s);
            boolean two = CausticMap.twoLayers();
            out[0] = s.caustics() * TorrenteConfig.causticStrength.get().floatValue() * TorrenteConfig.CAUSTIC_SCALE
                    * pattern.gain(two, s.causticSharpness());
            out[1] = s.causticScale() * pattern.size;
            out[2] = s.causticFade();
            out[3] = two ? 2f : 1f;
        });
        // 0.5.0 (Lagoon): a shallow-water colour and the caustics' tint and edge sharpness.
        FrameUniforms.vec4("torrente_Shallow", "rgb: shallow-water colour, a: how much shallow water takes it", out -> {
            WaterStyle s = frameStyle;
            out[0] = s.shallowColor()[0];
            out[1] = s.shallowColor()[1];
            out[2] = s.shallowColor()[2];
            out[3] = s.shallowMix();
        });
        FrameUniforms.vec4("torrente_CausticTint", "rgb: caustic tint (white: none), a: edge sharpness (1: as before 0.5.0)", out -> {
            WaterStyle s = frameStyle;
            out[0] = s.causticTint()[0];
            out[1] = s.causticTint()[1];
            out[2] = s.causticTint()[2];
            out[3] = s.causticSharpness();
        });
        FrameUniforms.vec4("torrente_Volume", "x: sunlight scattered in the water (0.8.0; 0 none), "
                + "y: softness of the cel bands' and steps' edges (0.10.1; 0 hard)", out -> {
            WaterStyle s = frameStyle;
            out[0] = s.scattering();
            out[1] = s.bandSoftness();
            out[2] = 0f;
            out[3] = 0f;
        });
        FrameUniforms.vec4("torrente_Cel", "x: cel bands (0/1), y: dither, z: highlight steps (0 smooth), w: color split",
                out -> {
            WaterStyle s = frameStyle;
            out[0] = s.celBands();
            out[1] = s.dither();
            out[2] = s.highlightSteps() >= 2f ? (float) Math.floor(s.highlightSteps()) : 0f;
            out[3] = TorrenteConfig.colorSplit.get() ? s.colorSplit() : 0f;
        });
        FrameUniforms.vec4("torrente_Storm", "x: swell slope (1 as before), y: swell peak (0 plain sines), "
                + "z: whitecaps (0 none), w: light through the crests (1 as before)", out -> {
            WaterStyle s = frameStyle;
            out[0] = s.swellSlope();
            out[1] = s.swellPeak();
            out[2] = TorrenteConfig.foam.get() ? s.whitecaps() : 0f;
            out[3] = s.crest();
        });
        FrameUniforms.vec4("torrente_Crest", "rgb: color of the light through the crests, a: how much it takes it "
                + "(0: the water color)", out -> {
            WaterStyle s = frameStyle;
            out[0] = s.crestColor()[0];
            out[1] = s.crestColor()[1];
            out[2] = s.crestColor()[2];
            out[3] = s.crestMix();
        });
        FrameUniforms.vec4("torrente_Deep", "rgb: deepest band color, a: ink rim and shore rings", out -> {
            WaterStyle s = frameStyle;
            out[0] = s.deepColor()[0];
            out[1] = s.deepColor()[1];
            out[2] = s.deepColor()[2];
            out[3] = s.celBands() > 0.5f ? s.ink() : 0f;
        });
        FrameUniforms.vec4("torrente_Mode", "x: depth mode (0 off, 1 Torrente, 2 Bathymetry)",
                out -> out[0] = Styles.depthMode());
        FrameUniforms.vec4("torrente_Swell", "xyz: amplitude weights of the three swell directions (downwind ones higher, sum of 0.5/0.3/0.2 kept), "
                + "w: swell length (1 as before)",
                WaterFeatures::writeSwell);
        FrameUniforms.vec4("torrente_Light", "x: crest glow, y: rain ring strength (0 when dry), z: caustic dispersion (HIGH), w: sky colour blend (0.5.0)",
                WaterFeatures::writeLight);
        FrameUniforms.vec4("torrente_Lod", "x: shade Voxy LOD water (lod_water option), y: debug channel, "
                        + "z: the sun's reflection (0.6.0), w: 1 while LOD water reads the planar reflection",
                out -> {
                    out[0] = TorrenteConfig.lodWater.get() ? 1f : 0f;
                    out[1] = TorrenteConfig.debugChannel.get().ordinal();
                    out[2] = TorrenteConfig.sunReflection.get().floatValue();
                    out[3] = Mirror.onLods() ? 1f : 0f;
                });
    }

    private static AtmosFeature causticsFeature;

    /** 0.10.0: the caustic pattern of this frame's style, for the frame slots. */
    static CausticStyle causticStyle() {
        return Styles.causticStyle(frameStyle);
    }

    private static final Object COLUMN_OWNER = new Object();
    /** The smallest window (256 blocks): caustics fade out within the vanilla render distance anyway. */
    private static final int COLUMN_SIZE = 256;

    /** Render tick: keeps the column field (water tops) running while caustics are drawn. */
    private static void keepColumnField() {
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null && causticsFeature != null && causticsFeature.isActive()) {
            com.solarbiscuit.atmosphera.lib.world.ColumnField.use(COLUMN_OWNER, level, COLUMN_SIZE);
        }
    }

    private static AtmosFeature shadingFeature;
    private static final String LOD_TERRAIN_USER = "torrente";
    private static boolean lodTerrainHeld;

    /**
     * 0.5.6: render tick. Holds the lib's LOD terrain field (lib 0.12.1, NeoVoxy API 4+) while distant water is shaded,
     * so LOD water without opaque depth gets its thickness from it. The lib updates the field and asks NeoVoxy for the
     * rebuild; this only acquires and releases.
     */
    private static void keepLodTerrain() {
        boolean want = shadingFeature != null && shadingFeature.isActive() && TorrenteConfig.lodWater.get()
                && Styles.depthMode() != Styles.DEPTH_OFF // 0.6.0: only the depth colour reads the field
                && Minecraft.getInstance().level != null
                && com.solarbiscuit.atmosphera.lib.world.LodTerrain.available();
        if (want != lodTerrainHeld) {
            lodTerrainHeld = want;
            if (want) {
                com.solarbiscuit.atmosphera.lib.world.LodTerrain.acquire(LOD_TERRAIN_USER);
            } else {
                com.solarbiscuit.atmosphera.lib.world.LodTerrain.release(LOD_TERRAIN_USER);
            }
        }
    }

    private static final float[][] SWELL_DIRS ={{0.8f, 0.6f}, {-0.36f, 0.933f}, {0.95f, -0.312f}};
    private static final float[] SWELL_AMP = {0.5f, 0.3f, 0.2f};
    private static final float[] AXES = new float[4];

    /**
     * Wind-aligned swell (0.2.0): each fixed direction's share of running downwind, from the lib's axis weights
     * (FrameUniforms.axisWeights, the same per-frame weights Gale uses), lifts its amplitude and lowers the others.
     * The weighted sum stays 1, so wind direction only moves height between directions. Phases are untouched.
     */
    private static void writeSwell(float[] out) {
        out[0] = out[1] = out[2] = 1f;
        out[3] = frameStyle.swellLength();
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || !TorrenteConfig.windAligned.get()) {
            return;
        }
        windThisFrame(level, Minecraft.getInstance().getFrameTime());
        FrameUniforms.axisWeights(WIND.dirX, WIND.dirZ, AXES);
        float align = Math.min(1f, WIND.strength * 1.5f);
        float sum = 0f;
        for (int i = 0; i < 3; i++) {
            float dx = SWELL_DIRS[i][0];
            float dz = SWELL_DIRS[i][1];
            float px = Math.max(dx, 0f), nx = Math.max(-dx, 0f), pz = Math.max(dz, 0f), nz = Math.max(-dz, 0f);
            float down = AXES[0] * px * px + AXES[1] * nx * nx + AXES[2] * pz * pz + AXES[3] * nz * nz;
            out[i] = (1f - align) + align * (0.3f + 2.1f * down);
            sum += SWELL_AMP[i] * out[i];
        }
        float k = 1f / Math.max(sum, 1e-3f);
        out[0] *= k;
        out[1] *= k;
        out[2] *= k;
    }

    private static void writeLight(float[] out) {
        out[0] = TorrenteConfig.crestGlow.get().floatValue();
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null && TorrenteConfig.rainRipples.get()) {
            float rain = level.getRainLevel(Minecraft.getInstance().getFrameTime());
            if (rain > 0.01f && rainsOnNearbyWater(level,
                    Minecraft.getInstance().gameRenderer.getMainCamera().getBlockPosition())) {
                // 0.4.1: rings come faster in heavy rain and sparser in drizzle (the library's Weather service; 0.8
                // is ordinary rain, so without a weather mod nothing changes).
                com.solarbiscuit.atmosphera.lib.world.Weather.current(level, Minecraft.getInstance().getFrameTime(), WEATHER);
                out[1] = ringStrength(rain, WEATHER);
            }
        }
        out[2] = TorrenteConfig.causticDispersion.get() && TorrenteConfig.quality.get() == TorrenteConfig.Quality.HIGH ? 1f : 0f;
        out[3] = frameStyle.skyBlend();
    }

    /** How strongly rain rings show: the rain level, more in heavy rain and less in drizzle (0.10.0: puddles use it too). */
    static float ringStrength(float rain, com.solarbiscuit.atmosphera.lib.world.Weather.Sample weather) {
        return rain * Math.max(0.4f, Math.min(1.4f, weather.modelled ? weather.intensity / Math.max(rain, 0.05f) / 0.8f : 1f));
    }

    /** Columns tested for rain: the camera's and four 16 blocks away (rings are drawn within 40 blocks). */
    private static final int[] RAIN_PROBES = {0, 0, 16, 0, -16, 0, 0, 16, 0, -16};
    private static final BlockPos.MutableBlockPos RAIN_POS = new BlockPos.MutableBlockPos();

    /**
     * Rain, not snow, on the water near the camera (0.2.4; it was tested at the camera itself, so a camera on a snowy
     * peak or in a snowy biome beside a rainy one turned the rings off everywhere). The column field gives each probe's
     * water surface: rain at any of them turns the rings on, snow at all of them keeps them off. Without field data
     * (field off, or no water under the probes) each probe is tested at the camera's height, or sea level if lower.
     * Render thread, no allocation.
     */
    private static boolean rainsOnNearbyWater(ClientLevel level, BlockPos camera) {
        // 0.5.5 (EM-9): up to five biome probes a frame while it rains; where it rains does not change, so the answer
        // is kept for 150 ms or until the camera moves 4 blocks.
        long now = System.nanoTime();
        if (rainDimension == level.dimension() && now - rainCheckedAt < RAIN_RECHECK_NS
                && Math.abs(camera.getX() - rainX) < 4 && Math.abs(camera.getY() - rainY) < 4
                && Math.abs(camera.getZ() - rainZ) < 4) {
            return rainNearby;
        }
        rainDimension = level.dimension();
        rainCheckedAt = now;
        rainX = camera.getX();
        rainY = camera.getY();
        rainZ = camera.getZ();
        rainNearby = probeRainOnNearbyWater(level, camera);
        return rainNearby;
    }

    private static final long RAIN_RECHECK_NS = 150_000_000L;
    /** The dimension, not the level: a static level reference would keep a left world alive. */
    private static Object rainDimension;
    private static long rainCheckedAt;
    private static int rainX;
    private static int rainY;
    private static int rainZ;
    private static boolean rainNearby;

    /** 0.5.5: one frame's {@link Wind#global} into {@code WIND}, shared by the swell and wave writers. */
    private static void windThisFrame(ClientLevel level, float partial) {
        long frame = com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame();
        if (frame != windFrame) {
            windFrame = frame;
            Wind.global(level, partial, WIND);
        }
    }

    private static long windFrame = -1;

    private static boolean probeRainOnNearbyWater(ClientLevel level, BlockPos camera) {
        boolean water = false;
        if (com.solarbiscuit.atmosphera.lib.world.ColumnField.ready()) {
            for (int i = 0; i < RAIN_PROBES.length; i += 2) {
                int x = camera.getX() + RAIN_PROBES[i];
                int z = camera.getZ() + RAIN_PROBES[i + 1];
                int raw = com.solarbiscuit.atmosphera.lib.world.ColumnField.waterRaw(x, z);
                if (raw != 0) {
                    water = true;
                    int y = (int) Math.floor(com.solarbiscuit.atmosphera.lib.world.ColumnField.top(raw) - 0.05f);
                    if (rainsAt(level, x, y, z)) {
                        return true;
                    }
                }
            }
        }
        if (water) {
            return false;
        }
        int y = Math.min(camera.getY(), level.getSeaLevel() - 1);
        for (int i = 0; i < RAIN_PROBES.length; i += 2) {
            if (rainsAt(level, camera.getX() + RAIN_PROBES[i], y, camera.getZ() + RAIN_PROBES[i + 1])) {
                return true;
            }
        }
        return false;
    }

    private static boolean rainsAt(ClientLevel level, int x, int y, int z) {
        return com.solarbiscuit.atmosphera.lib.world.Weather.rainsAt(level, RAIN_POS.set(x, y, z));
    }

    private static void writeWaves(float[] out) {
        WaterStyle s = frameStyle;
        out[0] = 0f;
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null && waves.isActive()) {
            float partial = Minecraft.getInstance().getFrameTime();
            windThisFrame(level, partial);
            float energy = 0.6f + 0.8f * WIND.strength + 0.5f * level.getRainLevel(partial)
                    + 0.4f * level.getThunderLevel(partial);
            out[0] = Math.min(SWELL_CAP, SWELL_HEIGHT * energy * TorrenteConfig.waveHeight.get().floatValue());
        }
        out[1] = TorrenteConfig.foam.get() ? s.foam() : 0f;
        out[2] = s.refraction();
        out[3] = TorrenteConfig.quality.get() == TorrenteConfig.Quality.HIGH ? 6f : 3f;
    }
}
