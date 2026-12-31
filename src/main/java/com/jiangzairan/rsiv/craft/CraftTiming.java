package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.StationKind;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Real-time durations for machine steps in a crafting plan.
 * Furnace / smoker / blast furnace use the recipe cooking time (200 / 200 / 100 ticks),
 * campfire uses its cooking time (600 ticks, 4 slots per campfire) and a brewing stand
 * takes 400 ticks per brew. Multiple bound stations of the same kind work in parallel.
 */
public final class CraftTiming {
    public static final long BREW_TICKS = 400L;
    public static final int CAMPFIRE_SLOTS = 4;

    private CraftTiming() {
    }

    public static boolean isTimed(RecipeKind kind) {
        return switch (kind) {
            case SMELTING, BLASTING, SMOKING, CAMPFIRE, BREWING -> true;
            default -> false;
        };
    }

    public static long stepTicks(RecipeInfo info) {
        if (info.kind == RecipeKind.BREWING) {
            return BREW_TICKS;
        }
        if (info.recipe() instanceof AbstractCookingRecipe cooking) {
            return Math.max(1L, cooking.cookingTime());
        }
        return 200L;
    }

    public static int parallelism(RecipeKind kind, StationKind station, Map<StationKind, Integer> stationCounts) {
        int count = stationCounts == null ? 0 : stationCounts.getOrDefault(station, 0);
        if (count <= 0) {
            count = 1;
        }
        if (kind == RecipeKind.CAMPFIRE) {
            return count * CAMPFIRE_SLOTS;
        }
        return count;
    }

    /** Total wall-clock ticks needed for all timed steps of a plan (steps run one after another). */
    public static long durationTicks(CraftPlan plan, Map<StationKind, Integer> stationCounts) {
        if (plan == null) {
            return 0L;
        }
        long total = 0L;
        List<CraftPlan.Step> steps = plan.steps();
        for (CraftPlan.Step step : steps) {
            RecipeInfo info = step.info();
            if (!isTimed(info.kind)) {
                continue;
            }
            int parallel = Math.max(1, parallelism(info.kind, info.station, stationCounts));
            long batches = ((long) step.crafts() + parallel - 1L) / parallel;
            total += batches * stepTicks(info);
        }
        return total;
    }

    public static String secondsText(long ticks) {
        double seconds = ticks / 20.0D;
        if (seconds >= 60.0D) {
            return String.format(Locale.ROOT, "%.1f", seconds);
        }
        return String.format(Locale.ROOT, "%.1f", seconds);
    }
}
