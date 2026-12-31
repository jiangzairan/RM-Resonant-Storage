package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.StationKind;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.predicates.PotionsPredicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.BrewingFuel;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BrewingInput;
import net.minecraft.world.item.crafting.BrewingRecipe;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PotionIngredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.item.crafting.TransmuteRecipe;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.providers.number.ints.ResolvableInt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Recursive crafting planner. It works on a simulated stock (snapshot of all bound containers),
 * builds a crafting tree using only bound workstations and finally reports the net material delta
 * so the caller can apply it to the real containers.
 */
public final class CraftPlanner {
    public enum FailType {
        MISSING,
        NO_STATION,
        NO_FUEL,
        TOO_COMPLEX,
        UNSUPPORTED
    }

    public record Failure(FailType type, ItemStack item, StationKind station, int depth, int priority) {
    }

    public static final int MAX_DEPTH = 14;
    /** Practical "unlimited" craft count ceiling (one hundred million operations). */
    public static final int MAX_ROOT_CRAFTS = 100_000_000;
    public static final int MAX_OPTIONS = 24;
    public static final int MAX_TRANSMUTE_ATTEMPTS = 96;
    private static final boolean DEBUG = Boolean.getBoolean("rsi.debug");

    private final ServerLevel level;
    private final RecipeIndex index;
    private final Set<StationKind> stations;
    private final LootContext lootContext;
    private final Map<ItemKey, Integer> burnCache = new HashMap<>();
    private final Map<ItemKey, Integer> brewUsesCache = new HashMap<>();

    private State cur;
    private Failure failure;

    private static final class State {
        final Stock stock;
        final List<CraftPlan.Step> steps = new ArrayList<>();
        final Set<Item> active = new HashSet<>();
        long fuelTicks;
        int brewUses;
        long craftsBudget;

        State(Stock stock) {
            this.stock = stock;
        }
    }

    private record Snapshot(Stock stock, int stepsSize, long fuelTicks, int brewUses, long craftsBudget) {
    }

    public CraftPlanner(ServerLevel level, RecipeIndex index, Set<StationKind> stations) {
        this.level = level;
        this.index = index;
        this.stations = stations.isEmpty() ? EnumSet.noneOf(StationKind.class) : EnumSet.copyOf(stations);
        LootParams params = new LootParams.Builder(level).create(LootContextParamSets.EMPTY);
        this.lootContext = new LootContext.Builder(params).create(Optional.empty());
    }

    public Failure failure() {
        return failure;
    }

    public CraftPlan planExact(RecipeInfo root, int crafts, List<ItemStack> extras, ItemStack hint, Stock initialStock) {
        this.failure = null;
        this.burnCache.clear();
        this.brewUsesCache.clear();
        State state = new State(initialStock.copy());
        state.craftsBudget = Math.min(4_000_000_000L, Math.max(4096L, (long) Math.max(crafts, 1) * 64L));
        this.cur = state;
        Stock before = initialStock.copy();
        if (!stations.contains(root.station)) {
            this.failure = new Failure(FailType.NO_STATION, ItemStack.EMPTY, root.station, 0, 3);
            return null;
        }
        if (crafts <= 0 || crafts > MAX_ROOT_CRAFTS) {
            this.failure = new Failure(FailType.TOO_COMPLEX, ItemStack.EMPTY, root.station, 0, 0);
            return null;
        }
        ItemStack result;
        if (root.isBrewing()) {
            result = rootBrewing(root, crafts, extras, hint);
        } else if (root.isTransmute()) {
            result = rootDynamic(root, crafts, hint, true);
        } else if (root.isTrim()) {
            result = rootDynamic(root, crafts, hint, false);
        } else {
            result = finishFixed(root, crafts, 0);
        }
        if (result == null || result.isEmpty()) {
            return null;
        }
        List<CraftPlan.Step> merged = mergeTimedSteps(state.steps);
        int total = 0;
        for (CraftPlan.Step step : merged) {
            total += step.crafts();
        }
        return new CraftPlan(root, crafts, result.copy(), before, state.stock.copy(),
                List.copyOf(merged), total);
    }

    /**
     * Per-slot recipe solving produces one timed step per ingredient slot (for example three
     * separate "smelt 1 raw iron" steps for an iron pickaxe). Merging consecutive identical timed
     * steps lets a single furnace run them as one continuous batch, which matches the banked fuel
     * accounting and keeps the physical machine executor in sync.
     */
    private static List<CraftPlan.Step> mergeTimedSteps(List<CraftPlan.Step> steps) {
        List<CraftPlan.Step> out = new ArrayList<>(steps.size());
        for (CraftPlan.Step step : steps) {
            if (!out.isEmpty()) {
                CraftPlan.Step merged = tryMergeStep(out.get(out.size() - 1), step);
                if (merged != null) {
                    out.set(out.size() - 1, merged);
                    continue;
                }
            }
            out.add(step);
        }
        return out;
    }

