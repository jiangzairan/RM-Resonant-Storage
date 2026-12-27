package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.StationKind;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.advancements.predicates.MinMaxBounds;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.BrewingRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SingleItemRecipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.crafting.TransmuteRecipe;
import net.minecraft.world.item.crafting.TransmuteResult;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Normalized, planning-friendly description of a vanilla recipe.
 */
public final class RecipeInfo {
    public final RecipeHolder<?> holder;
    public final RecipeKind kind;
    public final StationKind station;
    /** Ingredients needed per one craft (for brewing this list is empty). */
    public final List<Ingredient> ingredients;
    /** Fixed result template; null for dynamic recipes (transmute / trim). */
    public final ItemStack fixedResult;
    public final boolean shaped;
    public final int gridWidth;
    public final int gridHeight;
    public final IntList slotToIngredient;

    public final boolean smithHasTemplate;
    public final boolean smithHasAddition;
    public final boolean smithTrim;

    public final Ingredient transmuteInput;
    public final Ingredient transmuteMaterial;
    public final int transmuteMin;
    public final int transmuteMax;

    private RecipeInfo(RecipeHolder<?> holder, RecipeKind kind, List<Ingredient> ingredients, ItemStack fixedResult,
                       boolean shaped, int gridWidth, int gridHeight, IntList slotToIngredient,
                       boolean smithHasTemplate, boolean smithHasAddition, boolean smithTrim,
                       Ingredient transmuteInput, Ingredient transmuteMaterial, int transmuteMin, int transmuteMax) {
        this.holder = holder;
        this.kind = kind;
        this.station = kind.station;
        this.ingredients = ingredients;
        this.fixedResult = fixedResult;
        this.shaped = shaped;
        this.gridWidth = gridWidth;
        this.gridHeight = gridHeight;
        this.slotToIngredient = slotToIngredient;
        this.smithHasTemplate = smithHasTemplate;
        this.smithHasAddition = smithHasAddition;
        this.smithTrim = smithTrim;
        this.transmuteInput = transmuteInput;
        this.transmuteMaterial = transmuteMaterial;
        this.transmuteMin = transmuteMin;
        this.transmuteMax = transmuteMax;
    }

    public Recipe<?> recipe() {
        return holder.value();
    }

    public boolean isTransmute() {
        return transmuteInput != null;
    }

    public boolean isTrim() {
        return smithTrim;
    }

    public boolean isBrewing() {
        return kind == RecipeKind.BREWING;
    }

    /** Fixed result count per craft; dynamic recipes return 1 as a hint. */
    public int resultCount() {
        return fixedResult != null && !fixedResult.isEmpty() ? fixedResult.getCount() : 1;
    }

    /** Builds the crafting grid for the chosen per-ingredient stacks (one craft). */
    public CraftingInput buildCraftingInput(List<ItemStack> chosen) {
        if (shaped) {
            ItemStack[] grid = new ItemStack[gridWidth * gridHeight];
            for (int slot = 0; slot < grid.length; slot++) {
                int idx = slot < slotToIngredient.size() ? slotToIngredient.getInt(slot) : -1;
                grid[slot] = idx >= 0 && idx < chosen.size() ? chosen.get(idx) : ItemStack.EMPTY;
            }
            List<ItemStack> list = new ArrayList<>(grid.length);
            for (ItemStack stack : grid) {
                list.add(stack == null ? ItemStack.EMPTY : stack);
            }
            return CraftingInput.of(gridWidth, gridHeight, list);
        }
        ItemStack[] grid = new ItemStack[9];
        for (int i = 0; i < grid.length; i++) {
            int idx = i < slotToIngredient.size() ? slotToIngredient.getInt(i) : -1;
            grid[i] = idx >= 0 && idx < chosen.size() ? chosen.get(idx) : ItemStack.EMPTY;
        }
        return CraftingInput.of(3, 3, List.of(grid));
    }

    /** Returns the result of the transumte recipe for the given material count (used only for planning). */
    public TransmuteResult transmuteResult() {
        if (!(recipe() instanceof TransmuteRecipe)) {
            return null;
        }
        return RecipeReflection.field(recipe(), TransmuteResult.class, "result");
    }

