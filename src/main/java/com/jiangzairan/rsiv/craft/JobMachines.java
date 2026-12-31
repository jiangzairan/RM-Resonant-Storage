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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * Physical machine executors for timed crafting jobs: items are really inserted into the bound
 * furnace / blast furnace / smoker / campfire / brewing stand blocks, vanilla ticks them, and
 * the finished outputs are collected back into the job buffer.
 */
final class JobMachines {
    private JobMachines() {
    }

    interface Machine {
        /** @return true when this step has fully completed (all outputs collected). */
        boolean tick(ServerLevel level, Stock buffer);

        /** Pulls any remaining items out of the stations back into the buffer and clears the slots. */
        void abort(ServerLevel level, Stock buffer);
    }

    private record Station(BlockPos pos, Container container, BlockEntity entity) {
    }

    static Machine create(ServerLevel level, JobStep step) {
        return switch (step.kind) {
            case SMELTING, BLASTING, SMOKING -> new FurnaceMachine(level, step);
            case CAMPFIRE -> new CampfireMachine(level, step);
            case BREWING -> new BrewMachine(level, step);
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
        if (remainingOutputs > 0) {
            buffer.add(ItemKey.of(step.result), remainingOutputs);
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
            final Deque<ItemStack> fuelQueue = new ArrayDeque<>();
            boolean dead;

            St(BlockPos pos, Container c) {
                this.pos = pos;
                this.c = c;
            }
        }

        FurnaceMachine(ServerLevel level, JobStep step) {
            this.step = step;
            this.cookTicks = (int) Math.max(1L, step.ticksPerCraft);
            this.resultCount = Math.max(1, step.result.getCount());
            this.totalExpected = (long) step.crafts * resultCount;
            this.inputTemplate = step.inputs.isEmpty() ? ItemStack.EMPTY : step.inputs.get(0).copyWithCount(1);
            if (inputTemplate.isEmpty() || step.fuel.isEmpty()) {
                return;
            }
            List<Station> usable = new ArrayList<>();
            for (Station s : findStations(level, step.station)) {
                if (s.container() != null && isEmpty(s.container())) {
                    usable.add(s);
                }
            }
            if (usable.isEmpty()) {
                return;
            }
            // Fuel items (one entry per consumed fuel item).
            List<ItemStack> fuelItems = new ArrayList<>();
            List<Integer> burns = new ArrayList<>();
            for (ItemStack fuel : step.fuel) {
                ItemStack one = fuel.copyWithCount(1);
                fuelItems.add(one);
                burns.add(Math.max(0, burnTicks(level, one)));
            }
            int maxK = Math.min(usable.size(), fuelItems.size());
            int chosenK = 0;
            List<Deque<ItemStack>> queues = null;
            List<Integer> totals = null;
            for (int k = maxK; k >= 1; k--) {
                List<Deque<ItemStack>> tryQueues = new ArrayList<>();
                List<Integer> tryTotals = new ArrayList<>();
                for (int i = 0; i < k; i++) {
                    tryQueues.add(new ArrayDeque<>());
                    tryTotals.add(0);
                }
                for (int i = 0; i < fuelItems.size(); i++) {
                    int best = 0;
                    for (int j = 1; j < k; j++) {
                        if (tryTotals.get(j) < tryTotals.get(best)) {
                            best = j;
                        }
                    }
                    tryQueues.get(best).addLast(fuelItems.get(i));
                    tryTotals.set(best, tryTotals.get(best) + burns.get(i));
                }
                long capacity = 0;
                for (int total : tryTotals) {
                    capacity += total / cookTicks;
                }
                if (capacity >= step.crafts) {
                    chosenK = k;
                    queues = tryQueues;
                    totals = tryTotals;
                    break;
                }
            }
            if (chosenK == 0) {
                return;
            }
            long remaining = step.crafts;
            for (int i = 0; i < chosenK && remaining > 0; i++) {
                long capacity = totals.get(i) / cookTicks;
                long assign = Math.min(capacity, remaining);
                if (assign <= 0) {
                    continue;
                }
                St st = new St(usable.get(i).pos(), usable.get(i).container());
                st.inputRemaining = assign;
                st.fuelQueue.addAll(queues.get(i));
                remaining -= assign;
                stations.add(st);
                feed(level, st);
            }
        }

        private boolean feed(ServerLevel level, St st) {
            boolean changed = false;
            Container c = st.c;
            if (c.getItem(INPUT).isEmpty() && st.inputRemaining > 0) {
                int max = Math.max(1, Math.min(64, inputTemplate.getMaxStackSize()));
                int n = (int) Math.min(st.inputRemaining, max);
                c.setItem(INPUT, inputTemplate.copyWithCount(n));
                st.inputRemaining -= n;
                changed = true;
            }
            if (c.getItem(FUEL).isEmpty() && !st.fuelQueue.isEmpty()) {
                c.setItem(FUEL, st.fuelQueue.pollFirst());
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
                clearAll(level);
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
                feed(level, st);
            }
            if (produced >= totalExpected) {
                clearAll(level);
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
                clearAll(level);
                return true;
            }
            return false;
        }

        private void clearAll(ServerLevel level) {
            for (St st : stations) {
                if (st.dead) {
                    continue;
                }
                if (level.getBlockEntity(st.pos) == st.c) {
                    boolean changed = false;
                    for (int slot : new int[]{INPUT, FUEL, OUTPUT}) {
                        if (!st.c.getItem(slot).isEmpty()) {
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
            for (St st : stations) {
                if (st.dead) {
                    continue;
                }
                BlockEntity be = level.getBlockEntity(st.pos);
                if (be != st.c) {
                    continue;
                }
                boolean changed = false;
                for (int slot = 0; slot < Math.min(3, st.c.getContainerSize()); slot++) {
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

    // ------------------------------------------------------------------
    // Campfire (4 slots per campfire, no fuel, 600 ticks per item)
    // ------------------------------------------------------------------

    static final class CampfireMachine implements Machine {
        private static final int SLOTS = 4;

        private final JobStep step;
        private final int resultCount;
        private final long totalExpected;
        private final ItemStack inputTemplate;
        private final List<St> stations = new ArrayList<>();
        private long remainingToAssign;
        private long produced;

        private static final class St {
            final BlockPos pos;
            final CampfireBlockEntity campfire;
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
            this.inputTemplate = step.inputs.isEmpty() ? ItemStack.EMPTY : step.inputs.get(0).copyWithCount(1);
            if (inputTemplate.isEmpty()) {
                return;
            }
            for (Station s : findStations(level, step.station)) {
                if (s.entity() instanceof CampfireBlockEntity campfire && campfire.getItems().stream().allMatch(ItemStack::isEmpty)) {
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

        @Override
        public boolean tick(ServerLevel level, Stock buffer) {
            if (produced >= totalExpected) {
                clearAll(level);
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
                NonNullList<ItemStack> items = st.campfire.getItems();
                boolean changed = false;
                for (int slot = 0; slot < SLOTS; slot++) {
                    ItemStack stack = items.get(slot);
                    if (!stack.isEmpty()) {
                        if (ItemStack.isSameItemSameComponents(stack, step.result)
                                && stack.getCount() >= resultCount) {
                            buffer.add(stack.copy());
                            produced += stack.getCount();
                            items.set(slot, ItemStack.EMPTY);
                            changed = true;
                        }
                    } else if (remainingToAssign > 0) {
                        items.set(slot, inputTemplate.copyWithCount(1));
                        remainingToAssign--;
                        changed = true;
                    }
                }
                if (changed) {
                    st.campfire.setChanged();
                }
            }
            if (produced >= totalExpected && remainingToAssign == 0) {
                clearAll(level);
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
                return true;
            }
            return false;
        }

        private void clearAll(ServerLevel level) {
            for (St st : stations) {
                if (st.dead) {
                    continue;
                }
                if (level.getBlockEntity(st.pos) == st.campfire) {
                    NonNullList<ItemStack> items = st.campfire.getItems();
                    boolean changed = false;
                    for (int slot = 0; slot < SLOTS; slot++) {
                        if (!items.get(slot).isEmpty()) {
                            items.set(slot, ItemStack.EMPTY);
                            changed = true;
                        }
                    }
                    if (changed) {
                        st.campfire.setChanged();
                    }
                }
            }
        }

        @Override
        public void abort(ServerLevel level, Stock buffer) {
            for (St st : stations) {
                if (st.dead || level.getBlockEntity(st.pos) != st.campfire) {
                    continue;
                }
                NonNullList<ItemStack> items = st.campfire.getItems();
                boolean changed = false;
                for (int slot = 0; slot < SLOTS; slot++) {
                    ItemStack stack = items.get(slot);
                    if (!stack.isEmpty()) {
                        buffer.add(stack.copy());
                        items.set(slot, ItemStack.EMPTY);
                        changed = true;
                    }
                }
                if (changed) {
                    st.campfire.setChanged();
                }
            }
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
        private final ItemStack powderTemplate;
        private final List<St> stations = new ArrayList<>();
        private long produced;

        private static final class St {
            final BlockPos pos;
            final Container c;
            long todo;
            long powdersToFeed;
            boolean dead;

            St(BlockPos pos, Container c) {
                this.pos = pos;
                this.c = c;
            }
        }

        BrewMachine(ServerLevel level, JobStep step) {
            this.step = step;
            this.resultCount = Math.max(1, step.result.getCount());
            this.totalExpected = (long) step.crafts * resultCount;
            this.inputTemplate = step.inputs.size() > 0 ? step.inputs.get(0).copyWithCount(1) : ItemStack.EMPTY;
            this.reagentTemplate = step.inputs.size() > 1 ? step.inputs.get(1).copyWithCount(1) : ItemStack.EMPTY;
            this.powderTemplate = step.fuel.isEmpty() ? ItemStack.EMPTY : step.fuel.get(0).copyWithCount(1);
            if (inputTemplate.isEmpty() || reagentTemplate.isEmpty() || step.fuel.isEmpty()) {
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
            ItemStack first = step.fuel.get(0).copyWithCount(1);
            int usesPerPowder = Math.max(1, brewUses(level, first));
            int powderCount = step.fuel.size();
            int maxActive = (int) Math.min(Math.min(usable.size(), powderCount), Math.max(1L, (long) step.crafts));
            int chosenActive = 0;
            long[] chosenCrafts = null;
            long[] chosenPowders = null;
            for (int active = maxActive; active >= 1; active--) {
                long base = step.crafts / active;
                int rem = (int) (step.crafts % active);
                if (base == 0 && rem == 0) {
                    continue;
                }
                long[] crafts = new long[active];
                long[] powders = new long[active];
                long required = 0;
                for (int i = 0; i < active; i++) {
                    crafts[i] = base + (i < rem ? 1 : 0);
                    powders[i] = (crafts[i] + usesPerPowder - 1) / usesPerPowder;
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
                return;
            }
            for (int i = 0; i < chosenActive; i++) {
                St st = new St(usable.get(i).pos(), usable.get(i).container());
                st.todo = chosenCrafts[i];
                st.powdersToFeed = chosenPowders[i];
                stations.add(st);
            }
        }

        private boolean feed(St st) {
            boolean changed = false;
            Container c = st.c;
            if (c.getItem(FUEL).isEmpty() && st.powdersToFeed > 0) {
                int max = Math.max(1, Math.min(64, powderTemplate.getMaxStackSize()));
                int n = (int) Math.min(st.powdersToFeed, max);
                c.setItem(FUEL, powderTemplate.copyWithCount(n));
                st.powdersToFeed -= n;
                changed = true;
            }
            if (c.getItem(BOTTLE).isEmpty()) {
                if (st.todo > 0) {
                    c.setItem(BOTTLE, inputTemplate.copyWithCount(1));
                    c.setItem(INGREDIENT, reagentTemplate.copyWithCount(1));
                    st.todo--;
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
                clearAll(level);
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
                clearAll(level);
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
                clearAll(level);
                return true;
            }
            return false;
        }

        private void clearAll(ServerLevel level) {
            for (St st : stations) {
                if (st.dead || level.getBlockEntity(st.pos) != st.c) {
                    continue;
                }
                boolean changed = false;
                for (int slot = 0; slot < Math.min(5, st.c.getContainerSize()); slot++) {
                    if (!st.c.getItem(slot).isEmpty()) {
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
            for (St st : stations) {
                if (st.dead || level.getBlockEntity(st.pos) != st.c) {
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
    }
}
