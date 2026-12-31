package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.Binding;
import com.jiangzairan.rsiv.binding.NetworkData;
import com.jiangzairan.rsiv.binding.StationKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BrewingFuel;
import net.minecraft.world.item.component.CookingFuel;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.providers.number.ints.ResolvableInt;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Physical machine executors for timed crafting jobs: items and fuel are really inserted into the
 * bound furnace / blast furnace / smoker / campfire / brewing stand blocks, vanilla ticks them,
 * and finished outputs are collected back into the job buffer.
 *
 * <p>Item conservation rules: every item that was taken from the job buffer but is not actually
 * burned / brewed / cooked is returned to the buffer when the step finishes or is aborted, so no
 * fuel or ingredient is silently destroyed when a bulk job ends early.</p>
 */
final class JobMachines {
    private JobMachines() {
    }

    interface Machine {
        boolean tick(ServerLevel level, Stock buffer);

        void abort(ServerLevel level, Stock buffer);
    }

    private record Station(BlockPos pos, Container container, BlockEntity entity) {
    }

    static Machine create(ServerLevel level, JobStep step, Map<ItemKey, Long> fuelPool, Stock buffer) {
        return switch (step.kind) {
            case SMELTING, BLASTING, SMOKING -> new FurnaceMachine(level, step, fuelPool, buffer);
            case CAMPFIRE -> new CampfireMachine(level, step);
            case BREWING -> new BrewMachine(level, step, fuelPool, buffer);
            default -> null;
        };
    }

    // ------------------------------------------------------------------
    // shared helpers
    // ------------------------------------------------------------------

