package com.asyncexplorermaps.locator;

import com.asyncexplorermaps.AsyncExplorerMaps;
import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure seed/noise, zero-chunk-loading nearest structure locator for vanilla and modded Explorer Maps.
 *
 * Uses progressive expanding radius bands + StructurePlacement math + Structure.findValidGenerationPoint()
 * without ever calling level.getChunk(), without generating STRUCTURE_STARTS chunks, and without reading
 * region files. Supports both TagKey<Structure>, single ResourceKey<Structure>, and arbitrary HolderSet<Structure>
 * up to 2048 chunks (32,768 blocks) including Numismatic Overhaul's 1500-chunk sell_map searches.
 */
public final class ZeroChunkStructureLocator {
    public static final int MAX_RADIUS_CHUNKS = 2048;
    private static final int MAX_CACHE_ENTRIES = 2048;
    private static final int CUSTOM_PLACEMENT_MAX_CHUNK_RADIUS = 48;
    private static final int[] DEFAULT_BAND_EDGES = {48, 128, 288, 640, 1152};

    private record CacheKey(
            ResourceLocation dimension,
            String targetKey,
            int regionX,
            int regionZ,
            int radiusChunks
    ) {
    }

    public record CachedHit(BlockPos pos, @Nullable ResourceLocation structureId) {
    }

    private record CandidateEntry(ChunkPos chunkPos, List<Holder<Structure>> structures, long distSq) {
    }

    private record SearchOutcome(@Nullable Pair<BlockPos, Holder<Structure>> hit, boolean hadErrors) {
    }

    private static final Map<CacheKey, Optional<CachedHit>> RESULT_CACHE = new ConcurrentHashMap<>();

    private ZeroChunkStructureLocator() {
    }

    public static void clearCache() {
        RESULT_CACHE.clear();
    }

    public static int quantizeRegion(int chunkCoord, int regionSize) {
        int safeSize = Math.max(1, regionSize);
        return Math.floorDiv(chunkCoord, safeSize);
    }

    public static String tagCacheKey(ResourceLocation tagId) {
        return "tag:" + tagId;
    }

    public static String structureCacheKey(ResourceLocation structureId) {
        return "structure:" + structureId;
    }

