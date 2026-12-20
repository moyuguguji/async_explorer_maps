package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.asyncexplorermaps.map.AsyncExplorerMapManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ExplorationMapFunction.class)
public abstract class ExplorationMapFunctionMixin {
    @Shadow
    @Final
    private TagKey<Structure> destination;

    @Shadow
    @Final
    private Holder<MapDecorationType> mapDecoration;

    @Shadow
    @Final
    private byte zoom;

    @Shadow
    @Final
    private int searchRadius;

    @Shadow
    @Final
    private boolean skipKnownStructures;

    @Inject(method = "run", at = @At("HEAD"), cancellable = true)
    private void asyncExplorerMaps$runAsync(ItemStack stack, LootContext context, CallbackInfoReturnable<ItemStack> cir) {
        if (!AsyncExplorerMapsConfig.ASYNC_LOOT_EXPLORER_MAPS.get()) {
            return;
        }
        if (!stack.is(Items.MAP)) {
            cir.setReturnValue(stack);
            return;
        }
        Vec3 origin = context.getParamOrNull(LootContextParams.ORIGIN);
        if (origin == null) {
            cir.setReturnValue(stack);
            return;
        }
        ServerLevel serverLevel = context.getLevel();
        ItemStack result = AsyncExplorerMapManager.createAsyncExplorerMap(
                serverLevel,
                this.destination,
                this.mapDecoration,
                this.zoom,
                this.searchRadius,
                BlockPos.containing(origin),
                this.skipKnownStructures,
                ""
        );
        cir.setReturnValue(result.isEmpty() ? stack : result);
    }
}
