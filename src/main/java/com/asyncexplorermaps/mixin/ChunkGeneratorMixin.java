package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.asyncexplorermaps.locator.ZeroChunkStructureLocator;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Intercepts direct ChunkGenerator.findNearestMapStructure calls (bypassing ServerLevel.findNearestMapStructure)
 * using progressive-band zero-chunk-loading seed/noise structure detection + region caching.
 */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Inject(method = "findNearestMapStructure", at = @At("HEAD"), cancellable = true)
    private void asyncExplorerMaps$fastZeroChunkGeneratorLocate(
            ServerLevel level,
            HolderSet<Structure> structureSet,
            BlockPos pos,
            int radius,
            boolean skipKnownStructures,
            CallbackInfoReturnable<Pair<BlockPos, Holder<Structure>>> cir
    ) {
        if (!AsyncExplorerMapsConfig.OPTIMIZE_CHUNK_GENERATOR_FIND_NEAREST.get()) {
            return;
        }
        Pair<BlockPos, Holder<Structure>> found = ZeroChunkStructureLocator.findNearestPair(
                level, structureSet, pos, radius, null
        );
        cir.setReturnValue(found);
    }
}
