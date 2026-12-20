package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.asyncexplorermaps.map.AsyncExplorerMapManager;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import notsosig.numismaticoverhaul.currency.CurrencyHelper;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Optional compatibility mixin for Numismatic Overhaul's refactored SellMapAdapter$Factory
 * (supporting single structure, structure tags, multiple merged targets, custom decoration,
 * custom display name, configurable search_radius, and skip_known).
 *
 * Conditionally applied by AsyncExplorerMapsMixinPlugin only when the refactored
 * SellMapAdapter$Factory is present.
 */
@Mixin(targets = "notsosig.numismaticoverhaul.villagers.json.adapters.SellMapAdapter$Factory", remap = false)
public abstract class NumismaticSellMapFactoryMixin {
    @Shadow
    @Final
    private int price;

    @Shadow
    @Final
    @Nullable
    private ResourceLocation decorationId;

    @Shadow
    @Final
    @Nullable
    private String displayName;

    @Shadow
    @Final
    private int searchRadius;

    @Shadow
    @Final
    private boolean skipKnown;

    @Shadow
    @Final
    private int maxUses;

    @Shadow
    @Final
    private int experience;

    @Shadow
    @Final
    private float multiplier;

    @Shadow
    @Nullable
    private HolderSet<Structure> resolveHolderSet(Registry<Structure> registry) {
        throw new AssertionError();
    }

    @Shadow
    private Holder<MapDecorationType> resolveDecoration(Holder<Structure> feature) {
        throw new AssertionError();
    }

    @Shadow
    private String resolveDisplayName(Holder<Structure> feature) {
        throw new AssertionError();
    }

    @Inject(method = "getOffer", at = @At("HEAD"), cancellable = true)
    private void asyncExplorerMaps$getNumismaticSellMapAsync(
            Entity entity,
            RandomSource random,
            CallbackInfoReturnable<MerchantOffer> cir
    ) {
        if (!AsyncExplorerMapsConfig.ASYNC_NUMISMATIC_SELL_MAP.get()) {
            return;
        }
        if (!(entity.level() instanceof ServerLevel serverWorld)) {
            cir.setReturnValue(null);
            return;
        }

        Registry<Structure> registry = serverWorld.registryAccess().registryOrThrow(Registries.STRUCTURE);
        HolderSet<Structure> structureSet = this.resolveHolderSet(registry);
        if (structureSet == null || structureSet.size() == 0) {
            cir.setReturnValue(null);
            return;
        }

        // Extract serializable target specs from the resolved HolderSet without touching private record StructureTarget
        List<String> targetSpecs = new ArrayList<>();
        ResourceLocation primaryId;
        boolean singleStructure;

        var tagKeyOpt = structureSet.unwrapKey();
        if (tagKeyOpt.isPresent()) {
            primaryId = tagKeyOpt.get().location();
            singleStructure = false;
            targetSpecs.add("#" + primaryId);
        } else {
            for (Holder<Structure> holder : structureSet) {
                holder.unwrapKey().ifPresent(k -> targetSpecs.add(k.location().toString()));
            }
            if (targetSpecs.isEmpty()) {
                cir.setReturnValue(null);
                return;
            }
            primaryId = ResourceLocation.parse(targetSpecs.get(0));
            singleStructure = targetSpecs.size() == 1;
        }

        Holder<Structure> previewHolder = structureSet.get(0);
        boolean hasExplicitDecoration = this.decorationId != null
                && BuiltInRegistries.MAP_DECORATION_TYPE.getHolder(this.decorationId).isPresent();
        Holder<MapDecorationType> previewOrExplicitDecoration = this.resolveDecoration(previewHolder);

        boolean hasExplicitDisplayName = this.displayName != null && !this.displayName.isEmpty();
        String previewOrExplicitName = this.resolveDisplayName(previewHolder);

        ItemStack mapStack = AsyncExplorerMapManager.createAsyncExplorerMapForSpecs(
                serverWorld,
                targetSpecs,
                primaryId,
                singleStructure,
                previewOrExplicitDecoration,
                !hasExplicitDecoration,
                (byte) 2,
                this.searchRadius,
                entity.blockPosition(),
                this.skipKnown,
                previewOrExplicitName,
                !hasExplicitDisplayName,
                false, // Refactored SellMapAdapter uses DataComponents.ITEM_NAME
                true,
                AsyncExplorerMapManager.getTraderPlayerUuid(entity)
        );

        if (mapStack.isEmpty()) {
            cir.setReturnValue(null);
            return;
        }

        cir.setReturnValue(new MerchantOffer(
                CurrencyHelper.getClosestItemCost(this.price),
                Optional.of(new ItemCost(Items.MAP, 1)),
                mapStack,
                this.maxUses,
                this.experience,
                this.multiplier
        ));
    }
}
