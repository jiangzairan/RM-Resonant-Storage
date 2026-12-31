package com.jiangzairan.rsiv.client;

import com.jiangzairan.rsiv.client.gui.ControlCenterScreen;
import com.jiangzairan.rsiv.client.gui.CraftPlanScreen;
import com.jiangzairan.rsiv.network.RsiPayloads;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;


import java.util.Optional;

public class RsiVanillaClient implements ClientModInitializer {
    public static KeyMapping bindKey;
    public static KeyMapping listKey;

    @Override
    public void onInitializeClient() {
        bindKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.rsi_vanilla.bind", InputConstants.Type.KEYBOARD, InputConstants.KEY_B, KeyMapping.Category.GAMEPLAY));
        listKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.rsi_vanilla.list", InputConstants.Type.KEYBOARD, InputConstants.KEY_N, KeyMapping.Category.GAMEPLAY));

        ClientPlayNetworking.registerGlobalReceiver(RsiPayloads.Summary.TYPE, (payload, context) ->
                context.client().execute(() ->
                        ClientNetworkState.setSummary(payload.storageCount(), payload.stationMask())));
        ClientPlayNetworking.registerGlobalReceiver(RsiPayloads.PlanResponse.TYPE, (payload, context) ->
                context.client().execute(() -> CraftPlanScreen.deliver(payload)));
        ClientPlayNetworking.registerGlobalReceiver(RsiPayloads.UiData.TYPE, (payload, context) ->
                context.client().execute(() -> ControlCenterScreen.deliver(payload)));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientNetworkState.reset());

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) {
                return;
            }
            while (bindKey.consumeClick()) {
                Optional<BlockPos> pos = Optional.empty();
                if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
                    pos = Optional.of(hit.getBlockPos());
                }
                ClientPlayNetworking.send(new RsiPayloads.BindRequest(pos, true));
            }
            while (listKey.consumeClick()) {
                if (client.gui.screen() == null) {
                    client.setScreenAndShow(new ControlCenterScreen());
                }
            }
        });
    }
}
