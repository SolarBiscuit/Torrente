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
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11C;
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
 * second's, each already through its edge smoothstep (its top is flat, so filtering keeps the bright lines; a stored
 * distance to the edge would lose them, as its minimum is a crease). The cells are those of
 * {@code torrente_cells} with the cell index wrapped to the tile, so the pattern tiles; terrain reads the first layer
 * at {@code P / CELLS} and the second at {@code (P * 1.37 + offset) / CELLS}, as the cells were, so on HIGH the two
 * tiles never line up. Every rate is still a whole number of cycles an hour, so the hourly wrap of the clock holds.
 * <p>
 * Drawn at the {@code SKY} stage, before any terrain: a fragment pass (GL 3.3), or with the dev flag
 * {@code torrente_caustic_map=compute} a compute shader (GL 4.3, D4); {@code =off} keeps the cells per pixel. Terrain
 * falls back to the cells per pixel in any frame without a map ({@code torrente_CausticMap.x} is 0), so a failed
 * program or framebuffer only costs the time it saved. The map is not drawn after a frame without water on screen
 * (lib {@code FluidSections.seenRecently}): in a dry cave it would cost 0.02 ms for nothing. Voxy LOD seabeds have no caustics, so no LOD program reads it.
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
    private static long drawnFrame = -1;
    /** The last frame the map was current (drawn, or its clock still close enough to the world's). */
    private static long currentFrame = -1;
    private static float drawnTime;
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
        FrameUniforms.vec4("torrente_CausticMap", "x: 1 while the caustic map holds this frame's pattern (0.7.0), "
                + "y: 1 / cells per tile", CausticMap::writeSlot);
    }

    private static void writeSlot(float[] out) {
        boolean on = feature != null && feature.isActive() && tex != 0 && currentFrame >= 0
                && AtmosClient.frame() - currentFrame <= 1;
        out[0] = on ? 1f : 0f;
        out[1] = 1f / CELLS;
        out[2] = 0f;
        out[3] = 0f;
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
            }
        }
        if ("off".equals(mode)) {
            return;
        }
        if (!com.solarbiscuit.atmosphera.lib.mesh.FluidSections.seenRecently(AtmosClient.frame())) {
            // No water on screen last frame (lib 0.17.5): skip the map. Terrain under water that shows up this frame
            // works its cells out per pixel until the next frame draws the map, so nothing shows the skip.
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
        boolean stale = currentFrame < 0 || AtmosClient.frame() - currentFrame > 1;
        if (!stale && Math.abs(time - drawnTime) < STEP) {
            currentFrame = AtmosClient.frame();
            return;
        }
        float edge = 1f / Math.max(WaterFeatures.causticSharpness(), 0.25f);
        // The second layer is read on HIGH only (torrente_Caustics.w).
        float layers = com.solarbiscuit.atmosphera.torrente.TorrenteConfig.quality.get()
                == com.solarbiscuit.atmosphera.torrente.TorrenteConfig.Quality.HIGH ? 2f : 1f;
        GlStateSnapshot saved = GlStateSnapshot.save();
        try {
            GpuTimers.begin("torrente_caustic_map");
            if (compute) {
                GlCalls.useProgram(computeProgram);
                GL20C.glUniform4f(computeInfo, time, edge, layers, 0f);
                GL42C.glBindImageTexture(0, tex, 0, false, 0, GL42C.GL_WRITE_ONLY, GL30C.GL_RG8);
                GL43C.glDispatchCompute(SIZE / 8, SIZE / 8, 1);
                GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
                GL42C.glBindImageTexture(0, 0, 0, false, 0, GL42C.GL_WRITE_ONLY, GL30C.GL_RG8);
            } else {
                GL11C.glDisable(GL11C.GL_BLEND);
                GL11C.glDisable(GL11C.GL_DEPTH_TEST);
                GL11C.glDepthMask(false);
                GL11C.glViewport(0, 0, SIZE, SIZE);
                GlCalls.bindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
                GlCalls.useProgram(PROGRAM.id());
                GL20C.glUniform4f(PROGRAM.u(0), time, edge, layers, 0f);
                GlslPrograms.drawFullscreen();
            }
            GpuTimers.end("torrente_caustic_map");
        } finally {
            saved.restore();
        }
        drawnFrame = currentFrame = AtmosClient.frame();
        drawnTime = time;
        if (stale) {
            // The frame block may already hold this frame's values (Voxy writes it before the sky): say the map is there.
            FrameUniforms.rewrite("torrente_CausticMap");
        }
    }

    private static boolean createTarget() {
        tex = Textures.create2D("Torrente caustic map", SIZE, SIZE, GL30C.GL_RG8, GL30C.GL_RG, GL11C.GL_UNSIGNED_BYTE,
                GL11C.GL_LINEAR, GL11C.GL_REPEAT);
        if (!"compute".equals(mode) || computeFailed) {
            fbo = Textures.framebuffer("Torrente caustic map", tex);
            if (fbo == 0) {
                Torrente.LOGGER.error("[Atmosphera] Torrente caustic map is off (caustics worked out per pixel): its framebuffer is incomplete");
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
        drawnFrame = currentFrame = -1;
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
     * The map's source, after {@code #version}: a fragment pass, or (compute) a compute shader of 8x8 groups. The cells
     * are {@code torrente_cells} (WaterGlsl) with the cell index wrapped to the tile; keep the two alike.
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
                uniform vec4 u_Info; // x world seconds (atmos_Time.y), y edge width scale (1 / style sharpness), z layers
                const float CELLS = %1$d.0;
                const float TEXELS = %2$d.0;
                const float HOUR_CYCLE = 0.0017453293;
                // atmos_hash22 (AtmospheraLib), copied: two numbers in [0, 1) from an integer cell.
                vec2 cm_hash22(vec2 cell) {
                    uvec2 q = uvec2(ivec2(cell)) * uvec2(1597334673u, 3812015801u);
                    uint n = (q.x ^ q.y) * 1597334673u;
                    return vec2(uvec2(n, n * 0x2c1b3c6du) >> 8u) / 16777216.0;
                }
                // torrente_cells with the cell wrapped to the tile: distance to the nearest edge between cells.
                float cm_cells(vec2 p, float rate) {
                    vec2 i = floor(p);
                    vec2 f = fract(p);
                    float d1 = 8.0;
                    float d2 = 8.0;
                    for (int y = -1; y <= 1; y++) {
                        for (int x = -1; x <= 1; x++) {
                            vec2 g = vec2(x, y);
                            vec2 h = cm_hash22(mod(i + g, CELLS));
                            vec2 w = floor(rate * (0.6 + 0.5 * h) * 572.957795 + 0.5) * HOUR_CYCLE;
                            vec2 o = 0.5 + 0.38 * sin(u_Info.x * w + 6.2831853 * h);
                            vec2 r = g + o - f;
                            float d = dot(r, r);
                            if (d < d1) {
                                d2 = d1;
                                d1 = d;
                            } else if (d < d2) {
                                d2 = d;
                            }
                        }
                    }
                    return sqrt(d2) - sqrt(d1);
                }
                // Both layers' brightness at a texel center (as torrente_causticAt shaped them).
                vec2 cm_layers(vec2 texel) {
                    vec2 p = texel * (CELLS / TEXELS);
                    float a = 1.0 - smoothstep(0.0, 0.16 * u_Info.y, cm_cells(p, 1.4));
                    float b = u_Info.z > 1.5 ? 1.0 - smoothstep(0.0, 0.2 * u_Info.y, cm_cells(p, 1.68)) : 0.0;
                    return vec2(a, b);
                }
                """.formatted(CELLS, SIZE) + main;
    }
}
