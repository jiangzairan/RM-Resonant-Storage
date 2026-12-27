package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.Binding;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Live view over all storage sources: bound chests/containers plus shulker boxes carried by the
 * player. Supports snapshots, extraction and insertion.
 */
public final class StorageView {
    public static final int SHULKER_SLOTS = 27;

    private interface Source {
        int size();

        ItemStack get(int slot);

        void set(int slot, ItemStack stack);

        boolean canPlace(int slot, ItemStack stack);

        int maxStack(ItemStack stack);

        void markChanged();

        boolean isShulker();
    }

    private static final class ContainerSource implements Source {
        private final Container container;

        ContainerSource(Container container) {
            this.container = container;
        }

        @Override
        public int size() {
            return container.getContainerSize();
        }

        @Override
        public ItemStack get(int slot) {
            return container.getItem(slot);
        }

        @Override
        public void set(int slot, ItemStack stack) {
            container.setItem(slot, stack);
        }

        @Override
        public boolean canPlace(int slot, ItemStack stack) {
            return container.canPlaceItem(slot, stack);
        }

        @Override
        public int maxStack(ItemStack stack) {
            return Math.min(container.getMaxStackSize(stack), stack.getMaxStackSize());
        }

        @Override
        public void markChanged() {
            container.setChanged();
        }

        @Override
        public boolean isShulker() {
            return false;
        }
    }

    /** A shulker box item carried in the player inventory; contents live in DataComponents.CONTAINER. */
    private static final class ShulkerSource implements Source {
        private final ItemStack holder;
        private final Runnable onChange;
        private final NonNullList<ItemStack> items = NonNullList.withSize(SHULKER_SLOTS, ItemStack.EMPTY);

        ShulkerSource(ItemStack holder, Runnable onChange) {
            this.holder = holder;
            this.onChange = onChange;
            ItemContainerContents contents = holder.get(DataComponents.CONTAINER);
            if (contents != null) {
                contents.copyInto(items);
            }
        }

        @Override
        public int size() {
            return SHULKER_SLOTS;
        }

        @Override
        public ItemStack get(int slot) {
            return items.get(slot);
        }

        @Override
        public void set(int slot, ItemStack stack) {
            items.set(slot, stack);
            markChanged();
        }

        @Override
        public boolean canPlace(int slot, ItemStack stack) {
            return !isShulkerBoxItem(stack);
        }

        @Override
        public int maxStack(ItemStack stack) {
            return Math.min(64, stack.getMaxStackSize());
        }

        @Override
        public void markChanged() {
            holder.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
            onChange.run();
        }

        @Override
        public boolean isShulker() {
            return true;
        }
    }

    private final List<Source> sources;

    private StorageView(List<Source> sources) {
        this.sources = sources;
    }

    public static StorageView of(ServerLevel level, List<Binding> storageBindings) {
        List<Source> sources = new ArrayList<>();
        for (Binding binding : storageBindings) {
            BlockEntity be = level.getBlockEntity(binding.pos());
            if (be instanceof Container container) {
                sources.add(new ContainerSource(container));
            }
        }
        return new StorageView(sources);
    }