    private static CraftPlan.Step tryMergeStep(CraftPlan.Step a, CraftPlan.Step b) {
        if (a.info() != b.info() || !CraftTiming.isTimed(a.info().kind)) {
            return null;
        }
        if (a.result().getCount() != b.result().getCount()
                || !ItemStack.isSameItemSameComponents(a.result(), b.result())) {
            return null;
        }
        if (a.inputs().size() != b.inputs().size()) {
            return null;
        }
        for (int i = 0; i < a.inputs().size(); i++) {
            ItemStack x = a.inputs().get(i);
            ItemStack y = b.inputs().get(i);
            if (x.getCount() != y.getCount() || !ItemStack.isSameItemSameComponents(x, y)) {
                return null;
            }
        }
        long crafts = (long) a.crafts() + b.crafts();
        if (crafts > Integer.MAX_VALUE) {
            return null;
        }
        List<ItemStack> fuel = new ArrayList<>();
        for (ItemStack stack : a.fuel()) {
            mergeFuel(fuel, stack, stack.getCount());
        }
        for (ItemStack stack : b.fuel()) {
            mergeFuel(fuel, stack, stack.getCount());
        }
        return new CraftPlan.Step(a.info(), (int) crafts, a.result().copy(), copyStacks(a.inputs()), fuel);
    }

    // ------------------------------------------------------------------
    // Fixed-result recipes: crafting, cooking, stonecutting, smithing transform
    // ------------------------------------------------------------------

    private boolean solveFixed(RecipeInfo info, ItemStack proto, int missing, int depth) {
        if (info.fixedResult == null || info.fixedResult.isEmpty()) {
            return false;
        }
        if (!ItemStack.isSameItemSameComponents(info.fixedResult, proto)) {
            return false;
        }
        int resultCount = info.fixedResult.getCount();
        if (resultCount <= 0) {
            return false;
        }
        int crafts = ceilDiv(missing, resultCount);
        ItemStack result = finishFixed(info, crafts, depth);
        if (result == null) {
            return false;
        }
        long leftover = (long) crafts * result.getCount() - missing;
        if (leftover > 0) {
            cur.stock.add(ItemKey.of(result), leftover);
        }
        return true;
    }

    /** Performs exactly {@code crafts} operations of a fixed-result recipe. Returns the per-craft result. */
    private ItemStack finishFixed(RecipeInfo info, int crafts, int depth) {
        if (crafts <= 0) {
            return null;
        }
        if (cur.craftsBudget < crafts) {
            noteFailure(FailType.TOO_COMPLEX, ItemStack.EMPTY, info.station, depth);
            return null;
        }
        List<ItemStack> fuelUsed = new ArrayList<>();
        boolean fuelOk = switch (info.kind.fuelType) {
            case COOKING -> ensureBurnTicks(cookingTicks(info) * crafts, depth, fuelUsed, true);
            case BREWING -> true;
            case NONE -> true;
        };
        if (!fuelOk) {
            return null;
        }
        List<ItemStack> chosen = new ArrayList<>();
        for (int i = 0; i < info.ingredients.size(); i++) {
            chosen.add(ItemStack.EMPTY);
        }
        if (!chooseIngredients(info, crafts, chosen, 0, depth)) {
            return null;
        }
        ItemStack simulated = simulate(info, chosen);
        if (simulated == null || simulated.isEmpty()) {
            noteFailure(FailType.UNSUPPORTED, ItemStack.EMPTY, info.station, depth);
            return null;
        }
        if (info.fixedResult != null && !ItemStack.isSameItemSameComponents(simulated, info.fixedResult)) {
            noteFailure(FailType.UNSUPPORTED, ItemStack.EMPTY, info.station, depth);
            return null;
        }
        if (info.kind == RecipeKind.CRAFTING) {
            addRemainders(info, chosen, crafts);
        }
        cur.craftsBudget -= crafts;
        cur.steps.add(new CraftPlan.Step(info, crafts, simulated.copy(), copyStacks(chosen), fuelUsed));
        return simulated;
    }

