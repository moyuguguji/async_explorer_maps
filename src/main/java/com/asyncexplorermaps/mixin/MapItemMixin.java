package com.asyncexplorermaps.mixin;

import com.asyncexplorermaps.AsyncExplorerMapsConfig;
import com.asyncexplorermaps.locator.FastBiomePreviewRenderer;
import com.asyncexplorermaps.map.AsyncExplorerMapManager;
import com.asyncexplorermaps.map.ModDataComponents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(MapItem.class)
public abstract class MapItemMixin {
    @Inject(method = "renderBiomePreviewMap", at = @At("HEAD"), cancellable = true)
    private static void asyncExplorerMaps$fastBiomePreview(ServerLevel level, ItemStack stack, CallbackInfo ci) {
        if (!AsyncExplorerMapsConfig.FAST_BIOME_PREVIEW.get()) {
            return;
        }
        MapItemSavedData savedData = MapItem.getSavedData(stack, level);
        if (savedData != null) {
            FastBiomePreviewRenderer.renderIntoSavedData(level, savedData);
        }
        ci.cancel();
    }

    @Inject(method = "inventoryTick", at = @At("HEAD"))
    private void asyncExplorerMaps$finalizePendingMap(
            ItemStack stack,
            Level level,
            Entity entity,
            int slotId,
            boolean isSelected,
            CallbackInfo ci
    ) {
        if (!level.isClientSide()
                && level instanceof ServerLevel serverLevel
                && stack.has(ModDataComponents.PENDING_EXPLORER_MAP.get())) {
            AsyncExplorerMapManager.tickPendingStack(stack, serverLevel);
        }
    }

    @Inject(method = "appendHoverText", at = @At("TAIL"))
    private void asyncExplorerMaps$appendPendingTooltip(
            ItemStack stack,
            Item.TooltipContext context,
            List<Component> tooltip,
            TooltipFlag flag,
            CallbackInfo ci
    ) {
        if (stack.has(ModDataComponents.PENDING_EXPLORER_MAP.get())) {
            tooltip.add(Component.translatable("tooltip.async_explorer_maps.locating")
                    .withStyle(ChatFormatting.AQUA, ChatFormatting.ITALIC));
        }
    }
}
