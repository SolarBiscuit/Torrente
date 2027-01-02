package com.solarbiscuit.atmosphera.torrente.water;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.Capability;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.mesh.BitField;
import com.solarbiscuit.atmosphera.lib.mesh.BlockMeshHook;
import com.solarbiscuit.atmosphera.lib.mesh.MeshHooks;
import com.solarbiscuit.atmosphera.lib.mesh.VertexBits;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.wind.RealClock;
import com.solarbiscuit.atmosphera.lib.world.ColumnField;
import com.solarbiscuit.atmosphera.lib.world.ColumnFieldShader;
import com.solarbiscuit.atmosphera.lib.world.SkyView;
import com.solarbiscuit.atmosphera.lib.world.Weather;
import com.solarbiscuit.atmosphera.torrente.Torrente;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * 0.9.0 "Puddles": thin water films on the top faces of open ground while it rains and for a while after.
 * <ul>
 *   <li><b>Where:</b> top faces of the block states in {@link PuddleTable}, marked with the light bit
 *   {@code torrente:puddle} while chunks mesh; per pixel, only where rain reaches (the column field's rain top), within
 *   about 100 blocks and before the LOD band (light bits are 0 on LODs anyway).</li>
 *   <li><b>How much:</b> {@link #coverage}, 0-1, follows the rain at the camera: it grows towards the rain's intensity
 *   (the lib's {@link Weather}, Stratos's model when it is installed; heavier rain fills faster) and dries over about
 *   five minutes once the rain stops, or where the camera's biome snows or stays dry. A world joined in rain starts
 *   with its puddles. The shader shapes them with world-space noise, so the same places fill first every time.</li>
 *   <li><b>Look:</b> a thin film over the darkened ground: a trace of the water style's color, the sky mirrored by
 *   the style's reflection strength, the sun's mirror image, rain rings (0.9.2: a film of its own; 0.9.0 used the
 *   water's whole surface shading, which slowed all opaque terrain). Lumis's wet sheen leaves puddles to this.</li>
 * </ul>
 * A light bit rather than a third material bit: with every family mod installed the five material bits are taken, so a
 * material field would spill into light bits, and then every Torrente mesh feature would need Xenon's compact vertex
 * format. As a light field only this feature needs it.
 */
public final class Puddles {
    /** Seconds to fill from dry to the rain's intensity; heavy rain fills faster than drizzle. */
    private static final float FILL_SECONDS = 90f;
    /** Seconds to dry from full. */
    private static final float DRY_SECONDS = 300f;
    private static final int COLUMN_SIZE = 256;

    private static BitField bit;
    private static AtmosFeature feature;

    /** Whether chunks are meshed with the puddle bits now (0.11.8). */
    static boolean running() {
        return feature != null && feature.isActive();
    }
    private static float coverage;
    private static float rainNow;
    private static boolean started;
    private static final RealClock CLOCK = new RealClock(0.25f);
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    private static final Weather.Sample WEATHER = new Weather.Sample();
    private static final Object COLUMN_OWNER = new Object();

    private Puddles() {
    }

    /** Mod construction, from {@link WaterFeatures#register}. */
    static void register() {
        bit = VertexBits.light(Torrente.MOD_ID, "puddle", 1);
        feature = AtmosFeature.builder(Torrente.MOD_ID, "puddles")
                .provides(Capability.WATER_SHADING)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER, AtmosFeature.Uses.MESH_BITS, AtmosFeature.Uses.LIGHT_BITS,
                        AtmosFeature.Uses.FACE_NORMAL)
                .switchedBy(TorrenteConfig.puddles)
                .enabledWhen(() -> TorrenteConfig.puddles.enabled().get() && WaterFeatures.notVanilla())
                .register();
        int value = bit.set(0, 1);
        MeshHooks.registerBlock(feature, new BlockMeshHook() {
            @Override
            public int lightBits(BlockState state, BlockPos pos, BlockAndTintGetter level) {
                return PuddleTable.holds(state) ? value : 0;
            }
        });
        ColumnFieldShader.requireInTerrain(feature);
        SkyView.requireInTerrain(feature);
        int opaque = ShaderSnippets.PASS_SOLID | ShaderSnippets.PASS_CUTOUT;
        // 0.9.2: fragment stage only (no varying: the film takes its light from the pixel's own brightness).
        ShaderSnippets.register(feature, ShaderHook.FRAG_DECL, opaque, 11, WaterGlsl.FRAG_DECL_PUDDLES);
        // After Lumis's sun shading (9), whose shadow it reads (0.11.9), and the caustics (10); before Lumis's wet sheen (30), which
        // reads torrente_puddleCover.
        ShaderSnippets.register(feature, ShaderHook.FRAG_PRE_FOG, opaque, 20, WaterGlsl.puddles(bit.glslMacro()));
        FrameUniforms.vec4("torrente_Puddle", "x: puddle cover 0..2 (0 dry or off; 0.9.0), y: rain rings on puddles",
                Puddles::writeSlot);
        AtmosClient.onLeaveLevel(Puddles::leaveLevel);
    }

    private static void writeSlot(float[] out) {
        if (feature == null || !feature.isActive()) {
            return; // zeros: no puddles
        }
        out[0] = coverage * TorrenteConfig.puddleAmount.get().floatValue();
        out[1] = TorrenteConfig.rainRipples.get() ? rainNow : 0f;
    }

    /** Render tick: the cover follows the rain at the camera; keeps the column field while there is any. */
    static void update() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        // 0.10.0 (TOR-020): at 0% nothing is drawn, so nothing is worked out.
        if (feature == null || !feature.isActive() || level == null || TorrenteConfig.puddleAmount.get() <= 0.0) {
            coverage = 0f;
            rainNow = 0f;
            started = false;
            CLOCK.reset();
            return;
        }
        float dt = CLOCK.step();
        if (mc.isPaused()) {
            dt = 0f; // 0.10.0 (TOR-011): real time runs on in the pause menu; puddles dried there while the rain stood still
        }
        float partial = mc.getFrameTime();
        Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        POS.set(Mth.floor(camera.x), Mth.floor(camera.y), Mth.floor(camera.z));
        float rain = level.getRainLevel(partial);
        // Rain, not snow or a dry biome, where the camera is (the biome's precipitation at that height).
        boolean rains = rain > 0.01f && Weather.rainsAt(level, POS);
        float target = 0f;
        if (rains) {
            Weather.current(level, partial, WEATHER);
            target = Weather.intensityAt(level, camera.x, camera.z, partial, WEATHER.intensity);
        }
        rainNow = rains ? WaterFeatures.ringStrength(rain, WEATHER) : 0f; // 0.10.0: as the rings on the water
        if (!started) {
            // A world joined (or Torrente switched on) in rain starts with its puddles.
            coverage = target;
            started = true;
        } else if (target > coverage) {
            coverage = Math.min(target, coverage + dt * Math.max(target, 0.1f) / FILL_SECONDS);
        } else {
            coverage = Math.max(target, coverage - dt / DRY_SECONDS);
        }
        if (coverage > 0.001f) {
            ColumnField.use(COLUMN_OWNER, level, COLUMN_SIZE);
        }
    }

    /** Leaving a world (main thread): the next one starts from its own weather. */
    private static void leaveLevel() {
        coverage = 0f;
        rainNow = 0f;
        started = false;
        CLOCK.reset();
    }
}