    /** Bound containers plus every shulker box carried in the player's inventory. */
    public static StorageView of(ServerLevel level, List<Binding> storageBindings, ServerPlayer player) {
        StorageView view = of(level, storageBindings);
        if (player != null) {
            Inventory inventory = player.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (isShulkerBoxItem(stack)) {
                    view.sources.add(new ShulkerSource(stack, () -> {
                        inventory.setChanged();
                        player.inventoryMenu.broadcastChanges();
                    }));
                }
            }
        }
        return view;
    }

    /** Adds a single shulker box source backed by the given live stack (used by tests). */
    public StorageView withShulker(ItemStack liveStack, Runnable onChange) {
        List<Source> copy = new ArrayList<>(sources);
        copy.add(new ShulkerSource(liveStack, onChange));
        return new StorageView(copy);
    }

    public static boolean isShulkerBoxItem(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        return stack.getItem() instanceof BlockItem blockItem && blockItem.getBlock() instanceof ShulkerBoxBlock;
    }

    public int containerCount() {
        int count = 0;
        for (Source source : sources) {
            if (!source.isShulker()) {
                count++;
            }
        }
        return count;
    }

    public int shulkerCount() {
        int count = 0;
        for (Source source : sources) {
            if (source.isShulker()) {
                count++;
            }
        }
        return count;
    }

    public Stock snapshot() {
        Stock stock = new Stock();
        for (Source source : sources) {
            for (int slot = 0; slot < source.size(); slot++) {
                ItemStack stack = source.get(slot);
                if (!stack.isEmpty()) {
                    stock.add(stack);
                }
            }
        }
        return stock;
    }

    /** Extracts up to {@code amount} items matching {@code key}. Returns the amount extracted. */
    public int extract(ItemKey key, int amount) {
        int remaining = amount;
        for (Source source : sources) {
            if (remaining <= 0) {
                break;
            }
            boolean changed = false;
            for (int slot = 0; slot < source.size() && remaining > 0; slot++) {
                ItemStack stack = source.get(slot);
                if (stack.isEmpty() || !ItemKey.of(stack).equals(key)) {
                    continue;
                }
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
                changed = true;
                source.set(slot, stack);
            }
            if (changed) {
                source.markChanged();
            }
        }
        return amount - remaining;
    }

    /** Inserts into all sources (bound containers first, then shulker boxes). Returns leftover count. */
    public int insert(ItemStack stack) {
        return insert(stack, false);
    }

    /** Inserts only into carried shulker boxes. Returns leftover count. */
    public int insertIntoShulkers(ItemStack stack) {
        return insert(stack, true);
    }

    private int insert(ItemStack stack, boolean shulkersOnly) {
        if (stack.isEmpty()) {
            return 0;
        }
        int remaining = stack.getCount();
        // Merge into existing stacks first.
        for (Source source : sources) {
            if (remaining <= 0) {
                break;
            }
            if (shulkersOnly && !source.isShulker()) {
                continue;
            }
            boolean changed = false;
            for (int slot = 0; slot < source.size() && remaining > 0; slot++) {
                ItemStack existing = source.get(slot);
                if (existing.isEmpty() || !ItemStack.isSameItemSameComponents(existing, stack)) {
                    continue;
                }
                int max = source.maxStack(existing);
                int space = max - existing.getCount();
                if (space <= 0) {
                    continue;
                }
                int move = Math.min(space, remaining);
                existing.grow(move);
                source.set(slot, existing);
                remaining -= move;
                changed = true;
            }
            if (changed) {
                source.markChanged();
            }
        }
        // Then use empty slots.
        for (Source source : sources) {
            if (remaining <= 0) {
                break;
            }
            if (shulkersOnly && !source.isShulker()) {
                continue;
            }
            boolean changed = false;
            for (int slot = 0; slot < source.size() && remaining > 0; slot++) {
                ItemStack existing = source.get(slot);
                if (!existing.isEmpty() || !source.canPlace(slot, stack)) {
                    continue;
                }
                int max = source.maxStack(stack);
                int move = Math.min(max, remaining);
                source.set(slot, stack.copyWithCount(move));
                remaining -= move;
                changed = true;
            }
            if (changed) {
                source.markChanged();
            }
        }
        return remaining;
    }

    /** Checks whether the carried shulker boxes alone could accept the whole stack. */
    public boolean canInsertIntoShulkers(ItemStack stack) {
        if (stack.isEmpty() || !shulkerAllows(stack)) {
            return false;
        }
        int remaining = stack.getCount();
        for (Source source : sources) {
            if (!source.isShulker()) {
                continue;
            }
            for (int slot = 0; slot < source.size() && remaining > 0; slot++) {
                ItemStack existing = source.get(slot);
                if (existing.isEmpty()) {
                    if (source.canPlace(slot, stack)) {
                        remaining -= Math.min(source.maxStack(stack), remaining);
                    }
                } else if (ItemStack.isSameItemSameComponents(existing, stack)) {
                    remaining -= Math.max(0, Math.min(source.maxStack(existing) - existing.getCount(), remaining));
                }
            }
        }
        return remaining <= 0;
    }

    private static boolean shulkerAllows(ItemStack stack) {
        return !isShulkerBoxItem(stack);
    }
}
