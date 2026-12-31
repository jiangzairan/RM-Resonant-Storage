package com.jiangzairan.rsiv.craft;

import com.jiangzairan.rsiv.RsiVanillaMod;
import com.jiangzairan.rsiv.binding.BindingManager;
import com.jiangzairan.rsiv.binding.NetworkData;
import com.jiangzairan.rsiv.network.RsiPayloads;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Physical crafting jobs: materials are taken from storage when the job starts, timed machine
 * steps (furnace / blast furnace / smoker / campfire / brewing stand) are fed into the real bound
 * blocks and cooked by vanilla ticks, then the finished result is delivered.
 */
public final class CraftJobManager {
    private static final List<Job> JOBS = new ArrayList<>();

    private CraftJobManager() {
    }

    private record Surplus(ItemKey key, long amount) {
    }

    private static final class Job {
        final UUID playerId;
        final ServerLevel level;
        final RsiPayloads.CraftRequest request;
        final Stock buffer;
        final List<JobStep> steps;
        final ItemStack rootTemplate;
        final long rootCount;
        final List<Surplus> surplus;
        final Component resultName;
        final long totalTicks;
        final long totalCraftsAll;
        int stepIndex;
        JobMachines.Machine machine;
        long elapsedTicks;
        boolean done;

        Job(UUID playerId, ServerLevel level, RsiPayloads.CraftRequest request, Stock buffer, List<JobStep> steps,
            ItemStack rootTemplate, long rootCount, List<Surplus> surplus, Component resultName,
            long totalTicks, long totalCraftsAll) {
            this.playerId = playerId;
            this.level = level;
            this.request = request;
            this.buffer = buffer;
            this.steps = steps;
            this.rootTemplate = rootTemplate;
            this.rootCount = rootCount;
            this.surplus = surplus;
            this.resultName = resultName;
            this.totalTicks = totalTicks;
            this.totalCraftsAll = totalCraftsAll;
        }
    }

