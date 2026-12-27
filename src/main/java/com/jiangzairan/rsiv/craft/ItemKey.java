package com.jiangzairan.rsiv.craft;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Identity of an item stack for stock accounting: item + data components, ignoring count.
 */
public final class ItemKey {
    private final ItemStack proto;
    private final int hash;

    private ItemKey(ItemStack proto) {
        this.proto = proto.copyWithCount(1);
        this.hash = ItemStack.hashItemAndComponents(this.proto);
    }

    public static ItemKey of(ItemStack stack) {
        return new ItemKey(stack);
    }

    public ItemStack proto() {
        return proto;
    }

    public ItemStack prototype() {
        return proto.copy();
    }

    public Item item() {
        return proto.getItem();
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ItemKey other)) {
            return false;
        }
        return ItemStack.isSameItemSameComponents(proto, other.proto);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return proto + " x1";
    }
}
