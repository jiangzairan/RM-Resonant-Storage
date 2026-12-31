package com.jiangzairan.rsiv.craft;

import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Result of a successful planning run.
 */
public record CraftPlan(RecipeInfo root, int rootCrafts, ItemStack rootResult, Stock before, Stock after,
                        List<Step> steps, int totalCrafts) {
    /**
     * One recipe execution inside the recursive crafting tree.
     * inputs: item stacks consumed for ONE craft (count = how many of that stack per craft).
     * fuel: fuel items consumed for all {@code crafts} of this step (one entry per item).
     */
    public record Step(RecipeInfo info, int crafts, ItemStack result, List<ItemStack> inputs,
                       List<ItemStack> fuel) {
    }
}