    private static List<Station> findStations(ServerLevel level, StationKind kind) {
        List<Station> list = new ArrayList<>();
        NetworkData data = NetworkData.get(level.getServer());
        for (Binding binding : data.getBindings(level.dimension().identifier())) {
            if (!binding.isStation() || binding.station() != kind) {
                continue;
            }
            BlockPos pos = binding.pos();
            BlockState state = level.getBlockState(pos);
            if (StationKind.of(state) != kind) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) {
                list.add(new Station(pos.immutable(), be instanceof Container c ? c : null, be));
            }
        }
        return list;
    }

    private static boolean isEmpty(Container c) {
        if (c == null) {
            return false;
        }
        for (int i = 0; i < c.getContainerSize(); i++) {
            if (!c.getItem(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static LootContext lootContext(ServerLevel level) {
        LootParams params = new LootParams.Builder(level).create(LootContextParamSets.EMPTY);
        return new LootContext.Builder(params).create(Optional.empty());
    }

    private static int burnTicks(ServerLevel level, ItemStack stack) {
        try {
            if (stack.get(DataComponents.COOKING_FUEL) == null) {
                return 0;
            }
            return ResolvableInt.getFromItem(stack, DataComponents.COOKING_FUEL, CookingFuel::burnTime,
                    lootContext(level), 0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static int brewUses(ServerLevel level, ItemStack stack) {
        try {
            BrewingFuel fuel = stack.get(DataComponents.BREWING_FUEL);
            if (fuel == null) {
                return 0;
            }
            return fuel.uses().get(lootContext(level), 0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static void addLogicalOutput(Stock buffer, JobStep step, long remainingOutputs) {
        if (remainingOutputs > 0L) {
            buffer.add(ItemKey.of(step.result), remainingOutputs);
        }
    }

    private static void addGrouped(List<ItemStack> list, ItemStack proto, long count) {
        if (count <= 0L) {
            return;
        }
        for (ItemStack existing : list) {
            if (ItemStack.isSameItemSameComponents(existing, proto)) {
                existing.setCount((int) Math.min(Integer.MAX_VALUE, (long) existing.getCount() + count));
                return;
            }
        }
        list.add(proto.copyWithCount((int) Math.min(Integer.MAX_VALUE, count)));
    }

    /** Takes one stack (up to max stack size) of the next fuel in the grouped map; null when empty. */
    private static ItemStack nextGrouped(Map<ItemKey, Long> grouped) {
        Iterator<Map.Entry<ItemKey, Long>> iterator = grouped.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<ItemKey, Long> entry = iterator.next();
            long count = entry.getValue();
            if (count <= 0L) {
                iterator.remove();
                continue;
            }
            ItemStack proto = entry.getKey().prototype();
            int max = Math.max(1, Math.min(64, proto.getMaxStackSize()));
            int n = (int) Math.min(count, max);
            entry.setValue(count - n);
            if (entry.getValue() <= 0L) {
                iterator.remove();
            }
            return proto.copyWithCount(n);
        }
        return null;
    }

    /** Gives back fuel items that were reserved from the job pool but never used. */
    private static void returnTaken(List<ItemStack> taken, Map<ItemKey, Long> fuelPool, Stock buffer) {
        for (ItemStack fuel : taken) {
            if (fuel.isEmpty()) {
                continue;
            }
            ItemKey key = ItemKey.of(fuel);
            fuelPool.merge(key, (long) fuel.getCount(), Long::sum);
            buffer.add(key, (long) fuel.getCount());
        }
    }

    /** Gives back a fuel share that was reserved from the pool but not handed to any station. */
    private static void returnShare(Map<ItemKey, Long> share, Map<ItemKey, Long> fuelPool, Stock buffer) {
        if (share == null) {
            return;
        }
        for (Map.Entry<ItemKey, Long> entry : share.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0L) {
                fuelPool.merge(entry.getKey(), entry.getValue(), Long::sum);
                buffer.add(entry.getKey(), entry.getValue());
            }
        }
    }

    // ------------------------------------------------------------------
    // Furnace / blast furnace / smoker
    // ------------------------------------------------------------------

    static final class FurnaceMachine implements Machine {
        private static final int INPUT = 0;
        private static final int FUEL = 1;
        private static final int OUTPUT = 2;

        private final JobStep step;
        private final int cookTicks;
        private final int resultCount;
        private final long totalExpected;
        private final ItemStack inputTemplate;
        private final List<St> stations = new ArrayList<>();
        private long produced;

        private static final class St {
            final BlockPos pos;
            final Container c;
            long inputRemaining;
            final Map<ItemKey, Long> fuel = new LinkedHashMap<>();
            boolean dead;

            St(BlockPos pos, Container c) {
                this.pos = pos;
                this.c = c;
            }
        }

        FurnaceMachine(ServerLevel level, JobStep step, Map<ItemKey, Long> fuelPool, Stock buffer) {
            this.step = step;
            this.cookTicks = (int) Math.max(1L, step.ticksPerCraft);
            this.resultCount = Math.max(1, step.result.getCount());
            this.totalExpected = (long) step.crafts * resultCount;
            this.inputTemplate = step.inputs.isEmpty() ? ItemStack.EMPTY : step.inputs.get(0).copyWithCount(1);
            if (inputTemplate.isEmpty()) {
                return;
            }
            List<Station> usable = new ArrayList<>();
            for (Station s : findStations(level, step.station)) {
                Container c = s.container();
                if (c == null || c.getContainerSize() < 3) {
                    continue;
                }
                if (!c.getItem(INPUT).isEmpty() || !c.getItem(OUTPUT).isEmpty()) {
                    // Never mix our batch with items the player left in the input / output slot.
                    continue;
                }
                ItemStack existingFuel = c.getItem(FUEL);
                if (!existingFuel.isEmpty() && burnTicks(level, existingFuel) <= 0) {
                    // An unburnable item blocks the fuel slot, so vanilla would never light up.
                    continue;
                }
                // A furnace that already holds burnable fuel (a very common player setup) is fine:
                // the leftover fuel is returned to the network when the step ends.
                usable.add(s);
            }
            if (usable.isEmpty()) {
                return;
            }
            // Take enough whole fuel items from the job fuel pool to cover this step's cooking ticks.
            long ticksNeeded = (long) step.crafts * cookTicks;
            List<ItemStack> taken = new ArrayList<>();
            long burnSum = 0L;
            while (burnSum < ticksNeeded) {
                ItemKey bestKey = null;
                int bestBurn = 0;
                for (Map.Entry<ItemKey, Long> entry : fuelPool.entrySet()) {
                    if (entry.getValue() == null || entry.getValue() <= 0L) {
                        continue;
                    }
                    int burn = burnTicks(level, entry.getKey().prototype());
                    if (burn > bestBurn) {
                        bestBurn = burn;
                        bestKey = entry.getKey();
                    }
                }
                if (bestKey == null || bestBurn <= 0) {
                    returnTaken(taken, fuelPool, buffer);
                    return; // not enough fuel -> fallback logical
                }
                long avail = fuelPool.getOrDefault(bestKey, 0L);
                long need = Math.min(avail, (ticksNeeded - burnSum + bestBurn - 1L) / bestBurn);
                if (need <= 0L) {
                    returnTaken(taken, fuelPool, buffer);
                    return;
                }
                addGrouped(taken, bestKey.prototype(), need);
                fuelPool.put(bestKey, avail - need);
                buffer.removeLong(bestKey, need);
                burnSum += need * bestBurn;
            }
            long fuelItemCount = 0L;
            for (ItemStack fuel : taken) {
                fuelItemCount += fuel.getCount();
            }
            int maxK = (int) Math.min(usable.size(), fuelItemCount);
            int chosenK = 0;
            List<Map<ItemKey, Long>> chosenShare = null;
            List<Long> chosenCapacity = null;
            for (int k = maxK; k >= 1; k--) {
                List<Map<ItemKey, Long>> shares = new ArrayList<>();
                long[] stationBurn = new long[k];
                for (int i = 0; i < k; i++) {
                    shares.add(new LinkedHashMap<>());
                }
                for (ItemStack fuel : taken) {
                    ItemKey key = ItemKey.of(fuel);
                    int burn = burnTicks(level, fuel);
                    long count = fuel.getCount();
                    long base = count / k;
                    long rem = count % k;
                    for (int i = 0; i < k; i++) {
                        long share = base + (i < rem ? 1L : 0L);
                        if (share > 0L) {
                            shares.get(i).merge(key, share, Long::sum);
                            stationBurn[i] += share * burn;
                        }
                    }
                }
                long[] capacity = new long[k];
                long sumCapacity = 0L;
                for (int i = 0; i < k; i++) {
                    capacity[i] = stationBurn[i] / cookTicks;
                    sumCapacity += capacity[i];
                }
                if (sumCapacity >= step.crafts) {
                    chosenK = k;
                    chosenShare = shares;
                    chosenCapacity = new ArrayList<>();
                    for (long c : capacity) {
                        chosenCapacity.add(c);
                    }
                    break;
                }
            }
            if (chosenK == 0) {
                returnTaken(taken, fuelPool, buffer);
                return;
            }
            long remaining = step.crafts;
            for (int i = 0; i < chosenK; i++) {
                long assign = remaining > 0L ? Math.min(chosenCapacity.get(i), remaining) : 0L;
                if (assign <= 0L) {
                    // This station is not needed: give its fuel share back instead of burning it.
                    returnShare(chosenShare.get(i), fuelPool, buffer);
                    continue;
                }
                St st = new St(usable.get(i).pos(), usable.get(i).container());
                st.inputRemaining = assign;
                st.fuel.putAll(chosenShare.get(i));
                remaining -= assign;
                stations.add(st);
                feed(st);
            }
        }

        private boolean feed(St st) {
            boolean changed = false;
            Container c = st.c;
            if (c.getItem(INPUT).isEmpty() && st.inputRemaining > 0L) {
                int max = Math.max(1, Math.min(64, inputTemplate.getMaxStackSize()));
                int n = (int) Math.min(st.inputRemaining, max);
                c.setItem(INPUT, inputTemplate.copyWithCount(n));
                st.inputRemaining -= n;
                changed = true;
            }
            if (c.getItem(FUEL).isEmpty()) {
                ItemStack next = nextGrouped(st.fuel);
                if (next != null) {
                    c.setItem(FUEL, next);
                    changed = true;
                }
            }
            if (changed) {
                c.setChanged();
            }
            return changed;
        }

        @Override
        public boolean tick(ServerLevel level, Stock buffer) {
            if (produced >= totalExpected) {
                finish(level, buffer);
                return true;
            }
            if (stations.isEmpty()) {
                addLogicalOutput(buffer, step, totalExpected - produced);
                produced = totalExpected;
                return true;
            }
            for (St st : stations) {
                if (st.dead) {
                    continue;
                }
                BlockEntity be = level.getBlockEntity(st.pos);
                if (be != st.c || StationKind.of(level.getBlockState(st.pos)) != step.station) {
                    st.dead = true;
                    continue;
                }
                ItemStack out = st.c.getItem(OUTPUT);
                if (!out.isEmpty()) {
                    buffer.add(out.copy());
                    produced += out.getCount();
                    st.c.setItem(OUTPUT, ItemStack.EMPTY);
                    st.c.setChanged();
                }
                feed(st);
            }
            if (produced >= totalExpected) {
                finish(level, buffer);
                return true;
            }
            boolean anyAlive = false;
            for (St st : stations) {
                if (!st.dead) {
                    anyAlive = true;
                    break;
                }
            }
            if (!anyAlive) {
                addLogicalOutput(buffer, step, Math.max(0L, totalExpected - produced));
                produced = totalExpected;
                finish(level, buffer);
                return true;
            }
            return false;
        }

        /**
         * Ends the step: unlit fuel still waiting in the fuel map and whole items left in the
         * input / fuel / output slots are returned to the job buffer instead of being destroyed.
         */
        private void finish(ServerLevel level, Stock buffer) {
            for (St st : stations) {
                for (Map.Entry<ItemKey, Long> entry : st.fuel.entrySet()) {
                    if (entry.getValue() != null && entry.getValue() > 0L) {
                        buffer.add(entry.getKey(), entry.getValue());
                    }
                }
                st.fuel.clear();
                if (st.dead) {
                    continue;
                }
                if (level.getBlockEntity(st.pos) == st.c) {
                    boolean changed = false;
                    for (int slot : new int[]{INPUT, FUEL, OUTPUT}) {
                        ItemStack stack = st.c.getItem(slot);
                        if (!stack.isEmpty()) {
                            buffer.add(stack.copy());
                            st.c.setItem(slot, ItemStack.EMPTY);
                            changed = true;
                        }
                    }
                    if (changed) {
                        st.c.setChanged();
                    }
                }
            }
        }

        @Override
        public void abort(ServerLevel level, Stock buffer) {
            finish(level, buffer);
        }
    }

    // ------------------------------------------------------------------
    // Campfire (4 slots per campfire, no fuel, 600 ticks per item)
    // ------------------------------------------------------------------

    static final class CampfireMachine implements Machine {
        private static final int SLOTS = 4;
        private static final Field PROGRESS_FIELD = reflectField(CampfireBlockEntity.class, "cookingProgress");
        private static final Field TIME_FIELD = reflectField(CampfireBlockEntity.class, "cookingTime");

        private final JobStep step;
        private final int resultCount;
        private final long totalExpected;
        private final ItemStack inputTemplate;
        private final int cookTicks;
        private final List<St> stations = new ArrayList<>();
        private long remainingToAssign;
        private long produced;

        private static final class St {
            final BlockPos pos;
            final CampfireBlockEntity campfire;
            final boolean[] cooking = new boolean[SLOTS];
            final long[] timer = new long[SLOTS];
            boolean dead;

            St(BlockPos pos, CampfireBlockEntity campfire) {
                this.pos = pos;
                this.campfire = campfire;
            }
        }

        CampfireMachine(ServerLevel level, JobStep step) {
            this.step = step;
            this.resultCount = Math.max(1, step.result.getCount());
            this.totalExpected = (long) step.crafts * resultCount;
            this.remainingToAssign = step.crafts;
            this.cookTicks = (int) Math.max(1L, step.ticksPerCraft);
            this.inputTemplate = step.inputs.isEmpty() ? ItemStack.EMPTY : step.inputs.get(0).copyWithCount(1);
            if (inputTemplate.isEmpty() || PROGRESS_FIELD == null || TIME_FIELD == null) {
                return;
            }
            for (Station s : findStations(level, step.station)) {
                if (s.entity() instanceof CampfireBlockEntity campfire
                        && campfire.getItems().stream().allMatch(ItemStack::isEmpty)) {
                    BlockState state = level.getBlockState(s.pos());
                    if (state.hasProperty(CampfireBlock.WATERLOGGED) && state.getValue(CampfireBlock.WATERLOGGED)) {
                        continue;
                    }
                    if (state.hasProperty(CampfireBlock.LIT) && !state.getValue(CampfireBlock.LIT)) {
                        state = state.setValue(CampfireBlock.LIT, true);
                        level.setBlock(s.pos(), state, 3);
                    }
                    stations.add(new St(s.pos(), campfire));
                }
            }
        }

        private static Field reflectField(Class<?> owner, String name) {
            try {
                Field field = owner.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (Throwable t) {
                return null;
            }
        }

        /** Keeps vanilla from finishing (and dropping) the item on its own; our timer collects it. */
        private static void arm(CampfireBlockEntity campfire, int slot, int cookTicks) {
            try {
                ((int[]) PROGRESS_FIELD.get(campfire))[slot] = 0;
                ((int[]) TIME_FIELD.get(campfire))[slot] = Math.max(1_000_000, cookTicks * 4);
            } catch (Throwable ignored) {
            }
        }

        private static void disarm(CampfireBlockEntity campfire, int slot) {
            try {
                ((int[]) PROGRESS_FIELD.get(campfire))[slot] = 0;
                ((int[]) TIME_FIELD.get(campfire))[slot] = 0;
            } catch (Throwable ignored) {
            }
        }

        @Override
        public boolean tick(ServerLevel level, Stock buffer) {
            if (produced >= totalExpected && remainingToAssign == 0L) {
                finish(level, buffer);
                return true;
            }
            if (stations.isEmpty()) {
                addLogicalOutput(buffer, step, totalExpected - produced);
                produced = totalExpected;
                return true;
            }
            for (St st : stations) {
                if (st.dead) {
                    continue;
                }
                BlockEntity be = level.getBlockEntity(st.pos);
                if (be != st.campfire || StationKind.of(level.getBlockState(st.pos)) != step.station) {
                    st.dead = true;
                    continue;
                }
                BlockState state = level.getBlockState(st.pos);
                boolean lit = !state.hasProperty(CampfireBlock.LIT) || state.getValue(CampfireBlock.LIT);
                NonNullList<ItemStack> items = st.campfire.getItems();
                boolean changed = false;
                for (int slot = 0; slot < SLOTS; slot++) {
                    if (st.cooking[slot]) {
                        if (lit && st.timer[slot] > 0L) {
                            st.timer[slot]--;
                        }
                        if (st.timer[slot] <= 0L) {
                            items.set(slot, ItemStack.EMPTY);
                            disarm(st.campfire, slot);
                            st.cooking[slot] = false;
                            buffer.add(ItemKey.of(step.result), resultCount);
                            produced += resultCount;
                            changed = true;
                        }
                    } else if (remainingToAssign > 0L && items.get(slot).isEmpty()) {
                        items.set(slot, inputTemplate.copyWithCount(1));
                        arm(st.campfire, slot, cookTicks);
                        st.cooking[slot] = true;
                        st.timer[slot] = cookTicks;
                        remainingToAssign--;
                        changed = true;
                    }
                }
                if (changed) {
                    st.campfire.setChanged();
                }
            }
            if (produced >= totalExpected && remainingToAssign == 0L) {
                finish(level, buffer);
                return true;
            }
            boolean anyAlive = false;
            for (St st : stations) {
                if (!st.dead) {
                    anyAlive = true;
                    break;
                }
            }
            if (!anyAlive) {
                addLogicalOutput(buffer, step, Math.max(0L, totalExpected - produced));
                produced = totalExpected;
                finish(level, buffer);
                return true;
            }
            return false;
        }

        /** Moves any item still sitting on the campfire back to the job buffer and clears the slots. */
        private void finish(ServerLevel level, Stock buffer) {
            for (St st : stations) {
                if (st.dead) {
                    continue;
                }
                if (level.getBlockEntity(st.pos) == st.campfire) {
                    NonNullList<ItemStack> items = st.campfire.getItems();
                    boolean changed = false;
                    for (int slot = 0; slot < SLOTS; slot++) {
                        if (!items.get(slot).isEmpty()) {
                            buffer.add(items.get(slot).copy());
                            items.set(slot, ItemStack.EMPTY);
                            changed = true;
                        }
                        disarm(st.campfire, slot);
                        st.cooking[slot] = false;
                    }
                    if (changed) {
                        st.campfire.setChanged();
                    }
                }
            }
        }

        @Override
        public void abort(ServerLevel level, Stock buffer) {
            finish(level, buffer);
        }
    }

    // ------------------------------------------------------------------
    // Brewing stand (slots 0-2 bottles, 3 ingredient, 4 blaze powder)
    // ------------------------------------------------------------------

    static final class BrewMachine implements Machine {
        private static final int BOTTLE = 0;
        private static final int INGREDIENT = 3;
        private static final int FUEL = 4;

        private final JobStep step;
        private final int resultCount;
        private final long totalExpected;
        private final ItemStack inputTemplate;
        private final ItemStack reagentTemplate;
        private final List<St> stations = new ArrayList<>();
        private long produced;

        private static final class St {
            final BlockPos pos;
            final Container c;
            long todo;
            final Map<ItemKey, Long> powders = new LinkedHashMap<>();
            boolean dead;

            St(BlockPos pos, Container c) {
                this.pos = pos;
                this.c = c;
            }
        }

        BrewMachine(ServerLevel level, JobStep step, Map<ItemKey, Long> fuelPool, Stock buffer) {
            this.step = step;
            this.resultCount = Math.max(1, step.result.getCount());
            this.totalExpected = (long) step.crafts * resultCount;
            this.inputTemplate = step.inputs.size() > 0 ? step.inputs.get(0).copyWithCount(1) : ItemStack.EMPTY;
            this.reagentTemplate = step.inputs.size() > 1 ? step.inputs.get(1).copyWithCount(1) : ItemStack.EMPTY;
            if (inputTemplate.isEmpty() || reagentTemplate.isEmpty()) {
                return;
            }
            List<Station> usable = new ArrayList<>();
            for (Station s : findStations(level, step.station)) {
                if (s.container() != null && s.container().getContainerSize() >= 5 && isEmpty(s.container())) {
                    usable.add(s);
                }
            }
            if (usable.isEmpty()) {
                return;
            }
            // Take powder fuel for this step's brews from the job fuel pool (grouped by type).
            List<ItemStack> taken = new ArrayList<>();
            long usesSum = 0L;
            int bestUsesPerPowder = 1;
            while (usesSum < step.crafts) {
                ItemKey bestKey = null;
                int bestUses = 0;
                for (Map.Entry<ItemKey, Long> entry : fuelPool.entrySet()) {
                    if (entry.getValue() == null || entry.getValue() <= 0L) {
                        continue;
                    }
                    int uses = brewUses(level, entry.getKey().prototype());
                    if (uses > bestUses) {
                        bestUses = uses;
                        bestKey = entry.getKey();
                    }
                }
                if (bestKey == null || bestUses <= 0) {
                    returnTaken(taken, fuelPool, buffer);
                    return;
                }
                bestUsesPerPowder = bestUses;
                long avail = fuelPool.getOrDefault(bestKey, 0L);
                long need = Math.min(avail, (step.crafts - usesSum + bestUses - 1L) / bestUses);
                if (need <= 0L) {
                    returnTaken(taken, fuelPool, buffer);
                    return;
                }
                addGrouped(taken, bestKey.prototype(), need);
                fuelPool.put(bestKey, avail - need);
                buffer.removeLong(bestKey, need);
                usesSum += need * bestUses;
            }
            long powderCount = 0L;
            for (ItemStack powder : taken) {
                powderCount += powder.getCount();
            }
            long maxActive = Math.min(Math.min(usable.size(), powderCount), Math.max(1L, (long) step.crafts));
            int chosenActive = 0;
            long[] chosenCrafts = null;
            long[] chosenPowders = null;
            long[] takenCountsPerType = new long[taken.size()];
            for (int i = 0; i < taken.size(); i++) {
                takenCountsPerType[i] = taken.get(i).getCount();
            }
            for (int active = (int) maxActive; active >= 1; active--) {
                long base = step.crafts / active;
                int rem = (int) (step.crafts % active);
                long[] crafts = new long[active];
                long[] powders = new long[active];
                long required = 0L;
                for (int i = 0; i < active; i++) {
                    crafts[i] = base + (i < rem ? 1 : 0);
                    powders[i] = (crafts[i] + bestUsesPerPowder - 1) / bestUsesPerPowder;
                    required += powders[i];
                }
                if (required <= powderCount) {
                    chosenActive = active;
                    chosenCrafts = crafts;
                    chosenPowders = powders;
                    break;
                }
            }
            if (chosenActive == 0) {
                returnTaken(taken, fuelPool, buffer);
                return;
            }
            long totalRequired = 0L;
            for (long p : chosenPowders) {
                totalRequired += p;
            }
            int typeIndex = 0;
            long typeLeft = takenCountsPerType.length > 0 ? takenCountsPerType[0] : 0L;
            for (int i = 0; i < chosenActive; i++) {
                St st = new St(usable.get(i).pos(), usable.get(i).container());
                st.todo = chosenCrafts[i];
                long want = chosenPowders[i] + (i == 0 ? powderCount - totalRequired : 0L);
                while (want > 0L && typeIndex < taken.size()) {
                    if (typeLeft <= 0L) {
                        typeIndex++;
                        if (typeIndex >= taken.size()) {
                            break;
                        }
                        typeLeft = takenCountsPerType[typeIndex];
                    }
                    long take = Math.min(want, typeLeft);
                    if (take > 0L) {
                        st.powders.merge(ItemKey.of(taken.get(typeIndex)), take, Long::sum);
                        typeLeft -= take;
                        want -= take;
                    }
                }
                stations.add(st);
            }
        }

        private boolean feed(St st) {
            boolean changed = false;
            Container c = st.c;
            if (c.getItem(FUEL).isEmpty()) {
                ItemStack next = nextGrouped(st.powders);
                if (next != null) {
                    c.setItem(FUEL, next);
                    changed = true;
                }
            }
            if (c.getItem(BOTTLE).isEmpty() && st.todo > 0L) {
                c.setItem(BOTTLE, inputTemplate.copyWithCount(1));
                c.setItem(INGREDIENT, reagentTemplate.copyWithCount(1));
                st.todo--;
                changed = true;
            }
            if (changed) {
                c.setChanged();
            }
            return changed;
        }

        @Override
        public boolean tick(ServerLevel level, Stock buffer) {
            if (produced >= totalExpected) {
                finish(level, buffer);
                return true;
            }
            if (stations.isEmpty()) {
                addLogicalOutput(buffer, step, totalExpected - produced);
                produced = totalExpected;
                return true;
            }
            for (St st : stations) {
                if (st.dead) {
                    continue;
                }
                BlockEntity be = level.getBlockEntity(st.pos);
                if (be != st.c || StationKind.of(level.getBlockState(st.pos)) != step.station) {
                    st.dead = true;
                    continue;
                }
                ItemStack bottle = st.c.getItem(BOTTLE);
                if (!bottle.isEmpty() && ItemStack.isSameItemSameComponents(bottle, step.result)) {
                    buffer.add(bottle.copy());
                    produced += bottle.getCount();
                    st.c.setItem(BOTTLE, ItemStack.EMPTY);
                    st.c.setChanged();
                }
                feed(st);
            }
            if (produced >= totalExpected) {
                finish(level, buffer);
                return true;
            }
            boolean anyAlive = false;
            for (St st : stations) {
                if (!st.dead) {
                    anyAlive = true;
                    break;
                }
            }
            if (!anyAlive) {
                addLogicalOutput(buffer, step, Math.max(0L, totalExpected - produced));
                produced = totalExpected;
                finish(level, buffer);
                return true;
            }
            return false;
        }

        private void finish(ServerLevel level, Stock buffer) {
            for (St st : stations) {
                for (Map.Entry<ItemKey, Long> entry : st.powders.entrySet()) {
                    if (entry.getValue() != null && entry.getValue() > 0L) {
                        buffer.add(entry.getKey(), entry.getValue());
                    }
                }
                st.powders.clear();
                if (st.dead) {
                    continue;
                }
                if (level.getBlockEntity(st.pos) != st.c) {
                    continue;
                }
                boolean changed = false;
                for (int slot = 0; slot < Math.min(5, st.c.getContainerSize()); slot++) {
                    ItemStack stack = st.c.getItem(slot);
                    if (!stack.isEmpty()) {
                        buffer.add(stack.copy());
                        st.c.setItem(slot, ItemStack.EMPTY);
                        changed = true;
                    }
                }
                if (changed) {
                    st.c.setChanged();
                }
            }
        }

        @Override
        public void abort(ServerLevel level, Stock buffer) {
            finish(level, buffer);
        }
    }
}
