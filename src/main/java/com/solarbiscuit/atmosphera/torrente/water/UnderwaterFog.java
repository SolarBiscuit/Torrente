package com.solarbiscuit.atmosphera.torrente.water;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.luminance;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;
import com.solarbiscuit.atmosphera.torrente.style.Styles;
import com.solarbiscuit.atmosphera.torrente.style.WaterStyle;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.eventbus.api.IEventBus;

/**
 * The style's fog while the camera is in water, through Forge's fog events. They fire inside
 * {@code FogRenderer.setupColor/setupFog}, before the TAIL mixins of Atmospherics and NeoVoxy, so those still see
 * (and NeoVoxy still captures) the final values. Bathymetry's fog-distance mixin scales the distance as usual.
 */
public final class UnderwaterFog {
    static AtmosFeature feature;

    private UnderwaterFog() {
    }

    public static void register(IEventBus forgeBus) {
        forgeBus.addListener(UnderwaterFog::onFog);
        forgeBus.addListener(UnderwaterFog::onColor);
    }

    private static boolean applies(FogType type) {
        return type == FogType.WATER && feature != null && feature.isActive();
    }

    /** The camera's entity cannot see far (Blindness or Darkness). */
    static boolean blinded(Minecraft mc) {
        return mc.getCameraEntity() instanceof LivingEntity living
                && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS));
    }

    /** Distance: vanilla's (water vision, swamps) times the style and the option. Cancelled so Forge applies it. */
    private static void onFog(ViewportEvent.RenderFog event) {
        // 0.6.0: Blindness and Darkness set the distance under water too; the style stretched it.
        if (!applies(event.getType()) || blinded(Minecraft.getInstance())) {
            return;
        }
        WaterStyle style = Styles.active(AtmosClient.frame());
        float scale = style.fogDistance() * TorrenteConfig.visibility.get().floatValue();
        // 0.10.0 (TOR-006): never at or before the near distance: fog divides by the difference.
        event.setFarPlaneDistance(Math.max(event.getFarPlaneDistance() * scale, event.getNearPlaneDistance() + 0.5f));
        event.setCanceled(true);
    }

    /** Colour: towards the style colour, at the brightness vanilla computed (night, depth and effects carry over). */
    private static void onColor(ViewportEvent.ComputeFogColor event) {
        Camera camera = event.getCamera();
        if (!applies(com.solarbiscuit.atmosphera.lib.client.CameraFluid.get(camera)) || camera.getEntity() == null
                || !(camera.getEntity().level() instanceof ClientLevel level)) {
            return;
        }
        WaterStyle style = Styles.active(AtmosClient.frame());
        if (style.fogMix() <= 0f) {
            return;
        }
        // 0.5.2: the camera's own block position (it allocated a BlockPos every frame under water).
        int base = level.getBiome(camera.getBlockPosition()).value().getWaterFogColor();
        float baseLum = luminance(((base >> 16) & 255) / 255f, ((base >> 8) & 255) / 255f, (base & 255) / 255f);
        float r = event.getRed();
        float g = event.getGreen();
        float b = event.getBlue();
        float brightness = Math.min(1.5f, luminance(r, g, b) / Math.max(baseLum, 0.02f));
        float[] target = style.fogColor();
        float mix = style.fogMix();
        event.setRed(Mth.clamp(r + (target[0] * brightness - r) * mix, 0f, 1f));
        event.setGreen(Mth.clamp(g + (target[1] * brightness - g) * mix, 0f, 1f));
        event.setBlue(Mth.clamp(b + (target[2] * brightness - b) * mix, 0f, 1f));
    }
}
