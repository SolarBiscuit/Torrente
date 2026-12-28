package com.solarbiscuit.atmosphera.torrente;

import com.solarbiscuit.atmosphera.torrente.style.StyleLoader;
import com.solarbiscuit.atmosphera.torrente.water.CausticMap;
import com.solarbiscuit.atmosphera.torrente.water.Mirror;
import com.solarbiscuit.atmosphera.torrente.water.PuddleTable;
import com.solarbiscuit.atmosphera.torrente.water.Ripples;
import com.solarbiscuit.atmosphera.torrente.water.UnderwaterFog;
import com.solarbiscuit.atmosphera.torrente.water.WaterFeatures;
import com.solarbiscuit.atmosphera.torrente.water.Waterline;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;

/** 0.10.0 (TOR-024): all of Torrente, on the client only (it was in the {@code @Mod} class, which servers load too). */
final class TorrenteClient {
    private TorrenteClient() {
    }

    static void init(IEventBus modBus) {
        convertStyleNames();
        TorrenteConfig.register();
        WaterFeatures.register();
        UnderwaterFog.register(MinecraftForge.EVENT_BUS);
        // 0.3.0: /atmosphera reload shaders (and the reload key) rebuilds the reflection, ripple and waterline passes.
        com.solarbiscuit.atmosphera.lib.options.AtmosReload.register(Torrente.MOD_ID, () -> {
            Mirror.release();
            Ripples.release();
            CausticMap.release();
            Waterline.release();
        });
        // 0.6.0 (T-11): switched off as a whole in Atmosphera Home: the features stop by themselves (the library), the
        // reflection targets and the ripple grid are freed with them, and the post programs here.
        MinecraftForge.EVENT_BUS.addListener((com.solarbiscuit.atmosphera.lib.feature.ModuleToggled e) -> {
            if (e.is(Torrente.MOD_ID) && !e.enabled()) {
                Mirror.release();
                Ripples.release();
                CausticMap.release();
                Waterline.release();
            }
        });
        modBus.addListener((RegisterClientReloadListenersEvent e) -> {
            e.registerReloadListener(new StyleLoader());
            // 0.9.0: which blocks hold puddles (assets/<namespace>/puddles/*.json).
            e.registerReloadListener(new PuddleTable());
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggingIn e) ->
                PuddleTable.onLogin()); // 0.11.6
        // 0.9.0: the lists' #tag entries resolve once the server has sent its tags.
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TagsUpdatedEvent e) -> {
            if (e.getUpdateCause() == net.minecraftforge.event.TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) {
                PuddleTable.onTagsUpdated();
            }
        });
    }

    /**
     * 0.5.0 renamed the water styles. A file written before 0.5.0 (no {@code style_names} key) has its style converted
     * once, all names at the same time, before Forge reads it: VANILLA_PLUS to VANILLA, REIMAGINED to VANILLA_PLUS
     * (0.8.0: to VANILLA), AURORA to CELESTIAL, UNBOUND to ATMOSPHERA and GLIMMER to LAGOON. Forge then adds
     * {@code style_names = 2}.
     * <p>
     * 0.8.0 retired VANILLA_PLUS: a saved VANILLA_PLUS (0.5.0-0.7.x) becomes VANILLA. That second rewrite needs no marker:
     * the name it looks for no longer exists once it ran, so it never runs twice.
     */
    private static void convertStyleNames() {
        java.util.Map<String, String> names = java.util.Map.of("VANILLA_PLUS", "VANILLA", "REIMAGINED", "VANILLA",
                "AURORA", "CELESTIAL", "UNBOUND", "ATMOSPHERA", "GLIMMER", "LAGOON");
        // 0.5.1: AtmospheraLib's one-time rewrite (0.11.0).
        com.solarbiscuit.atmosphera.lib.options.ConfigMigration.Change change =
                com.solarbiscuit.atmosphera.lib.options.ConfigMigration.rewrite("torrente-client.toml", "style_names", null,
                        java.util.regex.Pattern.compile("(?m)^(\\s*style\\s*=\\s*\")([A-Za-z_]+)(\")"),
                        old -> names.get(old.toUpperCase(java.util.Locale.ROOT)), Torrente.LOGGER, "water style");
        if (change != null) {
            Torrente.LOGGER.info("Torrente 0.5.0 renamed the water styles: your style {} is now {}.", change.before(), change.after());
            return;
        }
        com.solarbiscuit.atmosphera.lib.options.ConfigMigration.Change retired =
                com.solarbiscuit.atmosphera.lib.options.ConfigMigration.rewrite("torrente-client.toml",
                        "torrente 0.8.0: no marker", null,
                        java.util.regex.Pattern.compile("(?m)^(\\s*style\\s*=\\s*\")([A-Za-z_]+)(\")"),
                        old -> "VANILLA_PLUS".equalsIgnoreCase(old) ? "VANILLA" : null, Torrente.LOGGER, "water style");
        if (retired != null) {
            Torrente.LOGGER.info("Torrente 0.8.0 retired the Vanilla Plus water style: your style is now Vanilla.");
        }
    }
}
