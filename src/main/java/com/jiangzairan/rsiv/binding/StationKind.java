package com.jiangzairan.rsiv.binding;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Optional;

/**
 * All vanilla workstations that can be bound to the network.
 * The ordinal of each constant is used as a bit in the network summary bitmask.
 */
public enum StationKind {
    CRAFTING("crafting_table", Items.CRAFTING_TABLE),
    FURNACE("furnace", Items.FURNACE),
    BLAST_FURNACE("blast_furnace", Items.BLAST_FURNACE),
    SMOKER("smoker", Items.SMOKER),
    CAMPFIRE("campfire", Items.CAMPFIRE),
    STONECUTTER("stonecutter", Items.STONECUTTER),
    SMITHING_TABLE("smithing_table", Items.SMITHING_TABLE),
    BREWING_STAND("brewing_stand", Items.BREWING_STAND),
    ANVIL("anvil", Items.ANVIL),
    GRINDSTONE("grindstone", Items.GRINDSTONE),
    LOOM("loom", Items.LOOM),
    CARTOGRAPHY_TABLE("cartography_table", Items.CARTOGRAPHY_TABLE),
    FLETCHING_TABLE("fletching_table", Items.FLETCHING_TABLE),
    COMPOSTER("composter", Items.COMPOSTER),
    CAULDRON("cauldron", Items.CAULDRON),
    LECTERN("lectern", Items.LECTERN),
    /** Any other vanilla workstation-like block that is not recipe driven. */
    OTHER("stone", Items.STONE);

    public static final Codec<StationKind> CODEC = Codec.STRING.comapFlatMap(
            name -> {
                try {
                    return com.mojang.serialization.DataResult.success(valueOf(name));
                } catch (IllegalArgumentException e) {
                    return com.mojang.serialization.DataResult.error(() -> "Unknown station kind: " + name);
                }
            },
            Enum::name);

    public final String id;
    public final Item icon;

    StationKind(String id, Item icon) {
        this.id = id;
        this.icon = icon;
    }

    public String translationKey() {
        return "rsi_vanilla.station." + id;
    }

    public Component displayName() {
        return Component.translatable(translationKey());
    }

    public ItemStack iconStack() {
        return new ItemStack(icon);
    }

    /** Classifies a block state as a station, or returns null when it is not a workstation. */
    public static StationKind of(BlockState state) {
        Block block = state.getBlock();
        if (block == Blocks.CRAFTING_TABLE) return CRAFTING;
        if (block == Blocks.FURNACE) return FURNACE;
        if (block == Blocks.BLAST_FURNACE) return BLAST_FURNACE;
        if (block == Blocks.SMOKER) return SMOKER;
        if (block == Blocks.CAMPFIRE || block == Blocks.SOUL_CAMPFIRE) return CAMPFIRE;
        if (block == Blocks.STONECUTTER) return STONECUTTER;
        if (block == Blocks.SMITHING_TABLE) return SMITHING_TABLE;
        if (block == Blocks.BREWING_STAND) return BREWING_STAND;
        if (block == Blocks.ANVIL || block == Blocks.CHIPPED_ANVIL || block == Blocks.DAMAGED_ANVIL) return ANVIL;
        if (block == Blocks.GRINDSTONE) return GRINDSTONE;
        if (block == Blocks.LOOM) return LOOM;
        if (block == Blocks.CARTOGRAPHY_TABLE) return CARTOGRAPHY_TABLE;
        if (block == Blocks.FLETCHING_TABLE) return FLETCHING_TABLE;
        if (block == Blocks.COMPOSTER) return COMPOSTER;
        if (block == Blocks.LECTERN) return LECTERN;
        if (block == Blocks.CAULDRON || block == Blocks.WATER_CAULDRON || block == Blocks.LAVA_CAULDRON
                || block == Blocks.POWDER_SNOW_CAULDRON) {
            return CAULDRON;
        }
        return null;
    }

    public static Optional<StationKind> byName(String name) {
        for (StationKind kind : values()) {
            if (kind.id.equals(name) || kind.name().equalsIgnoreCase(name)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }

    public static StationKind ofRegistryId(Identifier id) {
        for (StationKind kind : values()) {
            if (BuiltInRegistries.ITEM.getKey(kind.icon).equals(id)) {
                return kind;
            }
        }
        return OTHER;
    }
}
