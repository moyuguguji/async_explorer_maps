package com.asyncexplorermaps.map;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Implemented by Villager via Mixin to track the last interacting player UUID
 * across offer unlock, level-up (40-tick delayed), and restock cycles.
 */
public interface VillagerTracker {
    @Nullable
    UUID asyncExplorerMaps$getActivePlayerUuid();

    void asyncExplorerMaps$setLastPlayerUuid(@Nullable UUID playerUuid);
}
