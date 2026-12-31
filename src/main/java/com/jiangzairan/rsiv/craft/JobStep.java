package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.StationKind;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Serializable-lite execution step used by the physical crafting job runner.
 */
final class JobStep {
    final RecipeKind kind;
    final StationKind station;
    final int crafts;
    final ItemStack result;
    final long ticksPerCraft;
    final List<ItemStack> inputs;
    final List<ItemStack> fuel;

    JobStep(RecipeKind kind, StationKind station, int crafts, ItemStack result, long ticksPerCraft,
            List<ItemStack> inputs, List<ItemStack> fuel) {
        this.kind = kind;
        this.station = station;
        this.crafts = crafts;
        this.result = result;
        this.ticksPerCraft = ticksPerCraft;
        this.inputs = inputs;
        this.fuel = fuel;
    }
}
