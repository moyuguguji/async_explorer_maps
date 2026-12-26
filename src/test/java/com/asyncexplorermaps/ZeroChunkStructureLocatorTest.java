package com.asyncexplorermaps;

import com.asyncexplorermaps.locator.ZeroChunkStructureLocator;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ZeroChunkStructureLocatorTest {
    @Test
    void quantizesPositiveAndNegativeChunkCoordsConsistently() {
        assertEquals(0, ZeroChunkStructureLocator.quantizeRegion(0, 16));
        assertEquals(0, ZeroChunkStructureLocator.quantizeRegion(15, 16));
        assertEquals(1, ZeroChunkStructureLocator.quantizeRegion(16, 16));
        assertEquals(-1, ZeroChunkStructureLocator.quantizeRegion(-1, 16));
        assertEquals(-1, ZeroChunkStructureLocator.quantizeRegion(-16, 16));
        assertEquals(-2, ZeroChunkStructureLocator.quantizeRegion(-17, 16));
    }

    @Test
    void computesProgressiveSearchBandsUpToRequestedRadius() {
        // Small radius fits in a single band
        assertArrayEquals(new int[]{32}, ZeroChunkStructureLocator.computeSearchBands(32));

        // Standard Cartographer radius (100 chunks)
        assertArrayEquals(new int[]{48, 100}, ZeroChunkStructureLocator.computeSearchBands(100));

        // Numismatic Overhaul SellMapAdapter radius (1500 chunks = 24,000 blocks)
        assertArrayEquals(new int[]{48, 128, 288, 640, 1152, 1500}, ZeroChunkStructureLocator.computeSearchBands(1500));

        // Clamps above MAX_RADIUS_CHUNKS
        int[] capped = ZeroChunkStructureLocator.computeSearchBands(9999);
        assertEquals(ZeroChunkStructureLocator.MAX_RADIUS_CHUNKS, capped[capped.length - 1]);
    }

    @Test
    void separatesTagAndSingleStructureCacheKeys() {
        ResourceLocation id = ResourceLocation.withDefaultNamespace("mansion");
        assertNotEquals(
                ZeroChunkStructureLocator.tagCacheKey(id),
                ZeroChunkStructureLocator.structureCacheKey(id)
        );
    }

    @Test
    void canonicalizesMultiTargetSpecsIndependentlyOfOrder() {
        assertEquals("tag:minecraft:on_ocean_explorer_maps",
                ZeroChunkStructureLocator.canonicalSpecsCacheKey(List.of("#minecraft:on_ocean_explorer_maps")));
        assertEquals("structure:minecraft:mansion",
                ZeroChunkStructureLocator.canonicalSpecsCacheKey(List.of("minecraft:mansion")));

        String keyA = ZeroChunkStructureLocator.canonicalSpecsCacheKey(
                List.of("minecraft:village_plains", "#minecraft:village", "minecraft:mansion")
        );
        String keyB = ZeroChunkStructureLocator.canonicalSpecsCacheKey(
                List.of("minecraft:mansion", "minecraft:village_plains", "#minecraft:village")
        );
        assertEquals(keyA, keyB);
        assertTrue(keyA.startsWith("multi:"));
    }

    @Test
    void cacheStartsEmptyAndClearsCleanly() {
        ZeroChunkStructureLocator.clearCache();
        assertNull(ZeroChunkStructureLocator.getCached(
                ResourceLocation.withDefaultNamespace("overworld"),
                ResourceLocation.withDefaultNamespace("on_treasure_maps"),
                BlockPos.ZERO,
                50
        ));
        assertNull(ZeroChunkStructureLocator.getCachedStructure(
                ResourceLocation.withDefaultNamespace("overworld"),
                ResourceLocation.withDefaultNamespace("mansion"),
                BlockPos.ZERO,
                1500
        ));
    }

    @Test
    void filtersExcludedStructureChunksAccurately() {
        ResourceLocation tavern = ResourceLocation.fromNamespaceAndPath("nova_structures", "tavern_plains");
        ResourceLocation mansion = ResourceLocation.withDefaultNamespace("mansion");
        long chunkA = net.minecraft.world.level.ChunkPos.asLong(10, -20);
        long chunkB = net.minecraft.world.level.ChunkPos.asLong(11, -20);

        Map<ResourceLocation, Set<Long>> excluded = Map.of(tavern, Set.of(chunkA));

        assertTrue(ZeroChunkStructureLocator.isExcluded(excluded, tavern, chunkA));
        assertFalse(ZeroChunkStructureLocator.isExcluded(excluded, tavern, chunkB));
        assertFalse(ZeroChunkStructureLocator.isExcluded(excluded, mansion, chunkA));
        assertFalse(ZeroChunkStructureLocator.isExcluded(null, tavern, chunkA));
        assertFalse(ZeroChunkStructureLocator.isExcluded(Map.of(), tavern, chunkA));
        assertFalse(ZeroChunkStructureLocator.isExcluded(excluded, null, chunkA));
    }

    @Test
    void scalesRandomSpreadSearchRadiusBySpacingMatchingVanilla() {
        // Buried treasure (spacing 1, radius 50) -> 50 chunks
        assertEquals(50, ZeroChunkStructureLocator.computeEffectiveRadiusChunks(50, 1));

        // Pillager outpost (spacing 32, default ExplorationMapFunction radius 50) -> 1600 chunks
        assertEquals(1600, ZeroChunkStructureLocator.computeEffectiveRadiusChunks(50, 32));

        // Woodland mansion (spacing 80, Cartographer radius 100) -> clamped to MAX_RADIUS_CHUNKS (2048)
        assertEquals(ZeroChunkStructureLocator.MAX_RADIUS_CHUNKS,
                ZeroChunkStructureLocator.computeEffectiveRadiusChunks(100, 80));

        // Extreme values never overflow int
        assertEquals(ZeroChunkStructureLocator.MAX_RADIUS_CHUNKS,
                ZeroChunkStructureLocator.computeEffectiveRadiusChunks(Integer.MAX_VALUE, 100));
    }

    @Test
    void minCellRingNeverSkipsCornerCellsBetweenBands() {
        // First band starts at ring 0
        assertEquals(0, ZeroChunkStructureLocator.computeMinCellRing(-1, 32));

        // For prevBandMax = 128, spacing = 16: corner cell at ring 6 has dist >= 96*sqrt(2) = 135.7 > 128,
        // so the next band MUST include ring 6 (minCellRing <= 6).
        int minRing = ZeroChunkStructureLocator.computeMinCellRing(128, 16);
        assertTrue(minRing <= 5, "Expected minCellRing <= 5 to cover ring-6 diagonal corners, got " + minRing);

        // Verify generally across several (prevBandMax, spacing) pairs that every excluded ring
        // is strictly inside prevBandMax even at its farthest corner.
        for (int prevBand : new int[]{48, 128, 288, 640, 1152}) {
            for (int spacing : new int[]{1, 8, 16, 32, 60, 80}) {
                int startRing = ZeroChunkStructureLocator.computeMinCellRing(prevBand, spacing);
                if (startRing > 0) {
                    int skippedRing = startRing - 1;
                    // Max possible Euclidean distance of any chunk inside Chebyshev ring `skippedRing`
                    double maxCornerDist = Math.hypot((skippedRing + 1) * (double) spacing, (skippedRing + 1) * (double) spacing);
                    assertTrue(maxCornerDist <= prevBand + 1e-6,
                            "Skipped ring " + skippedRing + " for prevBand=" + prevBand + ", spacing=" + spacing
                                    + " could have corner dist " + maxCornerDist);
                }
            }
        }
    }
}
