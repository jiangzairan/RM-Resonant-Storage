package com.jiangzairan.rsiv.client;

import com.jiangzairan.rsiv.binding.StationKind;

/**
 * Client side cache of the network summary sent by the server.
 */
public final class ClientNetworkState {
    private static volatile int storageCount = 0;
    private static volatile int stationMask = 0;

    private ClientNetworkState() {
    }

    public static void setSummary(int storage, int mask) {
        storageCount = storage;
        stationMask = mask;
    }

    public static void reset() {
        storageCount = 0;
        stationMask = 0;
    }

    public static int storageCount() {
        return storageCount;
    }

    public static boolean hasStorage() {
        return storageCount > 0;
    }

    public static boolean hasStation(StationKind kind) {
        return kind != null && (stationMask & (1 << kind.ordinal())) != 0;
    }

    public static int stationMask() {
        return stationMask;
    }
}
