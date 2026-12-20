package com.asyncexplorermaps.map;

import com.asyncexplorermaps.AsyncExplorerMaps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * World-level persistent history of explorer map structures purchased per player.
 * Stored as: playerUUID -> dimensionId -> structureId -> Set<ChunkPos.toLong()>.
 *
 * Saved in the Overworld's DimensionDataStorage so all dimensions share a single
 * consistent file (data/async_explorer_maps_history.dat).
 */
public final class ExplorerMapHistorySavedData extends SavedData {
    private static final String DATA_NAME = "async_explorer_maps_history";
    private static final int MAX_CHUNKS_PER_STRUCTURE_PER_PLAYER = 4096;

    // playerUUID -> dimensionId -> structureId -> set of packed ChunkPos longs
    private final Map<UUID, Map<ResourceLocation, Map<ResourceLocation, Set<Long>>>> data = new HashMap<>();

    public ExplorerMapHistorySavedData() {
    }

    public static SavedData.Factory<ExplorerMapHistorySavedData> factory() {
        return new SavedData.Factory<>(
                ExplorerMapHistorySavedData::new,
                ExplorerMapHistorySavedData::load,
                null
        );
    }

    public static ExplorerMapHistorySavedData get(ServerLevel level) {
        ServerLevel overworld = level.getServer().overworld();
        if (overworld == null) {
            overworld = level;
        }
        return overworld.getDataStorage().computeIfAbsent(factory(), DATA_NAME);
    }

    public static ExplorerMapHistorySavedData load(CompoundTag root, HolderLookup.Provider registries) {
        ExplorerMapHistorySavedData history = new ExplorerMapHistorySavedData();
        CompoundTag playersTag = root.getCompound("players");
        for (String playerKey : playersTag.getAllKeys()) {
            UUID playerUuid;
            try {
                playerUuid = UUID.fromString(playerKey);
            } catch (IllegalArgumentException ignored) {
                AsyncExplorerMaps.LOGGER.warn("Skipping invalid player UUID in explorer map history: {}", playerKey);
                continue;
            }
            CompoundTag dimsTag = playersTag.getCompound(playerKey);
            Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim = new HashMap<>();
            for (String dimKey : dimsTag.getAllKeys()) {
                ResourceLocation dimId = ResourceLocation.tryParse(dimKey);
                if (dimId == null) continue;
                CompoundTag structsTag = dimsTag.getCompound(dimKey);
                Map<ResourceLocation, Set<Long>> byStruct = new HashMap<>();
                for (String structKey : structsTag.getAllKeys()) {
                    ResourceLocation structId = ResourceLocation.tryParse(structKey);
                    if (structId == null) continue;
                    long[] chunks = structsTag.getLongArray(structKey);
                    if (chunks.length == 0) continue;
                    Set<Long> set = new HashSet<>(chunks.length * 2);
                    for (long c : chunks) {
                        set.add(c);
                    }
                    byStruct.put(structId, set);
                }
                if (!byStruct.isEmpty()) {
                    byDim.put(dimId, byStruct);
                }
            }
            if (!byDim.isEmpty()) {
                history.data.put(playerUuid, byDim);
            }
        }
        return history;
    }

    @Override
    public CompoundTag save(CompoundTag root, HolderLookup.Provider registries) {
        CompoundTag playersTag = new CompoundTag();
        for (Map.Entry<UUID, Map<ResourceLocation, Map<ResourceLocation, Set<Long>>>> playerEntry : this.data.entrySet()) {
            CompoundTag dimsTag = new CompoundTag();
            for (Map.Entry<ResourceLocation, Map<ResourceLocation, Set<Long>>> dimEntry : playerEntry.getValue().entrySet()) {
                CompoundTag structsTag = new CompoundTag();
                for (Map.Entry<ResourceLocation, Set<Long>> structEntry : dimEntry.getValue().entrySet()) {
                    Set<Long> chunks = structEntry.getValue();
                    if (chunks.isEmpty()) continue;
                    long[] arr = new long[chunks.size()];
                    int i = 0;
                    for (Long c : chunks) {
                        arr[i++] = c;
                    }
                    structsTag.put(structEntry.getKey().toString(), new LongArrayTag(arr));
                }
                if (!structsTag.isEmpty()) {
                    dimsTag.put(dimEntry.getKey().toString(), structsTag);
                }
            }
            if (!dimsTag.isEmpty()) {
                playersTag.put(playerEntry.getKey().toString(), dimsTag);
            }
        }
        root.put("players", playersTag);
        return root;
    }