    public static RecipeInfo describe(RecipeHolder<?> holder) {
        Recipe<?> recipe = holder.value();
        if (recipe instanceof CraftingRecipe crafting) {
            PlacementInfo placement = recipe.placementInfo();
            if (placement.isImpossibleToPlace()) {
                return null;
            }
            List<Ingredient> ingredients = placement.ingredients();
            if (ingredients.isEmpty()) {
                return null;
            }
            IntList slots = placement.slotsToIngredientIndex();
            boolean shaped = crafting instanceof ShapedRecipe;
            int width = shaped ? ((ShapedRecipe) crafting).getWidth() : 3;
            int height = shaped ? ((ShapedRecipe) crafting).getHeight() : 3;
            ItemStack fixed = null;
            Ingredient tInput = null;
            Ingredient tMaterial = null;
            int tMin = 1;
            int tMax = 1;
            if (crafting instanceof TransmuteRecipe transmute) {
                tInput = RecipeReflection.field(transmute, Ingredient.class, "input");
                tMaterial = RecipeReflection.field(transmute, Ingredient.class, "material");
                MinMaxBounds.Ints bounds = RecipeReflection.field(transmute, MinMaxBounds.Ints.class, "materialCount");
                if (bounds != null) {
                    tMin = bounds.bounds().min().orElse(1);
                    tMax = bounds.bounds().max().orElse(8);
                }
                if (tInput == null || tMaterial == null) {
                    return null;
                }
            } else {
                ItemStackTemplate template = RecipeReflection.resultTemplate(recipe);
                if (template != null) {
                    fixed = template.create();
                }
            }
            return new RecipeInfo(holder, RecipeKind.CRAFTING, List.copyOf(ingredients), fixed,
                    shaped, width, height, slots,
                    false, false, false, tInput, tMaterial, tMin, tMax);
        }
        if (recipe instanceof SingleItemRecipe single) {
            RecipeKind kind = singleKind(recipe);
            if (kind == null) {
                return null;
            }
            ItemStackTemplate template = RecipeReflection.resultTemplate(recipe);
            if (template == null) {
                return null;
            }
            return new RecipeInfo(holder, kind, List.of(single.input()), template.create(),
                    false, 1, 1, null,
                    false, false, false, null, null, 1, 1);
        }
        if (recipe instanceof SmithingRecipe smith) {
            List<Ingredient> ingredients = new ArrayList<>();
            boolean hasTemplate = smith.templateIngredient().isPresent();
            boolean hasAddition = smith.additionIngredient().isPresent();
            if (hasTemplate) {
                ingredients.add(smith.templateIngredient().get());
            }
            ingredients.add(smith.baseIngredient());
            if (hasAddition) {
                ingredients.add(smith.additionIngredient().get());
            }
            ItemStack fixed = null;
            if (recipe instanceof SmithingTransformRecipe) {
                ItemStackTemplate template = RecipeReflection.resultTemplate(recipe);
                if (template == null) {
                    return null;
                }
                fixed = template.create();
            }
            boolean trim = recipe instanceof SmithingTrimRecipe;
            if (!trim && fixed == null) {
                return null;
            }
            return new RecipeInfo(holder, RecipeKind.SMITHING, List.copyOf(ingredients), fixed,
                    false, 1, 1, null, hasTemplate, hasAddition, trim, null, null, 1, 1);
        }
        if (recipe instanceof BrewingRecipe brewing) {
            return new RecipeInfo(holder, RecipeKind.BREWING, List.of(), brewing.getOutput().create(),
                    false, 1, 1, null, false, false, false, null, null, 1, 1);
        }
        return null;
    }

    private static RecipeKind singleKind(Recipe<?> recipe) {
        if (recipe instanceof SmeltingRecipe) {
            return RecipeKind.SMELTING;
        }
        if (recipe instanceof BlastingRecipe) {
            return RecipeKind.BLASTING;
        }
        if (recipe instanceof SmokingRecipe) {
            return RecipeKind.SMOKING;
        }
        if (recipe instanceof CampfireCookingRecipe) {
            return RecipeKind.CAMPFIRE;
        }
        if (recipe instanceof StonecutterRecipe) {
            return RecipeKind.STONECUTTING;
        }
        if (recipe instanceof AbstractCookingRecipe) {
            return RecipeKind.SMELTING;
        }
        return null;
    }

    /** Item types this recipe may produce, used for indexing candidate recipes by output. */
    public Set<Item> outputItems() {
        Set<Item> items = new LinkedHashSet<>();
        if (fixedResult != null && !fixedResult.isEmpty()) {
            items.add(fixedResult.getItem());
            return items;
        }
        if (isTransmute()) {
            TransmuteResult result = transmuteResult();
            if (result != null && result.item().isPresent()) {
                items.add(result.item().get().value());
            } else {
                transmuteInput.items().forEach(holder -> items.add(holder.value()));
            }
            return items;
        }
        if (isTrim()) {
            int baseIndex = smithHasTemplate ? 1 : 0;
            if (baseIndex < ingredients.size()) {
                ingredients.get(baseIndex).items().forEach(holder -> items.add(holder.value()));
            }
        }
        return items;
    }
}
