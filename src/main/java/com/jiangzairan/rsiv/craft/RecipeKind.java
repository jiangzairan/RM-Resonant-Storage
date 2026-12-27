package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.binding.StationKind;

public enum RecipeKind {
    CRAFTING(StationKind.CRAFTING, FuelType.NONE),
    SMELTING(StationKind.FURNACE, FuelType.COOKING),
    BLASTING(StationKind.BLAST_FURNACE, FuelType.COOKING),
    SMOKING(StationKind.SMOKER, FuelType.COOKING),
    CAMPFIRE(StationKind.CAMPFIRE, FuelType.NONE),
    STONECUTTING(StationKind.STONECUTTER, FuelType.NONE),
    SMITHING(StationKind.SMITHING_TABLE, FuelType.NONE),
    BREWING(StationKind.BREWING_STAND, FuelType.BREWING);

    public enum FuelType {
        NONE,
        COOKING,
        BREWING
    }

    public final StationKind station;
    public final FuelType fuelType;

    RecipeKind(StationKind station, FuelType fuelType) {
        this.station = station;
        this.fuelType = fuelType;
    }
}