    private static List<ItemStack> copyStacks(List<ItemStack> stacks) {
        List<ItemStack> copy = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            copy.add(stack.copy());
        }
        return copy;
    }

    public static void schedule(ServerPlayer player, RsiPayloads.CraftRequest request, CraftPlan plan,
                                Stock buffer, long durationTicks) {
        List<JobStep> steps = new ArrayList<>();
        long totalCrafts = 0L;
        for (CraftPlan.Step s : plan.steps()) {
            steps.add(new JobStep(s.info().kind, s.info().station, s.crafts(), s.result().copy(),
                    CraftTiming.stepTicks(s.info()), copyStacks(s.inputs()), copyStacks(s.fuel())));
            totalCrafts += s.crafts();
        }
        List<Surplus> surplus = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> entry : plan.after().view().entrySet()) {
            long delta = (long) entry.getValue() - plan.before().count(entry.getKey());
            if (delta > 0) {
                surplus.add(new Surplus(entry.getKey(), delta));
            }
        }
        ItemStack template = plan.rootResult().copyWithCount(1);
        long rootCount = (long) plan.rootResult().getCount() * plan.rootCrafts();
        Job job = new Job(player.getUUID(), player.level(), request, buffer, steps, template, rootCount, surplus,
                plan.rootResult().getHoverName(), durationTicks, totalCrafts);
        JOBS.add(job);
        Component msg = Component.translatable("rsi_vanilla.job.started", job.resultName, rootCount,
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
            if (!job.done) {
                job.elapsedTicks++;
                try {
                    advance(job);
                } catch (RuntimeException e) {
                    RsiVanillaMod.LOGGER.error("Crafting job crashed, refunding materials", e);
                    refund(job, server);
                    iterator.remove();
                    continue;
                }
                if (job.done) {
                    if (player != null) {
                        iterator.remove();
                        deliver(player, job);
                    }
                    continue;
                }
                if (player != null && job.elapsedTicks % 20L == 0L) {
                    sendProgress(player, job);
                }
            } else if (player != null) {
                iterator.remove();
                deliver(player, job);
            }
        }
    }

    /** Advances steps that can run right now (instant steps take no ticks, machines are ticked). */
    private static void advance(Job job) {
        ServerLevel level = job.level;
        while (job.stepIndex < job.steps.size()) {
            JobStep step = job.steps.get(job.stepIndex);
            if (job.machine == null) {
                consumeStepMaterials(job.buffer, step);
                if (CraftTiming.isTimed(step.kind)) {
                    job.machine = JobMachines.create(level, step);
                    if (job.machine == null) {
                        job.buffer.add(ItemKey.of(step.result), (long) step.result.getCount() * step.crafts);
                        job.stepIndex++;
                        continue;
                    }
                    if (job.machine.tick(level, job.buffer)) {
                        job.machine = null;
                        job.stepIndex++;
                    } else {
                        return;
                    }
                } else {
                    job.buffer.add(ItemKey.of(step.result), (long) step.result.getCount() * step.crafts);
                    job.stepIndex++;
                }
            } else {
                if (job.machine.tick(level, job.buffer)) {
                    job.machine = null;
                    job.stepIndex++;
                } else {
                    return;
                }
            }
        }
        job.done = true;
    }

    private static void consumeStepMaterials(Stock buffer, JobStep step) {
        for (ItemStack input : step.inputs) {
            if (input.isEmpty()) {
                continue;
            }
            long amount = (long) input.getCount() * step.crafts;
            buffer.removeLong(ItemKey.of(input), amount);
        }
        for (ItemStack fuel : step.fuel) {
            if (!fuel.isEmpty()) {
                buffer.removeLong(ItemKey.of(fuel), 1L);
            }
        }
    }

    private static void sendProgress(ServerPlayer player, Job job) {
        int percent = job.totalTicks <= 0L ? 100
                : (int) Math.min(99L, job.elapsedTicks * 100L / job.totalTicks);
        long remaining = Math.max(0L, job.totalTicks - job.elapsedTicks);
        player.sendOverlayMessage(Component.translatable("rsi_vanilla.job.progress",
                job.resultName, percent, CraftTiming.secondsText(remaining)));
    }

    // ------------------------------------------------------------------
    // Delivery
    // ------------------------------------------------------------------

    private static void deliver(ServerPlayer player, Job job) {
        BindingManager.Resolved resolved = BindingManager.resolve(job.level, NetworkData.get(job.level.getServer()));
        StorageView storage = StorageView.of(job.level, resolved.storage(), player);
        OutputDestination destination = OutputDestination.byOrdinal(job.request.destination());

        long remaining = job.rootCount;
        int maxStack = Math.max(1, job.rootTemplate.getMaxStackSize());
        while (remaining > 0L) {
            int chunk = (int) Math.min(remaining, maxStack);
            remaining -= chunk;
            deliverStack(player, storage, destination, job.rootTemplate.copyWithCount(chunk));
        }
        for (Surplus entry : job.surplus) {
            long amount = entry.amount();
            int max = Math.max(1, entry.key().prototype().getMaxStackSize());
            while (amount > 0L) {
                int chunk = (int) Math.min(amount, max);
                amount -= chunk;
                ItemStack part = entry.key().prototype().copyWithCount(chunk);
                int left = storage.insert(part);
                if (left > 0) {
                    giveFallback(player, storage, part.copyWithCount(left));
                }
            }
        }
        for (Map.Entry<ItemKey, Integer> entry : job.buffer.view().entrySet()) {
            long amount = entry.getValue();
            int max = Math.max(1, entry.getKey().prototype().getMaxStackSize());
            while (amount > 0L) {
                int chunk = (int) Math.min(amount, max);
                amount -= chunk;
                ItemStack part = entry.getKey().prototype().copyWithCount(chunk);
                int left = storage.insert(part);
                if (left > 0) {
                    giveFallback(player, storage, part.copyWithCount(left));
                }
            }
        }

        Component name = job.resultName;
        player.sendOverlayMessage(Component.translatable("rsi_vanilla.msg.crafted", name, job.rootCount));
        if (job.totalCraftsAll > 1L || job.steps.size() > 1) {
            player.sendSystemMessage(Component.translatable("rsi_vanilla.msg.crafted_chat",
                    name, job.rootCount, job.totalCraftsAll, job.steps.size()).withStyle(ChatFormatting.GREEN));
        }
    }

    private static void deliverStack(ServerPlayer player, StorageView storage, OutputDestination destination,
                                     ItemStack part) {
        if (destination == OutputDestination.SHULKER_BOX) {
            int left = storage.insertIntoShulkers(part);
            part.setCount(left);
        }
        if (!part.isEmpty()) {
            player.getInventory().add(part);
            if (!part.isEmpty()) {
                int left = storage.insert(part);
                if (left > 0) {
                    player.drop(part.copyWithCount(left), false, Prediction.SERVER_ONLY);
                }
            }
        }
    }

    private static void giveFallback(ServerPlayer player, StorageView storage, ItemStack part) {
        player.getInventory().add(part);
        if (!part.isEmpty()) {
            int left = storage.insert(part);
            if (left > 0) {
                player.drop(part.copyWithCount(left), false, Prediction.SERVER_ONLY);
            }
        }
    }

    // ------------------------------------------------------------------
    // Abort / refund (server stopping or crash safety)
    // ------------------------------------------------------------------

    public static void abortAll(MinecraftServer server) {
        if (JOBS.isEmpty()) {
            return;
        }
        for (Job job : new ArrayList<>(JOBS)) {
            try {
                if (job.machine != null) {
                    job.machine.abort(job.level, job.buffer);
                    job.machine = null;
                }
            } catch (RuntimeException e) {
                RsiVanillaMod.LOGGER.error("Failed to pull items out of machines while aborting", e);
            }
            refund(job, server);
        }
        JOBS.clear();
    }

    private static void refund(Job job, MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayer(job.playerId);
        StorageView storage = null;
        try {
            BindingManager.Resolved resolved = BindingManager.resolve(job.level, NetworkData.get(job.level.getServer()));
            storage = StorageView.of(job.level, resolved.storage());
        } catch (RuntimeException ignored) {
        }
        BlockPos fallbackPos = job.level.getRespawnData().pos();
        for (Map.Entry<ItemKey, Integer> entry : job.buffer.view().entrySet()) {
            long amount = entry.getValue();
            int max = Math.max(1, entry.getKey().prototype().getMaxStackSize());
            while (amount > 0L) {
                int chunk = (int) Math.min(amount, max);
                amount -= chunk;
                ItemStack part = entry.getKey().prototype().copyWithCount(chunk);
                int left = storage == null ? part.getCount() : storage.insert(part);
                if (left > 0 && player != null) {
                    ItemStack rest = part.copyWithCount(left);
                    player.getInventory().add(rest);
                    if (!rest.isEmpty()) {
                        player.drop(rest, false, Prediction.SERVER_ONLY);
                    }
                    left = 0;
                }
                if (left > 0) {
                    ItemEntity entity = new ItemEntity(job.level, fallbackPos.getX() + 0.5, fallbackPos.getY() + 0.5,
                            fallbackPos.getZ() + 0.5, part.copyWithCount(left));
                    job.level.addFreshEntity(entity);
                }
            }
        }
        job.buffer.clear();
    }

    public static int activeCount() {
        return JOBS.size();
    }
}