    public synchronized void record(UUID playerUuid, ResourceLocation dimension, ResourceLocation structureId, BlockPos pos) {
        recordChunk(playerUuid, dimension, structureId, new ChunkPos(pos).toLong());
    }

    public synchronized void recordChunk(UUID playerUuid, ResourceLocation dimension, ResourceLocation structureId, long chunkPosLong) {
        Set<Long> chunks = this.data
                .computeIfAbsent(playerUuid, k -> new HashMap<>())
                .computeIfAbsent(dimension, k -> new HashMap<>())
                .computeIfAbsent(structureId, k -> new HashSet<>());
        if (chunks.size() >= MAX_CHUNKS_PER_STRUCTURE_PER_PLAYER) {
            return;
        }
        if (chunks.add(chunkPosLong)) {
            setDirty();
        }
    }

    public synchronized boolean isExcluded(UUID playerUuid, ResourceLocation dimension, ResourceLocation structureId, long chunkPosLong) {
        Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim = this.data.get(playerUuid);
        if (byDim == null) return false;
        Map<ResourceLocation, Set<Long>> byStruct = byDim.get(dimension);
        if (byStruct == null) return false;
        Set<Long> chunks = byStruct.get(structureId);
        return chunks != null && chunks.contains(chunkPosLong);
    }

    /**
     * Returns a thread-safe snapshot of excluded chunk coordinates per structure ID
     * for the given player and dimension. Returns {@code null} if the player has no
     * history for any of the specified structures (fast path).
     */
    @Nullable
    public synchronized Map<ResourceLocation, Set<Long>> snapshotExcludedChunks(
            UUID playerUuid,
            ResourceLocation dimension,
            @Nullable Collection<ResourceLocation> structureIds
    ) {
        Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim = this.data.get(playerUuid);
        if (byDim == null) return null;
        Map<ResourceLocation, Set<Long>> byStruct = byDim.get(dimension);
        if (byStruct == null || byStruct.isEmpty()) return null;

        Map<ResourceLocation, Set<Long>> snapshot = null;
        if (structureIds == null) {
            for (Map.Entry<ResourceLocation, Set<Long>> e : byStruct.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    if (snapshot == null) snapshot = new HashMap<>();
                    snapshot.put(e.getKey(), Set.copyOf(e.getValue()));
                }
            }
        } else {
            for (ResourceLocation id : structureIds) {
                Set<Long> chunks = byStruct.get(id);
                if (chunks != null && !chunks.isEmpty()) {
                    if (snapshot == null) snapshot = new HashMap<>();
                    snapshot.put(id, Set.copyOf(chunks));
                }
            }
        }
        return snapshot;
    }

    public synchronized int clearPlayer(UUID playerUuid) {
        Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> removed = this.data.remove(playerUuid);
        if (removed == null) return 0;
        int count = countEntries(removed);
        if (count > 0) setDirty();
        return count;
    }

    public synchronized int clearPlayerStructure(UUID playerUuid, ResourceLocation structureId) {
        Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim = this.data.get(playerUuid);
        if (byDim == null) return 0;
        int count = 0;
        for (Map<ResourceLocation, Set<Long>> byStruct : byDim.values()) {
            Set<Long> removed = byStruct.remove(structureId);
            if (removed != null) {
                count += removed.size();
            }
        }
        byDim.entrySet().removeIf(e -> e.getValue().isEmpty());
        if (byDim.isEmpty()) {
            this.data.remove(playerUuid);
        }
        if (count > 0) setDirty();
        return count;
    }

    public synchronized int clearAll() {
        int count = 0;
        for (Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim : this.data.values()) {
            count += countEntries(byDim);
        }
        if (count > 0) {
            this.data.clear();
            setDirty();
        }
        return count;
    }

    public synchronized int countForPlayerInDimension(UUID playerUuid, ResourceLocation dimension) {
        Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim = this.data.get(playerUuid);
        if (byDim == null) return 0;
        Map<ResourceLocation, Set<Long>> byStruct = byDim.get(dimension);
        if (byStruct == null) return 0;
        int total = 0;
        for (Set<Long> chunks : byStruct.values()) {
            total += chunks.size();
        }
        return total;
    }

    public synchronized int countForPlayerTotal(UUID playerUuid) {
        Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim = this.data.get(playerUuid);
        if (byDim == null) return 0;
        return countEntries(byDim);
    }

    private static int countEntries(Map<ResourceLocation, Map<ResourceLocation, Set<Long>>> byDim) {
        int total = 0;
        for (Map<ResourceLocation, Set<Long>> byStruct : byDim.values()) {
            for (Set<Long> chunks : byStruct.values()) {
                total += chunks.size();
            }
        }
        return total;
    }
}
