package com.asyncexplorermaps;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class AsyncExplorerMapsConfig {
    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.BooleanValue ASYNC_LOOT_EXPLORER_MAPS;
    public static final ModConfigSpec.BooleanValue ASYNC_VILLAGER_EXPLORER_MAPS;
    public static final ModConfigSpec.BooleanValue ASYNC_NUMISMATIC_SELL_MAP;
    public static final ModConfigSpec.BooleanValue DEDUPLICATE_VILLAGER_MAPS;
    public static final ModConfigSpec.BooleanValue FAST_BIOME_PREVIEW;
    public static final ModConfigSpec.BooleanValue OPTIMIZE_FIND_NEAREST_MAP_STRUCTURE;
    public static final ModConfigSpec.BooleanValue OPTIMIZE_CHUNK_GENERATOR_FIND_NEAREST;
    public static final ModConfigSpec.IntValue MAX_CANDIDATE_CHECKS;
    public static final ModConfigSpec.IntValue CACHE_REGION_CHUNKS;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.push("explorer_maps");
        ASYNC_LOOT_EXPLORER_MAPS = builder
                .comment("Resolve loot chest ExplorationMapFunction asynchronously without loading chunks.")
                .define("asyncLootExplorerMaps", true);
        ASYNC_VILLAGER_EXPLORER_MAPS = builder
                .comment("Resolve Cartographer villager TreasureMapForEmeralds offers asynchronously without loading chunks.")
                .define("asyncVillagerExplorerMaps", true);
        ASYNC_NUMISMATIC_SELL_MAP = builder
                .comment("Resolve Numismatic Overhaul SellMapAdapter villager map trades asynchronously without loading chunks.")
                .define("asyncNumismaticSellMap", true);
        DEDUPLICATE_VILLAGER_MAPS = builder
                .comment("Deduplicate villager explorer map trades per player so unlocking new villagers or restocking skips already-purchased structure locations.")
                .define("deduplicateVillagerMaps", true);
        FAST_BIOME_PREVIEW = builder
                .comment("Use direct BiomeSource noise sampling instead of chunk-checked Voronoi getBiome in MapItem.renderBiomePreviewMap.")
                .define("fastBiomePreview", true);
        OPTIMIZE_FIND_NEAREST_MAP_STRUCTURE = builder
                .comment("Use zero-chunk-loading seed/noise lookup + caching for ServerLevel.findNearestMapStructure (speeds up modded explorer maps, dolphins, and /locate).")
                .define("optimizeFindNearestMapStructure", true);
        OPTIMIZE_CHUNK_GENERATOR_FIND_NEAREST = builder
                .comment("Also intercept direct ChunkGenerator.findNearestMapStructure calls with progressive zero-chunk-loading lookup + caching.")
                .define("optimizeChunkGeneratorFindNearest", true);
        MAX_CANDIDATE_CHECKS = builder
                .comment("Maximum structure placement candidates checked per search.")
                .defineInRange("maxCandidateChecks", 8192, 256, 65536);
        CACHE_REGION_CHUNKS = builder
                .comment("Region quantization size (in chunks) for caching nearest structure results.")
                .defineInRange("cacheRegionChunks", 16, 4, 64);
        builder.pop();

        SPEC = builder.build();
    }

    private AsyncExplorerMapsConfig() {
    }
}
