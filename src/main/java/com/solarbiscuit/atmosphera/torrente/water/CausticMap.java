package com.solarbiscuit.atmosphera.torrente.water;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.DevFlags;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlCaps;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.gpu.TerrainSamplers;
import com.solarbiscuit.atmosphera.lib.gpu.Textures;
import com.solarbiscuit.atmosphera.lib.wind.AtmosClock;
import com.solarbiscuit.atmosphera.torrente.Torrente;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;
import com.solarbiscuit.atmosphera.torrente.style.CausticStyle;
import com.solarbiscuit.atmosphera.torrente.style.Styles;
import com.solarbiscuit.atmosphera.torrente.style.WaterStyle;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;

/**
 * 0.7.0 (T-16): the caustic pattern, drawn once a frame into a small tiling texture that solid and cutout terrain read
 * instead of working out the moving Voronoi cells for every pixel under water (the cells were 0.15-0.30 ms of the solid
 * pass at 1440p; the map is drawn once, for {@value #SIZE}x{@value #SIZE} texels).
 * <p>
 * The map holds a tile of {@value #CELLS}x{@value #CELLS} cells, 16 texels a cell: r the first layer's brightness, g the
 * second's, each already shaped (its top is flat, so filtering keeps the bright lines; a stored distance to the edge
 * would lose them, as its minimum is a crease). Terrain reads the first layer at {@code P / CELLS} and the second at
 * {@code (P * 1.37 + offset) / CELLS}, so on HIGH the two tiles never line up. Every rate is a whole number of cycles an
 * hour and every wave a whole number of cycles a tile, so the hourly wrap of the clock and the tile's edge hold.
 * <p>
 * 0.10.0 "Caustic styles": three patterns ({@link CausticStyle}), all drawn here, so terrain costs the same with each. The
 * map has mipmaps (thin lines shimmered far away), and a change of style, sharpness or quality redraws it while the game
 * is paused too. {@code tools/Torrente/preview/caustic_preview.py} holds the same math: change both together.
 * <p>
 * Drawn at the {@code SKY} stage, before any terrain: a fragment pass (GL 3.3), or with the dev flag
 * {@code torrente_caustic_map=compute} a compute shader (GL 4.3, D4); {@code =off} draws no caustics. The map is not
 * drawn after a frame without water on screen (lib {@code FluidSections.seenRecently}): in a dry cave it would cost
 * 0.02 ms for nothing. Terrain that shows up under water then reads the last map for one frame; before the first map, and
 * when a program or the framebuffer fails, there are no caustics (the cells per pixel that stood in for it until 0.9.7
 * are in LegacyCode/Torrente/0.9.7-caustic-cells). Voxy LOD seabeds have no caustics, so no LOD program reads it.
 */
public final class CausticMap {
    static final int SIZE = 512;
    static final int CELLS = 32;

    private static AtmosFeature feature;
    private static final PostProgram PROGRAM = new PostProgram(Torrente.LOGGER, "Torrente caustic map", "Torrente caustic map",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> "#version 330 core\n" + CausticMap.FRAG_GLSL, "u_Info");
    private static int computeProgram;
    private static int computeInfo = -1;
    private static boolean computeFailed;
    /** "frag", "compute" or "off" (dev flag torrente_caustic_map), read at the first draw. */
    private static String mode;
    private static boolean failed;
    private static int tex;
    private static int fbo;
    /** What the map was last drawn for; {@link #drawn} false: it holds nothing yet. */
    private static boolean drawn;
    private static float drawnTime;
    private static float drawnEdge;
    private static boolean drawnTwoLayers;
    private static CausticStyle drawnStyle;
    /** The smallest mipmap is 8 texels wide: half a cell a texel, an even glow. */
    private static final int MIP_LEVELS = 6;
    /**
     * Redrawn at most 60 times a world second: the cells move at most 0.6 cells a second, 0.01 a step, too little to see,
     * and at 400 frames a second the map is drawn in one frame of seven. A paused game draws it no more.
     */
    private static final float STEP = 1f / 60f;

    private CausticMap() {
    }

    static void register(AtmosFeature caustics) {
        feature = caustics;
        PostPasses.register(caustics, PostPasses.Stage.SKY, 50, "torrente_caustic_map", CausticMap::render);
        TerrainSamplers.request(caustics, "torrente_CausticTex", GL11C.GL_TEXTURE_2D, TerrainSamplers.Stage.FRAGMENT, 38,
                () -> tex);
        FrameUniforms.vec4("torrente_CausticMap", "x: 1 while the caustic map holds a pattern (0.7.0), y: 1 / cells per tile, "
                + "z: share of the second layer, w: share of the darker layer (0.10.0)", CausticMap::writeSlot);
    }

