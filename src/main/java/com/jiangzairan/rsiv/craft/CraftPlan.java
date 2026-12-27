package com.jiangzairan.rsiv.craft;

import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Result of a successful planning run.
 */
public record CraftPlan(RecipeInfo root, int rootCrafts, ItemStack rootResult, Stock before, Stock after,
                        List<Step> steps, int totalCrafts) {
    /** One recipe execution inside the recursive crafting tree. */
    public record Step(RecipeInfo info, int crafts, ItemStack result) {
    }
}
