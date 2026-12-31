package com.jiangzairan.rsiv.craft;

import net.minecraft.world.item.ItemStack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Mutable item -> count bag used for planning. Zero entries are removed automatically.
 */
public final class Stock {
    private final Map<ItemKey, Integer> counts = new LinkedHashMap<>();

    public Stock() {
    }

    private Stock(Map<ItemKey, Integer> other) {
        this.counts.putAll(other);
    }

    public Stock copy() {
        return new Stock(counts);
    }

    public int count(ItemKey key) {
        return counts.getOrDefault(key, 0);
    }

    public int count(ItemStack stack) {
        return stack.isEmpty() ? 0 : count(ItemKey.of(stack));
    }

    public void add(ItemKey key, int amount) {
        add(key, (long) amount);
    }

    public void add(ItemKey key, long amount) {
        if (amount <= 0) {
            return;
        }
        long total = counts.getOrDefault(key, 0) + amount;
        counts.put(key, (int) Math.min(Integer.MAX_VALUE, total));
    }

    public void add(ItemStack stack) {
        if (!stack.isEmpty()) {
            add(ItemKey.of(stack), stack.getCount());
        }
    }

    /** Removes up to {@code amount} (64-bit); returns the amount actually removed. */
    public long removeLong(ItemKey key, long amount) {
        if (amount <= 0) {
            return 0L;
        }
        int have = counts.getOrDefault(key, 0);
        int taken = (int) Math.min((long) have, amount);
        if (taken <= 0) {
            return 0L;
        }
        if (taken == have) {
            counts.remove(key);
        } else {
            counts.put(key, have - taken);
        }
        return taken;
    }

    /** Removes up to {@code amount}; returns the amount actually removed. */
    public int remove(ItemKey key, int amount) {
        if (amount <= 0) {
            return 0;
        }
        int have = counts.getOrDefault(key, 0);
        int taken = Math.min(have, amount);
        if (taken <= 0) {
            return 0;
        }
        if (taken == have) {
            counts.remove(key);
        } else {
            counts.put(key, have - taken);
        }
        return taken;
    }

    public Map<ItemKey, Integer> view() {
        return Collections.unmodifiableMap(counts);
    }

    public void clear() {
        counts.clear();
    }

    public void restoreFrom(Stock other) {
        counts.clear();
        counts.putAll(other.counts);
    }
}