    private boolean chooseIngredients(RecipeInfo info, int crafts, List<ItemStack> chosen, int idx, int depth) {
        if (idx >= info.ingredients.size()) {
            return true;
        }
        Ingredient ingredient = info.ingredients.get(idx);
        for (ItemStack option : optionStacks(ingredient)) {
            Snapshot snapshot = snapshot();
            chosen.set(idx, option);
            if (solve(option.copyWithCount(1), crafts, depth + 1)
                    && chooseIngredients(info, crafts, chosen, idx + 1, depth)) {
                return true;
            }
            restore(snapshot);
        }
        return false;
    }

    private long cookingTicks(RecipeInfo info) {
        if (info.recipe() instanceof AbstractCookingRecipe cooking) {
            return Math.max(1, cooking.cookingTime());
        }
        return 200L;
    }

    // ------------------------------------------------------------------
    // Core recursive solver
    // ------------------------------------------------------------------

    private boolean solve(ItemStack proto, int count, int depth) {
        if (count <= 0 || proto.isEmpty()) {
            return true;
        }
        ItemKey key = ItemKey.of(proto);
        int have = cur.stock.count(key);
        if (have >= count) {
            cur.stock.remove(key, count);
            return true;
        }
        int missing = count - have;
        cur.stock.remove(key, have);
        if (DEBUG) {
            com.jiangzairan.rsiv.RsiVanillaMod.LOGGER.info("[plan] {}solve({} x{}, depth={}, have={})",
                    "  ".repeat(Math.min(depth, 12)), proto.getHoverName().getString(), count, depth, have);
        }
        if (depth > MAX_DEPTH) {
            noteFailure(FailType.TOO_COMPLEX, proto, null, depth);
            return false;
        }
        Item item = proto.getItem();
        if (!cur.active.add(item)) {
            noteFailure(FailType.MISSING, proto, null, depth);
            return false;
        }
        try {
            boolean sawStation = false;
            for (RecipeInfo info : orderedCandidates(proto)) {
                if (!stations.contains(info.station)) {
                    continue;
                }
                sawStation = true;
                Snapshot snapshot = snapshot();
                boolean ok;
                try {
                    if (info.isBrewing()) {
                        ok = solveBrewing(info, proto, missing, depth);
                    } else if (info.isTransmute()) {
                        ok = solveTransmute(info, proto, missing, depth);
                    } else if (info.isTrim()) {
                        ok = solveTrim(info, proto, missing, depth);
                    } else {
                        ok = solveFixed(info, proto, missing, depth);
                    }
                } catch (RuntimeException e) {
                    ok = false;
                }
                if (DEBUG) {
                    com.jiangzairan.rsiv.RsiVanillaMod.LOGGER.info("[plan] {}  recipe {} -> {}",
                            "  ".repeat(Math.min(depth, 12)), info.holder.id().identifier(), ok ? "OK" : "fail");
                }
                if (ok) {
                    return true;
                }
                restore(snapshot);
            }
            if (!sawStation) {
                // All candidate recipes need stations that are not bound.
                StationKind needed = index.candidates(item).isEmpty() ? null : index.candidates(item).get(0).station;
                noteFailure(needed != null && !stations.contains(needed) ? FailType.NO_STATION : FailType.MISSING,
                        proto, needed, depth);
            } else {
                noteFailure(FailType.MISSING, proto, null, depth);
            }
            return false;
        } finally {
            cur.active.remove(item);
        }
    }

    private List<RecipeInfo> orderedCandidates(ItemStack proto) {
        List<RecipeInfo> list = new ArrayList<>(index.candidates(proto.getItem()));
        if (list.size() <= 1) {
            return list;
        }
        // Prefer recipes that can be satisfied from current stock with the fewest missing ingredient types.
        Map<RecipeInfo, Integer> missingScore = new HashMap<>();
        for (RecipeInfo info : list) {
            int missing = 0;
            for (Ingredient ingredient : info.ingredients) {
                if (!hasAnyOptionInStock(ingredient)) {
                    missing++;
                }
            }
            missingScore.put(info, missing);
        }
        list.sort(Comparator.comparingInt((RecipeInfo info) -> missingScore.getOrDefault(info, 0))
                .thenComparingInt(info -> info.kind.fuelType == RecipeKind.FuelType.NONE ? 0 : 1)
                .thenComparingInt(info -> info.ingredients.size())
                .thenComparing(info -> info.holder.id().identifier().toString()));
        return list;
    }

    private boolean hasAnyOptionInStock(Ingredient ingredient) {
        for (ItemStack option : optionStacks(ingredient)) {
            if (cur.stock.count(ItemKey.of(option)) > 0) {
                return true;
            }
        }
        return false;
    }