    /**
     * Produces an order-independent canonical cache key for a list of target specs
     * where entries starting with '#' represent structure tags and others represent structure IDs.
     */
    public static String canonicalSpecsCacheKey(List<String> targetSpecs) {
        if (targetSpecs == null || targetSpecs.isEmpty()) {
            return "multi:";
        }
        if (targetSpecs.size() == 1) {
            String single = targetSpecs.get(0).trim();
            if (single.startsWith("#")) {
                return "tag:" + single.substring(1);
            }
            return "structure:" + single;
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (String spec : targetSpecs) {
            if (spec != null && !spec.isBlank()) {
                sorted.add(spec.trim());
            }
        }
        return "multi:" + String.join(",", sorted);
    }

    /**
     * Resolves a list of serialized target specs ("#ns:tag" or "ns:structure") into a HolderSet<Structure>.
     */
    @Nullable
    public static HolderSet<Structure> resolveSpecsToHolderSet(
            net.minecraft.core.Registry<Structure> registry,
            List<String> targetSpecs
    ) {
        if (targetSpecs == null || targetSpecs.isEmpty()) {
            return null;
        }
        if (targetSpecs.size() == 1) {
            String raw = targetSpecs.get(0).trim();
            boolean isTag = raw.startsWith("#");
            ResourceLocation rl = ResourceLocation.tryParse(isTag ? raw.substring(1) : raw);
            if (rl == null) {
                return null;
            }
            if (isTag) {
                Optional<HolderSet.Named<Structure>> named = registry.getTag(TagKey.create(Registries.STRUCTURE, rl));
                return named.filter(h -> h.size() > 0).orElse(null);
            } else {
                Optional<Holder.Reference<Structure>> holder = registry.getHolder(ResourceKey.create(Registries.STRUCTURE, rl));
                return holder.map(HolderSet::direct).orElse(null);
            }
        }

        Set<Holder<Structure>> merged = new LinkedHashSet<>();
        for (String rawSpec : targetSpecs) {
            if (rawSpec == null || rawSpec.isBlank()) {
                continue;
            }
            String raw = rawSpec.trim();
            boolean isTag = raw.startsWith("#");
            ResourceLocation rl = ResourceLocation.tryParse(isTag ? raw.substring(1) : raw);
            if (rl == null) {
                continue;
            }
            if (isTag) {
                registry.getTag(TagKey.create(Registries.STRUCTURE, rl))
                        .ifPresent(named -> named.forEach(merged::add));
            } else {
                registry.getHolder(ResourceKey.create(Registries.STRUCTURE, rl))
                        .ifPresent(merged::add);
            }
        }
        return merged.isEmpty() ? null : HolderSet.direct(new ArrayList<>(merged));
    }

    @Nullable
    public static Optional<CachedHit> getCachedHitForSpecs(
            ResourceLocation dimension,
            List<String> targetSpecs,
            BlockPos origin,
            int radiusChunks
    ) {
        return getCachedHitForSpecs(dimension, targetSpecs, origin, radiusChunks, null);
    }

    @Nullable
    public static Optional<CachedHit> getCachedHitForSpecs(
            ResourceLocation dimension,
            List<String> targetSpecs,
            BlockPos origin,
            int radiusChunks,
            @Nullable Map<ResourceLocation, Set<Long>> excludedByStructure
    ) {
        CacheKey key = makeCacheKey(dimension, canonicalSpecsCacheKey(targetSpecs), origin, radiusChunks);
        Optional<CachedHit> cached = RESULT_CACHE.get(key);
        if (cached == null) {
            return null;
        }
        if (cached.isPresent() && excludedByStructure != null && !excludedByStructure.isEmpty()) {
            CachedHit hit = cached.get();
            if (isExcluded(excludedByStructure, hit.structureId(), new ChunkPos(hit.pos()).toLong())) {
                return null;
            }
        }
        return cached;
    }

    public static boolean isExcluded(
            @Nullable Map<ResourceLocation, Set<Long>> excludedByStructure,
            @Nullable ResourceLocation structureId,
            long chunkPosLong
    ) {
        if (excludedByStructure == null || excludedByStructure.isEmpty() || structureId == null) {
            return false;
        }
        Set<Long> chunks = excludedByStructure.get(structureId);
        return chunks != null && chunks.contains(chunkPosLong);
    }

    /**
     * Thread-safe, zero-chunk-loading nearest structure search for arbitrary multi-target specs
     * (single structure, single tag, or merged structures + tags), returning both BlockPos and matched Holder.
     */
    @Nullable
    public static Pair<BlockPos, Holder<Structure>> findNearestPairForSpecs(
            ServerLevel level,
            List<String> targetSpecs,
            BlockPos origin,
            int radiusChunks,
            @Nullable AtomicBoolean cancelToken
    ) {
        return findNearestPairForSpecs(level, targetSpecs, origin, radiusChunks, null, cancelToken);
    }

    @Nullable
    public static Pair<BlockPos, Holder<Structure>> findNearestPairForSpecs(
            ServerLevel level,
            List<String> targetSpecs,
            BlockPos origin,
            int radiusChunks,
            @Nullable Map<ResourceLocation, Set<Long>> excludedByStructure,
            @Nullable AtomicBoolean cancelToken
    ) {
        if (!level.getServer().getWorldData().worldGenOptions().generateStructures()) {
            return null;
        }

        boolean hasExclusions = excludedByStructure != null && !excludedByStructure.isEmpty();
        String targetKey = canonicalSpecsCacheKey(targetSpecs);
        CacheKey cacheKey = makeCacheKey(level.dimension().location(), targetKey, origin, radiusChunks);
        Optional<CachedHit> cached = RESULT_CACHE.get(cacheKey);
        if (cached != null) {
            if (cached.isEmpty()) {
                return null;
            }
            CachedHit hit = cached.get();
            if (!hasExclusions || !isExcluded(excludedByStructure, hit.structureId(), new ChunkPos(hit.pos()).toLong())) {
                HolderSet<Structure> set = resolveSpecsToHolderSet(
                        level.registryAccess().registryOrThrow(Registries.STRUCTURE), targetSpecs
                );
                if (set != null) {
                    Holder<Structure> resolved = resolveHolderForCachedHit(level, set, hit.structureId());
                    if (resolved != null) {
                        return Pair.of(hit.pos(), resolved);
                    }
                }
            }
        }

        HolderSet<Structure> structureSet = resolveSpecsToHolderSet(
                level.registryAccess().registryOrThrow(Registries.STRUCTURE), targetSpecs
        );
        if (structureSet == null || structureSet.size() == 0) {
            if (!hasExclusions) {
                putCache(cacheKey, Optional.empty());
            }
            return null;
        }

        SearchOutcome outcome = findNearestPairUncached(
                level, structureSet, origin, radiusChunks, excludedByStructure, cancelToken
        );
        Pair<BlockPos, Holder<Structure>> found = outcome.hit();
        if (!hasExclusions && (cancelToken == null || !cancelToken.get()) && (found != null || !outcome.hadErrors())) {
            putCache(cacheKey, toCachedHit(found));
        }
        return found;
    }

    /**
     * Converts vanilla's RandomSpread cell-ring search radius into an effective chunk radius
     * ({@code requestedRadius * maxSpacing}), clamped to {@link #MAX_RADIUS_CHUNKS}.
     * Matches vanilla ChunkGenerator.findNearestMapStructure where radius=50 with spacing=32
     * (e.g. Pillager Outpost) searches 50 cell rings (1,600 chunks) rather than 50 chunks.
     */
    public static int computeEffectiveRadiusChunks(int requestedRadius, int maxSpacing) {
        int safeReq = Math.max(1, requestedRadius);
        int safeSpacing = Math.max(1, maxSpacing);
        long scaled = (long) safeReq * (long) safeSpacing;
        return (int) Math.min(MAX_RADIUS_CHUNKS, Math.max(safeReq, scaled));
    }

    /**
     * Computes the minimum Chebyshev cell ring to inspect when expanding from {@code prevBandMax}
     * to a larger Euclidean radius band, ensuring corner cells (dist up to sqrt(2) * ring * spacing)
     * are never skipped between bands.
     */
    public static int computeMinCellRing(int prevBandMax, int spacing) {
        if (prevBandMax < 0) {
            return 0;
        }
        int safeSpacing = Math.max(1, spacing);
        return Math.max(0, (int) Math.floor(prevBandMax / (safeSpacing * 1.415)) - 1);
    }

    /**
     * Computes progressive expanding search band upper-bounds up to {@code clampedRadius},
     * allowing nearby/common structures to resolve in <1ms even when radius is 1500 chunks.
     */
    public static int[] computeSearchBands(int radiusChunks) {
        int clamped = Math.max(1, Math.min(MAX_RADIUS_CHUNKS, radiusChunks));
        List<Integer> bands = new ArrayList<>(DEFAULT_BAND_EDGES.length + 1);
        for (int edge : DEFAULT_BAND_EDGES) {
            if (edge < clamped) {
                bands.add(edge);
            } else {
                break;
            }
        }
        bands.add(clamped);
        return bands.stream().mapToInt(Integer::intValue).toArray();
    }

    @Nullable
    public static Optional<BlockPos> getCached(
            ResourceLocation dimension,
            ResourceLocation tagId,
            BlockPos origin,
            int radiusChunks
    ) {
        return getCachedByKey(dimension, tagCacheKey(tagId), origin, radiusChunks);
    }

    @Nullable
    public static Optional<BlockPos> getCachedStructure(
            ResourceLocation dimension,
            ResourceLocation structureId,
            BlockPos origin,
            int radiusChunks
    ) {
        return getCachedByKey(dimension, structureCacheKey(structureId), origin, radiusChunks);
    }

    @Nullable
    private static Optional<BlockPos> getCachedByKey(
            ResourceLocation dimension,
            String targetKey,
            BlockPos origin,
            int radiusChunks
    ) {
        CacheKey key = makeCacheKey(dimension, targetKey, origin, radiusChunks);
        Optional<CachedHit> cached = RESULT_CACHE.get(key);
        if (cached == null) {
            return null;
        }
        return cached.map(CachedHit::pos);
    }

    private static CacheKey makeCacheKey(
            ResourceLocation dimension,
            String targetKey,
            BlockPos origin,
            int radiusChunks
    ) {
        int regionSize = safeRegionChunks();
        int chunkX = SectionPos.blockToSectionCoord(origin.getX());
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        return new CacheKey(
                dimension,
                targetKey,
                quantizeRegion(chunkX, regionSize),
                quantizeRegion(chunkZ, regionSize),
                Math.max(1, Math.min(MAX_RADIUS_CHUNKS, radiusChunks))
        );
    }

    private static int safeRegionChunks() {
        try {
            return AsyncExplorerMapsConfig.CACHE_REGION_CHUNKS.get();
        } catch (Throwable ignored) {
            return 16;
        }
    }

    private static int safeMaxCandidateChecks() {
        try {
            return AsyncExplorerMapsConfig.MAX_CANDIDATE_CHECKS.get();
        } catch (Throwable ignored) {
            return 8192;
        }
    }

    /**
     * Thread-safe, zero-chunk-loading nearest structure search for a Structure TagKey.
     */
    @Nullable
    public static BlockPos findNearest(
            ServerLevel level,
            TagKey<Structure> structureTag,
            BlockPos origin,
            int radiusChunks,
            @Nullable AtomicBoolean cancelToken
    ) {
        if (!level.getServer().getWorldData().worldGenOptions().generateStructures()) {
            return null;
        }

        CacheKey cacheKey = makeCacheKey(level.dimension().location(), tagCacheKey(structureTag.location()), origin, radiusChunks);
        Optional<CachedHit> cached = RESULT_CACHE.get(cacheKey);
        if (cached != null) {
            return cached.map(CachedHit::pos).orElse(null);
        }

        Optional<HolderSet.Named<Structure>> tagOpt = level.registryAccess()
                .registryOrThrow(Registries.STRUCTURE)
                .getTag(structureTag);
        if (tagOpt.isEmpty() || tagOpt.get().size() == 0) {
            putCache(cacheKey, Optional.empty());
            return null;
        }

        SearchOutcome outcome = findNearestPairUncached(level, tagOpt.get(), origin, radiusChunks, null, cancelToken);
        Pair<BlockPos, Holder<Structure>> found = outcome.hit();
        if ((cancelToken == null || !cancelToken.get()) && (found != null || !outcome.hadErrors())) {
            putCache(cacheKey, toCachedHit(found));
        }
        return found != null ? found.getFirst() : null;
    }

    /**
     * Thread-safe, zero-chunk-loading nearest structure search for a single ResourceKey<Structure>
     * (used by Numismatic Overhaul SellMapAdapter and single-structure explorer maps).
     */
    @Nullable
    public static BlockPos findNearestStructure(
            ServerLevel level,
            ResourceKey<Structure> structureKey,
            BlockPos origin,
            int radiusChunks,
            @Nullable AtomicBoolean cancelToken
    ) {
        if (!level.getServer().getWorldData().worldGenOptions().generateStructures()) {
            return null;
        }

        CacheKey cacheKey = makeCacheKey(level.dimension().location(), structureCacheKey(structureKey.location()), origin, radiusChunks);
        Optional<CachedHit> cached = RESULT_CACHE.get(cacheKey);
        if (cached != null) {
            return cached.map(CachedHit::pos).orElse(null);
        }

        Optional<Holder.Reference<Structure>> holderOpt = level.registryAccess()
                .registryOrThrow(Registries.STRUCTURE)
                .getHolder(structureKey);
        if (holderOpt.isEmpty()) {
            putCache(cacheKey, Optional.empty());
            return null;
        }

        SearchOutcome outcome = findNearestPairUncached(
                level, HolderSet.direct(holderOpt.get()), origin, radiusChunks, null, cancelToken
        );
        Pair<BlockPos, Holder<Structure>> found = outcome.hit();
        if ((cancelToken == null || !cancelToken.get()) && (found != null || !outcome.hadErrors())) {
            putCache(cacheKey, toCachedHit(found));
        }
        return found != null ? found.getFirst() : null;
    }

    /**
     * Cached Pair<BlockPos, Holder<Structure>> lookup for ChunkGenerator.findNearestMapStructure.
     */
    @Nullable
    public static Pair<BlockPos, Holder<Structure>> findNearestPair(
            ServerLevel level,
            HolderSet<Structure> structureSet,
            BlockPos origin,
            int radiusChunks,
            @Nullable AtomicBoolean cancelToken
    ) {
        if (structureSet.size() == 0) {
            return null;
        }

        String targetKey = deriveHolderSetCacheKey(structureSet);
        if (targetKey != null) {
            CacheKey cacheKey = makeCacheKey(level.dimension().location(), targetKey, origin, radiusChunks);
            Optional<CachedHit> cached = RESULT_CACHE.get(cacheKey);
            if (cached != null) {
                if (cached.isEmpty()) {
                    return null;
                }
                CachedHit hit = cached.get();
                Holder<Structure> resolved = resolveHolderForCachedHit(level, structureSet, hit.structureId());
                if (resolved != null) {
                    return Pair.of(hit.pos(), resolved);
                }
            }

            SearchOutcome outcome = findNearestPairUncached(level, structureSet, origin, radiusChunks, null, cancelToken);
            Pair<BlockPos, Holder<Structure>> found = outcome.hit();
            if ((cancelToken == null || !cancelToken.get()) && (found != null || !outcome.hadErrors())) {
                putCache(cacheKey, toCachedHit(found));
            }
            return found;
        }

        return findNearestPairUncached(level, structureSet, origin, radiusChunks, null, cancelToken).hit();
    }

    @Nullable
    public static BlockPos findNearestInHolderSet(
            ServerLevel level,
            HolderSet<Structure> structureSet,
            BlockPos origin,
            int radiusChunks,
            @Nullable AtomicBoolean cancelToken
    ) {
        Pair<BlockPos, Holder<Structure>> pair = findNearestPair(level, structureSet, origin, radiusChunks, cancelToken);
        return pair != null ? pair.getFirst() : null;
    }

    @Nullable
    private static String deriveHolderSetCacheKey(HolderSet<Structure> structureSet) {
        Optional<TagKey<Structure>> tagKey = structureSet.unwrapKey();
        if (tagKey.isPresent()) {
            return tagCacheKey(tagKey.get().location());
        }
        if (structureSet.size() == 1) {
            Optional<ResourceKey<Structure>> singleKey = structureSet.get(0).unwrapKey();
            if (singleKey.isPresent()) {
                return structureCacheKey(singleKey.get().location());
            }
        }
        return null;
    }

    @Nullable
    private static Holder<Structure> resolveHolderForCachedHit(
            ServerLevel level,
            HolderSet<Structure> structureSet,
            @Nullable ResourceLocation structureId
    ) {
        if (structureId != null) {
            Optional<Holder.Reference<Structure>> ref = level.registryAccess()
                    .registryOrThrow(Registries.STRUCTURE)
                    .getHolder(ResourceKey.create(Registries.STRUCTURE, structureId));
            if (ref.isPresent()) {
                return ref.get();
            }
        }
        return structureSet.size() > 0 ? structureSet.get(0) : null;
    }

    private static Optional<CachedHit> toCachedHit(@Nullable Pair<BlockPos, Holder<Structure>> pair) {
        if (pair == null) {
            return Optional.empty();
        }
        ResourceLocation id = pair.getSecond().unwrapKey().map(ResourceKey::location).orElse(null);
        return Optional.of(new CachedHit(pair.getFirst(), id));
    }

    private static SearchOutcome findNearestPairUncached(
            ServerLevel level,
            HolderSet<Structure> structureSet,
            BlockPos origin,
            int radiusChunks,
            @Nullable Map<ResourceLocation, Set<Long>> excludedByStructure,
            @Nullable AtomicBoolean cancelToken
    ) {
        ChunkGeneratorStructureState structureState = level.getChunkSource().getGeneratorState();
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        BiomeSource biomeSource = generator.getBiomeSource();
        RandomState randomState = level.getChunkSource().randomState();
        StructureTemplateManager templateManager = level.getStructureManager();
        long seed = level.getSeed();
        var registryAccess = level.registryAccess();

        Map<StructurePlacement, List<Holder<Structure>>> byPlacement = new LinkedHashMap<>();
        int maxSpacing = 1;
        for (Holder<Structure> holder : structureSet) {
            for (StructurePlacement placement : structureState.getPlacementsForStructure(holder)) {
                byPlacement.computeIfAbsent(placement, k -> new ArrayList<>()).add(holder);
                if (placement instanceof RandomSpreadStructurePlacement spread) {
                    maxSpacing = Math.max(maxSpacing, Math.max(1, spread.spacing()));
                }
            }
        }
        if (byPlacement.isEmpty()) {
            return new SearchOutcome(null, false);
        }

        boolean hasExclusions = excludedByStructure != null && !excludedByStructure.isEmpty();
        int centerChunkX = SectionPos.blockToSectionCoord(origin.getX());
        int centerChunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        int effectiveRadiusChunks = computeEffectiveRadiusChunks(radiusChunks, maxSpacing);
        int[] bands = computeSearchBands(effectiveRadiusChunks);
        int maxChecks = safeMaxCandidateChecks();
        int checked = 0;

        Set<Long> visitedChunks = new HashSet<>();
        AtomicBoolean encounteredError = new AtomicBoolean(false);
        int prevBandMax = -1;

        for (int bandMax : bands) {
            if (isCancelled(cancelToken, level) || checked >= maxChecks) {
                return new SearchOutcome(null, encounteredError.get());
            }

            List<CandidateEntry> bandCandidates = collectBandCandidatesSorted(
                    byPlacement,
                    structureState,
                    seed,
                    centerChunkX,
                    centerChunkZ,
                    radiusChunks,
                    prevBandMax,
                    bandMax,
                    visitedChunks,
                    cancelToken
            );
            prevBandMax = bandMax;

            for (CandidateEntry candidate : bandCandidates) {
                if (isCancelled(cancelToken, level) || checked >= maxChecks) {
                    return new SearchOutcome(null, encounteredError.get());
                }

                long candidateChunkLong = candidate.chunkPos().toLong();
                boolean checkedAnyStructure = false;

                for (Holder<Structure> holder : candidate.structures()) {
                    if (isCancelled(cancelToken, level)) {
                        return new SearchOutcome(null, encounteredError.get());
                    }
                    if (hasExclusions) {
                        ResourceLocation holderId = holder.unwrapKey().map(ResourceKey::location).orElse(null);
                        if (isExcluded(excludedByStructure, holderId, candidateChunkLong)) {
                            continue;
                        }
                    }
                    checkedAnyStructure = true;
                    BlockPos pos = checkCandidateWithoutLoading(
                            holder.value(),
                            registryAccess,
                            generator,
                            biomeSource,
                            randomState,
                            templateManager,
                            seed,
                            level,
                            candidate.chunkPos(),
                            encounteredError
                    );
                    if (pos != null) {
                        return new SearchOutcome(Pair.of(pos.immutable(), holder), encounteredError.get());
                    }
                }

                if (checkedAnyStructure) {
                    checked++;
                }
            }
        }

        return new SearchOutcome(null, encounteredError.get());
    }

    private static List<CandidateEntry> collectBandCandidatesSorted(
            Map<StructurePlacement, List<Holder<Structure>>> byPlacement,
            ChunkGeneratorStructureState structureState,
            long seed,
            int centerChunkX,
            int centerChunkZ,
            int requestedRadius,
            int prevBandMax,
            int bandMax,
            Set<Long> visitedChunks,
            @Nullable AtomicBoolean cancelToken
    ) {
        Map<Long, List<Holder<Structure>>> chunkToStructures = new HashMap<>();
        long minDistSq = prevBandMax < 0 ? 0L : (long) prevBandMax * (long) prevBandMax;
        long maxDistSq = (long) bandMax * (long) bandMax;

        for (Map.Entry<StructurePlacement, List<Holder<Structure>>> entry : byPlacement.entrySet()) {
            if (cancelToken != null && cancelToken.get()) {
                return List.of();
            }
            StructurePlacement placement = entry.getKey();
            List<Holder<Structure>> holders = entry.getValue();

            if (placement instanceof ConcentricRingsStructurePlacement rings) {
                if (prevBandMax < 0) {
                    List<ChunkPos> ringPositions = structureState.getRingPositionsFor(rings);
                    if (ringPositions != null) {
                        for (ChunkPos pos : ringPositions) {
                            long key = pos.toLong();
                            if (visitedChunks.add(key)) {
                                addCandidate(chunkToStructures, key, holders);
                            }
                        }
                    }
                }
            } else if (placement instanceof RandomSpreadStructurePlacement spread) {
                int spacing = Math.max(1, spread.spacing());
                int placementMaxChunks = computeEffectiveRadiusChunks(requestedRadius, spacing);
                if (prevBandMax >= placementMaxChunks) {
                    continue;
                }
                int placementBandMax = Math.min(bandMax, placementMaxChunks);
                long placementMaxDistSq = (long) placementBandMax * (long) placementBandMax;

                int centerCellX = Math.floorDiv(centerChunkX, spacing);
                int centerCellZ = Math.floorDiv(centerChunkZ, spacing);
                int minCellRing = computeMinCellRing(prevBandMax, spacing);
                int maxCellRing = Math.min(Math.max(1, requestedRadius), (placementBandMax / spacing) + 1);

                for (int ring = minCellRing; ring <= maxCellRing; ring++) {
                    if (cancelToken != null && cancelToken.get()) {
                        return List.of();
                    }
                    for (int dxCell = -ring; dxCell <= ring; dxCell++) {
                        for (int dzCell = -ring; dzCell <= ring; dzCell++) {
                            if (ring > 0 && Math.abs(dxCell) != ring && Math.abs(dzCell) != ring) {
                                continue;
                            }
                            int sampleChunkX = (centerCellX + dxCell) * spacing;
                            int sampleChunkZ = (centerCellZ + dzCell) * spacing;
                            ChunkPos potential = spread.getPotentialStructureChunk(seed, sampleChunkX, sampleChunkZ);
                            long dx = potential.x - centerChunkX;
                            long dz = potential.z - centerChunkZ;
                            long distSq = dx * dx + dz * dz;
                            if (distSq <= placementMaxDistSq && (prevBandMax < 0 || distSq > minDistSq)) {
                                long key = potential.toLong();
                                if (!visitedChunks.contains(key)
                                        && spread.isStructureChunk(structureState, potential.x, potential.z)) {
                                    addCandidate(chunkToStructures, key, holders);
                                }
                            }
                        }
                    }
                }
            } else if (prevBandMax < CUSTOM_PLACEMENT_MAX_CHUNK_RADIUS) {
                int startRing = Math.max(0, prevBandMax + 1);
                int endRing = Math.min(Math.min(bandMax, Math.max(1, requestedRadius)), CUSTOM_PLACEMENT_MAX_CHUNK_RADIUS);
                for (int ring = startRing; ring <= endRing; ring++) {
                    if (cancelToken != null && cancelToken.get()) {
                        return List.of();
                    }
                    for (int dx = -ring; dx <= ring; dx++) {
                        for (int dz = -ring; dz <= ring; dz++) {
                            if (ring > 0 && Math.abs(dx) != ring && Math.abs(dz) != ring) {
                                continue;
                            }
                            int cx = centerChunkX + dx;
                            int cz = centerChunkZ + dz;
                            long key = ChunkPos.asLong(cx, cz);
                            if (!visitedChunks.contains(key) && placement.isStructureChunk(structureState, cx, cz)) {
                                addCandidate(chunkToStructures, key, holders);
                            }
                        }
                    }
                }
            }
        }

        visitedChunks.addAll(chunkToStructures.keySet());

        List<CandidateEntry> entries = new ArrayList<>(chunkToStructures.size());
        for (Map.Entry<Long, List<Holder<Structure>>> e : chunkToStructures.entrySet()) {
            ChunkPos pos = new ChunkPos(e.getKey());
            long dx = pos.x - centerChunkX;
            long dz = pos.z - centerChunkZ;
            entries.add(new CandidateEntry(pos, e.getValue(), dx * dx + dz * dz));
        }
        entries.sort(Comparator.comparingLong(CandidateEntry::distSq));
        return entries;
    }

    private static void addCandidate(Map<Long, List<Holder<Structure>>> map, long chunkKey, List<Holder<Structure>> holders) {
        List<Holder<Structure>> list = map.computeIfAbsent(chunkKey, k -> new ArrayList<>(holders.size()));
        for (Holder<Structure> h : holders) {
            if (!list.contains(h)) {
                list.add(h);
            }
        }
    }

    @Nullable
    private static BlockPos checkCandidateWithoutLoading(
            Structure structure,
            net.minecraft.core.RegistryAccess registryAccess,
            ChunkGenerator generator,
            BiomeSource biomeSource,
            RandomState randomState,
            StructureTemplateManager templateManager,
            long seed,
            ServerLevel heightAccessor,
            ChunkPos chunkPos,
            AtomicBoolean encounteredError
    ) {
        try {
            Structure.GenerationContext ctx = new Structure.GenerationContext(
                    registryAccess,
                    generator,
                    biomeSource,
                    randomState,
                    templateManager,
                    seed,
                    chunkPos,
                    heightAccessor,
                    structure.biomes()::contains
            );
            Optional<Structure.GenerationStub> stub = structure.findValidGenerationPoint(ctx);
            return stub.map(Structure.GenerationStub::position).orElse(null);
        } catch (Throwable t) {
            if (encounteredError.compareAndSet(false, true)) {
                AsyncExplorerMaps.LOGGER.warn("Skipped candidate {} for structure due to error (suppressing empty cache): {}", chunkPos, t.getMessage());
            } else {
                AsyncExplorerMaps.LOGGER.debug("Skipped candidate {} for structure due to error: {}", chunkPos, t.getMessage());
            }
            return null;
        }
    }

    private static boolean isCancelled(@Nullable AtomicBoolean cancelToken, ServerLevel level) {
        return (cancelToken != null && cancelToken.get()) || !level.getServer().isRunning();
    }

    private static void putCache(CacheKey key, Optional<CachedHit> value) {
        if (RESULT_CACHE.size() >= MAX_CACHE_ENTRIES) {
            RESULT_CACHE.clear();
        }
        RESULT_CACHE.put(key, value);
    }
}
