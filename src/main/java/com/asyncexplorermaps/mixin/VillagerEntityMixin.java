package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.map.AsyncExplorerMapManager;
import com.asyncexplorermaps.map.ModDataComponents;
import com.asyncexplorermaps.map.VillagerTracker;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Tracks the last interacting player UUID across initial offer generation, delayed level-ups
 * (40-tick timer in Villager), and restock cycles, and refreshes used explorer map offers on restock.
 */
@Mixin(Villager.class)
public abstract class VillagerEntityMixin extends AbstractVillager implements VillagerTracker {
    @Unique
    private static final String ASYNC_MAPS_LAST_PLAYER_TAG = "AsyncExplorerMapsLastPlayer";

    @Unique
    @Nullable
    private UUID asyncExplorerMaps$lastPlayerUuid;

    @Unique
    private List<Integer> asyncExplorerMaps$usedMapOfferIndices;

    protected VillagerEntityMixin() {
        super(null, null);
    }

    @Override
    @Nullable
    public UUID asyncExplorerMaps$getActivePlayerUuid() {
        if (this.getTradingPlayer() instanceof ServerPlayer sp) {
            return sp.getUUID();
        }
        return this.asyncExplorerMaps$lastPlayerUuid;
    }

    @Override
    public void asyncExplorerMaps$setLastPlayerUuid(@Nullable UUID playerUuid) {
        this.asyncExplorerMaps$lastPlayerUuid = playerUuid;
    }

    @Inject(method = "mobInteract", at = @At("HEAD"))
    private void asyncExplorerMaps$captureInteractingPlayer(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (!this.level().isClientSide() && player instanceof ServerPlayer sp) {
            this.asyncExplorerMaps$lastPlayerUuid = sp.getUUID();
        }
    }

    @Inject(method = "rewardTradeXp", at = @At("HEAD"))
    private void asyncExplorerMaps$captureTradingPlayerOnXp(MerchantOffer offer, CallbackInfo ci) {
        if (!this.level().isClientSide() && this.getTradingPlayer() instanceof ServerPlayer sp) {
            this.asyncExplorerMaps$lastPlayerUuid = sp.getUUID();
        }
    }

    @Inject(method = "restock", at = @At("HEAD"))
    private void asyncExplorerMaps$collectUsedExplorerMapOffers(CallbackInfo ci) {
        this.asyncExplorerMaps$usedMapOfferIndices = null;
        if (this.level().isClientSide()) {
            return;
        }
        MerchantOffers offers = this.getOffers();
        for (int i = 0; i < offers.size(); i++) {
            MerchantOffer offer = offers.get(i);
            if (offer.getUses() > 0 && offer.getResult().has(ModDataComponents.EXPLORER_MAP_META.get())) {
                if (this.asyncExplorerMaps$usedMapOfferIndices == null) {
                    this.asyncExplorerMaps$usedMapOfferIndices = new ArrayList<>();
                }
                this.asyncExplorerMaps$usedMapOfferIndices.add(i);
            }
        }
    }

    @Inject(
            method = "restock",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/npc/Villager;resendOffersToTradingPlayer()V"
            )
    )
    private void asyncExplorerMaps$refreshExplorerMapOffersOnRestock(CallbackInfo ci) {
        List<Integer> indices = this.asyncExplorerMaps$usedMapOfferIndices;
        this.asyncExplorerMaps$usedMapOfferIndices = null;
        if (indices == null || indices.isEmpty() || !(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        MerchantOffers offers = this.getOffers();
        UUID fallbackPlayer = this.asyncExplorerMaps$getActivePlayerUuid();
        for (int index : indices) {
            if (index < 0 || index >= offers.size()) {
                continue;
            }
            MerchantOffer oldOffer = offers.get(index);
            MerchantOffer refreshed = AsyncExplorerMapManager.refreshOfferOnRestock(
                    serverLevel, oldOffer, this.blockPosition(), fallbackPlayer
            );
            if (refreshed != null) {
                offers.set(index, refreshed);
            }
        }
    }

    @Inject(method = "restock", at = @At("RETURN"))
    private void asyncExplorerMaps$clearRestockIndices(CallbackInfo ci) {
        this.asyncExplorerMaps$usedMapOfferIndices = null;
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void asyncExplorerMaps$saveLastPlayer(CompoundTag tag, CallbackInfo ci) {
        if (this.asyncExplorerMaps$lastPlayerUuid != null) {
            tag.putUUID(ASYNC_MAPS_LAST_PLAYER_TAG, this.asyncExplorerMaps$lastPlayerUuid);
        }
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void asyncExplorerMaps$loadLastPlayer(CompoundTag tag, CallbackInfo ci) {
        if (tag.hasUUID(ASYNC_MAPS_LAST_PLAYER_TAG)) {
            this.asyncExplorerMaps$lastPlayerUuid = tag.getUUID(ASYNC_MAPS_LAST_PLAYER_TAG);
        }
    }
}
