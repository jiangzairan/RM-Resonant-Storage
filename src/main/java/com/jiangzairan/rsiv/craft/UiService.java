package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.Binding;
import com.jiangzairan.rsiv.binding.NetworkData;
import com.jiangzairan.rsiv.binding.StationKind;
import com.jiangzairan.rsiv.network.RsiPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the control center UI snapshot (bound blocks + active crafting jobs) for a player.
 */
public final class UiService {
    private UiService() {
    }

    public static void handleUiRequest(ServerPlayer player) {
        ServerLevel level = player.level();
        NetworkData data = NetworkData.get(level.getServer());
        Identifier dim = level.dimension().identifier();
        List<RsiPayloads.UiBinding> bindings = new ArrayList<>();
        for (Binding binding : data.getBindings(dim)) {
            BlockPos pos = binding.pos();
            if (binding.isStorage()) {
                if (level.getBlockEntity(pos) instanceof Container) {
                    ItemStack icon = new ItemStack(level.getBlockState(pos).getBlock().asItem());
                    if (icon.isEmpty()) {
                        icon = new ItemStack(Items.CHEST);
                    }
                    bindings.add(new RsiPayloads.UiBinding(icon, -1,
                            pos.getX(), pos.getY(), pos.getZ()));
                }
            } else {
                BlockState state = level.getBlockState(pos);
                StationKind actual = StationKind.of(state);
                if (actual != null && actual == binding.station()) {
                    bindings.add(new RsiPayloads.UiBinding(actual.iconStack(), actual.ordinal(),
                            pos.getX(), pos.getY(), pos.getZ()));
                }
            }
        }
        ServerPlayNetworking.send(player, new RsiPayloads.UiData(bindings, CraftJobManager.snapshotJobs()));
    }
}
