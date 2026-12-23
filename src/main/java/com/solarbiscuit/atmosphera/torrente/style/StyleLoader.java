package com.solarbiscuit.atmosphera.torrente.style;

import com.solarbiscuit.atmosphera.torrente.Torrente;
import com.solarbiscuit.atmosphera.torrente.TorrenteConfig;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Loads the preset styles from {@code assets/torrente/styles/<style>.json} at every resource reload; a resource pack
 * replaces a preset by shipping the same path. Keys a file leaves out keep {@link WaterStyle#FALLBACK}.
 * See {@code atmosphera.json} for the format (named {@code unbound.json} before 0.5.0). VANILLA and CUSTOM have no file.
 */
public final class StyleLoader extends SimplePreparableReloadListener<Map<TorrenteConfig.Style, WaterStyle>> {
    @Override
    protected Map<TorrenteConfig.Style, WaterStyle> prepare(ResourceManager manager, ProfilerFiller profiler) {
        // 0.10.0: the loader asks about each style right before it reads that style's file: the name for the warning.
        TorrenteConfig.Style[] reading = new TorrenteConfig.Style[1];
        // 0.5.1: AtmospheraLib's preset loader (0.11.0).
        return com.solarbiscuit.atmosphera.lib.util.JsonPresets.load(manager, Torrente.MOD_ID, "styles",
                TorrenteConfig.Style.class,
                style -> {
                    reading[0] = style;
                    return style != TorrenteConfig.Style.CUSTOM && style != TorrenteConfig.Style.VANILLA;
                },
                json -> {
                    List<String> ignored = new ArrayList<>();
                    WaterStyle style = WaterStyle.fromJson(json, WaterStyle.FALLBACK, ignored);
                    if (!ignored.isEmpty()) {
                        Torrente.LOGGER.warn("Water style {}: ignored {} (unknown key, or a value of the wrong kind).",
                                reading[0], ignored);
                    }
                    return style;
                }, Torrente.LOGGER, "Water style");
    }

    @Override
    protected void apply(Map<TorrenteConfig.Style, WaterStyle> styles, ResourceManager manager, ProfilerFiller profiler) {
        Styles.publish(styles);
        Torrente.LOGGER.info("Loaded {} water styles.", styles.size());
    }
}
