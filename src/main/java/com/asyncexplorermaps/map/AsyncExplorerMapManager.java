package com.asyncexplorermaps.map;

import com.asyncexplorermaps.AsyncExplorerMaps;
import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.asyncexplorermaps.locator.FastBiomePreviewRenderer;
import com.asyncexplorermaps.locator.ZeroChunkStructureLocator;
import com.mojang.datafixers.util.Pair;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.StructureTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.MapItemColor;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Orchestrates asynchronous, non-blocking Explorer Map creation for:
 * - Vanilla loot chests (ExplorationMapFunction)
 * - Vanilla Cartographer villagers (VillagerTrades.TreasureMapForEmeralds)
 * - Numismatic Overhaul Cartographer villagers (SellMapAdapter.Factory: single/tag/multi-target)
 */
public final class AsyncExplorerMapManager {
    private static final int MAX_RESOLVED_CACHE = 1024;
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);
    private static final AtomicLong SERVER_EPOCH = new AtomicLong(0L);

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "async-explorer-maps-" + THREAD_COUNTER.getAndIncrement());
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        return thread;
    });

    private record SharedSearchKey(
            ResourceLocation dimension,
            String targetKey,
            int regionX,
            int regionZ,
            int searchRadius,
            @Nullable UUID excludeForPlayer
    ) {
    }

    private static final class InFlightSearch {
        final List<PendingExplorerMapComponent> waiters = new ArrayList<>();
    }

    private record ResolvedMapResult(
            boolean found,
            @Nullable MapId mapId,
            @Nullable BlockPos targetPos,
            @Nullable ResourceLocation matchedStructureId,
            ResourceLocation decorationId,
            String displayNameKey,
            boolean useCustomName
    ) {
        static ResolvedMapResult notFound(ResourceLocation decorationId, String displayNameKey, boolean useCustomName) {
            return new ResolvedMapResult(false, null, null, null, decorationId, displayNameKey, useCustomName);
        }
    }

    private static final Object IN_FLIGHT_LOCK = new Object();
    private static final Map<SharedSearchKey, InFlightSearch> IN_FLIGHT_BY_KEY = new HashMap<>();
    private static final Map<UUID, ResolvedMapResult> RESOLVED_BY_REQUEST = new ConcurrentHashMap<>();
    private static final Set<UUID> IN_FLIGHT_REQUESTS = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, WeakReference<ItemStack>> LIVE_STACKS = new ConcurrentHashMap<>();
    private static final Map<UUID, UUID> PENDING_BUYERS = new ConcurrentHashMap<>();

    private AsyncExplorerMapManager() {
    }

    public static void onServerStopping() {
        SERVER_EPOCH.incrementAndGet();
        synchronized (IN_FLIGHT_LOCK) {
            IN_FLIGHT_BY_KEY.clear();
            IN_FLIGHT_REQUESTS.clear();
        }
        RESOLVED_BY_REQUEST.clear();
        LIVE_STACKS.clear();
        PENDING_BUYERS.clear();
        ZeroChunkStructureLocator.clearCache();
    }

    @Nullable
    public static UUID getTraderPlayerUuid(@Nullable Entity trader) {
        if (trader instanceof VillagerTracker tracker) {
            return tracker.asyncExplorerMaps$getActivePlayerUuid();
        }
        if (trader instanceof AbstractVillager av && av.getTradingPlayer() instanceof ServerPlayer sp) {
            return sp.getUUID();
        }
        return null;
    }

    /**
     * Records a purchased villager explorer map location into per-player history
     * and stores the buyer UUID on the offer for future restock refreshes.
     */
    public static void onOfferPurchased(ServerLevel level, MerchantOffer offer, UUID buyerUuid) {
        ItemStack result = offer.getResult();
        ExplorerMapMetaComponent meta = result.get(ModDataComponents.EXPLORER_MAP_META.get());
        if (meta == null) {
            return;
        }
        result.set(ModDataComponents.EXPLORER_MAP_META.get(), meta.withLastBuyer(buyerUuid));

        if (!AsyncExplorerMapsConfig.DEDUPLICATE_VILLAGER_MAPS.get()) {
            return;
        }

        if (meta.matchedStructureId().isPresent() && meta.matchedPos().isPresent()) {
            ExplorerMapHistorySavedData.get(level).record(
                    buyerUuid,
                    level.dimension().location(),
                    meta.matchedStructureId().get(),
                    meta.matchedPos().get()
            );
            return;
        }

        PendingExplorerMapComponent pending = result.get(ModDataComponents.PENDING_EXPLORER_MAP.get());
        if (pending != null) {
            ResolvedMapResult resolved = RESOLVED_BY_REQUEST.get(pending.requestId());
            if (resolved != null && resolved.found() && resolved.matchedStructureId() != null && resolved.targetPos() != null) {
                ExplorerMapHistorySavedData.get(level).record(
                        buyerUuid,
                        level.dimension().location(),
                        resolved.matchedStructureId(),
                        resolved.targetPos()
                );
            } else {
                PENDING_BUYERS.put(pending.requestId(), buyerUuid);
            }
        }
    }

    /**
     * Re-rolls a used explorer map MerchantOffer on villager restock so the next offer
     * points to the next closest unvisited structure for that player.
     */
    @Nullable
    public static MerchantOffer refreshOfferOnRestock(
            ServerLevel level,
            MerchantOffer oldOffer,
            BlockPos origin,
            @Nullable UUID fallbackPlayerUuid
    ) {
        if (!AsyncExplorerMapsConfig.DEDUPLICATE_VILLAGER_MAPS.get()) {
            return null;
        }
        ExplorerMapMetaComponent meta = oldOffer.getResult().get(ModDataComponents.EXPLORER_MAP_META.get());
        if (meta == null) {
            return null;
        }
        UUID playerUuid = meta.lastBuyerUuid().orElse(fallbackPlayerUuid);
        List<String> specs = meta.targetSpecs();
        if (specs == null || specs.isEmpty()) {
            specs = List.of(meta.singleStructure() ? meta.destinationId().toString() : ("#" + meta.destinationId()));
        }

        Holder<MapDecorationType> decoration = resolveDecorationHolder(meta.decorationId());
        ItemStack newStack = createAsyncExplorerMapForSpecs(
                level,
                specs,
                meta.destinationId(),
                meta.singleStructure(),
                decoration,
                meta.autoDecoration(),
                meta.zoom(),
                meta.searchRadius(),
                origin,
                meta.skipKnown(),
                meta.displayNameKey(),
                meta.autoDisplayName(),
                meta.useCustomName(),
                true,
                playerUuid
        );
        if (newStack.isEmpty()) {
            return null;
        }

        ExplorerMapMetaComponent newMeta = newStack.get(ModDataComponents.EXPLORER_MAP_META.get());
        if (newMeta != null && playerUuid != null) {
            newStack.set(ModDataComponents.EXPLORER_MAP_META.get(), newMeta.withLastBuyer(playerUuid));
        }

        MerchantOffer replacement = new MerchantOffer(
                oldOffer.getItemCostA(),
                oldOffer.getItemCostB(),
                newStack,
                0,
                oldOffer.getMaxUses(),
                oldOffer.getXp(),
                oldOffer.getPriceMultiplier(),
                oldOffer.getDemand()
        );
        replacement.setSpecialPriceDiff(oldOffer.getSpecialPriceDiff());
        return replacement;
    }

    /**
     * Async Explorer Map targeting a TagKey<Structure> (vanilla chest loot & Cartographer trades).
     */
    public static ItemStack createAsyncExplorerMap(
            ServerLevel level,
            TagKey<Structure> destination,
            Holder<MapDecorationType> decoration,
            byte zoom,
            int searchRadius,
            BlockPos origin,
            boolean skipKnown,
            String displayNameKey
    ) {
        return createAsyncExplorerMap(level, destination, decoration, zoom, searchRadius, origin, skipKnown, displayNameKey, false, null);
    }

    public static ItemStack createAsyncExplorerMap(
            ServerLevel level,
            TagKey<Structure> destination,
            Holder<MapDecorationType> decoration,
            byte zoom,
            int searchRadius,
            BlockPos origin,
            boolean skipKnown,
            String displayNameKey,
            boolean trackForVillagerDedup,
            @Nullable UUID excludeForPlayer
    ) {
        return createAsyncExplorerMapForSpecs(
                level,
                List.of("#" + destination.location()),
                destination.location(),
                false,
                decoration,
                false,
                zoom,
                searchRadius,
                origin,
                skipKnown,
                displayNameKey,
                false,
                false,
                trackForVillagerDedup,
                excludeForPlayer
        );
    }

    /**
     * Async Explorer Map targeting a single ResourceKey<Structure>.
     */
    public static ItemStack createAsyncExplorerMapForStructure(
            ServerLevel level,
            ResourceKey<Structure> structureKey,
            Holder<MapDecorationType> decoration,
            byte zoom,
            int searchRadius,
            BlockPos origin,
            boolean skipKnown,
            String displayNameKey,
            boolean useCustomName
    ) {
        return createAsyncExplorerMapForSpecs(
                level,
                List.of(structureKey.location().toString()),
                structureKey.location(),
                true,
                decoration,
                false,
                zoom,
                searchRadius,
                origin,
                skipKnown,
                displayNameKey,
                false,
                useCustomName
        );
    }

    /**
     * Async Explorer Map targeting arbitrary structure/tag specs (single structure, single tag, or
     * merged list of structures & tags), with optional matched-structure auto-decoration and auto-name
     * matching Numismatic Overhaul's refactored SellMapAdapter.
     */
    public static ItemStack createAsyncExplorerMapForSpecs(
            ServerLevel level,
            List<String> targetSpecs,
            ResourceLocation primaryDestinationId,
            boolean singleStructure,
            Holder<MapDecorationType> previewOrExplicitDecoration,
            boolean autoDecoration,
            byte zoom,
            int searchRadius,
            BlockPos origin,
            boolean skipKnown,
            String previewOrExplicitDisplayName,
            boolean autoDisplayName,
            boolean useCustomName
    ) {
        return createAsyncExplorerMapForSpecs(
                level, targetSpecs, primaryDestinationId, singleStructure,
                previewOrExplicitDecoration, autoDecoration, zoom, searchRadius, origin, skipKnown,
                previewOrExplicitDisplayName, autoDisplayName, useCustomName,
                false, null
        );
    }

    public static ItemStack createAsyncExplorerMapForSpecs(
            ServerLevel level,
            List<String> targetSpecs,
            ResourceLocation primaryDestinationId,
            boolean singleStructure,
            Holder<MapDecorationType> previewOrExplicitDecoration,
            boolean autoDecoration,
            byte zoom,
            int searchRadius,
            BlockPos origin,
            boolean skipKnown,
            String previewOrExplicitDisplayName,
            boolean autoDisplayName,
            boolean useCustomName,
            boolean trackForVillagerDedup,
            @Nullable UUID excludeForPlayer
    ) {
        if (targetSpecs == null || targetSpecs.isEmpty()) {
            return ItemStack.EMPTY;
        }

        List<String> immutableSpecs = List.copyOf(targetSpecs);
        String safeName = previewOrExplicitDisplayName == null ? "" : previewOrExplicitDisplayName;
        ResourceLocation explicitDecorationId = decorationHolderToId(previewOrExplicitDecoration);
        UUID effectiveExclude = (AsyncExplorerMapsConfig.DEDUPLICATE_VILLAGER_MAPS.get() && excludeForPlayer != null)
                ? excludeForPlayer
                : null;

        Map<ResourceLocation, Set<Long>> excludedByStructure = snapshotExclusionsForSpecs(level, immutableSpecs, effectiveExclude);

        // 1. Instant cache hit path (0ms)
        Optional<ZeroChunkStructureLocator.CachedHit> cached = ZeroChunkStructureLocator.getCachedHitForSpecs(
                level.dimension().location(), immutableSpecs, origin, searchRadius, excludedByStructure
        );
        if (cached != null) {
            if (cached.isPresent()) {
                ZeroChunkStructureLocator.CachedHit hit = cached.get();
                Holder<Structure> matchedHolder = resolveStructureHolder(level, hit.structureId());
                Holder<MapDecorationType> finalDec = (autoDecoration && matchedHolder != null)
                        ? resolveAutoDecoration(matchedHolder)
                        : previewOrExplicitDecoration;
                String finalName = (autoDisplayName && matchedHolder != null)
                        ? resolveAutoDisplayName(matchedHolder)
                        : safeName;
                ItemStack completed = buildCompletedMapOnMainThread(level, hit.pos(), finalDec, zoom, finalName, useCustomName, null);
                if (trackForVillagerDedup) {
                    completed.set(ModDataComponents.EXPLORER_MAP_META.get(), new ExplorerMapMetaComponent(
                            immutableSpecs, primaryDestinationId, explicitDecorationId, zoom, searchRadius,
                            skipKnown, safeName, singleStructure, useCustomName, autoDecoration, autoDisplayName,
                            Optional.ofNullable(hit.structureId()), Optional.of(hit.pos().immutable()),
                            Optional.ofNullable(effectiveExclude)
                    ));
                }
                return completed;
            }
            return ItemStack.EMPTY;
        }

        // 2. Non-blocking async path
        UUID requestId = UUID.randomUUID();
        PendingExplorerMapComponent pending = new PendingExplorerMapComponent(
                requestId,
                primaryDestinationId,
                explicitDecorationId,
                zoom,
                searchRadius,
                origin.immutable(),
                skipKnown,
                safeName,
                singleStructure,
                useCustomName,
                immutableSpecs,
                autoDecoration,
                autoDisplayName,
                Optional.ofNullable(effectiveExclude)
        );

        ItemStack stack = new ItemStack(Items.FILLED_MAP);
        stack.set(ModDataComponents.PENDING_EXPLORER_MAP.get(), pending);
        if (trackForVillagerDedup) {
            stack.set(ModDataComponents.EXPLORER_MAP_META.get(), new ExplorerMapMetaComponent(
                    immutableSpecs, primaryDestinationId, explicitDecorationId, zoom, searchRadius,
                    skipKnown, safeName, singleStructure, useCustomName, autoDecoration, autoDisplayName,
                    Optional.empty(), Optional.empty(), Optional.ofNullable(effectiveExclude)
            ));
        }
        if (previewOrExplicitDecoration.value().hasMapColor()) {
            stack.set(DataComponents.MAP_COLOR, new MapItemColor(previewOrExplicitDecoration.value().mapColor()));
        }
        applyDisplayName(stack, safeName, useCustomName);

        LIVE_STACKS.put(requestId, new WeakReference<>(stack));
        submitBackgroundResolution(level, pending, excludedByStructure);
        return stack;
    }

    @Nullable
    private static Map<ResourceLocation, Set<Long>> snapshotExclusionsForSpecs(
            ServerLevel level,
            List<String> targetSpecs,
            @Nullable UUID playerUuid
    ) {
        if (playerUuid == null || !AsyncExplorerMapsConfig.DEDUPLICATE_VILLAGER_MAPS.get()) {
            return null;
        }
        HolderSet<Structure> set = ZeroChunkStructureLocator.resolveSpecsToHolderSet(
                level.registryAccess().registryOrThrow(Registries.STRUCTURE), targetSpecs
        );
        List<ResourceLocation> ids = null;
        if (set != null && set.size() > 0) {
            ids = new ArrayList<>(set.size());
            for (Holder<Structure> holder : set) {
                holder.unwrapKey().map(ResourceKey::location).ifPresent(ids::add);
            }
        }
        return ExplorerMapHistorySavedData.get(level).snapshotExcludedChunks(
                playerUuid, level.dimension().location(), ids
        );
    }

    /**
     * Called from MapItem.inventoryTick on the server to finalize a pending Explorer Map
     * if it was moved/copied out of a chest or villager trade before async resolution completed,
     * or to resume resolution after a world save/reload.
     */
    public static void tickPendingStack(ItemStack stack, ServerLevel level) {
        PendingExplorerMapComponent pending = stack.get(ModDataComponents.PENDING_EXPLORER_MAP.get());
        if (pending == null) {
            return;
        }

        ResolvedMapResult resolved = RESOLVED_BY_REQUEST.get(pending.requestId());
        if (resolved != null) {
            applyResolvedResultToStack(stack, resolved);
            return;
        }

        if (!IN_FLIGHT_REQUESTS.contains(pending.requestId())) {
            LIVE_STACKS.put(pending.requestId(), new WeakReference<>(stack));
            Map<ResourceLocation, Set<Long>> excluded = snapshotExclusionsForSpecs(
                    level, pending.effectiveTargetSpecs(), pending.excludeForPlayer().orElse(null)
            );
            submitBackgroundResolution(level, pending, excluded);
        }
    }

    private static SharedSearchKey makeSharedSearchKey(ServerLevel level, PendingExplorerMapComponent pending) {
        int regionChunks;
        try {
            regionChunks = AsyncExplorerMapsConfig.CACHE_REGION_CHUNKS.get();
        } catch (Throwable ignored) {
            regionChunks = 16;
        }
        int chunkX = SectionPos.blockToSectionCoord(pending.originPos().getX());
        int chunkZ = SectionPos.blockToSectionCoord(pending.originPos().getZ());
        return new SharedSearchKey(
                level.dimension().location(),
                ZeroChunkStructureLocator.canonicalSpecsCacheKey(pending.effectiveTargetSpecs()),
                ZeroChunkStructureLocator.quantizeRegion(chunkX, regionChunks),
                ZeroChunkStructureLocator.quantizeRegion(chunkZ, regionChunks),
                Math.max(1, Math.min(ZeroChunkStructureLocator.MAX_RADIUS_CHUNKS, pending.searchRadius())),
                pending.excludeForPlayer().orElse(null)
        );
    }

    private static void submitBackgroundResolution(
            ServerLevel level,
            PendingExplorerMapComponent pending,
            @Nullable Map<ResourceLocation, Set<Long>> excludedByStructure
    ) {
        SharedSearchKey searchKey = makeSharedSearchKey(level, pending);
        InFlightSearch search;
        synchronized (IN_FLIGHT_LOCK) {
            if (!IN_FLIGHT_REQUESTS.add(pending.requestId())) {
                return;
            }
            InFlightSearch existing = IN_FLIGHT_BY_KEY.get(searchKey);
            if (existing != null) {
                existing.waiters.add(pending);
                return;
            }
            search = new InFlightSearch();
            search.waiters.add(pending);
            IN_FLIGHT_BY_KEY.put(searchKey, search);
        }

        long epoch = SERVER_EPOCH.get();
        BiomeSource biomeSource = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        List<String> specs = pending.effectiveTargetSpecs();

        EXECUTOR.execute(() -> {
            AtomicBoolean cancel = new AtomicBoolean(false);
            boolean scheduledMainThread = false;
            try {
                if (SERVER_EPOCH.get() != epoch || !level.getServer().isRunning()) {
                    return;
                }

                Pair<BlockPos, Holder<Structure>> foundPair = ZeroChunkStructureLocator.findNearestPairForSpecs(
                        level, specs, pending.originPos(), pending.searchRadius(), excludedByStructure, cancel
                );

                if (SERVER_EPOCH.get() != epoch || !level.getServer().isRunning()) {
                    return;
                }

                BlockPos foundPos = foundPair != null ? foundPair.getFirst() : null;
                Holder<Structure> matchedStructure = foundPair != null ? foundPair.getSecond() : null;
                ResourceLocation matchedStructureId = matchedStructure != null
                        ? matchedStructure.unwrapKey().map(ResourceKey::location).orElse(null)
                        : null;

                // Precompute biome preview colors once per unique zoom across all coalesced waiters
                Map<Byte, byte[]> previewsByZoom = new HashMap<>();
                if (foundPos != null) {
                    List<PendingExplorerMapComponent> snapshotWaiters;
                    synchronized (IN_FLIGHT_LOCK) {
                        snapshotWaiters = List.copyOf(search.waiters);
                    }
                    for (PendingExplorerMapComponent waiter : snapshotWaiters) {
                        byte z = waiter.zoom();
                        previewsByZoom.computeIfAbsent(z, zoomKey -> {
                            int centerX = FastBiomePreviewRenderer.snapMapCenter(foundPos.getX(), zoomKey);
                            int centerZ = FastBiomePreviewRenderer.snapMapCenter(foundPos.getZ(), zoomKey);
                            return FastBiomePreviewRenderer.computePreviewColors(
                                    biomeSource, sampler, centerX, centerZ, zoomKey
                            );
                        });
                    }
                }

                final BlockPos finalFound = foundPos;
                final Holder<Structure> finalMatchedStructure = matchedStructure;
                final ResourceLocation finalMatchedId = matchedStructureId;
                scheduledMainThread = true;
                level.getServer().execute(() -> {
                    List<PendingExplorerMapComponent> allWaiters = detachInFlightSearch(searchKey, search);
                    if (SERVER_EPOCH.get() != epoch) {
                        return;
                    }
                    completeGroupOnMainThread(level, allWaiters, finalFound, finalMatchedStructure, finalMatchedId, previewsByZoom);
                });
            } catch (Throwable t) {
                AsyncExplorerMaps.LOGGER.warn("Failed to asynchronously resolve Explorer Map for {}", specs, t);
            } finally {
                if (!scheduledMainThread) {
                    detachInFlightSearch(searchKey, search);
                }
            }
        });
    }

    private static List<PendingExplorerMapComponent> detachInFlightSearch(SharedSearchKey key, InFlightSearch search) {
        synchronized (IN_FLIGHT_LOCK) {
            IN_FLIGHT_BY_KEY.remove(key, search);
            List<PendingExplorerMapComponent> waiters = List.copyOf(search.waiters);
            for (PendingExplorerMapComponent waiter : waiters) {
                IN_FLIGHT_REQUESTS.remove(waiter.requestId());
            }
            return waiters;
        }
    }

    private static void completeGroupOnMainThread(
            ServerLevel level,
            List<PendingExplorerMapComponent> waiters,
            @Nullable BlockPos foundPos,
            @Nullable Holder<Structure> matchedStructure,
            @Nullable ResourceLocation matchedStructureId,
            Map<Byte, byte[]> previewsByZoom
    ) {
        Map<Byte, MapId> sharedMapIdsByZoom = new HashMap<>();
        for (PendingExplorerMapComponent waiter : waiters) {
            ResourceLocation finalDecorationId = (waiter.autoDecoration() && matchedStructure != null)
                    ? decorationHolderToId(resolveAutoDecoration(matchedStructure))
                    : waiter.decorationId();
            String finalDisplayName = (waiter.autoDisplayName() && matchedStructure != null)
                    ? resolveAutoDisplayName(matchedStructure)
                    : waiter.displayNameKey();

            MapId sharedMapId = null;
            if (foundPos != null) {
                sharedMapId = sharedMapIdsByZoom.computeIfAbsent(waiter.zoom(), zoomKey -> {
                    MapItemSavedData savedData = MapItemSavedData.createFresh(
                            foundPos.getX(),
                            foundPos.getZ(),
                            zoomKey,
                            true,
                            true,
                            level.dimension()
                    );
                    byte[] precomputedColors = previewsByZoom.get(zoomKey);
                    if (precomputedColors != null && precomputedColors.length == FastBiomePreviewRenderer.MAP_PIXELS) {
                        for (int pz = 0; pz < FastBiomePreviewRenderer.MAP_SIZE; pz++) {
                            for (int px = 0; px < FastBiomePreviewRenderer.MAP_SIZE; px++) {
                                byte packed = precomputedColors[px + pz * FastBiomePreviewRenderer.MAP_SIZE];
                                if (packed != 0) {
                                    savedData.setColor(px, pz, packed);
                                }
                            }
                        }
                    } else {
                        FastBiomePreviewRenderer.renderIntoSavedData(level, savedData);
                    }
                    MapId mapId = level.getFreeMapId();
                    level.setMapData(mapId, savedData);
                    return mapId;
                });
            }

            ResolvedMapResult result = (foundPos != null && sharedMapId != null)
                    ? new ResolvedMapResult(true, sharedMapId, foundPos, matchedStructureId, finalDecorationId, finalDisplayName, waiter.useCustomName())
                    : ResolvedMapResult.notFound(finalDecorationId, finalDisplayName, waiter.useCustomName());

            finalizeSingleWaiter(level, waiter, result);
        }
    }

    private static void finalizeSingleWaiter(
            ServerLevel level,
            PendingExplorerMapComponent pending,
            ResolvedMapResult result
    ) {
        UUID deferredBuyer = PENDING_BUYERS.remove(pending.requestId());
        if (deferredBuyer != null && result.found() && result.matchedStructureId() != null && result.targetPos() != null) {
            ExplorerMapHistorySavedData.get(level).record(
                    deferredBuyer,
                    level.dimension().location(),
                    result.matchedStructureId(),
                    result.targetPos()
            );
        }

        if (RESOLVED_BY_REQUEST.size() >= MAX_RESOLVED_CACHE) {
            RESOLVED_BY_REQUEST.clear();
        }
        RESOLVED_BY_REQUEST.put(pending.requestId(), result);

        WeakReference<ItemStack> ref = LIVE_STACKS.remove(pending.requestId());
        if (ref != null) {
            ItemStack liveStack = ref.get();
            if (liveStack != null && !liveStack.isEmpty() && liveStack.has(ModDataComponents.PENDING_EXPLORER_MAP.get())) {
                applyResolvedResultToStack(liveStack, result);
            }
        }
    }

    private static void applyResolvedResultToStack(ItemStack stack, ResolvedMapResult result) {
        stack.remove(ModDataComponents.PENDING_EXPLORER_MAP.get());
        if (result.found() && result.mapId() != null && result.targetPos() != null) {
            stack.set(DataComponents.MAP_ID, result.mapId());
            Holder<MapDecorationType> decoration = resolveDecorationHolder(result.decorationId());
            MapItemSavedData.addTargetDecoration(stack, result.targetPos(), "+", decoration);
            applyDisplayName(stack, result.displayNameKey(), result.useCustomName());

            ExplorerMapMetaComponent meta = stack.get(ModDataComponents.EXPLORER_MAP_META.get());
            if (meta != null && result.matchedStructureId() != null) {
                stack.set(ModDataComponents.EXPLORER_MAP_META.get(),
                        meta.withResolved(result.matchedStructureId(), result.targetPos()));
            }
        } else {
            Component notFound = Component.translatable("item.async_explorer_maps.not_found").withStyle(ChatFormatting.GRAY);
            if (result.useCustomName()) {
                stack.set(DataComponents.CUSTOM_NAME, notFound);
            } else {
                stack.set(DataComponents.ITEM_NAME, notFound);
            }
        }
    }

    private static ItemStack buildCompletedMapOnMainThread(
            ServerLevel level,
            BlockPos targetPos,
            Holder<MapDecorationType> decoration,
            byte zoom,
            String displayNameKey,
            boolean useCustomName,
            @Nullable byte[] precomputedColors
    ) {
        MapItemSavedData savedData = MapItemSavedData.createFresh(
                targetPos.getX(),
                targetPos.getZ(),
                zoom,
                true,
                true,
                level.dimension()
        );
        if (precomputedColors != null && precomputedColors.length == FastBiomePreviewRenderer.MAP_PIXELS) {
            for (int pz = 0; pz < FastBiomePreviewRenderer.MAP_SIZE; pz++) {
                for (int px = 0; px < FastBiomePreviewRenderer.MAP_SIZE; px++) {
                    byte packed = precomputedColors[px + pz * FastBiomePreviewRenderer.MAP_SIZE];
                    if (packed != 0) {
                        savedData.setColor(px, pz, packed);
                    }
                }
            }
        } else {
            FastBiomePreviewRenderer.renderIntoSavedData(level, savedData);
        }

        MapId mapId = level.getFreeMapId();
        level.setMapData(mapId, savedData);

        ItemStack stack = new ItemStack(Items.FILLED_MAP);
        stack.set(DataComponents.MAP_ID, mapId);
        MapItemSavedData.addTargetDecoration(stack, targetPos, "+", decoration);
        applyDisplayName(stack, displayNameKey, useCustomName);
        return stack;
    }

    /**
     * Auto-resolves map decoration icon from a matched Structure Holder, mirroring
     * Numismatic Overhaul's SellMapAdapter$Factory#resolveDecoration.
     */
    public static Holder<MapDecorationType> resolveAutoDecoration(Holder<Structure> feature) {
        if (feature.is(StructureTags.ON_OCEAN_EXPLORER_MAPS)) return MapDecorationTypes.OCEAN_MONUMENT;
        if (feature.is(StructureTags.ON_WOODLAND_EXPLORER_MAPS)) return MapDecorationTypes.WOODLAND_MANSION;
        if (feature.is(StructureTags.ON_TREASURE_MAPS)) return MapDecorationTypes.RED_X;
        if (feature.is(StructureTags.ON_TRIAL_CHAMBERS_MAPS)) return MapDecorationTypes.TRIAL_CHAMBERS;
        if (feature.is(StructureTags.ON_JUNGLE_EXPLORER_MAPS)) return MapDecorationTypes.JUNGLE_TEMPLE;
        if (feature.is(StructureTags.ON_SWAMP_EXPLORER_MAPS)) return MapDecorationTypes.SWAMP_HUT;
        if (feature.is(StructureTags.ON_DESERT_VILLAGE_MAPS)) return MapDecorationTypes.DESERT_VILLAGE;
        if (feature.is(StructureTags.ON_PLAINS_VILLAGE_MAPS)) return MapDecorationTypes.PLAINS_VILLAGE;
        if (feature.is(StructureTags.ON_SAVANNA_VILLAGE_MAPS)) return MapDecorationTypes.SAVANNA_VILLAGE;
        if (feature.is(StructureTags.ON_SNOWY_VILLAGE_MAPS)) return MapDecorationTypes.SNOWY_VILLAGE;
        if (feature.is(StructureTags.ON_TAIGA_VILLAGE_MAPS)) return MapDecorationTypes.TAIGA_VILLAGE;
        return MapDecorationTypes.TARGET_X;
    }

    /**
     * Auto-resolves map display name translation key from a matched Structure Holder, mirroring
     * Numismatic Overhaul's SellMapAdapter$Factory#resolveDisplayName.
     */
    public static String resolveAutoDisplayName(Holder<Structure> feature) {
        if (feature.is(StructureTags.ON_OCEAN_EXPLORER_MAPS)) return "filled_map.monument";
        if (feature.is(StructureTags.ON_WOODLAND_EXPLORER_MAPS)) return "filled_map.mansion";
        if (feature.is(StructureTags.ON_TRIAL_CHAMBERS_MAPS)) return "filled_map.trial_chambers";
        if (feature.is(StructureTags.ON_JUNGLE_EXPLORER_MAPS)) return "filled_map.jungle_temple";
        if (feature.is(StructureTags.ON_SWAMP_EXPLORER_MAPS)) return "filled_map.swamp_hut";
        if (feature.is(StructureTags.ON_DESERT_VILLAGE_MAPS)) return "filled_map.village_desert";
        if (feature.is(StructureTags.ON_PLAINS_VILLAGE_MAPS)) return "filled_map.village_plains";
        if (feature.is(StructureTags.ON_SAVANNA_VILLAGE_MAPS)) return "filled_map.village_savanna";
        if (feature.is(StructureTags.ON_SNOWY_VILLAGE_MAPS)) return "filled_map.village_snowy";
        if (feature.is(StructureTags.ON_TAIGA_VILLAGE_MAPS)) return "filled_map.village_taiga";
        return feature.unwrapKey()
                .map(key -> "filled_map." + key.location().getPath().toLowerCase(Locale.ROOT))
                .orElse("filled_map.unknown");
    }

    private static void applyDisplayName(ItemStack stack, @Nullable String displayNameKey, boolean useCustomName) {
        if (displayNameKey != null && !displayNameKey.isEmpty()) {
            Component name = Component.translatable(displayNameKey);
            if (useCustomName) {
                stack.set(DataComponents.CUSTOM_NAME, name);
            } else {
                stack.set(DataComponents.ITEM_NAME, name);
            }
        }
    }

    @Nullable
    private static Holder<Structure> resolveStructureHolder(ServerLevel level, @Nullable ResourceLocation structureId) {
        if (structureId == null) {
            return null;
        }
        return level.registryAccess()
                .registryOrThrow(Registries.STRUCTURE)
                .getHolder(ResourceKey.create(Registries.STRUCTURE, structureId))
                .<Holder<Structure>>map(h -> h)
                .orElse(null);
    }

    private static ResourceLocation decorationHolderToId(Holder<MapDecorationType> holder) {
        return holder.unwrapKey()
                .map(ResourceKey::location)
                .orElse(MapDecorationTypes.RED_X.unwrapKey().map(ResourceKey::location).orElse(ResourceLocation.withDefaultNamespace("red_x")));
    }

    private static Holder<MapDecorationType> resolveDecorationHolder(ResourceLocation id) {
        return BuiltInRegistries.MAP_DECORATION_TYPE.getHolder(id)
                .<Holder<MapDecorationType>>map(h -> h)
                .orElse(MapDecorationTypes.RED_X);
    }
}
