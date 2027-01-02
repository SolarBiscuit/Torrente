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
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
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
    /** 0.5.1: the shared post-program holders (lib 0.11.0). {@link #failedWidth}: the targets. */
    private static final PostProgram SCATTER_PROGRAM = new PostProgram(Torrente.LOGGER, "Torrente mirror scatter",
            "Torrente reflections", () -> FULLSCREEN_VERTEX_430,
            () -> "#version 430 core\n" + FrameUniforms.glslBlock() + com.solarbiscuit.atmosphera.lib.compat.lod.LodHost.GLSL + MirrorFloor.GLSL + Mirror.SCATTER,
            "u_Depth", "u_InvViewProj", "u_ViewProj", "u_Plane", "atmos_DhDepth", "u_Lod")
            .early(() -> feature != null && feature.isActive());
    private static final PostProgram RESOLVE_PROGRAM = new PostProgram(Torrente.LOGGER, "Torrente mirror resolve",
            "Torrente reflections", () -> FULLSCREEN_VERTEX_430, () -> Mirror.RESOLVE, "u_Scene", "u_Size")
            .early(() -> feature != null && feature.isActive());
    /** The target size a framebuffer was incomplete at (0.10.0: tried again at another size; it stayed off for good). */
    private static int failedWidth;
    private static int failedHeight;
    private static int keys;
    private static int keyFbo;
    private static int colour;
    private static int colourFbo;
    private static int width;
    private static int height;
    /** True when this frame's water may read the result (the pass ran last frame or this one). */
    private static long drawnFrame = -1;
    /** 0.10.0 (TOR-017): when the reflection was last drawn, and how long its targets then stay. */
    private static long drawnAt;
    private static final long IDLE_NS = 10_000_000_000L;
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
    private static final int SEEN_FROM_ABOVE = seenFromAbove();
    /** Key fields hold 13 bits a side. */
    private static final int MAX_SIDE = 8191;
    /** 0.5.5: true while {@link FrameUniforms#rewrite} re-runs {@link #writeSlot} after this frame's draw. */
    private static boolean rewriting;
    /** 0.11.9 (T-21): the frame and plane {@link #look} last answered for, and its answer. */
    private static long lookedFrame = -1;
    private static float lookedPlane = Float.NaN;
    private static boolean seen = true;

    // The plane: world y of the water surface, chosen from the column field and held steady.
    private static float plane = Float.NaN;
    /**
     * 0.8.1 (T-14): the plane the reflection is drawn at: the chosen one, or the last one while the reflection fades
     * out after the choice dropped it.
     */
    private static float shownPlane = Float.NaN;
    /** 0.8.1 (T-14): the reflection's strength (torrente_Mirror.z), eased in and out over {@link #FADE_SECONDS}. */
    private static float strength;
    private static final float FADE_SECONDS = 0.25f;
    private static final com.solarbiscuit.atmosphera.lib.wind.RealClock FADE_CLOCK =
            new com.solarbiscuit.atmosphera.lib.wind.RealClock(0.1f);
    /** 0.8.1 (T-14): a chosen plane is kept this long after its water was last found (it was dropped at once). */
    private static final long HOLD_NS = 1_000_000_000L;
    private static long planeSeenAt;
    private static float candidate = Float.NaN;
    private static int candidateFrames;
    private static int planeCountdown;
    private static final Object COLUMN_OWNER = new Object();
    /** Distinct water heights of one choice and their votes; heights past the last slot are not counted. */
    private static final int MAX_TOPS = 64;
    private static final float[] TOPS = new float[MAX_TOPS];
    private static final float[] VOTES = new float[MAX_TOPS];
    /** 0.9.3: the same votes, each weighted by how much its column can mirror from the camera ({@link #grazing}). */
    private static final float[] SCORES = new float[MAX_TOPS];
    /**
     * 0.8.1 (T-14): every column within this many blocks is read; beyond it, every 2nd in x and z of a grid fixed to the
     * world (every 4th missed a 3-wide stream for good where the grid fell between its columns).
     */
    private static final int NEAR = 8;
    private static final int FAR = 32;
    /**
     * 0.8.1 (T-14): the votes a height needs: 16 blocks of water near the camera (8 in front of it), or 8 far samples
     * (4 in front). A 5x5 pond beside the camera or a 3-wide stream passing it always has them.
     */
    private static final float MIN_VOTES = 32f;

    private Mirror() {
    }

    /**
     * 0.8.1: the dev property read safely. It was parsed in the static initializer, so a value that is not a number
     * failed this class's initialization during mod construction and the game did not start.
     */
    private static int seenFromAbove() {
        String text = com.solarbiscuit.atmosphera.lib.client.DevFlags.text("torrente_mirror_tops", "2");
        try {
            return Math.max(0, Math.min(2, Integer.parseInt(text.trim())));
        } catch (NumberFormatException e) {
            Torrente.LOGGER.warn("[Atmosphera] Torrente: torrente_mirror_tops={} is not 0, 1 or 2; using 2", text);
            return 2;
        }
    }

    static void register(AtmosFeature shading) {
        feature = AtmosFeature.builder(Torrente.MOD_ID, "mirror")
                .provides(Capability.WATER_SHADING)
                .uses(AtmosFeature.Uses.TERRAIN_SHADER, AtmosFeature.Uses.SCENE_DEPTH, AtmosFeature.Uses.SCENE_COLOR,
                        AtmosFeature.Uses.WORLD_PASS)
                .requiresGl(4, 3)
                .respectOverlapWhen(TorrenteConfig.shading.respectOverlapSupplier()) // 0.10.0: as the water it belongs to
                .enabledWhen(() -> TorrenteConfig.shading.enabled().get() && WaterFeatures.notVanilla() && TorrenteConfig.mirror.get()
                        && TorrenteConfig.quality.get() != TorrenteConfig.Quality.LOW)
                .register();
        PostPasses.register(feature, PostPasses.Stage.BEFORE_TRANSLUCENT, 10, "torrente_mirror", Mirror::render);
        PostPasses.register(feature, PostPasses.Stage.SKY, 60, "torrente_mirror_look", Mirror::look);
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
        if (Float.isNaN(shownPlane) || strength <= 0f || !onLods() || Minecraft.useShaderTransparency()
                || com.solarbiscuit.atmosphera.lib.client.CameraFluid.get() == FogType.WATER) {
            return false;
        }
        if (!seen && lookedPlane == shownPlane && lookedFrame == com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame()) {
            return false; // 0.11.9 (T-21): looking up, say: no water of this height is on screen, near or far
        }
        return Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().y > shownPlane + 0.05;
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
        // 0.10.0 (TOR-003): Fabulous too: nothing is reflected there, but the column field was kept and a plane chosen.
        if (level == null || feature == null || !feature.isActive() || Minecraft.useShaderTransparency()) {
            plane = shownPlane = Float.NaN;
            strength = 0f;
            FADE_CLOCK.reset();
            return;
        }
        Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        ColumnField.use(COLUMN_OWNER, level, 256);
        // 0.5.5: a rewrite after this frame's draw only refreshes the "drawn" flag; the plane choice runs once a frame.
        if (!rewriting) {
            if (--planeCountdown <= 0) {
                planeCountdown = 4;
                choosePlane(camera);
            }
            fade();
        }
        if (Float.isNaN(shownPlane) || com.solarbiscuit.atmosphera.lib.client.CameraFluid.get() == FogType.WATER
                || camera.y < shownPlane + 0.05) {
            return;
        }
        out[0] = (float) (shownPlane - camera.y);
        out[1] = drawnFrame >= 0 && com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame() - drawnFrame <= 1 ? 1f : 0f;
        out[2] = strength;
        out[3] = onLods() && colour != 0 && drawnFrame >= 0
                && com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame() - drawnFrame <= 2 ? 1f : 0f;
    }

    /**
     * The water top with the most votes (0.9.3: weighted, below) within 32 blocks, held until another height has won for 10 choices in a row
     * (about 40 frames), so the plane never flickers between two pools.
     * <p>
     * 0.8.1 (T-14): reflections beside small water switched off after a one-block step. The columns read were every 4th
     * one counted from the camera's own block, so the grid moved with each step, and a height needed more than 3 hits:
     * beside a 3-wide stream one step dropped or found the plane 45% of the time, at a 7x7 pond 34%, and a 5x5 pond
     * almost never had one. Now every column within {@link #NEAR} blocks is read (a vote each, two in front of the
     * camera), and beyond it every 2nd column of a grid fixed to the world (4 votes each: the 4 columns it stands for,
     * halved against the near ones; twice that in front). When no height has {@link #MIN_VOTES}, the plane is kept for
     * {@link #HOLD_NS} before it is dropped, and the reflection then fades out ({@link #fade}).
     * <p>
     * 0.9.3 (T-14): of the heights with {@link #MIN_VOTES}, the one that can mirror the most wins, not the one with the
     * most water: each vote is weighted by {@link #grazing}, and water at or above the eye (never drawn) cannot win. On a
     * stream built 100 blocks above a lake, the lake's 1660 votes beat the stream's 284 and the plane sat at the lake,
     * seen almost straight down, where it mirrors nothing: the stream showed no reflection at any step.
     */
    private static void choosePlane(Vec3 camera) {
        float best = Float.NaN;
        float planeVotes = 0f;
        if (ColumnField.ready()) {
            org.joml.Vector3f look = Minecraft.getInstance().gameRenderer.getMainCamera().getLookVector();
            float lx = look.x();
            float lz = look.z();
            int cx = (int) Math.floor(camera.x);
            int cz = (int) Math.floor(camera.z);
            int n = 0;
            for (int dz = -NEAR; dz <= NEAR; dz++) {
                for (int dx = -NEAR; dx <= NEAR; dx++) {
                    n = vote(camera, cx + dx, cz + dz, dx * lx + dz * lz, 2f, n);
                }
            }
            int x0 = Math.floorDiv(cx - FAR, 2) * 2;
            int z0 = Math.floorDiv(cz - FAR, 2) * 2;
            for (int z = z0; z <= cz + FAR; z += 2) {
                for (int x = x0; x <= cx + FAR; x += 2) {
                    int dx = x - cx;
                    int dz = z - cz;
                    if (Math.abs(dx) > NEAR || Math.abs(dz) > NEAR) {
                        n = vote(camera, x, z, dx * lx + dz * lz, 4f, n);
                    }
                }
            }
            float bestScore = -1f;
            for (int i = 0; i < n; i++) {
                if (VOTES[i] >= MIN_VOTES && SCORES[i] > bestScore && camera.y >= TOPS[i] + 0.05) {
                    bestScore = SCORES[i];
                    best = TOPS[i];
                }
                if (!Float.isNaN(plane) && Math.abs(TOPS[i] - plane) <= 0.01f) {
                    planeVotes = VOTES[i];
                }
            }
        }
        long now = System.nanoTime();
        if (planeVotes >= MIN_VOTES) {
            planeSeenAt = now;
        }
        if (Float.isNaN(best)) {
            candidateFrames = 0;
            if (!Float.isNaN(plane) && now - planeSeenAt > HOLD_NS) {
                plane = Float.NaN;
            }
            return;
        }
        if (Float.isNaN(plane)) {
            plane = best;
            planeSeenAt = now;
        } else if (Math.abs(best - plane) > 0.01f) {
            if (Float.isNaN(candidate) || Math.abs(best - candidate) > 0.01f) {
                candidate = best;
                candidateFrames = 0;
            }
            if (++candidateFrames >= 10) {
                plane = best;
                planeSeenAt = now;
                candidateFrames = 0;
            }
        } else {
            candidateFrames = 0;
        }
    }

    /**
     * 0.8.1 (T-14): one column's vote for its water height. {@code ahead} is the column's offset along the camera's
     * horizontal look direction: water in front of the camera, the water it looks at, counts twice. Returns the number
     * of distinct heights. No allocation. 0.9.3: the vote weighted by {@link #grazing} goes to the height's score too.
     */
    private static int vote(Vec3 camera, int x, int z, float ahead, float votes, int n) {
        int raw = ColumnField.waterRaw(x, z);
        if (raw == 0) {
            return n;
        }
        float top = ColumnField.top(raw);
        int i = 0;
        while (i < n && Math.abs(TOPS[i] - top) > 0.01f) {
            i++;
        }
        if (i == n) {
            if (n == MAX_TOPS) {
                return n;
            }
            TOPS[n] = top;
            VOTES[n] = 0f;
            SCORES[n] = 0f;
            n++;
        }
        float v = ahead > 0f ? votes * 2f : votes;
        VOTES[i] += v;
        SCORES[i] += v * grazing(camera.y - top, x + 0.5 - camera.x, z + 0.5 - camera.z);
        return n;
    }

    /**
     * 0.9.3 (T-14): how much a water column at this offset from the eye ({@code h} above it, {@code dx, dz} beside)
     * can mirror: Schlick's Fresnel term without water's 2% floor, {@code (1 - cos)^5}, the cosine taken between the
     * view ray and the vertical. Water seen at grazing angles mirrors almost everything; water far below, seen nearly
     * straight down, almost nothing. The floor is left out: at 2% a large lake far below still outvoted a small stream
     * at eye level by its area alone.
     */
    private static float grazing(double h, double dx, double dz) {
        double c = Math.abs(h) / Math.sqrt(h * h + dx * dx + dz * dz + 1e-6);
        double k = 1.0 - c;
        double k2 = k * k;
        return (float) (k2 * k2 * k);
    }

    /**
     * 0.8.1 (T-14): once a frame. The reflection fades in over {@link #FADE_SECONDS} when a plane is chosen, and out
     * at the last plane when the choice drops it, instead of switching on and off. A change between two heights stays
     * immediate, as before.
     */
    private static void fade() {
        float dt = FADE_CLOCK.step();
        if (!Float.isNaN(plane)) {
            shownPlane = plane;
            strength = Math.min(1f, strength + dt / FADE_SECONDS);
        } else {
            strength = Math.max(0f, strength - dt / FADE_SECONDS);
            if (strength <= 0f) {
                shownPlane = Float.NaN;
            }
        }
    }

    private static void render(PostPasses.Context ctx) {
        Minecraft mc = Minecraft.getInstance();
        // 0.8.1 (T-14): drawn at the shown plane, which stays while the reflection fades out.
        if (SCATTER_PROGRAM.failed() || RESOLVE_PROGRAM.failed() || Float.isNaN(shownPlane) || strength <= 0f
                || Minecraft.useShaderTransparency() // 0.6.0: Fabulous draws the water into a target of its own
                || com.solarbiscuit.atmosphera.lib.client.CameraFluid.get() == FogType.WATER) {
            return;
        }
        Vec3 camera = ctx.camera();
        float planeRel = (float) (shownPlane - camera.y);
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
        // 0.8.0: the untilted far plane; the matrix's own terms are tilted on hit frames (lib 0.17.6), which made this
        // negative and the LOD split below NaN.
        float vanillaFar = FrameUniforms.farPlane(ctx.projection());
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
            GL13C.glActiveTexture(PostUnits.texture(2));
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, lodDepth);
            GL13C.glActiveTexture(PostUnits.texture(0));
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, depth);
            GlCalls.bindImageTexture(0, keys, 0, false, 0, GL42C.GL_READ_WRITE, GL30C.GL_R32UI);
            GlCalls.useProgram(SCATTER_PROGRAM.id());
            org.lwjgl.opengl.GL20C.glUniform1i(SCATTER_PROGRAM.u(0), PostUnits.unit(0));
            org.lwjgl.opengl.GL20C.glUniformMatrix4fv(SCATTER_PROGRAM.u(1), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
            org.lwjgl.opengl.GL20C.glUniformMatrix4fv(SCATTER_PROGRAM.u(2), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.viewProjection()));
            org.lwjgl.opengl.GL20C.glUniform4f(SCATTER_PROGRAM.u(3), planeRel, width, height, SEEN_FROM_ABOVE);
            // 0.6.0 (T-10): Distant Horizons keeps its terrain in a depth texture of its own; the lib's GLSL reads it (0.11.4: DH
            // 3.4 stores it reversed, and all of the sky counted as land before the camera). NeoVoxy's is in the scene
            // depth, but held at the far plane beyond it: those points get a distance between the two ranges.
            org.lwjgl.opengl.GL20C.glUniform1i(SCATTER_PROGRAM.u(4), PostUnits.unit(2));
            org.lwjgl.opengl.GL20C.glUniform2f(SCATTER_PROGRAM.u(5), lodDepth != 0 ? 1f : 0f,
                    lodDepth == 0 && vanillaFar > 0f && lodFar > vanillaFar ? (float) Math.sqrt(lodFar * (double) vanillaFar) : 0f);
            GlslPrograms.drawFullscreen();
            GL11C.glColorMask(true, true, true, true);
            GpuTimers.end("torrente_mirror_scatter");

            // 2. Resolve into the colour target the water reads.
            GpuTimers.begin("torrente_mirror_resolve");
            // 0.6.2: the framebuffer bit too: the next frame clears the keys as an attachment, and nothing ordered that
            // clear after these image writes.
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);
            GL13C.glActiveTexture(PostUnits.texture(1));
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, scene);
            GlCalls.bindImageTexture(0, keys, 0, false, 0, GL42C.GL_READ_ONLY, GL30C.GL_R32UI);
            GlCalls.useProgram(RESOLVE_PROGRAM.id());
            org.lwjgl.opengl.GL20C.glUniform1i(RESOLVE_PROGRAM.u(0), PostUnits.unit(1));
            org.lwjgl.opengl.GL20C.glUniform4f(RESOLVE_PROGRAM.u(1), width, height, 0f, 0f);
            GlslPrograms.drawFullscreen();
            GpuTimers.end("torrente_mirror_resolve");
            drawnFrame = com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame();
            drawnAt = System.nanoTime();
            DRAWN_VIEW.set(ctx.viewProjection());
            drawnCamera = camera;
            drawnPlane = planeRel;
        } finally {
            GlCalls.bindImageTexture(0, 0, 0, false, 0, GL42C.GL_READ_ONLY, GL30C.GL_R32UI);
            for (int i = 0; i < 3; i++) {
                GL13C.glActiveTexture(PostUnits.texture(i));
                GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
            }
            saved.restore();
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

    /**
     * 0.5.5 (EM-1): whether the plane, out to the render distance around the camera, can be on screen (0.6.0: out to
     * where the reflection has faded, while LOD water reads it). 0.11.9: exact ({@link PlaneView}).
     */
    private static boolean planeOnScreen(PostPasses.Context ctx, float planeRel, Minecraft mc) {
        float r = onLods() ? 1536f : mc.options.getEffectiveRenderDistance() * 16f + 16f;
        return PlaneView.visible(ctx.viewProjection(), planeRel, r);
    }

    /**
     * 0.11.9 (T-21): before the terrain, in the same frame: whether the plane is on screen, for {@link #servesLods}. Asked
     * with this frame's view, so turning towards the water never misses a frame.
     */
    private static void look(PostPasses.Context ctx) {
        lookedFrame = com.solarbiscuit.atmosphera.lib.client.AtmosClient.frame();
        lookedPlane = shownPlane;
        seen = Float.isNaN(shownPlane) || planeOnScreen(ctx, (float) (shownPlane - ctx.camera().y), Minecraft.getInstance());
    }

    private static boolean ensureTargets(int w, int h) {
        if (keys != 0 && w == width && h == height) {
            return true;
        }
        if (w == failedWidth && h == failedHeight) {
            return false;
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
            Torrente.LOGGER.error("[Atmosphera] Torrente reflections are off at {}x{}: a framebuffer is incomplete", w, h);
            failedWidth = w;
            failedHeight = h;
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
     * a shader reload. 0.10.0 (TOR-017): also after ten seconds without a reflection drawn (away from water, under water,
     * Fabulous); coming back to water makes them again.
     */
    static void update() {
        if (keys != 0 && (feature == null || !feature.isActive() || Minecraft.getInstance().level == null
                || System.nanoTime() - drawnAt > IDLE_NS)) {
            releaseTargets();
            drawnFrame = -1;
        }
    }

    /**
     * 0.5.2: leaving a level (main thread). The plane is chosen anew in the next one; before, the old world's height
     * was used for up to four frames. CPU state only.
     */
    private static void leaveLevel() {
        plane = shownPlane = Float.NaN;
        strength = 0f; // 0.8.1: no fade carried into the next world
        FADE_CLOCK.reset();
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
        failedWidth = failedHeight = 0;
        drawnFrame = -1;
    }

    /** After the version line, the frame block, {@code LodHost.GLSL} and {@link MirrorFloor#GLSL}. */
    static final String SCATTER = """
            layout(r32ui, binding = 0) uniform coherent uimage2D u_Keys;
            uniform sampler2D u_Depth;
            uniform mat4 u_InvViewProj;
            uniform mat4 u_ViewProj;
            uniform vec4 u_Plane;   // x plane height relative to the camera, yz target size, w SEEN_FROM_ABOVE
            uniform vec2 u_Lod;     // x 1 = Distant Horizons' depth is bound; y distance for points held at the far plane
            in vec2 v_Uv;

            vec3 mir_point(vec2 uv, float depth) {
                vec4 rel = u_InvViewProj * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                return rel.xyz / max(rel.w, 1e-12); // w is 1 / the distance along the view: above 0 on the screen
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
                    if (u_Lod.x < 0.5) {
                        return;
                    }
                    float z = atmos_lodDistance(uv);
                    if (z > 1e8) {
                        return;
                    }
                    vec3 q = mir_point(uv, 0.5);
                    p = q * (z / max((u_ViewProj * vec4(q, 1.0)).w, 1e-6));
                } else if (u_Lod.y > 0.0 && depth >= 0.9999997) {
                    p = normalize(mir_point(uv, 0.5)) * u_Lod.y;
                } else {
                    // Only the height first: most pixels under the horizon stop here.
                    vec4 ndc = vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                    float w = dot(vec4(u_InvViewProj[0].w, u_InvViewProj[1].w, u_InvViewProj[2].w, u_InvViewProj[3].w), ndc);
                    float y = dot(vec4(u_InvViewProj[0].y, u_InvViewProj[1].y, u_InvViewProj[2].y, u_InvViewProj[3].y), ndc);
                    if (!(w > 0.0) || y / w < u_Plane.x + 0.05) {
                        return;
                    }
                    p = vec3(dot(vec4(u_InvViewProj[0].x, u_InvViewProj[1].x, u_InvViewProj[2].x, u_InvViewProj[3].x), ndc), y,
                            dot(vec4(u_InvViewProj[0].z, u_InvViewProj[1].z, u_InvViewProj[2].z, u_InvViewProj[3].z), ndc)) / w;
                    near = true;
                }
                // Only what stands above the water (and not the shore pixel at the water line itself). 0.11.5: NeoVoxy's LODs lie a
                // little closer in the depth buffer than they are, which lifts their sea above the plane: more room there.
                float above = 0.05;
                if (near && u_Lod.x < 0.5 && atmos_Lod.w > 0.5) {
                    above = torrente_mirrorFloor(p, atmos_Lod.x);
                }
                if (p.y < u_Plane.x + above) {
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
                uint fade = uint(smoothstep(above, above + 0.4, p.y - u_Plane.x) * 31.0 + 0.5);
                // The source lowest on the screen wins (key: seen from above, its row, its column, the fade).
                imageAtomicMin(u_Keys, min(ivec2(t * vec2(size)), size - 1), top | (uint(src.y) << 18) | (uint(src.x) << 5) | fade);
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
