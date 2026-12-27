package com.jiangzairan.rsiv.craft;

/**
 * Where crafted output should be delivered.
 */
public enum OutputDestination {
    PLAYER_INVENTORY,
    SHULKER_BOX;

    public static OutputDestination byOrdinal(int ordinal) {
        OutputDestination[] values = values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : PLAYER_INVENTORY;
    }
}
