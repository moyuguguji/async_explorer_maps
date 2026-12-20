package com.asyncexplorermaps.locator;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

/**
 * Fast, zero-chunk-lookup, thread-safe biome preview renderer matching vanilla
 * MapItem.renderBiomePreviewMap's sepia/water coastline style while bypassing
 * BiomeManager Voronoi zoom and Level chunk lookups.
 */
public final class FastBiomePreviewRenderer {
    public static final int MAP_SIZE = 128;
    public static final int MAP_PIXELS = MAP_SIZE * MAP_SIZE;
    private static final int SURFACE_QUART_Y = QuartPos.fromBlock(64);

    private FastBiomePreviewRenderer() {
    }

    /**
     * Computes the exact grid-snapped map center coordinate matching MapItemSavedData.createFresh.
     */
    public static int snapMapCenter(double targetCoord, byte scale) {
        int span = MAP_SIZE * (1 << Mth.clamp(scale, 0, 4));
        int grid = Mth.floor((targetCoord + 64.0) / (double) span);
        return grid * span + span / 2 - 64;
    }

    /**
     * Thread-safe background computation of the 128x128 Explorer Map coastline preview buffer.
     */
    public static byte[] computePreviewColors(
            BiomeSource biomeSource,
            Climate.Sampler sampler,
            int mapCenterX,
            int mapCenterZ,
            byte scale
    ) {
        int stepBlocks = 1 << Mth.clamp(scale, 0, 4);
        int originX = mapCenterX / stepBlocks - 64;
        int originZ = mapCenterZ / stepBlocks - 64;

        boolean[] watery = new boolean[MAP_PIXELS];
        for (int pz = 0; pz < MAP_SIZE; pz++) {
            int worldZ = (originZ + pz) * stepBlocks;
            int qz = QuartPos.fromBlock(worldZ);
            int rowOffset = pz * MAP_SIZE;
            for (int px = 0; px < MAP_SIZE; px++) {
                int worldX = (originX + px) * stepBlocks;
                int qx = QuartPos.fromBlock(worldX);
                Holder<Biome> biome = biomeSource.getNoiseBiome(qx, SURFACE_QUART_Y, qz, sampler);
                watery[rowOffset + px] = biome.is(BiomeTags.WATER_ON_MAP_OUTLINES);
            }
        }

        return buildOutlineColors(watery);
    }

    /**
     * Pure pixel-art coastline builder from the 128x128 watery biome mask (matches vanilla exactly).
     */
    public static byte[] buildOutlineColors(boolean[] watery) {
        byte[] colors = new byte[MAP_PIXELS];
        for (int pz = 1; pz < MAP_SIZE - 1; pz++) {
            for (int px = 1; px < MAP_SIZE - 1; px++) {
                int waterNeighbors = 0;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if ((dz != 0 || dx != 0) && isWatery(watery, pz + dz, px + dx)) {
                            waterNeighbors++;
                        }
                    }
                }

                MapColor.Brightness brightness = MapColor.Brightness.LOWEST;
                MapColor color = MapColor.NONE;
                if (isWatery(watery, pz, px)) {
                    color = MapColor.COLOR_ORANGE;
                    if (waterNeighbors > 7 && px % 2 == 0) {
                        switch ((pz + (int) (Mth.sin((float) px) * 7.0F)) / 8 % 5) {
                            case 0, 4 -> brightness = MapColor.Brightness.LOW;
                            case 1, 3 -> brightness = MapColor.Brightness.NORMAL;
                            case 2 -> brightness = MapColor.Brightness.HIGH;
                        }
                    } else if (waterNeighbors > 7) {
                        color = MapColor.NONE;
                    } else if (waterNeighbors > 5) {
                        brightness = MapColor.Brightness.NORMAL;
                    } else if (waterNeighbors > 1) {
                        brightness = MapColor.Brightness.LOW;
                    }
                } else if (waterNeighbors > 0) {
                    color = MapColor.COLOR_BROWN;
                    if (waterNeighbors > 3) {
                        brightness = MapColor.Brightness.NORMAL;
                    } else {
                        brightness = MapColor.Brightness.LOWEST;
                    }
                }

                if (color != MapColor.NONE) {
                    colors[px + pz * MAP_SIZE] = color.getPackedId(brightness);
                }
            }
        }
        return colors;
    }

    private static boolean isWatery(boolean[] watery, int pz, int px) {
        return watery[pz * MAP_SIZE + px];
    }

    /**
     * Fast direct replacement for MapItem.renderBiomePreviewMap on an existing MapItemSavedData.
     */
    public static void renderIntoSavedData(ServerLevel level, MapItemSavedData data) {
        if (!level.dimension().equals(data.dimension)) {
            return;
        }
        BiomeSource biomeSource = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        byte[] preview = computePreviewColors(biomeSource, sampler, data.centerX, data.centerZ, data.scale);
        for (int pz = 0; pz < MAP_SIZE; pz++) {
            for (int px = 0; px < MAP_SIZE; px++) {
                byte packed = preview[px + pz * MAP_SIZE];
                if (packed != 0) {
                    data.setColor(px, pz, packed);
                }
            }
        }
    }
}
