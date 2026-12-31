package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.network.RsiPayloads;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * Server-side queue for crafting jobs that contain timed machine steps
 * (smelting, blasting, smoking, campfire cooking, brewing).
 * Materials are only charged when the job finishes; progress is shown on the action bar.
 */
public final class CraftJobManager {
    private static final List<Job> JOBS = new ArrayList<>();

    private CraftJobManager() {
    }

    private static final class Job {
        final UUID playerId;
        final RsiPayloads.CraftRequest request;
        final Component resultName;
        final long totalCraftsOutput;
        final long totalTicks;
        long remainingTicks;

        Job(UUID playerId, RsiPayloads.CraftRequest request, Component resultName, long totalCraftsOutput,
            long totalTicks) {
            this.playerId = playerId;
            this.request = request;
            this.resultName = resultName;
            this.totalCraftsOutput = totalCraftsOutput;
            this.totalTicks = totalTicks;
            this.remainingTicks = totalTicks;
        }
    }

    public static void schedule(ServerPlayer player, RsiPayloads.CraftRequest request, CraftPlan plan,
                                long durationTicks) {
        long output = (long) plan.rootResult().getCount() * plan.rootCrafts();
        Job job = new Job(player.getUUID(), request, plan.rootResult().getHoverName(), output, durationTicks);
        JOBS.add(job);
        Component msg = Component.translatable("rsi_vanilla.job.started", job.resultName, output,
                CraftTiming.secondsText(durationTicks));
        player.sendSystemMessage(msg);
        player.sendOverlayMessage(msg);
    }

    public static void tick(MinecraftServer server) {
        if (JOBS.isEmpty()) {
            return;
        }
        Iterator<Job> iterator = JOBS.iterator();
        while (iterator.hasNext()) {
            Job job = iterator.next();
            ServerPlayer player = server.getPlayerList().getPlayer(job.playerId);
            if (job.remainingTicks > 0) {
                job.remainingTicks--;
                if (player != null && job.remainingTicks > 0 && job.remainingTicks % 20 == 0) {
                    sendProgress(player, job);
                }
            }
            if (job.remainingTicks <= 0 && player != null) {
                iterator.remove();
                CraftService.handleNow(player, job.request);
            }
        }
    }

    private static void sendProgress(ServerPlayer player, Job job) {
        int percent = job.totalTicks <= 0 ? 100
                : (int) Math.min(100L, (job.totalTicks - job.remainingTicks) * 100L / job.totalTicks);
        player.sendOverlayMessage(Component.translatable("rsi_vanilla.job.progress",
                job.resultName, percent, CraftTiming.secondsText(job.remainingTicks)));
    }

    /** Drops pending jobs (e.g. when the server stops). Materials were not charged yet, so nothing is lost. */
    public static void clear() {
        JOBS.clear();
    }

    public static int activeCount() {
        return JOBS.size();
    }
}
