package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.asyncexplorermaps.map.AsyncExplorerMapManager;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

@Mixin(VillagerTrades.TreasureMapForEmeralds.class)
public abstract class TreasureMapForEmeraldsMixin {
    @Shadow
    @Final
    private int emeraldCost;

    @Shadow
    @Final
    private TagKey<Structure> destination;

    @Shadow
    @Final
    private String displayName;

    @Shadow
    @Final
    private Holder<MapDecorationType> destinationType;

    @Shadow
    @Final
    private int maxUses;

    @Shadow
    @Final
    private int villagerXp;

    @Inject(method = "getOffer", at = @At("HEAD"), cancellable = true)
    private void asyncExplorerMaps$getOfferAsync(Entity trader, RandomSource random, CallbackInfoReturnable<MerchantOffer> cir) {
        if (!AsyncExplorerMapsConfig.ASYNC_VILLAGER_EXPLORER_MAPS.get()) {
            return;
        }
        if (!(trader.level() instanceof ServerLevel serverLevel)) {
            cir.setReturnValue(null);
            return;
        }

        ItemStack mapStack = AsyncExplorerMapManager.createAsyncExplorerMap(
                serverLevel,
                this.destination,
                this.destinationType,
                (byte) 2,
                100,
                trader.blockPosition(),
                true,
                this.displayName,
                true,
                AsyncExplorerMapManager.getTraderPlayerUuid(trader)
        );
        if (mapStack.isEmpty()) {
            cir.setReturnValue(null);
            return;
        }

        cir.setReturnValue(new MerchantOffer(
                new ItemCost(Items.EMERALD, this.emeraldCost),
                Optional.of(new ItemCost(Items.COMPASS)),
                mapStack,
                this.maxUses,
                this.villagerXp,
                0.2F
        ));
    }
}