    /** Ingredient options ordered by usefulness: stocked first, then craftable, then the rest. */
    private List<ItemStack> optionStacks(Ingredient ingredient) {
        List<ItemStack> stocked = new ArrayList<>();
        List<ItemStack> craftable = new ArrayList<>();
        List<ItemStack> rest = new ArrayList<>();
        Set<ItemKey> seen = new HashSet<>();
        ingredient.items().forEach(holder -> {
            ItemStack stack = new ItemStack(holder);
            if (stack.isEmpty()) {
                return;
            }
            ItemKey key = ItemKey.of(stack);
            if (!seen.add(key)) {
                return;
            }
            if (cur.stock.count(key) > 0) {
                stocked.add(stack);
            } else if (!index.candidates(stack.getItem()).isEmpty()) {
                craftable.add(stack);
            } else {
                rest.add(stack);
            }
        });
        stocked.sort(Comparator.comparingInt((ItemStack stack) -> -cur.stock.count(ItemKey.of(stack))));
        if (craftable.size() > 1) {
            craftable.sort(Comparator.comparingInt((ItemStack stack) -> index.candidates(stack.getItem()).size()));
        }
        List<ItemStack> ordered = new ArrayList<>(stocked.size() + craftable.size() + rest.size());
        ordered.addAll(stocked);
        ordered.addAll(craftable);
        ordered.addAll(rest);
        return ordered.size() > MAX_OPTIONS ? ordered.subList(0, MAX_OPTIONS) : ordered;
    }

    private ItemStack rootDynamic(RecipeInfo info, int crafts, ItemStack hint, boolean transmute) {
        if (transmute) {
            return tryTransmute(info, crafts, false, hint, 0);
        }
        return tryTrim(info, crafts, false, hint, 0);
    }

    // ------------------------------------------------------------------
    // Transmute recipes (dyeing, waxing, ...)
    // ------------------------------------------------------------------

    private boolean solveTransmute(RecipeInfo info, ItemStack proto, int missing, int depth) {
        ItemStack out = tryTransmute(info, missing, true, proto, depth);
        if (out == null) {
            return false;
        }
        long leftover = (long) cur.steps.get(cur.steps.size() - 1).crafts() * out.getCount() - missing;
        if (leftover > 0) {
            cur.stock.add(ItemKey.of(out), leftover);
        }
        return true;
    }

