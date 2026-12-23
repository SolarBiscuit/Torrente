package com.solarbiscuit.atmosphera.torrente;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Torrente: water for the Atmosphera suite. Everything goes through the AtmospheraLib API: the config and options
 * tab, the features (surface shading, refraction, waves, caustics, underwater fog, reflections, ripples, puddles), their
 * vertex bits and snippets, and data-driven water styles. Client-only; on a dedicated server it does nothing: what draws
 * is in {@link TorrenteClient}, which only the client loads (0.10.0).
 */
@Mod(Torrente.MOD_ID)
public final class Torrente {
    public static final String MOD_ID = "torrente";
    public static final Logger LOGGER = LoggerFactory.getLogger("Torrente");

    public Torrente() {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            TorrenteClient.init(FMLJavaModLoadingContext.get().getModEventBus());
        } else {
            LOGGER.info("Torrente is client-only; inactive on this dedicated server.");
        }
    }
}
