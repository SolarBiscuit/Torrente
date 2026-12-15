package com.solarbiscuit.atmosphera.torrente.water;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.Capability;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.lib.gpu.SceneTextures;
import com.solarbiscuit.atmosphera.lib.gpu.TerrainSamplers;
import com.solarbiscuit.atmosphera.lib.shader.ShaderHook;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.world.ColumnField;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.gpu.Textures;
import com.solarbiscuit.atmosphera.torrente.Torrente;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

/**
 * Planar reflections, 0.3.0 "Mirror" (screen-space planar reflections, SSPR). Most water near the camera lies at one
 * height, so the opaque scene is reflected across that one horizontal plane in two full-screen fragment passes at the
 * lib's {@code BEFORE_TRANSLUCENT} stage, after the scene copies and before the water is drawn:
 * <ol>
 *   <li><b>Scatter:</b> every pixel above the plane mirrors its point across it, projects it, and writes its own screen
 *   position into the texel it lands on with {@code imageAtomicMin} (an R32UI image). The smallest key, the source
 *   lowest on the screen, wins: of several points that land on one texel, the one nearest the water line hides the
 *   others in a true mirror.</li>
 *   <li><b>Resolve:</b> each texel fetches the scene colour at its source (holes of one texel take a neighbour's), and
 *   fades out sources near the screen's edges, so things leaving the screen fade instead of popping.</li>
 * </ol>
 * The water shader reads the result at its own screen position, bent by the ripples, and uses it in place of the sky
 * reflection where it has data; elsewhere (holes, other water heights, LODs) the sky view stays. Fragment passes only
 * (the suite's design rule against compute stands), but image load/store needs GL 4.3 here ({@code requiresGl}).
 * Off on LOW quality; full size or half the screen's width and height (0.6.0, {@code water.mirror_resolution}).
 * 0.6.0 (T-10): distant LOD terrain is reflected on both LOD hosts, LOD water reads the reflection too (the last
 * frame's, reprojected), and surfaces the camera sees from above no longer show in the water as they are.
 */
public final class Mirror {
    private static AtmosFeature feature;
    /**
     * 0.5.4: GLSL 4.30, matching {@code requiresGl(4, 3)}. The programs were 4.60 before, so on a GL 4.3-4.5 driver
     * they failed to compile and the reflections were silently off. Image load/store with a binding is GLSL 4.20+.
     */
    static final String FULLSCREEN_VERTEX_430 = GlslPrograms.FULLSCREEN_VERTEX.replace("#version 330 core", "#version 430 core");
    /** 0.5.1: the shared post-program holders (lib 0.11.0). {@link #failed}: the targets. */
    private static final PostProgram SCATTER_PROGRAM = new PostProgram(Torrente.LOGGER, "Torrente mirror scatter",
            "Torrente reflections", () -> FULLSCREEN_VERTEX_430, () -> Mirror.SCATTER,
            "u_Depth", "u_InvViewProj", "u_ViewProj", "u_Plane", "u_LodDepth", "u_Lod");
    private static final PostProgram RESOLVE_PROGRAM = new PostProgram(Torrente.LOGGER, "Torrente mirror resolve",
            "Torrente reflections", () -> FULLSCREEN_VERTEX_430, () -> Mirror.RESOLVE, "u_Scene", "u_Size");
    private static boolean failed;
    private static int keys;
    private static int keyFbo;
    private static int colour;
    private static int colourFbo;
    private static int width;
    private static int height;
    /** True when this frame's water may read the result (the pass ran last frame or this one). */
    private static long drawnFrame = -1;
    /** 0.6.0 (T-10): the camera and view the reflection was last drawn with, for LOD water, which is drawn before it. */
    private static final org.joml.Matrix4f DRAWN_VIEW = new org.joml.Matrix4f();
    private static Vec3 drawnCamera = Vec3.ZERO;
    private static float drawnPlane;
    /** Texture unit of the reflection in LOD programs; -1 when none was free (LOD water then keeps the sky view). */
    private static int lodUnit = -1;
    /**
     * Sources seen only from above (a mirror sees them from below): 0 as before 0.6.0, 1 left out, 2 used only where
     * nothing else lands, darkened like an underside. Dev property {@code torrente_mirror_tops}.
     */
    private static final int SEEN_FROM_ABOVE = Integer.parseInt(com.solarbiscuit.atmosphera.lib.client.DevFlags.text("torrente_mirror_tops", "2"));
    /** Key fields hold 13 bits a side. */
    private static final int MAX_SIDE = 8191;
    /** 0.5.5: true while {@link FrameUniforms#rewrite} re-runs {@link #writeSlot} after this frame's draw. */
    private static boolean rewriting;
    private static final org.joml.Vector4f CORNER = new org.joml.Vector4f();

