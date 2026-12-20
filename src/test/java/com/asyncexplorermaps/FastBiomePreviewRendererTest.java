package com.asyncexplorermaps;

import com.asyncexplorermaps.locator.FastBiomePreviewRenderer;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FastBiomePreviewRendererTest {
    @Test
    void snapMapCenterMatchesVanillaGrid() {
        // Scale 2 => span = 512; target (0, 0) snaps to grid 0 => 0 * 512 + 256 - 64 = 192
        assertEquals(192, FastBiomePreviewRenderer.snapMapCenter(0, (byte) 2));
        assertEquals(192, FastBiomePreviewRenderer.snapMapCenter(447, (byte) 2));
        assertEquals(704, FastBiomePreviewRenderer.snapMapCenter(448, (byte) 2));

        // Negative coordinate floorDiv check: -65 => grid -1 => -512 + 256 - 64 = -320
        assertEquals(-320, FastBiomePreviewRenderer.snapMapCenter(-65, (byte) 2));
    }

    @Test
    void buildOutlineColorsDrawsCoastlineBetweenLandAndWater() {
        boolean[] watery = new boolean[FastBiomePreviewRenderer.MAP_PIXELS];
        // Make a 20x20 square of water in the center of the map
        for (int z = 50; z < 70; z++) {
            for (int x = 50; x < 70; x++) {
                watery[z * FastBiomePreviewRenderer.MAP_SIZE + x] = true;
            }
        }

        byte[] colors = FastBiomePreviewRenderer.buildOutlineColors(watery);

        // Far inland land pixel stays transparent (0)
        assertEquals(0, colors[10 + 10 * 128]);

        // Land pixel adjacent to water gets brown coastline outline
        byte coastColor = colors[49 + 60 * 128];
        assertNotEquals(0, coastColor);
        assertEquals(MapColor.COLOR_BROWN.id, (coastColor & 0xFF) >> 2);

        // Water edge pixel gets orange outline
        byte waterEdgeColor = colors[50 + 60 * 128];
        assertNotEquals(0, waterEdgeColor);
        assertEquals(MapColor.COLOR_ORANGE.id, (waterEdgeColor & 0xFF) >> 2);
    }
}
