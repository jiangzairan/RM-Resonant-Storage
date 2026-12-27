package com.jiangzairan.rsiv.binding;

import com.mojang.serialization.Codec;

public enum BindingKind {
    STORAGE,
    STATION;

    public static final Codec<BindingKind> CODEC = Codec.STRING.comapFlatMap(
            name -> {
                try {
                    return com.mojang.serialization.DataResult.success(valueOf(name));
                } catch (IllegalArgumentException e) {
                    return com.mojang.serialization.DataResult.error(() -> "Unknown binding kind: " + name);
                }
            },
            Enum::name);
}