    /** Tries to perform a transmute recipe. In missing mode {@code amountOrCrafts} is the missing count; otherwise exact crafts. */
    private ItemStack tryTransmute(RecipeInfo info, int amountOrCrafts, boolean missingMode, ItemStack hint, int depth) {
        TransmuteRecipe recipe = (TransmuteRecipe) info.recipe();
        List<ItemStack> inputOptions = optionStacks(info.transmuteInput);
        List<ItemStack> materialOptions = optionStacks(info.transmuteMaterial);
        if (inputOptions.isEmpty() || materialOptions.isEmpty()) {
            return null;
        }
        boolean hinted = hint != null && !hint.isEmpty();
        int attempts = 0;
        for (ItemStack inputOption : inputOptions) {
            for (int k = info.transmuteMin; k <= info.transmuteMax && k <= 8; k++) {
                for (ItemStack materialOption : materialOptions) {
                    if (++attempts > MAX_TRANSMUTE_ATTEMPTS) {
                        noteFailure(FailType.MISSING, null, null, depth);
                        return null;
                    }
                    if (hinted && inputOption.getCount() > 0) {
                        // quick filter: the input item type must be able to produce the hinted item
                        // (no cheap check available, full simulation below decides)
                    }
                    ItemStack[] grid = new ItemStack[9];
                    for (int i = 0; i < grid.length; i++) {
                        grid[i] = ItemStack.EMPTY;
                    }
                    grid[0] = inputOption.copyWithCount(1);
                    for (int i = 1; i <= k && i < grid.length; i++) {
                        grid[i] = materialOption.copyWithCount(1);
                    }
                    CraftingInput input = CraftingInput.of(3, 3, List.of(grid));
                    if (!recipe.matches(input, level)) {
                        continue;
                    }
                    ItemStack out = recipe.assemble(input);
                    if (out.isEmpty()) {
                        continue;
                    }
                    if (hinted && !ItemStack.isSameItemSameComponents(out, hint)) {
                        continue;
                    }
                    int resultCount = out.getCount();
                    int crafts = missingMode ? ceilDiv(amountOrCrafts, resultCount) : amountOrCrafts;
                    if (crafts <= 0) {
                        continue;
                    }
                    if (cur.craftsBudget < crafts) {
                        noteFailure(FailType.TOO_COMPLEX, ItemStack.EMPTY, info.station, depth);
                        return null;
                    }
                    Snapshot snapshot = snapshot();
                    boolean ok = solve(inputOption.copyWithCount(1), crafts, depth + 1);
                    if (ok && k > 0) {
                        ok = solve(materialOption.copyWithCount(1), (int) Math.min(Integer.MAX_VALUE, (long) crafts * k), depth + 1);
                    }
                    if (!ok) {
                        restore(snapshot);
                        continue;
                    }
                    NonNullList<ItemStack> remaining = recipe.getRemainingItems(input);
                    for (ItemStack stack : remaining) {
                        if (!stack.isEmpty()) {
                            cur.stock.add(ItemKey.of(stack), (long) stack.getCount() * crafts);
                        }
                    }
                    cur.craftsBudget -= crafts;
                    List<ItemStack> tInputs = new ArrayList<>();
                    tInputs.add(inputOption.copyWithCount(1));
                    if (k > 0) {
                        tInputs.add(materialOption.copyWithCount(k));
                    }
                    cur.steps.add(new CraftPlan.Step(info, crafts, out.copy(), tInputs, List.of()));
                    return out;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Smithing trim recipes
    // ------------------------------------------------------------------

    private boolean solveTrim(RecipeInfo info, ItemStack proto, int missing, int depth) {
        ItemStack out = tryTrim(info, missing, true, proto, depth);
        if (out == null) {
            return false;
        }
        int crafts = cur.steps.get(cur.steps.size() - 1).crafts();
        long leftover = (long) crafts * out.getCount() - missing;
        if (leftover > 0) {
            cur.stock.add(ItemKey.of(out), leftover);
        }
        return true;
    }

    private ItemStack tryTrim(RecipeInfo info, int amountOrCrafts, boolean missingMode, ItemStack hint, int depth) {
        SmithingTrimRecipe recipe = (SmithingTrimRecipe) info.recipe();
        int baseIdx = info.smithHasTemplate ? 1 : 0;
        List<ItemStack> templateOptions = info.smithHasTemplate ? optionStacks(info.ingredients.get(0)) : List.of(ItemStack.EMPTY);
        List<ItemStack> baseOptions = optionStacks(info.ingredients.get(baseIdx));
        List<ItemStack> additionOptions = info.smithHasAddition
                ? optionStacks(info.ingredients.get(info.ingredients.size() - 1)) : List.of(ItemStack.EMPTY);
        int attempts = 0;
        for (ItemStack base : baseOptions) {
            if (hint != null && !hint.isEmpty() && base.getItem() != hint.getItem()) {
                continue;
            }
            for (ItemStack addition : additionOptions) {
                for (ItemStack template : templateOptions) {
                    if (++attempts > MAX_TRANSMUTE_ATTEMPTS) {
                        noteFailure(FailType.MISSING, null, null, depth);
                        return null;
                    }
                    SmithingRecipeInput input = new SmithingRecipeInput(
                            template.copyWithCount(1), base.copyWithCount(1), addition.copyWithCount(1));
                    if (!recipe.matches(input, level)) {
                        continue;
                    }
                    ItemStack out = recipe.assemble(input);
                    if (out.isEmpty()) {
                        continue;
                    }
                    if (hint != null && !hint.isEmpty() && !ItemStack.isSameItemSameComponents(out, hint)) {
                        continue;
                    }
                    int resultCount = out.getCount();
                    int crafts = missingMode ? ceilDiv(amountOrCrafts, resultCount) : amountOrCrafts;
                    if (crafts <= 0) {
                        continue;
                    }
                    if (cur.craftsBudget < crafts) {
                        noteFailure(FailType.TOO_COMPLEX, ItemStack.EMPTY, info.station, depth);
                        return null;
                    }
                    Snapshot snapshot = snapshot();
                    boolean ok = true;
                    if (info.smithHasTemplate) {
                        ok = solve(template.copyWithCount(1), crafts, depth + 1);
                    }
                    if (ok) {
                        ok = solve(base.copyWithCount(1), crafts, depth + 1);
                    }
                    if (ok && info.smithHasAddition) {
                        ok = solve(addition.copyWithCount(1), crafts, depth + 1);
                    }
                    if (!ok) {
                        restore(snapshot);
                        continue;
                    }
                    cur.craftsBudget -= crafts;
                    List<ItemStack> sInputs = new ArrayList<>();
                    if (info.smithHasTemplate) {
                        sInputs.add(template.copyWithCount(1));
                    }
                    sInputs.add(base.copyWithCount(1));
                    if (info.smithHasAddition) {
                        sInputs.add(addition.copyWithCount(1));
                    }
                    cur.steps.add(new CraftPlan.Step(info, crafts, out.copy(), sInputs, List.of()));
                    return out;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Brewing
    // ------------------------------------------------------------------

    private boolean solveBrewing(RecipeInfo info, ItemStack proto, int missing, int depth) {
        BrewingRecipe recipe = (BrewingRecipe) info.recipe();
        ItemStack out = recipe.getOutput().create();
        if (out.isEmpty() || !ItemStack.isSameItemSameComponents(out, proto)) {
            return false;
        }
        int crafts = ceilDiv(missing, out.getCount());
        ItemStack result = brew(recipe, info, crafts, null, null, depth);
        if (result == null) {
            return false;
        }
        long leftover = (long) crafts * result.getCount() - missing;
        if (leftover > 0) {
            cur.stock.add(ItemKey.of(result), leftover);
        }
        return true;
    }

    private ItemStack rootBrewing(RecipeInfo info, int crafts, List<ItemStack> extras, ItemStack hint) {
        BrewingRecipe recipe = (BrewingRecipe) info.recipe();
        ItemStack input = extras != null && extras.size() > 0 ? extras.get(0) : null;
        ItemStack reagent = extras != null && extras.size() > 1 ? extras.get(1) : null;
        return brew(recipe, info, crafts, input, reagent, 0);
    }

    private ItemStack brew(BrewingRecipe recipe, RecipeInfo info, int crafts, ItemStack forcedInput,
                           ItemStack forcedReagent, int depth) {
        if (crafts <= 0) {
            return null;
        }
        if (cur.craftsBudget < crafts) {
            noteFailure(FailType.TOO_COMPLEX, ItemStack.EMPTY, info.station, depth);
            return null;
        }
        List<ItemStack> fuelUsed = new ArrayList<>();
        Snapshot outer = snapshot();
        if (!ensureBrewUses(crafts, depth, fuelUsed, true)) {
            restore(outer);
            return null;
        }
        List<ItemStack> inputs = forcedInput != null && !forcedInput.isEmpty()
                ? List.of(forcedInput) : potionCandidates(recipe.getInput());
        List<ItemStack> reagents = forcedReagent != null && !forcedReagent.isEmpty()
                ? List.of(forcedReagent) : potionCandidates(recipe.getReagent());
        for (ItemStack input : inputs) {
            for (ItemStack reagent : reagents) {
                BrewingInput brewingInput = new BrewingInput(input.copyWithCount(1), reagent.copyWithCount(1));
                if (!recipe.matches(brewingInput)) {
                    continue;
                }
                ItemStack out = recipe.assemble(brewingInput);
                if (out.isEmpty()) {
                    continue;
                }
                Snapshot snapshot = snapshot();
                if (!solve(input.copyWithCount(1), crafts, depth + 1)) {
                    restore(snapshot);
                    continue;
                }
                if (!solve(reagent.copyWithCount(1), crafts, depth + 1)) {
                    restore(snapshot);
                    continue;
                }
                cur.craftsBudget -= crafts;
                cur.steps.add(new CraftPlan.Step(info, crafts, out.copy(),
                        List.of(input.copyWithCount(1), reagent.copyWithCount(1)), fuelUsed));
                return out;
            }
        }
        restore(outer);
        return null;
    }

    private List<ItemStack> potionCandidates(PotionIngredient ingredient) {
        List<ItemStack> stocked = new ArrayList<>();
        List<ItemStack> rest = new ArrayList<>();
        List<ItemStack> items = new ArrayList<>();
        ingredient.ingredient().items().forEach(holder -> items.add(new ItemStack(holder)));
        Optional<PotionsPredicate> predicate = ingredient.potions();
        if (predicate.isEmpty()) {
            for (ItemStack stack : items) {
                addPotionCandidate(stack, stocked, rest);
            }
        } else {
            for (ItemStack base : items) {
                Item item = base.getItem();
                for (Holder.Reference<net.minecraft.world.item.alchemy.Potion> potion : BuiltInRegistries.POTION.holders()) {
                    ItemStack stack = PotionContents.createItemStack(item, potion);
                    PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
                    if (contents != null && predicate.get().matches(contents)) {
                        addPotionCandidate(stack, stocked, rest);
                    }
                }
            }
        }
        stocked.sort(Comparator.comparingInt((ItemStack stack) -> -cur.stock.count(ItemKey.of(stack))));
        List<ItemStack> ordered = new ArrayList<>(stocked.size() + rest.size());
        ordered.addAll(stocked);
        ordered.addAll(rest);
        return ordered.size() > 64 ? ordered.subList(0, 64) : ordered;
    }

    private void addPotionCandidate(ItemStack stack, List<ItemStack> stocked, List<ItemStack> rest) {
        if (cur.stock.count(ItemKey.of(stack)) > 0) {
            stocked.add(stack);
        } else {
            rest.add(stack);
        }
    }

    private boolean ensureBrewUses(int crafts, int depth, List<ItemStack> fuelUsed, boolean bank) {
        if (bank && cur.brewUses >= crafts) {
            cur.brewUses -= crafts;
            return true;
        }
        long deficit = bank ? (long) crafts - cur.brewUses : crafts;
        while (deficit > 0) {
            FuelChoice choice = pickFuel(deficit, true);
            if (choice == null) {
                noteFailure(FailType.NO_FUEL, ItemStack.EMPTY, null, depth);
                return false;
            }
            cur.stock.remove(choice.key, 1);
            mergeFuel(fuelUsed, choice.key.prototype());
            if (bank) {
                cur.brewUses += choice.value;
                deficit = (long) crafts - cur.brewUses;
            } else {
                deficit -= choice.value;
            }
            if (choice.remainder != null) {
                cur.stock.add(ItemKey.of(choice.remainder), 1);
            }
        }
        if (bank) {
            cur.brewUses -= crafts;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Fuel handling
    // ------------------------------------------------------------------

    private boolean ensureBurnTicks(long ticks, int depth, List<ItemStack> fuelUsed, boolean bank) {
        if (ticks <= 0) {
            return true;
        }
        if (bank && cur.fuelTicks >= ticks) {
            cur.fuelTicks -= ticks;
            return true;
        }
        long deficit = bank ? ticks - cur.fuelTicks : ticks;
        while (deficit > 0) {
            FuelChoice choice = pickFuel(deficit, false);
            if (choice == null) {
                noteFailure(FailType.NO_FUEL, ItemStack.EMPTY, null, depth);
                return false;
            }
            cur.stock.remove(choice.key, 1);
            mergeFuel(fuelUsed, choice.key.prototype());
            if (bank) {
                cur.fuelTicks += choice.value;
                deficit = ticks - cur.fuelTicks;
            } else {
                deficit -= choice.value;
            }
            if (choice.remainder != null) {
                cur.stock.add(ItemKey.of(choice.remainder), 1);
            }
        }
        if (bank) {
            cur.fuelTicks -= ticks;
        }
        return true;
    }

    private record FuelChoice(ItemKey key, int value, ItemStack remainder) {
    }

    /**
     * Picks a fuel item from stock for the given deficit. Prefers the highest burn value so
     * dedicated fuels (coal, charcoal, blaze rods...) are consumed before crafting materials
     * such as logs or planks.
     */
    private FuelChoice pickFuel(long deficit, boolean brewing) {
        FuelChoice best = null;
        for (Map.Entry<ItemKey, Integer> entry : cur.stock.view().entrySet()) {
            if (entry.getValue() <= 0) {
                continue;
            }
            ItemStack stack = entry.getKey().proto();
            int value;
            if (brewing) {
                value = brewUses(stack);
            } else {
                value = burnTime(stack);
            }
            if (value <= 0) {
                continue;
            }
            ItemStack remainder = null;
            ItemStackTemplate remainderTemplate = stack.getItem().getCraftingRemainder();
            if (remainderTemplate != null) {
                remainder = remainderTemplate.create();
            }
            FuelChoice choice = new FuelChoice(entry.getKey(), value, remainder);
            if (best == null || betterFuel(choice, best)) {
                best = choice;
            }
        }
        return best;
    }

    private boolean betterFuel(FuelChoice candidate, FuelChoice current) {
        if (candidate.value != current.value) {
            return candidate.value > current.value;
        }
        boolean candidateActive = cur.active.contains(candidate.key.item());
        boolean currentActive = cur.active.contains(current.key.item());
        if (candidateActive != currentActive) {
            return !candidateActive;
        }
        return candidate.key.toString().compareTo(current.key.toString()) < 0;
    }

    private int burnTime(ItemStack stack) {
        ItemKey key = ItemKey.of(stack);
        Integer cached = burnCache.get(key);
        if (cached != null) {
            return cached;
        }
        int value = 0;
        try {
            if (stack.get(DataComponents.COOKING_FUEL) != null) {
                value = ResolvableInt.getFromItem(stack, DataComponents.COOKING_FUEL,
                        net.minecraft.world.item.component.CookingFuel::burnTime, lootContext, 0);
            }
        } catch (RuntimeException ignored) {
            value = 0;
        }
        burnCache.put(key, value);
        return value;
    }

    private int brewUses(ItemStack stack) {
        ItemKey key = ItemKey.of(stack);
        Integer cached = brewUsesCache.get(key);
        if (cached != null) {
            return cached;
        }
        int value = 0;
        try {
            BrewingFuel fuel = stack.get(DataComponents.BREWING_FUEL);
            if (fuel != null) {
                value = fuel.uses().get(lootContext, 0);
            }
        } catch (RuntimeException ignored) {
            value = 0;
        }
        brewUsesCache.put(key, value);
        return value;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    @SuppressWarnings({"rawtypes", "unchecked"})
    private ItemStack simulate(RecipeInfo info, List<ItemStack> chosen) {
        Recipe recipe = info.recipe();
        return switch (info.kind) {
            case CRAFTING -> {
                CraftingRecipe crafting = (CraftingRecipe) recipe;
                CraftingInput input = info.buildCraftingInput(chosen);
                yield crafting.matches(input, level) ? crafting.assemble(input) : null;
            }
            case SMELTING, BLASTING, SMOKING, CAMPFIRE, STONECUTTING -> {
                SingleRecipeInput input = new SingleRecipeInput(chosen.get(0).copyWithCount(1));
                yield recipe.matches(input, level) ? recipe.assemble(input) : null;
            }
            case SMITHING -> {
                ItemStack template = info.smithHasTemplate ? chosen.get(0).copyWithCount(1) : ItemStack.EMPTY;
                int baseIdx = info.smithHasTemplate ? 1 : 0;
                ItemStack base = chosen.get(baseIdx).copyWithCount(1);
                ItemStack addition = info.smithHasAddition
                        ? chosen.get(chosen.size() - 1).copyWithCount(1) : ItemStack.EMPTY;
                SmithingRecipeInput input = new SmithingRecipeInput(template, base, addition);
                yield recipe.matches(input, level) ? recipe.assemble(input) : null;
            }
            default -> null;
        };
    }

    private void addRemainders(RecipeInfo info, List<ItemStack> chosen, int crafts) {
        CraftingRecipe recipe = (CraftingRecipe) info.recipe();
        CraftingInput input = info.buildCraftingInput(chosen);
        NonNullList<ItemStack> remaining;
        try {
            remaining = recipe.getRemainingItems(input);
        } catch (RuntimeException e) {
            return;
        }
        for (ItemStack stack : remaining) {
            if (!stack.isEmpty()) {
                cur.stock.add(ItemKey.of(stack), (long) stack.getCount() * crafts);
            }
        }
    }

    private Snapshot snapshot() {
        return new Snapshot(cur.stock.copy(), cur.steps.size(), cur.fuelTicks, cur.brewUses, cur.craftsBudget);
    }

    private void restore(Snapshot snapshot) {
        cur.stock.restoreFrom(snapshot.stock());
        while (cur.steps.size() > snapshot.stepsSize()) {
            cur.steps.remove(cur.steps.size() - 1);
        }
        cur.fuelTicks = snapshot.fuelTicks();
        cur.brewUses = snapshot.brewUses();
        cur.craftsBudget = snapshot.craftsBudget();
    }

    private void noteFailure(FailType type, ItemStack item, StationKind station, int depth) {
        int priority = switch (type) {
            case MISSING -> 4;
            case NO_FUEL -> 3;
            case NO_STATION -> 2;
            case UNSUPPORTED -> 1;
            case TOO_COMPLEX -> 0;
        };
        if (DEBUG) {
            com.jiangzairan.rsiv.RsiVanillaMod.LOGGER.info("[plan] note failure {} item={} station={} depth={} prio={}",
                    type, item, station, depth, priority);
        }
        if (failure == null || depth > failure.depth || (depth == failure.depth && priority > failure.priority)) {
            failure = new Failure(type, item == null ? ItemStack.EMPTY : item.copy(), station, depth, priority);
        }
    }

    private static void mergeFuel(List<ItemStack> fuelUsed, ItemStack one) {
        mergeFuel(fuelUsed, one, 1);
    }

    private static void mergeFuel(List<ItemStack> fuelUsed, ItemStack one, int amount) {
        if (one.isEmpty() || amount <= 0) {
            return;
        }
        for (ItemStack existing : fuelUsed) {
            if (ItemStack.isSameItemSameComponents(existing, one)) {
                existing.setCount(existing.getCount() + amount);
                return;
            }
        }
        fuelUsed.add(one.copyWithCount(amount));
    }

    private static List<ItemStack> copyStacks(List<ItemStack> stacks) {
        List<ItemStack> copy = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            copy.add(stack.copy());
        }
        return copy;
    }

    private static int ceilDiv(int a, int b) {
        return (a + b - 1) / b;
    }
}
