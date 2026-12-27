package com.jiangzairan.rsiv.binding;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * World level persistent storage of all bound containers and workstations.
 * A single shared network exists per world so any player can use bound blocks.
 */
public final class NetworkData extends SavedData {
    public static final Codec<NetworkData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Binding.CODEC.listOf().optionalFieldOf("bindings", List.of()).forGetter(data -> data.bindings)
    ).apply(instance, NetworkData::new));

    public static final SavedDataType<NetworkData> TYPE = new SavedDataType<>(
            Identifier.fromNamespaceAndPath("rsi_vanilla", "network"),
            NetworkData::new,
            CODEC,
            DataFixTypes.SAVED_DATA_MAP_DATA);

    private final List<Binding> bindings = new ArrayList<>();

    public NetworkData() {
    }

    private NetworkData(List<Binding> initial) {
        this.bindings.addAll(initial);
    }

    public static NetworkData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(TYPE);
    }

    public List<Binding> getBindings() {
        return Collections.unmodifiableList(bindings);
    }

    public List<Binding> getBindings(Identifier dimension) {
        List<Binding> result = new ArrayList<>();
        for (Binding binding : bindings) {
            if (binding.dimension().equals(dimension)) {
                result.add(binding);
            }
        }
        return result;
    }

    public Optional<Binding> find(Identifier dimension, BlockPos pos) {
        for (Binding binding : bindings) {
            if (binding.dimension().equals(dimension) && binding.pos().equals(pos)) {
                return Optional.of(binding);
            }
        }
        return Optional.empty();
    }

    public boolean add(Binding binding) {
        if (find(binding.dimension(), binding.pos()).isPresent()) {
            return false;
        }
        bindings.add(binding);
        setDirty();
        return true;
    }

    public boolean remove(Identifier dimension, BlockPos pos) {
        boolean removed = bindings.removeIf(b -> b.dimension().equals(dimension) && b.pos().equals(pos));
        if (removed) {
            setDirty();
        }
        return removed;
    }

    public int clear() {
        int size = bindings.size();
        if (size > 0) {
            bindings.clear();
            setDirty();
        }
        return size;
    }
}
