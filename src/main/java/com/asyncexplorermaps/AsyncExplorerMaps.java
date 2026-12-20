package com.asyncexplorermaps;

import com.asyncexplorermaps.command.AsyncExplorerMapsCommands;
import com.asyncexplorermaps.map.AsyncExplorerMapManager;
import com.asyncexplorermaps.map.ModDataComponents;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(AsyncExplorerMaps.MOD_ID)
public final class AsyncExplorerMaps {
    public static final String MOD_ID = "async_explorer_maps";
    public static final Logger LOGGER = LoggerFactory.getLogger("AsyncExplorerMaps");

    public AsyncExplorerMaps(IEventBus modEventBus, ModContainer modContainer) {
        ModDataComponents.DATA_COMPONENTS.register(modEventBus);
        modContainer.registerConfig(ModConfig.Type.COMMON, AsyncExplorerMapsConfig.SPEC);

        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, event -> AsyncExplorerMapManager.onServerStopping());
        NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent.class, event -> AsyncExplorerMapsCommands.register(event.getDispatcher()));
    }
}
