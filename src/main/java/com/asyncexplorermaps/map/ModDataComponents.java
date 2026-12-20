package com.asyncexplorermaps.map;

import com.asyncexplorermaps.AsyncExplorerMaps;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModDataComponents {
    public static final DeferredRegister.DataComponents DATA_COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, AsyncExplorerMaps.MOD_ID);

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<PendingExplorerMapComponent>> PENDING_EXPLORER_MAP =
            DATA_COMPONENTS.registerComponentType("pending_explorer_map", builder -> builder
                    .persistent(PendingExplorerMapComponent.CODEC)
                    .networkSynchronized(PendingExplorerMapComponent.STREAM_CODEC));

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<ExplorerMapMetaComponent>> EXPLORER_MAP_META =
            DATA_COMPONENTS.registerComponentType("explorer_map_meta", builder -> builder
                    .persistent(ExplorerMapMetaComponent.CODEC)
                    .networkSynchronized(ExplorerMapMetaComponent.STREAM_CODEC));

    private ModDataComponents() {
    }
}
