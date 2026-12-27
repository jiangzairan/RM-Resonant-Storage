package com.jiangzairan.rsiv;

import com.jiangzairan.rsiv.binding.BindingManager;
import com.jiangzairan.rsiv.binding.NetworkData;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.arguments.IntegerArgument;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;

public final class RsiCommands {
    private RsiCommands() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(build(Commands.literal("rsiv")));
            dispatcher.register(build(Commands.literal("rsivanilla")));
        });
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> build(
            com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> root) {
        return root
                .then(Commands.literal("bind").executes(ctx -> withPlayer(ctx.getSource(), player -> {
                    Optional<net.minecraft.core.BlockPos> pos = BindingManager.raycast(player, 7.0D);
                    BindingManager.handleBind(player, pos, false);
                    return 1;
                })))
                .then(Commands.literal("unbind").executes(ctx -> withPlayer(ctx.getSource(), player -> {
                    Optional<net.minecraft.core.BlockPos> pos = BindingManager.raycast(player, 7.0D);
                    if (pos.isEmpty()) {
                        player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.look_at_block"));
                        return 0;
                    }
                    boolean removed = BindingManager.unbind(player.level(), pos.get());
                    if (removed) {
                        BindingManager.syncAll(player.level().getServer());
                        player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.unbound",
                                BindingManager.blockLabel(player.level(), pos.get()), pos.get().toShortString()));
                        return 1;
                    }
                    player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.not_bound"));
                    return 0;
                })))
                .then(Commands.literal("toggle").executes(ctx -> withPlayer(ctx.getSource(), player -> {
                    Optional<net.minecraft.core.BlockPos> pos = BindingManager.raycast(player, 7.0D);
                    BindingManager.handleBind(player, pos, true);
                    return 1;
                })))
                .then(Commands.literal("near")
                        .executes(ctx -> withPlayer(ctx.getSource(), player -> bindNear(player, 8)))
                        .then(Commands.argument("radius", IntegerArgument.integer(1, BindingManager.MAX_NEAR_RADIUS))
                                .executes(ctx -> withPlayer(ctx.getSource(), player ->
                                        bindNear(player, IntegerArgument.getInteger(ctx, "radius"))))))
                .then(Commands.literal("list").executes(ctx -> withPlayer(ctx.getSource(), player -> {
                    BindingManager.handleList(player);
                    return 1;
                })))
                .then(Commands.literal("status").executes(ctx -> withPlayer(ctx.getSource(), player -> {
                    var summary = BindingManager.computeSummary(player.level(),
                            NetworkData.get(player.level().getServer()));
                    player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.status",
                            summary.storageCount(), Integer.bitCount(summary.stationMask()))
                            .withStyle(ChatFormatting.GOLD));
                    return 1;
                })))
                .then(Commands.literal("clear").executes(ctx -> withPlayer(ctx.getSource(), player -> {
                    int cleared = NetworkData.get(player.level().getServer()).clear();
                    BindingManager.syncAll(player.level().getServer());
                    player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.cleared", cleared));
                    return cleared;
                })));
    }

    private static int bindNear(ServerPlayer player, int radius) {
        int added = BindingManager.bindNear(player.level(), player.blockPosition(), radius);
        BindingManager.syncAll(player.level().getServer());
        player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.near_done", radius, added));
        return added;
    }

    private static int withPlayer(CommandSourceStack source, java.util.function.ToIntFunction<ServerPlayer> action) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.translatable("rsi_vanilla.msg.player_only"));
            return 0;
        }
        return action.applyAsInt(player);
    }
}
