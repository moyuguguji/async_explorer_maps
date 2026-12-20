package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.asyncexplorermaps.locator.ZeroChunkStructureLocator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Inject(method = "findNearestMapStructure", at = @At("HEAD"), cancellable = true)
    private void asyncExplorerMaps$fastZeroChunkLocate(
            TagKey<Structure> structureTag,
            BlockPos pos,
            int radius,
            boolean skipExistingChunks,
            CallbackInfoReturnable<BlockPos> cir
    ) {
        if (!AsyncExplorerMapsConfig.OPTIMIZE_FIND_NEAREST_MAP_STRUCTURE.get()) {
            return;
        }
        ServerLevel self = (ServerLevel) (Object) this;
        BlockPos found = ZeroChunkStructureLocator.findNearest(self, structureTag, pos, radius, null);
        cir.setReturnValue(found);
    }
}
