package com.jiangzairan.rsiv.binding;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

import java.util.Optional;

/**
 * One bound block inside the resonant network.
 * Storage bindings have a null station; station bindings always carry a {@link StationKind}.
 */
public record Binding(Identifier dimension, BlockPos pos, BindingKind kind, StationKind station) {
    public static final Codec<Binding> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Identifier.CODEC.fieldOf("dimension").forGetter(Binding::dimension),
            BlockPos.CODEC.fieldOf("pos").forGetter(Binding::pos),
            BindingKind.CODEC.fieldOf("kind").forGetter(Binding::kind),
            StationKind.CODEC.optionalFieldOf("station").forGetter(b -> Optional.ofNullable(b.station()))
    ).apply(instance, (dimension, pos, kind, station) ->
            new Binding(dimension, pos, kind, kind == BindingKind.STATION ? station.orElse(StationKind.OTHER) : null)));

    public boolean isStorage() {
        return kind == BindingKind.STORAGE;
    }

    public boolean isStation() {
        return kind == BindingKind.STATION;
    }

    public String describe() {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }
}