    private static void writeSlot(float[] out) {
        out[0] = drawn && feature != null && feature.isActive() ? 1f : 0f;
        out[1] = 1f / CELLS;
        boolean two = twoLayers();
        CausticStyle style = WaterFeatures.causticStyle();
        out[2] = two ? style.second : 0f;
        out[3] = two ? style.darker : 0f;
    }

    /** The second layer is drawn and read on HIGH only. */
    static boolean twoLayers() {
        return TorrenteConfig.quality.get() == TorrenteConfig.Quality.HIGH;
    }

    /** Render tick: frees the map while caustics are off or no world is shown. */
    static void update() {
        if (tex != 0 && (feature == null || !feature.isActive() || Minecraft.getInstance().level == null)) {
            releaseTarget();
        }
    }

    private static void render(PostPasses.Context ctx) {
        Minecraft mc = Minecraft.getInstance();
        if (failed || mc.level == null) {
            return;
        }
        if (mode == null) {
            mode = DevFlags.text("torrente_caustic_map", "frag");
            if ("compute".equals(mode) && GlCaps.version() < 43) {
                Torrente.LOGGER.info("[Atmosphera] Torrente caustic map: compute needs GL 4.3, drawn in a fragment pass");
                mode = "frag";
            } else if (!"compute".equals(mode) && !"frag".equals(mode) && !"off".equals(mode)) {
                Torrente.LOGGER.warn("[Atmosphera] Torrente: torrente_caustic_map={} is not frag, compute or off; using frag", mode);
                mode = "frag";
            }
        }
        if ("off".equals(mode)) {
            return;
        }
        if (!com.solarbiscuit.atmosphera.lib.mesh.FluidSections.seenRecently(AtmosClient.frame())) {
            // No water on screen last frame (lib 0.17.5): skip the map. Terrain under water that shows up this frame
            // reads the last one.
            return;
        }
        boolean compute = "compute".equals(mode) && !computeFailed;
        if (!compute && !PROGRAM.ready()) {
            return;
        }
        if (compute && computeProgram == 0 && !buildCompute()) {
            return;
        }
        if (tex == 0 && !createTarget()) {
            return;
        }
        double held = AtmosClock.overrideSeconds();
        // The clock the terrain reads (atmos_Time.y): world seconds, wrapped hourly.
        float time = (float) (!Double.isNaN(held) ? held : AtmosClock.worldSeconds(mc.level, ctx.partialTick()) % 3600.0);
        // 0.10.0 (TOR-002): this frame's style, not the last one's, and compared before the time: a style or quality picked
        // in the paused game, where the clock stands still, changed the water but not its caustics.
        WaterStyle water = Styles.active(AtmosClient.frame());
        CausticStyle style = Styles.causticStyle(water);
        float edge = style.edge(water.causticSharpness());
        boolean two = twoLayers();
        if (drawn && style == drawnStyle && edge == drawnEdge && two == drawnTwoLayers
                && Math.abs(time - drawnTime) < STEP) {
            return;
        }
        float layers = two ? 2f : 1f;
        GlStateSnapshot saved = GlStateSnapshot.save();
        try {
            GpuTimers.begin("torrente_caustic_map");
            if (compute) {
                GlCalls.useProgram(computeProgram);
                GL20C.glUniform4f(computeInfo, time, edge, layers, style.ordinal());
                GlCalls.bindImageTexture(0, tex, 0, false, 0, GL42C.GL_WRITE_ONLY, GL30C.GL_RG8);
                try {
                    GL43C.glDispatchCompute(SIZE / 8, SIZE / 8, 1);
                    // The mipmaps are made from what the shader wrote, and terrain reads it as a texture.
                    GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT | GL42C.GL_TEXTURE_UPDATE_BARRIER_BIT
                            | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);
                } finally {
                    GlCalls.bindImageTexture(0, 0, 0, false, 0, GL42C.GL_WRITE_ONLY, GL30C.GL_RG8);
                }
            } else {
                GL11C.glDisable(GL11C.GL_BLEND);
                GL11C.glDisable(GL11C.GL_DEPTH_TEST);
                GL11C.glDepthMask(false);
                GL11C.glViewport(0, 0, SIZE, SIZE);
                GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
                GlCalls.useProgram(PROGRAM.id());
                GL20C.glUniform4f(PROGRAM.u(0), time, edge, layers, style.ordinal());
                GlslPrograms.drawFullscreen();
            }
            Textures.with2D(14, tex, MIPMAPS);
            GpuTimers.end("torrente_caustic_map");
        } finally {
            saved.restore();
        }
        boolean first = !drawn;
        drawn = true;
        drawnTime = time;
        drawnEdge = edge;
        drawnTwoLayers = two;
        drawnStyle = style;
        if (first) {
            // The frame block may already hold this frame's values (Voxy writes it before the sky): say the map is there.
            FrameUniforms.rewrite("torrente_CausticMap");
        }
    }

    private static final Runnable MIPMAPS = () -> GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);

    private static boolean createTarget() {
        tex = Textures.create2D("Torrente caustic map", SIZE, SIZE, GL30C.GL_RG8, GL30C.GL_RG, GL11C.GL_UNSIGNED_BYTE,
                GL11C.GL_LINEAR, GL11C.GL_REPEAT);
        Textures.with2D(14, tex, () -> {
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, MIP_LEVELS);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR_MIPMAP_LINEAR);
            GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D); // allocates the levels
        });
        GpuResources.textureBytes(tex, SIZE * SIZE * 2L * 4L / 3L);
        if (!"compute".equals(mode) || computeFailed) {
            fbo = Textures.framebuffer("Torrente caustic map", tex);
            if (fbo == 0) {
                Torrente.LOGGER.error("[Atmosphera] Torrente caustic map is off (no caustics): its framebuffer is incomplete");
                failed = true;
                releaseTarget();
                return false;
            }
        }
        return tex != 0;
    }

    private static boolean buildCompute() {
        int shader = GL20C.glCreateShader(GL43C.GL_COMPUTE_SHADER);
        GL20C.glShaderSource(shader, "#version 430 core\n" + glsl(true));
        GL20C.glCompileShader(shader);
        if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == GL11C.GL_FALSE) {
            Torrente.LOGGER.error("[Atmosphera] Torrente caustic map compute shader did not compile, drawn in a fragment pass: {}",
                    GL20C.glGetShaderInfoLog(shader));
            GL20C.glDeleteShader(shader);
            computeFailed = true;
            releaseTarget(); // made for imageStore, without a framebuffer
            return false;
        }
        int program = GL20C.glCreateProgram();
        GL20C.glAttachShader(program, shader);
        GL20C.glLinkProgram(program);
        GL20C.glDetachShader(program, shader);
        GL20C.glDeleteShader(shader);
        if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == GL11C.GL_FALSE) {
            Torrente.LOGGER.error("[Atmosphera] Torrente caustic map compute program did not link, drawn in a fragment pass: {}",
                    GL20C.glGetProgramInfoLog(program));
            GL20C.glDeleteProgram(program);
            computeFailed = true;
            releaseTarget();
            return false;
        }
        computeProgram = GpuResources.program(program, "Torrente caustic map (compute)");
        computeInfo = GL20C.glGetUniformLocation(computeProgram, "u_Info");
        return true;
    }

    private static void releaseTarget() {
        if (fbo != 0) {
            GpuResources.deleteFramebuffer(fbo);
        }
        if (tex != 0) {
            GpuResources.deleteTexture(tex);
        }
        fbo = tex = 0;
        drawn = false;
    }

    /** Frees the programs and the map (the lib's shader reload); the next frame builds them again. */
    public static void release() {
        PROGRAM.release();
        if (computeProgram != 0) {
            GpuResources.deleteProgram(computeProgram);
            computeProgram = 0;
        }
        releaseTarget();
        failed = false;
        computeFailed = false;
        mode = null;
    }

    /** The fragment pass's source after its version line (also read by tools/common/voxy-glsl-check). */
    static final String FRAG_GLSL = glsl(false);

    /**
     * The map's source, after {@code #version}: a fragment pass, or (compute) a compute shader of 8x8 groups.
     */
    static String glsl(boolean compute) {
        String head = compute ? """
                layout(local_size_x = 8, local_size_y = 8) in;
                layout(rg8, binding = 0) uniform writeonly image2D u_Map;
                """ : """
                out vec4 fragColor;
                """;
        String main = compute ? """
                void main() {
                    ivec2 c = ivec2(gl_GlobalInvocationID.xy);
                    imageStore(u_Map, c, vec4(cm_layers(vec2(c) + 0.5), 0.0, 1.0));
                }
                """ : """
                void main() {
                    fragColor = vec4(cm_layers(gl_FragCoord.xy), 0.0, 1.0);
                }
                """;
        return head + """
                // x world seconds (atmos_Time.y), y line width (1 / style sharpness), z layers, w pattern (CausticStyle)
                uniform vec4 u_Info;
                const float CELLS = %1$d.0;
                const float TEXELS = %2$d.0;
                const float HOUR_CYCLE = 0.0017453293;
                // atmos_hash22 (AtmospheraLib), copied: two numbers in [0, 1) from an integer cell.
                vec2 cm_hash22(vec2 cell) {
                    uvec2 q = uvec2(ivec2(cell));
                    uint n = (q.x ^ (q.y << 16u)) * 0xb5d22443u;
                    n ^= n >> 16u;
                    n *= n + 0xefa75a07u;
                    return vec2(n >> 16u, (n ^ (n >> 16u)) & 0xffffu) / 65536.0;
                }
                // Moving cells, wrapped to the tile: the distances to the three nearest points, nearest first. y - x is
                // 0 on an edge between two cells, z - x is 0 where three meet.
                vec3 cm_cells(vec2 p, float rate) {
                    vec2 i = floor(p);
                    vec2 f = fract(p);
                    vec3 n = vec3(8.0);
                    for (int y = -1; y <= 1; y++) {
                        for (int x = -1; x <= 1; x++) {
                            vec2 g = vec2(x, y);
                            vec2 h = cm_hash22(mod(i + g, CELLS));
                            vec2 w = floor(rate * (0.6 + 0.5 * h) * 572.957795 + 0.5) * HOUR_CYCLE;
                            vec2 o = 0.5 + 0.38 * sin(u_Info.x * w + 6.2831853 * h);
                            vec2 r = g + o - f;
                            float d = dot(r, r);
                            if (d < n.x) {
                                n = vec3(d, n.x, n.y);
                            } else if (d < n.y) {
                                n = vec3(n.x, d, n.y);
                            } else if (d < n.z) {
                                n.z = d;
                            }
                        }
                    }
                    return sqrt(n);
                }
                // A sine with whole cycles over the tile (k) and over the hour (cycles).
                float cm_wave(vec2 p, vec2 k, float cycles) {
                    return sin(dot(p, k) * (6.2831853 / CELLS) + u_Info.x * cycles * HOUR_CYCLE);
                }
                // Bends the cells' straight edges into curves.
                vec2 cm_warp(vec2 p, float amount, float speed) {
                    return p + amount * vec2(
                            cm_wave(p, vec2(5.0, 9.0), 430.0 * speed) + 0.6 * cm_wave(p, vec2(-13.0, 7.0), 610.0 * speed),
                            cm_wave(p, vec2(8.0, -6.0), 510.0 * speed) + 0.6 * cm_wave(p, vec2(4.0, 15.0), 370.0 * speed));
                }
                float cm_layer(vec2 p, bool second) {
                    int kind = int(u_Info.w + 0.5);
                    if (kind == 1) {
                        // Naturale: threads with a faint veil, swelling and fading over a few blocks, brightest where they meet.
                        vec3 d = cm_cells(cm_warp(p, 0.24, 1.0), second ? 1.1 : 0.9);
                        float e = (d.y - d.x) / u_Info.y;
                        float swell = 0.62 + 0.38 * cm_wave(p, vec2(3.0, -4.0), 290.0) * cm_wave(p, vec2(-2.0, 5.0), 230.0);
                        float node = exp(-6.0 * (d.z - d.x));
                        return clamp(swell * (exp(-9.0 * e) + 0.35 * exp(-2.5 * e)) * (0.7 + 0.6 * node), 0.0, 1.0);
                    }
                    if (kind == 2) {
                        // Tropical: a solid line that widens into the junctions, and a soft halo.
                        vec3 d = cm_cells(cm_warp(p, 0.17, 2.0), second ? 2.0 : 1.7);
                        float e = (d.y - d.x) / u_Info.y;
                        float node = exp(-6.0 * (d.z - d.x));
                        return clamp(0.78 * (1.0 - smoothstep(0.02, 0.12 + 0.17 * node, e)) + 0.22 * exp(-5.0 * e), 0.0, 1.0);
                    }
                    // Atmosphera: the edges alone, as in every version before 0.10.0.
                    vec3 d = cm_cells(p, second ? 1.68 : 1.4);
                    return 1.0 - smoothstep(0.0, (second ? 0.2 : 0.16) * u_Info.y, d.y - d.x);
                }
                // Both layers' brightness at a texel center.
                vec2 cm_layers(vec2 texel) {
                    vec2 p = texel * (CELLS / TEXELS);
                    return vec2(cm_layer(p, false), u_Info.z > 1.5 ? cm_layer(p, true) : 0.0);
                }
                """.formatted(CELLS, SIZE) + main;
    }
}
