package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.map.AsyncExplorerMapManager;
import com.asyncexplorermaps.map.VillagerTracker;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.trading.MerchantOffer;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Records purchased explorer map structure chunks into per-player history
 * whenever a player completes a trade with a Villager or Wandering Trader.
 */
@Mixin(AbstractVillager.class)
public abstract class AbstractVillagerMixin {
    @Shadow
    @Nullable
    public abstract Player getTradingPlayer();

    @Inject(method = "notifyTrade", at = @At("HEAD"))
    private void asyncExplorerMaps$recordPurchasedExplorerMap(MerchantOffer offer, CallbackInfo ci) {
        AbstractVillager self = (AbstractVillager) (Object) this;
        if (self.level().isClientSide() || !(self.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        if (this.getTradingPlayer() instanceof ServerPlayer player) {
            if (self instanceof VillagerTracker tracker) {
                tracker.asyncExplorerMaps$setLastPlayerUuid(player.getUUID());
            }
            AsyncExplorerMapManager.onOfferPurchased(serverLevel, offer, player.getUUID());
        }
    }
}
