package com.jiangzairan.rsiv.binding;

import com.jiangzairan.rsiv.network.RsiPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Server side binding logic: classification, bind/unbind, summaries and validation.
 */
public final class BindingManager {
    public static final double MAX_BIND_DISTANCE = 9.0D;
    public static final int MAX_NEAR_RADIUS = 16;

    private BindingManager() {
    }

    public record Classified(BlockPos pos, BindingKind kind, StationKind station) {
    }

    public record Resolved(List<Binding> storage, Set<StationKind> stations,
                           Map<StationKind, Integer> stationCounts) {
    }

    /**
     * Classifies the block at the given position into one or more bindable entries
     * (a double chest yields both halves so all 54 slots are covered).
     */
    public static List<Classified> classify(ServerLevel level, BlockPos pos) {
        List<Classified> result = new ArrayList<>();
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return result;
        }
        StationKind station = StationKind.of(state);
        if (station != null) {
            result.add(new Classified(pos.immutable(), BindingKind.STATION, station));
            return result;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof Container) {
            result.add(new Classified(pos.immutable(), BindingKind.STORAGE, null));
            if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)
                    && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                BlockPos partner = pos.relative(ChestBlock.getConnectedDirection(state));
                BlockState partnerState = level.getBlockState(partner);
                if (partnerState.getBlock() instanceof ChestBlock && partnerState.hasProperty(ChestBlock.TYPE)
                        && partnerState.getValue(ChestBlock.TYPE) != ChestType.SINGLE
                        && level.getBlockEntity(partner) instanceof Container) {
                    result.add(new Classified(partner.immutable(), BindingKind.STORAGE, null));
                }
            }
        }
        return result;
    }

    public static Identifier dimensionOf(ServerLevel level) {
        return level.dimension().identifier();
    }

    /** Toggles every bindable part at the position. Returns true when the block is now bound. */
    public static boolean toggle(ServerLevel level, BlockPos pos) {
        NetworkData data = NetworkData.get(level.getServer());
        Identifier dim = dimensionOf(level);
        List<Classified> parts = classify(level, pos);
        if (!parts.isEmpty()) {
            boolean anyBound = false;
            for (Classified part : parts) {
                if (data.find(dim, part.pos()).isPresent()) {
                    anyBound = true;
                    break;
                }
            }
            if (anyBound) {
                for (Classified part : parts) {
                    data.remove(dim, part.pos());
                }
                return false;
            }
            for (Classified part : parts) {
                data.add(toBinding(dim, part));
            }
            return true;
        }
        // The block is no longer bindable but might still have a stale binding.
        if (data.remove(dim, pos)) {
            return false;
        }
        return false;
    }

    /** Explicit bind. Returns true when at least one new binding was added. */
    public static boolean bind(ServerLevel level, BlockPos pos) {
        NetworkData data = NetworkData.get(level.getServer());
        Identifier dim = dimensionOf(level);
        boolean added = false;
        for (Classified part : classify(level, pos)) {
            added |= data.add(toBinding(dim, part));
        }
        return added;
    }

    /** Explicit unbind. Returns true when at least one binding was removed. */
    public static boolean unbind(ServerLevel level, BlockPos pos) {
        NetworkData data = NetworkData.get(level.getServer());
        Identifier dim = dimensionOf(level);
        boolean removed = false;
        List<Classified> parts = classify(level, pos);
        if (!parts.isEmpty()) {
            for (Classified part : parts) {
                removed |= data.remove(dim, part.pos());
            }
        } else {
            removed = data.remove(dim, pos);
        }
        return removed;
    }

    private static Binding toBinding(Identifier dim, Classified part) {
        return new Binding(dim, part.pos(), part.kind(), part.station());
    }

    public static int bindNear(ServerLevel level, BlockPos center, int radius) {
        NetworkData data = NetworkData.get(level.getServer());
        Identifier dim = dimensionOf(level);
        int added = 0;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-radius, -radius, -radius),
                center.offset(radius, radius, radius))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            for (Classified part : classify(level, pos)) {
                if (data.add(toBinding(dim, part))) {
                    added++;
                }
            }
        }
        return added;
    }

    public static Optional<BlockPos> raycast(ServerPlayer player, double maxDistance) {
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getLookAngle().scale(maxDistance));
        BlockHitResult hit = player.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, player));
        if (hit.getType() == HitResult.Type.BLOCK) {
            return Optional.of(hit.getBlockPos());
        }
        return Optional.empty();
    }

    public static void handleBind(ServerPlayer player, Optional<BlockPos> posOpt, boolean toggleMode) {
        if (posOpt.isEmpty()) {
            player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.look_at_block"));
            return;
        }
        BlockPos pos = posOpt.get();
        ServerLevel level = player.level();
        if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > MAX_BIND_DISTANCE * MAX_BIND_DISTANCE) {
            player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.too_far"));
            return;
        }
        Identifier dim = dimensionOf(level);
        NetworkData data = NetworkData.get(player.level().getServer());
        List<Classified> parts = classify(level, pos);
        if (parts.isEmpty()) {
            if (data.remove(dim, pos)) {
                syncAll(player.level().getServer());
                player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.unbound",
                        blockLabel(level, pos), pos.toShortString()));
            } else {
                player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.not_bindable"));
            }
            return;
        }
        boolean alreadyBound = data.find(dim, pos).isPresent();
        if (toggleMode && alreadyBound) {
            for (Classified part : parts) {
                data.remove(dim, part.pos());
            }
            syncAll(player.level().getServer());
            player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.unbound",
                    labelOf(level, parts.get(0)), pos.toShortString()));
            return;
        }
        boolean added = false;
        for (Classified part : parts) {
            added |= data.add(toBinding(dim, part));
        }
        if (added) {
            syncAll(player.level().getServer());
            player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.bound",
                    labelOf(level, parts.get(0)), pos.toShortString()));
        } else {
            player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.already_bound"));
        }
    }

    public static Component labelOf(ServerLevel level, Classified part) {
        if (part.kind() == BindingKind.STORAGE) {
            return Component.translatable("rsi_vanilla.kind.storage");
        }
        return part.station() != null ? part.station().displayName()
                : level.getBlockState(part.pos()).getBlock().getName();
    }

    public static Component blockLabel(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!state.isAir()) {
            return state.getBlock().getName();
        }
        return Component.translatable("rsi_vanilla.kind.unknown");
    }

    public static void onBlockBroken(ServerLevel level, BlockPos pos) {
        NetworkData data = NetworkData.get(level.getServer());
        Identifier dim = dimensionOf(level);
        if (data.remove(dim, pos)) {
            syncAll(level.getServer());
        }
    }

    public record Summary(int storageCount, int stationMask) {
    }

    /**
     * Computes a summary for the given level. Stale bindings in loaded chunks are pruned.
     * Unloaded chunks are trusted so remote bindings are not dropped from the count.
     */
    public static Summary computeSummary(ServerLevel level, NetworkData data) {
        Identifier dim = dimensionOf(level);
        int storage = 0;
        int mask = 0;
        boolean changed = false;
        for (Binding binding : new ArrayList<>(data.getBindings(dim))) {
            if (!level.isLoaded(binding.pos())) {
                if (binding.isStorage()) {
                    storage++;
                } else if (binding.station() != null) {
                    mask |= 1 << binding.station().ordinal();
                }
                continue;
            }
            if (binding.isStorage()) {
                if (level.getBlockEntity(binding.pos()) instanceof Container) {
                    storage++;
                } else {
                    data.remove(dim, binding.pos());
                    changed = true;
                }
            } else {
                StationKind actual = StationKind.of(level.getBlockState(binding.pos()));
                if (actual == binding.station() && actual != null) {
                    mask |= 1 << actual.ordinal();
                } else {
                    data.remove(dim, binding.pos());
                    changed = true;
                }
            }
        }
        return new Summary(storage, mask);
    }

    public static void syncSummary(ServerPlayer player) {
        NetworkData data = NetworkData.get(player.level().getServer());
        Summary summary = computeSummary(player.level(), data);
        ServerPlayNetworking.send(player, new RsiPayloads.Summary(summary.storageCount(), summary.stationMask()));
    }

    public static void syncAll(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            syncSummary(player);
        }
    }

    /**
     * Resolves all valid bindings in the given level, loading chunks and pruning broken entries.
     */
    public static Resolved resolve(ServerLevel level, NetworkData data) {
        Identifier dim = dimensionOf(level);
        List<Binding> storage = new ArrayList<>();
        Set<StationKind> stations = EnumSet.noneOf(StationKind.class);
        Map<StationKind, Integer> counts = new EnumMap<>(StationKind.class);
        for (Binding binding : new ArrayList<>(data.getBindings(dim))) {
            if (binding.isStorage()) {
                if (level.getBlockEntity(binding.pos()) instanceof Container) {
                    storage.add(binding);
                } else {
                    data.remove(dim, binding.pos());
                }
            } else {
                StationKind actual = StationKind.of(level.getBlockState(binding.pos()));
                if (actual != null && actual == binding.station()) {
                    stations.add(actual);
                    counts.merge(actual, 1, Integer::sum);
                } else {
                    data.remove(dim, binding.pos());
                }
            }
        }
        return new Resolved(storage, stations, counts);
    }

    public static void handleList(ServerPlayer player) {
        ServerLevel level = player.level();
        NetworkData data = NetworkData.get(player.level().getServer());
        Identifier dim = dimensionOf(level);
        Summary summary = computeSummary(level, data);
        List<Binding> here = data.getBindings(dim);
        int total = data.getBindings().size();
        player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.list_header",
                level.dimension().identifier().toString(), summary.storageCount(),
                Integer.bitCount(summary.stationMask())).withStyle(ChatFormatting.GOLD));
        if (here.isEmpty()) {
            player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.list_empty")
                    .withStyle(ChatFormatting.GRAY));
        }
        for (Binding binding : here) {
            Component name = binding.isStorage()
                    ? Component.translatable("rsi_vanilla.kind.storage")
                    : (binding.station() != null ? binding.station().displayName()
                    : blockLabel(level, binding.pos()));
            String key = binding.isStorage() ? "rsi_vanilla.msg.list_storage" : "rsi_vanilla.msg.list_station";
            player.sendSystemMessage(Component.translatable(key, name.copy().withStyle(ChatFormatting.YELLOW),
                    Component.literal(binding.describe()).withStyle(ChatFormatting.GRAY)));
        }
        int elsewhere = total - here.size();
        if (elsewhere > 0) {
            player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.other_dimensions", elsewhere)
                    .withStyle(ChatFormatting.DARK_GRAY));
        }
    }
}