    // The plane: world y of the water surface, chosen from the column field and held steady.
    private static float plane = Float.NaN;
    private static float candidate = Float.NaN;
    private static int candidateFrames;
    private static int planeCountdown;
    private static final Object COLUMN_OWNER = new Object();
    private static final float[] TOPS = new float[289];
    private static final int[] COUNTS = new int[289];

    private Mirror() {
    }

    static void register(AtmosFeature shading) {
        feature = AtmosFeature.builder(Torrente.MOD_ID, "mirror")
                .provides(Capability.WATER_SHADING)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER, AtmosFeature.Uses.SCENE_DEPTH, AtmosFeature.Uses.SCENE_COLOR,
                        AtmosFeature.Uses.WORLD_PASS)
                .requiresGl(4, 3)
                .enabledWhen(() -> TorrenteConfig.shading.enabled().get() && WaterFeatures.notVanilla() && TorrenteConfig.mirror.get()
                        && TorrenteConfig.quality.get() != TorrenteConfig.Quality.LOW)
                .register();
        PostPasses.register(feature, PostPasses.Stage.BEFORE_TRANSLUCENT, 10, "torrente_mirror", Mirror::render);
        // 0.7.0 (T-16): near water reads the reflection only on its surface. LOD water reads the last one too, so while it
        // may (LOD water on, and the reflection would be drawn: a plane below the camera, not under water) the copies
        // the reflection is made from stay.
        com.solarbiscuit.atmosphera.lib.gpu.SceneTextures.fluidOnly(feature);
        com.solarbiscuit.atmosphera.lib.gpu.SceneTextures.demand(Mirror::servesLods);
        TerrainSamplers.request(feature, "torrente_MirrorTex", GL11C.GL_TEXTURE_2D, TerrainSamplers.Stage.FRAGMENT, 40,
                () -> colour);
        ShaderSnippets.register(feature, ShaderHook.FRAG_DECL, ShaderSnippets.PASS_TRANSLUCENT, 11,
                "uniform sampler2D torrente_MirrorTex;\n");
        // 0.6.0 (T-10): the same texture for LOD water. LODs are drawn before this frame's reflection, so they read the
        // last one; the matrix rows say where a point was on the screen then.
        lodUnit = com.solarbiscuit.atmosphera.lib.compat.lod.LodUnits.claim("torrente:mirror", 8);
        if (lodUnit >= 0) {
            ShaderSnippets.register(feature, ShaderHook.LOD_DECL, ShaderSnippets.PASS_TRANSLUCENT, 9,
                    "#define TORRENTE_LOD_MIRROR\nlayout(binding = " + lodUnit + ") uniform sampler2D torrente_MirrorLod;\n");
            com.solarbiscuit.atmosphera.lib.compat.lod.LodDraw.add(() -> {
                if (feature.isActive()) {
                    com.solarbiscuit.atmosphera.lib.gpu.AtmosGl.bindTextureUnit(lodUnit, GL11C.GL_TEXTURE_2D, colour);
                }
            });
        }
        com.solarbiscuit.atmosphera.lib.client.AtmosClient.onLeaveLevel(Mirror::leaveLevel);
        FrameUniforms.vec4("torrente_Mirror", "x: plane height relative to the camera, y: 1 while reflections are drawn, "
                + "z: strength, w: 1 while LOD water may read the last reflection (0.6.0)", Mirror::writeSlot);
        FrameUniforms.vec4("torrente_MirrorRowX", "last reflection's view-projection, row x (camera-relative)", out -> row(out, 0));
        FrameUniforms.vec4("torrente_MirrorRowY", "row y", out -> row(out, 1));
        FrameUniforms.vec4("torrente_MirrorRowW", "row w", out -> row(out, 3));
        FrameUniforms.vec4("torrente_MirrorThen", "xyz: camera now minus the camera of the last reflection, w: its plane "
                + "relative to that camera", out -> {
            Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            out[0] = (float) (camera.x - drawnCamera.x);
            out[1] = (float) (camera.y - drawnCamera.y);
            out[2] = (float) (camera.z - drawnCamera.z);
            out[3] = drawnPlane;
        });
    }

    private static void row(float[] out, int r) {
        out[0] = DRAWN_VIEW.get(0, r);
        out[1] = DRAWN_VIEW.get(1, r);
        out[2] = DRAWN_VIEW.get(2, r);
        out[3] = DRAWN_VIEW.get(3, r);
    }

    /** 0.7.0 (T-16): the reflection would be drawn this frame for LOD water to read (render thread). */
    private static boolean servesLods() {
        if (Float.isNaN(plane) || !onLods()
                || com.solarbiscuit.atmosphera.lib.client.CameraFluid.get() == FogType.WATER) {
            return false;
        }
        return Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().y > plane + 0.05;
    }

    /** True while LOD water reads the reflection (0.6.0): then near water needs no fade at the LOD edge. */
    static boolean onLods() {
        return lodUnit >= 0 && feature != null && feature.isActive() && TorrenteConfig.lodWater.get();
    }

    /** The macro the water snippet tests: defined while the mirror feature is compiled in. */
    static String macro() {
        return feature.macro();
    }

    /** Frame slot, written before the BEFORE_TRANSLUCENT stage runs: also where the plane is chosen. */
    private static void writeSlot(float[] out) {
        out[0] = out[1] = out[2] = out[3] = 0f;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || feature == null || !feature.isActive()) {
            plane = Float.NaN;
            return;
        }
        Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        ColumnField.use(COLUMN_OWNER, level, 256);
        // 0.5.5: a rewrite after this frame's draw only refreshes the "drawn" flag; the plane choice runs once a frame.
        if (!rewriting && --planeCountdown <= 0) {
            planeCountdown = 4;
            choosePlane(camera);
        }
        if (Float.isNaN(plane) || com.solarbiscuit.atmosphera.lib.client.CameraFluid.get() == FogType.WATER
                || camera.y < plane + 0.05) {
            return;
        }
        out[0] = (float) (plane - camera.y);
        out[1] = drawnFrame >= 0 && com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame() - drawnFrame <= 1 ? 1f : 0f;
        out[2] = 1f;
        out[3] = onLods() && colour != 0 && drawnFrame >= 0
                && com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame() - drawnFrame <= 2 ? 1f : 0f;
    }

    /**
     * The most common water top among the columns within 32 blocks (every 4th column), held until another height has
     * won for 10 choices in a row (about 40 frames), so the plane never flickers between two pools.
     */
    private static void choosePlane(Vec3 camera) {
        if (!ColumnField.ready()) {
            plane = Float.NaN;
            return;
        }
        int cx = (int) Math.floor(camera.x);
        int cz = (int) Math.floor(camera.z);
        int n = 0;
        for (int dz = -32; dz <= 32; dz += 4) {
            for (int dx = -32; dx <= 32; dx += 4) {
                int raw = ColumnField.waterRaw(cx + dx, cz + dz);
                if (raw == 0) {
                    continue;
                }
                float top = ColumnField.top(raw);
                int i = 0;
                while (i < n && Math.abs(TOPS[i] - top) > 0.01f) {
                    i++;
                }
                if (i == n) {
                    TOPS[n] = top;
                    COUNTS[n] = 0;
                    n++;
                }
                COUNTS[i]++;
            }
        }
        float best = Float.NaN;
        int bestCount = 3;
        for (int i = 0; i < n; i++) {
            if (COUNTS[i] > bestCount) {
                bestCount = COUNTS[i];
                best = TOPS[i];
            }
        }
        if (Float.isNaN(best)) {
            plane = Float.NaN;
            candidateFrames = 0;
            return;
        }
        if (Float.isNaN(plane)) {
            plane = best;
        } else if (Math.abs(best - plane) > 0.01f) {
            if (Float.isNaN(candidate) || Math.abs(best - candidate) > 0.01f) {
                candidate = best;
                candidateFrames = 0;
            }
            if (++candidateFrames >= 10) {
                plane = best;
                candidateFrames = 0;
            }
        } else {
            candidateFrames = 0;
        }
    }

    private static void render(PostPasses.Context ctx) {
        Minecraft mc = Minecraft.getInstance();
        if (failed || SCATTER_PROGRAM.failed() || RESOLVE_PROGRAM.failed() || Float.isNaN(plane)
                || Minecraft.useShaderTransparency() // 0.6.0: Fabulous draws the water into a target of its own
                || com.solarbiscuit.atmosphera.lib.client.CameraFluid.get() == FogType.WATER) {
            return;
        }
        Vec3 camera = ctx.camera();
        float planeRel = (float) (plane - camera.y);
        if (planeRel > -0.05f) {
            return;
        }
        // 0.5.5 (EM-1): no water at the plane's height can be on screen (looking up, away from the plane): skip both
        // passes. The water stops using the reflection the next frame, when nothing of it is visible.
        if (!planeOnScreen(ctx, planeRel, mc)) {
            return;
        }
        long frame = com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame();
        boolean slotStale = drawnFrame < 0 || frame - drawnFrame > 1;
        int depth = SceneTextures.depthTexture();
        int scene = SceneTextures.colorTexture();
        RenderTargets.Scene target = RenderTargets.scene();
        if (depth == 0 || scene == 0 || !target.usable()) {
            return;
        }
        if (!SceneTextures.isDepthValid() || !SceneTextures.isColorValid()) {
            // 0.7.0 (T-16): the copies were skipped (no water on screen, and none for LOD water): nothing to reflect,
            // and nothing would read it.
            return;
        }
        if (!SCATTER_PROGRAM.ready() || !RESOLVE_PROGRAM.ready()) {
            return;
        }
        int divisor = TorrenteConfig.mirrorResolution.get() == TorrenteConfig.MirrorResolution.FULL ? 1 : 2;
        while (Math.max(target.width(), target.height()) / divisor > MAX_SIDE) {
            divisor++;
        }
        float vanillaFar = farPlane(ctx.projection());
        float lodFar = com.solarbiscuit.atmosphera.lib.compat.lod.LodHost.farDistance(frame);
        int lodDepth = com.solarbiscuit.atmosphera.lib.compat.lod.LodHost.depthTexture(frame);
        if (!ensureTargets(Math.max(1, target.width() / divisor), Math.max(1, target.height() / divisor))) {
            return;
        }
        GlStateSnapshot saved = GlStateSnapshot.save();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GL11C.glDisable(GL11C.GL_BLEND);
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glViewport(0, 0, width, height);

            // 1. Clear the keys to "none", then scatter. 0.6.0: with the colour target bound and masked, so the keys are
            // not the bound target's attachment while the shader writes them as an image.
            GpuTimers.begin("torrente_mirror_scatter");
            GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, keyFbo);
            GL30C.glClearBufferuiv(GL11C.GL_COLOR, 0, stack.ints(-1, -1, -1, -1));
            GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, colourFbo);
            GL11C.glColorMask(false, false, false, false);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE14);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, lodDepth);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE12);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, depth);
            GlCalls.bindImageTexture(0, keys, 0, false, 0, GL42C.GL_READ_WRITE, GL30C.GL_R32UI);
            GlCalls.useProgram(SCATTER_PROGRAM.id());
            org.lwjgl.opengl.GL20C.glUniform1i(SCATTER_PROGRAM.u(0), 12);
            org.lwjgl.opengl.GL20C.glUniformMatrix4fv(SCATTER_PROGRAM.u(1), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
            org.lwjgl.opengl.GL20C.glUniformMatrix4fv(SCATTER_PROGRAM.u(2), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.viewProjection()));
            org.lwjgl.opengl.GL20C.glUniform4f(SCATTER_PROGRAM.u(3), planeRel, width, height, SEEN_FROM_ABOVE);
            // 0.6.0 (T-10): Distant Horizons keeps its terrain in a depth texture of its own (near, far, on). NeoVoxy's is
            // in the scene depth, but held at the far plane beyond it: those points get a distance between the two ranges.
            org.lwjgl.opengl.GL20C.glUniform1i(SCATTER_PROGRAM.u(4), 14);
            org.lwjgl.opengl.GL20C.glUniform4f(SCATTER_PROGRAM.u(5),
                    com.solarbiscuit.atmosphera.lib.compat.dh.DhBridge.nearPlane(),
                    com.solarbiscuit.atmosphera.lib.compat.dh.DhBridge.farPlane(), lodDepth != 0 ? 1f : 0f,
                    lodDepth == 0 && lodFar > vanillaFar ? (float) Math.sqrt(lodFar * (double) vanillaFar) : 0f);
            GlslPrograms.drawFullscreen();
            GL11C.glColorMask(true, true, true, true);
            GpuTimers.end("torrente_mirror_scatter");

            // 2. Resolve into the colour target the water reads.
            GpuTimers.begin("torrente_mirror_resolve");
            // 0.6.2: the framebuffer bit too: the next frame clears the keys as an attachment, and nothing ordered that
            // clear after these image writes.
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE13);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, scene);
            GlCalls.bindImageTexture(0, keys, 0, false, 0, GL42C.GL_READ_ONLY, GL30C.GL_R32UI);
            GlCalls.useProgram(RESOLVE_PROGRAM.id());
            org.lwjgl.opengl.GL20C.glUniform1i(RESOLVE_PROGRAM.u(0), 13);
            org.lwjgl.opengl.GL20C.glUniform4f(RESOLVE_PROGRAM.u(1), width, height, 0f, 0f);
            GlslPrograms.drawFullscreen();
            GpuTimers.end("torrente_mirror_resolve");
            drawnFrame = com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame();
            DRAWN_VIEW.set(ctx.viewProjection());
            drawnCamera = camera;
            drawnPlane = planeRel;
        } finally {
            GlCalls.bindImageTexture(0, 0, 0, false, 0, GL42C.GL_READ_ONLY, GL30C.GL_R32UI);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE12);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE13);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE14);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
            saved.restore();
            // The scene copies live on units 12 and 13 for the terrain programs: put them back.
            SceneTextures.bind();
        }
        if (slotStale && drawnFrame == frame) {
            // 0.5.5: the first frame drawn after a gap (start, or the plane back on screen) had its slot written with
            // "not drawn", so the water would show the sky fallback for a frame; refresh only this slot.
            rewriting = true;
            try {
                FrameUniforms.rewrite("torrente_Mirror");
            } finally {
                rewriting = false;
            }
        }
    }

    /** The far clip distance of a perspective projection (blocks). */
    private static float farPlane(org.joml.Matrix4f p) {
        return p.m32() / (p.m22() + 1f);
    }

    /**
     * 0.5.5 (EM-1): whether the plane, out to the render distance around the camera, can be on screen (0.6.0: out to
     * where the reflection has faded, while LOD water reads it). A convex quad
     * is off screen when all four corners lie outside the same clip plane (exact for the quad; conservative for the
     * water on it).
     */
    private static boolean planeOnScreen(PostPasses.Context ctx, float planeRel, Minecraft mc) {
        float r = onLods() ? 1536f : mc.options.getEffectiveRenderDistance() * 16f + 16f;
        int outside = 0x3F;
        for (int i = 0; i < 4; i++) {
            float x = (i & 1) == 0 ? -r : r;
            float z = (i & 2) == 0 ? -r : r;
            ctx.viewProjection().transform(CORNER.set(x, planeRel, z, 1f));
            int bits = 0;
            if (CORNER.x < -CORNER.w) bits |= 1;
            if (CORNER.x > CORNER.w) bits |= 2;
            if (CORNER.y < -CORNER.w) bits |= 4;
            if (CORNER.y > CORNER.w) bits |= 8;
            if (CORNER.z < -CORNER.w) bits |= 16;
            if (CORNER.z > CORNER.w) bits |= 32;
            outside &= bits;
        }
        return outside == 0;
    }

    private static boolean ensureTargets(int w, int h) {
        if (keys != 0 && w == width && h == height) {
            return true;
        }
        releaseTargets();
        width = w;
        height = h;
        keys = Textures.create2D("Torrente mirror keys", w, h, GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT,
                GL11C.GL_NEAREST, GL11C.GL_REPEAT);
        colour = Textures.create2D("Torrente mirror", w, h, GL11C.GL_RGBA8, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE,
                GL11C.GL_LINEAR, org.lwjgl.opengl.GL12C.GL_CLAMP_TO_EDGE);
        keyFbo = Textures.framebuffer("Torrente mirror keys", keys);
        colourFbo = Textures.framebuffer("Torrente mirror", colour);
        if (keyFbo == 0 || colourFbo == 0) {
            Torrente.LOGGER.error("[Atmosphera] Torrente reflections are off: a framebuffer is incomplete");
            failed = true;
            releaseTargets();
            return false;
        }
        return true;
    }




    private static void releaseTargets() {
        for (int fbo : new int[] {keyFbo, colourFbo}) {
            if (fbo != 0) {
                GpuResources.deleteFramebuffer(fbo);
            }
        }
        for (int tex : new int[] {keys, colour}) {
            if (tex != 0) {
                GpuResources.deleteTexture(tex);
            }
        }
        keyFbo = colourFbo = keys = colour = 0;
        width = height = 0;
    }

    /**
     * 0.5.2: render tick. Frees the two screen-size targets (8 bytes a pixel: about 66 MB at 4K on HIGH) while the
     * reflections are off (option, VANILLA style, shading off) or no world is shown; they were kept until
     * a shader reload.
     */
    static void update() {
        if (keys != 0 && (feature == null || !feature.isActive() || Minecraft.getInstance().level == null)) {
            releaseTargets();
        }
    }

    /**
     * 0.5.2: leaving a level (main thread). The plane is chosen anew in the next one; before, the old world's height
     * was used for up to four frames. CPU state only.
     */
    private static void leaveLevel() {
        plane = Float.NaN;
        candidate = Float.NaN;
        candidateFrames = 0;
        planeCountdown = 0;
        drawnFrame = -1;
    }

    private static void releasePrograms() {
        SCATTER_PROGRAM.release();
        RESOLVE_PROGRAM.release();
    }

    /** Frees programs and targets (the lib's shader reload); the next frame rebuilds them. */
    public static void release() {
        releasePrograms();
        releaseTargets();
        failed = false;
        drawnFrame = -1;
    }

    static final String SCATTER = """
            #version 430 core
            layout(r32ui, binding = 0) uniform coherent uimage2D u_Keys;
            uniform sampler2D u_Depth;
            uniform mat4 u_InvViewProj;
            uniform mat4 u_ViewProj;
            uniform vec4 u_Plane;   // x plane height relative to the camera, yz target size, w SEEN_FROM_ABOVE
            uniform sampler2D u_LodDepth;
            uniform vec4 u_Lod;     // x near, y far, z 1 = u_LodDepth is bound; w distance for points held at the far plane
            in vec2 v_Uv;

            vec3 mir_point(vec2 uv, float depth) {
                vec4 rel = u_InvViewProj * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                return rel.xyz / rel.w;
            }

            // Whether the surface at p is level: its neighbour above or below on the screen (the nearer one, so an edge
            // does not count) lies at the same height.
            bool mir_level(vec2 uv, vec3 p, float texel) {
                vec3 a = mir_point(uv + vec2(0.0, texel), textureLod(u_Depth, uv + vec2(0.0, texel), 0.0).r) - p;
                vec3 b = mir_point(uv - vec2(0.0, texel), textureLod(u_Depth, uv - vec2(0.0, texel), 0.0).r) - p;
                vec3 d = dot(a, a) < dot(b, b) ? a : b;
                return abs(d.y) < 0.3 * length(d.xz);
            }

            void main() {
                ivec2 size = ivec2(u_Plane.yz);
                ivec2 src = ivec2(gl_FragCoord.xy);
                vec2 uv = (vec2(src) + 0.5) / vec2(size);
                float depth = textureLod(u_Depth, uv, 0.0).r;
                vec3 p;
                bool near = false;
                if (depth >= 1.0) {
                    // Sky, or Distant Horizons terrain: its own depth gives the distance along the view axis.
                    if (u_Lod.z < 0.5) {
                        return;
                    }
                    float d = textureLod(u_LodDepth, uv, 0.0).r;
                    if (d >= 1.0) {
                        return;
                    }
                    float z = 2.0 * u_Lod.x * u_Lod.y / (u_Lod.y + u_Lod.x - (d * 2.0 - 1.0) * (u_Lod.y - u_Lod.x));
                    vec3 q = mir_point(uv, 0.5);
                    p = q * (z / max((u_ViewProj * vec4(q, 1.0)).w, 1e-6));
                } else if (u_Lod.w > 0.0 && depth >= 0.9999997) {
                    p = normalize(mir_point(uv, 0.5)) * u_Lod.w;
                } else {
                    // Only the height first: most pixels under the horizon stop here.
                    vec4 ndc = vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    float w = dot(vec4(u_InvViewProj[0].w, u_InvViewProj[1].w, u_InvViewProj[2].w, u_InvViewProj[3].w), ndc);
                    float y = dot(vec4(u_InvViewProj[0].y, u_InvViewProj[1].y, u_InvViewProj[2].y, u_InvViewProj[3].y), ndc);
                    if (y / w < u_Plane.x + 0.05) {
                        return;
                    }
                    p = vec3(dot(vec4(u_InvViewProj[0].x, u_InvViewProj[1].x, u_InvViewProj[2].x, u_InvViewProj[3].x), ndc), y,
                            dot(vec4(u_InvViewProj[0].z, u_InvViewProj[1].z, u_InvViewProj[2].z, u_InvViewProj[3].z), ndc)) / w;
                    near = true;
                }
                // Only what stands above the water (and not the shore pixel at the water line itself).
                if (p.y < u_Plane.x + 0.05) {
                    return;
                }
                vec4 clip = u_ViewProj * vec4(p.x, 2.0 * u_Plane.x - p.y, p.z, 1.0);
                // 0.6.2: written so that a position that is not a number stops here (it passed the old tests, and the
                // image write below went to an undefined texel).
                if (!(clip.w > 1e-4)) {
                    return;
                }
                vec2 t = clip.xy / clip.w * 0.5 + 0.5;
                if (!(all(greaterThanEqual(t, vec2(0.0))) && all(lessThan(t, vec2(1.0))))) {
                    return;
                }
                // 0.6.0 (T-10): a level surface below the eye is seen from above; from the water it faces away.
                uint top = 0u;
                if (near && u_Plane.w > 0.5 && p.y < 0.0 && mir_level(uv, p, 1.0 / float(size.y))) {
                    if (u_Plane.w < 1.5) {
                        return;
                    }
                    top = 0x80000000u;
                }
                // 0.5.8 (T-2): things lying on the water (lily pads, about 0.1-0.2 above the plane) reflect faintly. In a
                // real mirror the thing itself hides most of its image; here it showed whole, under itself, ignoring the
                // sun. 0.6.0: worked out here and kept in the key (5 bits), so the second pass reads no depth.
                uint fade = uint(smoothstep(0.05, 0.45, p.y - u_Plane.x) * 31.0 + 0.5);
                // The source lowest on the screen wins (key: seen from above, its row, its column, the fade).
                imageAtomicMin(u_Keys, ivec2(t * vec2(size)), top | (uint(src.y) << 18) | (uint(src.x) << 5) | fade);
            }
            """;

    static final String RESOLVE = """
            #version 430 core
            layout(r32ui, binding = 0) uniform readonly uimage2D u_Keys;
            uniform sampler2D u_Scene;
            uniform vec4 u_Size;    // xy target size
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                ivec2 size = ivec2(u_Size.xy);
                ivec2 p = ivec2(gl_FragCoord.xy);
                uint key = imageLoad(u_Keys, p).r;
                if (key == 0xFFFFFFFFu) {
                    // A hole of one texel: take a direct neighbour's source.
                    uint n = imageLoad(u_Keys, clamp(p + ivec2(0, 1), ivec2(0), size - 1)).r;
                    n = min(n, imageLoad(u_Keys, clamp(p - ivec2(0, 1), ivec2(0), size - 1)).r);
                    n = min(n, imageLoad(u_Keys, clamp(p + ivec2(1, 0), ivec2(0), size - 1)).r);
                    n = min(n, imageLoad(u_Keys, clamp(p - ivec2(1, 0), ivec2(0), size - 1)).r);
                    key = n;
                }
                if (key == 0xFFFFFFFFu) {
                    fragColor = vec4(0.0);
                    return;
                }
                vec2 src = (vec2(float((key >> 5) & 0x1FFFu), float((key >> 18) & 0x1FFFu)) + 0.5) / u_Size.xy;
                // Sources near the left, right and top edges of the screen fade out instead of popping.
                float fade = smoothstep(0.0, 0.08, src.x) * smoothstep(0.0, 0.08, 1.0 - src.x)
                        * smoothstep(0.0, 0.08, 1.0 - src.y);
                fade *= mix(0.25, 1.0, float(key & 31u) * (1.0 / 31.0));
                vec3 colour = textureLod(u_Scene, src, 0.0).rgb;
                // Seen from above only: stands in for the underside the water would show, in its own shade.
                if ((key & 0x80000000u) != 0u) {
                    colour *= 0.4;
                }
                fragColor = vec4(colour, fade);
            }
            """;
}
