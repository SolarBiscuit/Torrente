package com.solarbiscuit.atmosphera.torrente.water;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.client.CameraFluid;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.world.WaterColumn;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlStateSnapshot;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.PostPasses;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.torrente.Torrente;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;
import com.solarbiscuit.atmosphera.torrente.style.Styles;
import com.solarbiscuit.atmosphera.torrente.style.WaterStyle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;

/**
 * The waterline, 0.4.0 "Contact": with the eye right at the water surface the near plane cuts it, so part of the
 * screen is under water and part above. Vanilla switches the whole view at once. This pass tints the part whose
 * near-plane point lies under the surface with the style's underwater fog colour and draws a soft bright line where
 * the plane cuts it, worked out per pixel from the camera (no stencil). It runs only while the eye is within a few
 * hundredths of a block of the surface at its column, so it costs nothing the rest of the time.
 */
public final class Waterline {
    private static final float BAND = 0.12f;
    private static AtmosFeature feature;
    /** 0.5.1: the shared post-program holder (lib 0.11.0). 0.11.9: compiled on the title screen. */
    private static final PostProgram PROGRAM = new PostProgram(Torrente.LOGGER, "Torrente waterline", "Torrente waterline",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> "#version 330 core\n" + Waterline.LINE, "u_InvViewProj", "u_Surface", "u_Fog")
            .early(() -> feature != null && feature.isActive() && TorrenteConfig.waterline.get());
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();

    private Waterline() {
    }

    static void register(AtmosFeature underwater) {
        feature = underwater;
        PostPasses.register(underwater, PostPasses.Stage.AFTER_WEATHER, 20, "torrente_waterline", Waterline::render);
    }

    private static void render(PostPasses.Context ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || PROGRAM.failed() || !TorrenteConfig.waterline.get() || Minecraft.useShaderTransparency()
                || UnderwaterFog.blinded(mc)) {
            return;
        }
        // 0.10.0 (TOR-012): in lava or powder snow beside water the screen shows neither side of the line.
        FogType fluid = CameraFluid.get();
        if (fluid == FogType.LAVA || fluid == FogType.POWDER_SNOW) {
            return;
        }
        Vec3 camera = ctx.camera();
        float surface = WaterColumn.surfaceNear(level, net.minecraft.util.Mth.floor(camera.x),
                net.minecraft.util.Mth.floor(camera.y), net.minecraft.util.Mth.floor(camera.z), POS);
        if (Float.isNaN(surface) || Math.abs(camera.y - surface) > BAND) {
            return;
        }
        RenderTargets.Scene scene = RenderTargets.scene();
        if (!scene.usable() || !PROGRAM.ready()) {
            return;
        }
        WaterStyle style = Styles.active(AtmosClient.frame());
        float[] fog = style.fogColor();
        // 0.6.0: lit as the water at the eye is (it was the style's daylight colour, glowing at night and in caves).
        float light = light(level, ctx.partialTick());
        GlStateSnapshot saved = GlStateSnapshot.save();
        try {
            if (!RenderTargets.bindColorOnly(scene)) {
                return;
            }
            GlCalls.useProgram(PROGRAM.id());
            GL20C.glUniformMatrix4fv(PROGRAM.u(0), false, com.solarbiscuit.atmosphera.lib.gpu.GlScratch.mat4(ctx.invViewProjection()));
            // y: 1 with the eye under water, where vanilla already tints the view: then only the line is drawn.
            boolean under = fluid == FogType.WATER;
            GL20C.glUniform4f(PROGRAM.u(1), (float) (surface - camera.y), under ? 1f : 0f, light, 0f);
            GL20C.glUniform4f(PROGRAM.u(2), fog[0] * light, fog[1] * light, fog[2] * light, 0.35f);
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glEnable(GL11C.GL_BLEND);
            GL14C.glBlendFuncSeparate(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA, GL11C.GL_ZERO, GL11C.GL_ONE);
            GlslPrograms.drawFullscreen();
            GL11C.glDisable(GL11C.GL_BLEND);
        } finally {
            saved.restore();
        }
    }

    /** How bright the light at the eye makes things, 0.05-1: sky light by the time of day, or block light. */
    private static float light(ClientLevel level, float partial) {
        BlockPos eye = Minecraft.getInstance().gameRenderer.getMainCamera().getBlockPosition();
        float sky = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, eye) / 15f * level.getSkyDarken(partial);
        float block = level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, eye) / 15f;
        float most = Math.max(sky, block);
        return 0.05f + 0.95f * most / (4f - 3f * most); // vanilla's light curve
    }

    /** Frees the program (the lib's shader reload). */
    public static void release() {
        PROGRAM.release();
    }

    static final String LINE = """
            uniform mat4 u_InvViewProj;
            uniform vec4 u_Surface;  // x surface height relative to the camera, y 1 with the eye under water, z the light
            uniform vec4 u_Fog;      // rgb underwater fog colour, a its share
            in vec2 v_Uv;
            out vec4 fragColor;

            void main() {
                // This pixel's point on the near plane, relative to the camera, against the surface.
                vec4 near = u_InvViewProj * vec4(v_Uv * 2.0 - 1.0, -1.0, 1.0);
                vec3 p = near.xyz / near.w;
                float h = p.y - u_Surface.x;
                // In pixels from the line, so the line keeps its width whatever the near plane's distance.
                float px = h / max(fwidth(h), 1e-7);
                float under = (1.0 - smoothstep(-0.5, 0.5, px)) * (1.0 - u_Surface.y);
                float line = 1.0 - smoothstep(0.5, 2.0, abs(px));
                // 0.10.0 (TOR-004): looking straight up or down the near plane lies level with the surface, and every pixel
                // can be "on the line" at once. The line needs a plane that cuts the surface: its height must change across
                // the screen, against the size of a pixel on it (the cosine of the pitch: gone within about half a degree
                // of straight up or down, whole from about one).
                vec3 dx = dFdx(p);
                vec3 dy = dFdy(p);
                line *= smoothstep(0.008, 0.02, length(vec2(dx.y, dy.y)) / max(max(length(dx), length(dy)), 1e-12));
                vec3 col = mix(u_Fog.rgb, vec3(0.92, 0.97, 1.0) * u_Surface.z, line);
                fragColor = vec4(col, max(under * u_Fog.a, line * 0.6));
            }
            """;
}
