package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.RsiVanillaMod;
import com.jiangzairan.rsiv.binding.BindingManager;
import com.jiangzairan.rsiv.binding.NetworkData;
import com.jiangzairan.rsiv.binding.StationKind;
import com.jiangzairan.rsiv.network.RsiPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.BrewingInput;
import net.minecraft.world.item.crafting.BrewingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Server side entry point for plan previews and crafting execution.
 */
public final class CraftService {
    public static final int MAX_UI_CRAFTS = CraftPlanner.MAX_ROOT_CRAFTS;

    private static RecipeManager cachedManager;
    private static RecipeIndex cachedIndex;

    private CraftService() {
    }

    private static synchronized RecipeIndex indexOf(ServerLevel level) {
        RecipeManager manager = level.recipeAccess();
        if (manager != cachedManager || cachedIndex == null) {
            cachedIndex = RecipeIndex.build(manager);
            cachedManager = manager;
        }
        return cachedIndex;
    }

    private static boolean recipeExists(ServerLevel level, Identifier id) {
        for (RecipeHolder<?> holder : level.recipeAccess().getRecipes()) {
            if (holder.id().identifier().equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static List<ItemStack> normalizedExtras(List<ItemStack> raw) {
        List<ItemStack> extras = new ArrayList<>();
        if (raw != null) {
            for (ItemStack extra : raw) {
                if (extra != null && !extra.isEmpty()) {
                    extras.add(extra.copyWithCount(1));
                }
            }
        }
        return extras;
    }

    private static RecipeInfo resolveRoot(RecipeIndex index, List<ItemStack> extras, Identifier recipeId) {
        if (extras.size() >= 2) {
            RecipeInfo brewing = findBrewingRecipe(index, extras.get(0), extras.get(1));
            if (brewing != null) {
                return brewing;
            }
        }
        return index.byId(recipeId);
    }

    private static RecipeInfo findBrewingRecipe(RecipeIndex index, ItemStack input, ItemStack reagent) {
        BrewingInput brewingInput = new BrewingInput(input, reagent);
        for (RecipeInfo info : index.all()) {
            if (info.isBrewing() && info.recipe() instanceof BrewingRecipe brewing
                    && brewing.matches(brewingInput)) {
                return info;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Plan preview (drives the crafting plan screen)
    // ------------------------------------------------------------------

    public static void handlePlan(ServerPlayer player, RsiPayloads.PlanRequest request) {
        ServerLevel level = player.level();
        NetworkData data = NetworkData.get(level.getServer());
        BindingManager.Resolved resolved = BindingManager.resolve(level, data);
        BindingManager.syncSummary(player);

        int crafts = Math.max(1, Math.min(MAX_UI_CRAFTS, request.crafts()));
        List<ItemStack> extras = normalizedExtras(request.extras());
        ItemStack hint = request.hint() == null ? ItemStack.EMPTY : request.hint();

        if (resolved.storage().isEmpty()) {
            send(player, failureResponse(request.seq(), request.recipeId(), request.categoryId(), extras, crafts, hint,
                    RsiPayloads.PlanResponse.FAIL_NO_STORAGE, ItemStack.EMPTY, -1, hint, 0, 0, false));
            return;
        }
        StorageView storage = StorageView.of(level, resolved.storage(), player);
        RecipeIndex index;
        try {
            index = indexOf(level);
        } catch (RuntimeException e) {
            RsiVanillaMod.LOGGER.error("Failed to index recipes", e);
            send(player, failureResponse(request.seq(), request.recipeId(), request.categoryId(), extras, crafts, hint,
                    RsiPayloads.PlanResponse.FAIL_NOT_FOUND, ItemStack.EMPTY, -1, hint, 0, 0, false));
            return;
        }
        RecipeInfo root = resolveRoot(index, extras, request.recipeId());
        if (root == null) {
            int code = extras.size() < 2 && recipeExists(level, request.recipeId())
                    ? RsiPayloads.PlanResponse.FAIL_UNSUPPORTED : RsiPayloads.PlanResponse.FAIL_NOT_FOUND;
            send(player, failureResponse(request.seq(), request.recipeId(), request.categoryId(), extras, crafts, hint,
                    code, ItemStack.EMPTY, -1, hint, 0, 0, false));
            return;
        }
        RsiPayloads.PlanResponse response = buildPlan(level, index, resolved.stations(),
                resolved.stationCounts(), storage, root, crafts, extras, hint, request.seq(),
                request.recipeId(), request.categoryId());
        send(player, response);
    }

    private static void send(ServerPlayer player, RsiPayloads.PlanResponse response) {
        ServerPlayNetworking.send(player, response);
    }

    private static RsiPayloads.PlanResponse failureResponse(int seq, Identifier recipeId, Identifier categoryId,
                                                           List<ItemStack> extras, int crafts, ItemStack hint,
                                                           int code, ItemStack failItem, int failStation,
                                                           ItemStack display, int maxCrafts,
                                                           int shulkerCount, boolean shulkerCanAccept) {
        return new RsiPayloads.PlanResponse(seq, recipeId, categoryId, extras, crafts, hint, false, code,
                failItem, failStation, display, 0, maxCrafts, 0L, shulkerCount, shulkerCanAccept,
                List.of(), List.of(), List.of());
    }

    /**
     * Computes a plan preview for {@code crafts} operations without touching any real container.
     */
    public static RsiPayloads.PlanResponse buildPlan(ServerLevel level, RecipeIndex index, Set<StationKind> stations,
                                                     Map<StationKind, Integer> stationCounts, StorageView storage,
                                                     RecipeInfo root, int crafts, List<ItemStack> extras,
                                                     ItemStack hint, int seq, Identifier recipeId,
                                                     Identifier categoryId) {
        crafts = Math.max(1, Math.min(MAX_UI_CRAFTS, crafts));
        Stock initial = storage.snapshot();
        ItemStack display = hint != null && !hint.isEmpty() ? hint.copyWithCount(1)
                : (root.fixedResult != null ? root.fixedResult.copyWithCount(1) : ItemStack.EMPTY);
        if (hint == null) {
            hint = ItemStack.EMPTY;
        }
        int shulkerCount = storage.shulkerCount();
        boolean displayFitsShulker = storage.canInsertIntoShulkers(display);
        if (!stations.contains(root.station)) {
            return failureResponse(seq, recipeId, categoryId, extras, crafts, hint,
                    RsiPayloads.PlanResponse.FAIL_NO_STATION, ItemStack.EMPTY, root.station.ordinal(), display, 0,
                    shulkerCount, displayFitsShulker);
        }
        CraftPlanner planner = new CraftPlanner(level, index, stations);
        CraftPlan plan = planner.planExact(root, crafts, extras, hint, initial);
        int maxCrafts = computeMaxCrafts(level, index, stations, root, extras, hint, initial);

        if (plan == null) {
            CraftPlanner.Failure failure = planner.failure();
            int code = failCode(failure);
            ItemStack failItem = failure != null && failure.item() != null ? failure.item() : ItemStack.EMPTY;
            int failStation = failure != null && failure.station() != null ? failure.station().ordinal() : -1;
            return new RsiPayloads.PlanResponse(seq, recipeId, categoryId, extras, crafts, hint, false, code,
                    failItem, failStation, display, 0, maxCrafts, 0L, shulkerCount, displayFitsShulker,
                    List.of(), List.of(), List.of());
        }

        List<RsiPayloads.StepInfo> steps = new ArrayList<>();
        for (CraftPlan.Step step : plan.steps()) {
            steps.add(new RsiPayloads.StepInfo(step.result().copy(), step.crafts(), step.info().station.ordinal()));
        }
        List<RsiPayloads.MaterialInfo> materials = new ArrayList<>();
        List<RsiPayloads.MaterialInfo> leftovers = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> entry : plan.before().view().entrySet()) {
            int delta = plan.after().count(entry.getKey()) - entry.getValue();
            if (delta < 0) {
                materials.add(new RsiPayloads.MaterialInfo(entry.getKey().prototype(), -delta, entry.getValue()));
            }
        }
        for (Map.Entry<ItemKey, Integer> entry : plan.after().view().entrySet()) {
            int before = plan.before().count(entry.getKey());
            int delta = entry.getValue() - before;
            if (delta > 0) {
                leftovers.add(new RsiPayloads.MaterialInfo(entry.getKey().prototype(), delta, before));
            }
        }
        long totalCrafts = (long) plan.rootResult().getCount() * plan.rootCrafts();
        long estimatedTicks = CraftTiming.durationTicks(plan, stationCounts);
        return new RsiPayloads.PlanResponse(seq, recipeId, categoryId, extras, crafts, hint, true,
                RsiPayloads.PlanResponse.FAIL_NONE, ItemStack.EMPTY, -1, plan.rootResult().copyWithCount(1),
                totalCrafts, maxCrafts, estimatedTicks, shulkerCount,
                storage.canInsertIntoShulkers(plan.rootResult()), steps, materials, leftovers);
    }

    private static int computeMaxCrafts(ServerLevel level, RecipeIndex index, Set<StationKind> stations,
                                        RecipeInfo root, List<ItemStack> extras, ItemStack hint, Stock initial) {
        // Exponential probe followed by binary search: works without a small fixed ceiling.
        if (!canCraft(level, index, stations, root, extras, hint, initial, 1)) {
            return 0;
        }
        int best = 1;
        int bound = 1;
        while (best < MAX_UI_CRAFTS) {
            int next = (int) Math.min((long) MAX_UI_CRAFTS, (long) bound * 2L);
            if (next <= best) {
                break;
            }
            if (canCraft(level, index, stations, root, extras, hint, initial, next)) {
                best = next;
                bound = next;
                continue;
            }
            int low = best + 1;
            int high = next - 1;
            while (low <= high) {
                int mid = low + ((high - low) >>> 1);
                if (canCraft(level, index, stations, root, extras, hint, initial, mid)) {
                    best = mid;
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            return best;
        }
        return best;
    }

    private static boolean canCraft(ServerLevel level, RecipeIndex index, Set<StationKind> stations, RecipeInfo root,
                                    List<ItemStack> extras, ItemStack hint, Stock initial, int crafts) {
        CraftPlanner probe = new CraftPlanner(level, index, stations);
        return probe.planExact(root, crafts, extras, hint, initial) != null;
    }

    private static int failCode(CraftPlanner.Failure failure) {
        if (failure == null) {
            return RsiPayloads.PlanResponse.FAIL_MISSING;
        }
        return switch (failure.type()) {
            case NO_STATION -> RsiPayloads.PlanResponse.FAIL_NO_STATION;
            case MISSING -> RsiPayloads.PlanResponse.FAIL_MISSING;
            case NO_FUEL -> RsiPayloads.PlanResponse.FAIL_NO_FUEL;
            case TOO_COMPLEX -> RsiPayloads.PlanResponse.FAIL_TOO_COMPLEX;
            case UNSUPPORTED -> RsiPayloads.PlanResponse.FAIL_UNSUPPORTED;
        };
    }

    // ------------------------------------------------------------------
    // Execution
    // ------------------------------------------------------------------

    public static void handle(ServerPlayer player, RsiPayloads.CraftRequest request) {
        run(player, request, false);
    }

    private static void run(ServerPlayer player, RsiPayloads.CraftRequest request, boolean immediate) {
        ServerLevel level = player.level();
        NetworkData data = NetworkData.get(level.getServer());
        BindingManager.Resolved resolved = BindingManager.resolve(level, data);
        BindingManager.syncSummary(player);
        if (resolved.storage().isEmpty()) {
            fail(player, Component.translatable("rsi_vanilla.error.no_storage"));
            return;
        }
        StorageView storage = StorageView.of(level, resolved.storage(), player);
        Stock initial = storage.snapshot();
        RecipeIndex index;
        try {
            index = indexOf(level);
        } catch (RuntimeException e) {
            RsiVanillaMod.LOGGER.error("Failed to index recipes", e);
            fail(player, Component.translatable("rsi_vanilla.error.recipe_not_found"));
            return;
        }
        List<ItemStack> extras = normalizedExtras(request.extras());
        RecipeInfo root = resolveRoot(index, extras, request.recipeId());
        if (root == null) {
            if (extras.size() < 2 && recipeExists(level, request.recipeId())) {
                fail(player, Component.translatable("rsi_vanilla.error.unsupported_recipe"));
            } else {
                fail(player, Component.translatable("rsi_vanilla.error.recipe_not_found"));
            }
            return;
        }
        if (!resolved.stations().contains(root.station)) {
            fail(player, Component.translatable("rsi_vanilla.error.no_station", root.station.displayName()));
            return;
        }
        int crafts = Math.max(1, Math.min(MAX_UI_CRAFTS, request.crafts()));
        CraftPlanner planner = new CraftPlanner(level, index, resolved.stations());
        CraftPlan plan = planner.planExact(root, crafts, extras, request.hint(), initial);
        if (plan == null) {
            fail(player, failureMessage(planner.failure()));
            return;
        }
        if (!immediate) {
            long durationTicks = CraftTiming.durationTicks(plan, resolved.stationCounts());
            if (durationTicks > 0L) {
                Stock buffer = extractForJob(storage, plan);
                if (buffer == null) {
                    fail(player, Component.translatable("rsi_vanilla.error.storage_changed"));
                    return;
                }
                CraftJobManager.schedule(player, request, plan, buffer, durationTicks);
                return;
            }
        }
        apply(player, storage, plan, OutputDestination.byOrdinal(request.destination()));
    }

    /**
     * Takes all materials consumed by the plan out of storage right away (used for timed jobs
     * so the chests decrease immediately and the items can be fed to the bound machines).
     * Returns null (and rolls back) if storage no longer has everything.
     */
    private static Stock extractForJob(StorageView storage, CraftPlan plan) {
        Stock buffer = new Stock();
        List<Extracted> extracted = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> entry : plan.before().view().entrySet()) {
            int consumed = entry.getValue() - plan.after().count(entry.getKey());
            if (consumed <= 0) {
                continue;
            }
            int got = storage.extract(entry.getKey(), consumed);
            if (got > 0) {
                buffer.add(entry.getKey(), got);
                extracted.add(new Extracted(entry.getKey(), got));
            }
            if (got < consumed) {
                for (Extracted item : extracted) {
                    int max = Math.max(1, item.key().prototype().getMaxStackSize());
                    long left = item.count();
                    while (left > 0L) {
                        int chunk = (int) Math.min(left, max);
                        storage.insert(item.key().prototype().copyWithCount(chunk));
                        left -= chunk;
                    }
                }
                return null;
            }
        }
        return buffer;
    }

    private static void apply(ServerPlayer player, StorageView storage, CraftPlan plan, OutputDestination destination) {
        // 1. Extract consumed materials and store surplus/intermediates back into the bound containers.
        ItemStack rootResult = extractAndStore(storage, plan);
        if (rootResult == null) {
            fail(player, Component.translatable("rsi_vanilla.error.storage_changed"));
            return;
        }

        // 2. Deliver the crafted result in stack-sized chunks (64-bit safe for huge craft counts).
        long remainingChunks = (long) plan.rootResult().getCount() * plan.rootCrafts();
        ItemStack template = plan.rootResult().copyWithCount(1);
        int maxStack = Math.max(1, template.getMaxStackSize());
        while (remainingChunks > 0L) {
            int chunk = (int) Math.min(remainingChunks, maxStack);
            remainingChunks -= chunk;
            ItemStack part = template.copyWithCount(chunk);
            if (destination == OutputDestination.SHULKER_BOX) {
                int left = storage.insertIntoShulkers(part);
                part.setCount(left);
            }
            if (!part.isEmpty()) {
                player.getInventory().add(part);
                if (!part.isEmpty()) {
                    int left = storage.insert(part);
                    if (left > 0) {
                        player.drop(part.copyWithCount(left), false, Prediction.SERVER_ONLY);
                    }
                }
            }
        }

        long totalCount = (long) plan.rootResult().getCount() * plan.rootCrafts();
        Component name = rootResult.getHoverName();
        player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.crafted", name, totalCount));
        if (plan.totalCrafts() > 1 || plan.steps().size() > 1) {
            player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.crafted_chat",
                    name, totalCount, plan.totalCrafts(),
                    plan.steps().size()).withStyle(ChatFormatting.GREEN));
        }
    }

    /**
     * Applies a finished plan to storage: extracts consumed materials and inserts leftovers.
     * Returns the total crafted output stack, or null when storage no longer matches the plan.
     */
    public static ItemStack extractAndStore(StorageView storage, CraftPlan plan) {
        Stock before = plan.before();
        Stock after = plan.after();
        List<Extracted> extracted = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> entry : before.view().entrySet()) {
            int consumed = entry.getValue() - after.count(entry.getKey());
            if (consumed <= 0) {
                continue;
            }
            int got = storage.extract(entry.getKey(), consumed);
            if (got > 0) {
                extracted.add(new Extracted(entry.getKey(), got));
            }
            if (got < consumed) {
                for (Extracted item : extracted) {
                    storage.insert(item.key().prototype().copyWithCount(item.count()));
                }
                return null;
            }
        }
        for (Map.Entry<ItemKey, Integer> entry : after.view().entrySet()) {
            int surplus = entry.getValue() - before.count(entry.getKey());
            if (surplus <= 0) {
                continue;
            }
            storage.insert(entry.getKey().prototype().copyWithCount(surplus));
        }
        ItemStack out = plan.rootResult().copy();
        out.setCount((int) Math.min(Integer.MAX_VALUE, (long) plan.rootResult().getCount() * plan.rootCrafts()));
        return out;
    }

    private record Extracted(ItemKey key, int count) {
    }

    public static Component failureMessage(CraftPlanner.Failure failure) {
        if (failure == null) {
            return Component.translatable("rsi_vanilla.error.missing_unknown");
        }
        return switch (failure.type()) {
            case NO_STATION -> failure.station() != null
                    ? Component.translatable("rsi_vanilla.error.no_station", failure.station().displayName())
                    : Component.translatable("rsi_vanilla.error.missing_unknown");
            case MISSING -> failure.item() != null && !failure.item().isEmpty()
                    ? Component.translatable("rsi_vanilla.error.missing_material", failure.item().getHoverName())
                    : Component.translatable("rsi_vanilla.error.missing_unknown");
            case NO_FUEL -> Component.translatable("rsi_vanilla.error.missing_fuel");
            case TOO_COMPLEX -> Component.translatable("rsi_vanilla.error.too_complex");
            case UNSUPPORTED -> Component.translatable("rsi_vanilla.error.unsupported_recipe");
        };
    }

    private static void fail(ServerPlayer player, Component message) {
        player.sendSystemMessage(message.copy().withStyle(ChatFormatting.RED));
        player.sendOverlayMessage(message);
    }
}
