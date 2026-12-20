package com.asyncexplorermaps.command;

import com.asyncexplorermaps.map.ExplorerMapHistorySavedData;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * Commands for inspecting and clearing per-player explorer map deduplication history.
 */
public final class AsyncExplorerMapsCommands {
    private AsyncExplorerMapsCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("asyncmaps")
                .then(Commands.literal("clear")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            ExplorerMapHistorySavedData history = ExplorerMapHistorySavedData.get(ctx.getSource().getLevel());
                            int removed = history.clearPlayer(player.getUUID());
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("command.async_explorer_maps.clear_self", removed),
                                    false
                            );
                            return removed;
                        })
                        .then(Commands.argument("structure", ResourceLocationArgument.id())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    ResourceLocation structureId = ResourceLocationArgument.getId(ctx, "structure");
                                    ExplorerMapHistorySavedData history = ExplorerMapHistorySavedData.get(ctx.getSource().getLevel());
                                    int removed = history.clearPlayerStructure(player.getUUID(), structureId);
                                    ctx.getSource().sendSuccess(
                                            () -> Component.translatable("command.async_explorer_maps.clear_structure", removed, structureId.toString()),
                                            false
                                    );
                                    return removed;
                                })))
                .then(Commands.literal("clearall")
                        .requires(src -> src.hasPermission(2))
                        .executes(ctx -> {
                            ExplorerMapHistorySavedData history = ExplorerMapHistorySavedData.get(ctx.getSource().getLevel());
                            int removed = history.clearAll();
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("command.async_explorer_maps.clear_all", removed),
                                    true
                            );
                            return removed;
                        }))
                .then(Commands.literal("status")
                        .executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            ExplorerMapHistorySavedData history = ExplorerMapHistorySavedData.get(ctx.getSource().getLevel());
                            ResourceLocation dim = ctx.getSource().getLevel().dimension().location();
                            int inDim = history.countForPlayerInDimension(player.getUUID(), dim);
                            int total = history.countForPlayerTotal(player.getUUID());
                            ctx.getSource().sendSuccess(
                                    () -> Component.translatable("command.async_explorer_maps.status", inDim, dim.toString(), total),
                                    false
                            );
                            return inDim;
                        })));
    }
}
