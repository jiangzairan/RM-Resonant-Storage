package com.jiangzairan.rsiv;

import com.jiangzairan.rsiv.binding.BindingManager;
import com.jiangzairan.rsiv.craft.CraftJobManager;
import com.jiangzairan.rsiv.craft.CraftService;
import com.jiangzairan.rsiv.network.RsiPayloads;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class RsiVanillaMod implements ModInitializer {
    public static final String MOD_ID = "rsi_vanilla";
    public static final Logger LOGGER = LoggerFactory.getLogger("Resonant Storage");

    private static final Map<UUID, Identifier> LAST_DIMENSION = new HashMap<>();
    private static int tickCounter;

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.serverboundPlay().register(RsiPayloads.BindRequest.TYPE, RsiPayloads.BindRequest.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RsiPayloads.ListRequest.TYPE, RsiPayloads.ListRequest.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RsiPayloads.CraftRequest.TYPE, RsiPayloads.CraftRequest.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RsiPayloads.PlanRequest.TYPE, RsiPayloads.PlanRequest.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RsiPayloads.UiRequest.TYPE, RsiPayloads.UiRequest.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RsiPayloads.Summary.TYPE, RsiPayloads.Summary.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RsiPayloads.PlanResponse.TYPE, RsiPayloads.PlanResponse.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RsiPayloads.UiData.TYPE, RsiPayloads.UiData.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(RsiPayloads.BindRequest.TYPE, (payload, context) ->
                BindingManager.handleBind(context.player(), payload.pos(), payload.toggle()));
        ServerPlayNetworking.registerGlobalReceiver(RsiPayloads.ListRequest.TYPE, (payload, context) ->
                BindingManager.handleList(context.player()));
        ServerPlayNetworking.registerGlobalReceiver(RsiPayloads.CraftRequest.TYPE, (payload, context) ->
                CraftService.handle(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(RsiPayloads.PlanRequest.TYPE, (payload, context) ->
                CraftService.handlePlan(context.player(), payload));
        ServerPlayNetworking.registerGlobalReceiver(RsiPayloads.UiRequest.TYPE, (payload, context) ->
                com.jiangzairan.rsiv.craft.UiService.handleUiRequest(context.player()));

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            LAST_DIMENSION.put(handler.player.getUUID(), handler.player.level().dimension().identifier());
            BindingManager.syncSummary(handler.player);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                LAST_DIMENSION.remove(handler.player.getUUID()));

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            CraftJobManager.tick(server);
            if (++tickCounter < 20) {
                return;
            }
            tickCounter = 0;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                Identifier dim = player.level().dimension().identifier();
                Identifier previous = LAST_DIMENSION.put(player.getUUID(), dim);
                if (!dim.equals(previous)) {
                    BindingManager.syncSummary(player);
                }
            }
        });

        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (level instanceof ServerLevel serverLevel) {
                BindingManager.onBlockBroken(serverLevel, pos);
            }
        });

        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING.register(server ->
                CraftJobManager.abortAll(server));

        RsiCommands.register();

        if (Boolean.getBoolean("rsi.selftest")) {
            com.jiangzairan.rsiv.dev.SelfTest.register();
        }
        LOGGER.info("Resonant Storage initialized: bind vanilla containers and workstations, then craft from JEI.");
    }
}
