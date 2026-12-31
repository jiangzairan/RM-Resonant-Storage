package com.jiangzairan.rsiv.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * All custom packets exchanged between client and server.
 */
public final class RsiPayloads {
    private RsiPayloads() {
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("rsi_vanilla", path);
    }

    private static void writeStacks(RegistryFriendlyByteBuf buf, List<ItemStack> stacks) {
        buf.writeVarInt(stacks.size());
        for (ItemStack stack : stacks) {
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, stack);
        }
    }

    private static List<ItemStack> readStacks(RegistryFriendlyByteBuf buf) {
        int size = buf.readVarInt();
        List<ItemStack> list = new ArrayList<>(Math.min(size, 16));
        for (int i = 0; i < size; i++) {
            list.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf));
        }
        return list;
    }

    /** Client -> server: bind / unbind the block the player is looking at. */
    public record BindRequest(Optional<BlockPos> pos, boolean toggle) implements CustomPacketPayload {
        public static final Type<BindRequest> TYPE = new Type<>(id("bind_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, BindRequest> CODEC = StreamCodec.composite(
                ByteBufCodecs.optional(BlockPos.STREAM_CODEC), BindRequest::pos,
                ByteBufCodecs.BOOL, BindRequest::toggle,
                BindRequest::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client -> server: print the network contents into chat. */
    public record ListRequest() implements CustomPacketPayload {
        public static final Type<ListRequest> TYPE = new Type<>(id("list_request"));
        public static final ListRequest INSTANCE = new ListRequest();
        public static final StreamCodec<RegistryFriendlyByteBuf, ListRequest> CODEC = StreamCodec.unit(INSTANCE);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server -> client: compact network summary used by the JEI button state. */
    public record Summary(int storageCount, int stationMask) implements CustomPacketPayload {
        public static final Type<Summary> TYPE = new Type<>(id("summary"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Summary> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Summary::storageCount,
                ByteBufCodecs.VAR_INT, Summary::stationMask,
                Summary::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client -> server: ask for a crafting plan preview without executing anything. */
    public record PlanRequest(int seq, Identifier recipeId, Identifier categoryId, List<ItemStack> extras, int crafts,
                              ItemStack hint) implements CustomPacketPayload {
        public static final Type<PlanRequest> TYPE = new Type<>(id("plan_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlanRequest> CODEC = StreamCodec.of(
                (buf, value) -> {
                    buf.writeVarInt(value.seq());
                    Identifier.STREAM_CODEC.encode(buf, value.recipeId());
                    Identifier.STREAM_CODEC.encode(buf, value.categoryId());
                    writeStacks(buf, value.extras());
                    buf.writeVarInt(value.crafts());
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, value.hint());
                },
                buf -> new PlanRequest(
                        buf.readVarInt(),
                        Identifier.STREAM_CODEC.decode(buf),
                        Identifier.STREAM_CODEC.decode(buf),
                        readStacks(buf),
                        buf.readVarInt(),
                        ItemStack.OPTIONAL_STREAM_CODEC.decode(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** One recipe execution inside the plan. */
    public record StepInfo(ItemStack result, int crafts, int station) {
    }

    /** A material line: stack prototype, needed amount and (for requirements) the stock before crafting. */
    public record MaterialInfo(ItemStack stack, int needed, int have) {
    }

    /** Server -> client: result of a plan request. */
    public record PlanResponse(int seq, Identifier recipeId, Identifier categoryId, List<ItemStack> extras,
                               int crafts, ItemStack hint, boolean ok, int failType, ItemStack failItem,
                               int failStation, ItemStack result, long totalCrafts, int maxCrafts,
                               long estimatedTicks, int shulkerCount, boolean shulkerCanAccept,
                               List<StepInfo> steps, List<MaterialInfo> materials,
                               List<MaterialInfo> leftovers) implements CustomPacketPayload {
        public static final int FAIL_NONE = 0;
        public static final int FAIL_NO_STORAGE = 1;
        public static final int FAIL_NO_STATION = 2;
        public static final int FAIL_MISSING = 3;
        public static final int FAIL_NO_FUEL = 4;
        public static final int FAIL_TOO_COMPLEX = 5;
        public static final int FAIL_UNSUPPORTED = 6;
        public static final int FAIL_NOT_FOUND = 7;

        public static final Type<PlanResponse> TYPE = new Type<>(id("plan_response"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlanResponse> CODEC = StreamCodec.of(
                PlanResponse::write, PlanResponse::read);

        private static void write(RegistryFriendlyByteBuf buf, PlanResponse value) {
            buf.writeVarInt(value.seq);
            Identifier.STREAM_CODEC.encode(buf, value.recipeId);
            Identifier.STREAM_CODEC.encode(buf, value.categoryId);
            writeStacks(buf, value.extras);
            buf.writeVarInt(value.crafts);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, value.hint);
            buf.writeBoolean(value.ok);
            buf.writeVarInt(value.failType);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, value.failItem);
            buf.writeVarInt(value.failStation);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, value.result);
            buf.writeLong(value.totalCrafts);
            buf.writeVarInt(value.maxCrafts);
            buf.writeLong(value.estimatedTicks);
            buf.writeVarInt(value.shulkerCount);
            buf.writeBoolean(value.shulkerCanAccept);
            buf.writeVarInt(value.steps.size());
            for (StepInfo step : value.steps) {
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, step.result());
                buf.writeVarInt(step.crafts());
                buf.writeVarInt(step.station());
            }
            writeMaterials(buf, value.materials);
            writeMaterials(buf, value.leftovers);
        }

        private static PlanResponse read(RegistryFriendlyByteBuf buf) {
            int seq = buf.readVarInt();
            Identifier recipeId = Identifier.STREAM_CODEC.decode(buf);
            Identifier categoryId = Identifier.STREAM_CODEC.decode(buf);
            List<ItemStack> extras = readStacks(buf);
            int crafts = buf.readVarInt();
            ItemStack hint = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
            boolean ok = buf.readBoolean();
            int failType = buf.readVarInt();
            ItemStack failItem = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
            int failStation = buf.readVarInt();
            ItemStack result = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
            long totalCrafts = buf.readLong();
            int maxCrafts = buf.readVarInt();
            long estimatedTicks = buf.readLong();
            int shulkerCount = buf.readVarInt();
            boolean shulkerCanAccept = buf.readBoolean();
            int stepCount = buf.readVarInt();
            List<StepInfo> steps = new ArrayList<>(Math.min(stepCount, 64));
            for (int i = 0; i < stepCount; i++) {
                ItemStack stepResult = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                int stepCrafts = buf.readVarInt();
                int station = buf.readVarInt();
                steps.add(new StepInfo(stepResult, stepCrafts, station));
            }
            List<MaterialInfo> materials = readMaterials(buf);
            List<MaterialInfo> leftovers = readMaterials(buf);
            return new PlanResponse(seq, recipeId, categoryId, extras, crafts, hint, ok, failType, failItem,
                    failStation, result, totalCrafts, maxCrafts, estimatedTicks, shulkerCount, shulkerCanAccept,
                    steps, materials, leftovers);
        }

        private static void writeMaterials(RegistryFriendlyByteBuf buf, List<MaterialInfo> list) {
            buf.writeVarInt(list.size());
            for (MaterialInfo info : list) {
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, info.stack());
                buf.writeVarInt(info.needed());
                buf.writeVarInt(info.have());
            }
        }

        private static List<MaterialInfo> readMaterials(RegistryFriendlyByteBuf buf) {
            int size = buf.readVarInt();
            List<MaterialInfo> list = new ArrayList<>(Math.min(size, 64));
            for (int i = 0; i < size; i++) {
                ItemStack stack = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                int needed = buf.readVarInt();
                int have = buf.readVarInt();
                list.add(new MaterialInfo(stack, needed, have));
            }
            return list;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client -> server: request the control center UI snapshot. */
    public record UiRequest() implements CustomPacketPayload {
        public static final Type<UiRequest> TYPE = new Type<>(id("ui_request"));
        public static final UiRequest INSTANCE = new UiRequest();
        public static final StreamCodec<RegistryFriendlyByteBuf, UiRequest> CODEC = StreamCodec.unit(INSTANCE);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** One bound block row in the control center UI. station == -1 means a storage container. */
    public record UiBinding(ItemStack icon, int station, int x, int y, int z) {
    }

    /** One active crafting job row in the control center UI. */
    public record UiJob(ItemStack result, long totalCount, int percent, long remainingTicks, String owner) {
    }

    /** Server -> client: snapshot for the control center UI (bound blocks + active jobs). */
    public record UiData(List<UiBinding> bindings, List<UiJob> jobs) implements CustomPacketPayload {
        public static final Type<UiData> TYPE = new Type<>(id("ui_data"));
        public static final StreamCodec<RegistryFriendlyByteBuf, UiData> CODEC = StreamCodec.of(UiData::write, UiData::read);

        private static void write(RegistryFriendlyByteBuf buf, UiData value) {
            buf.writeVarInt(value.bindings.size());
            for (UiBinding b : value.bindings) {
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, b.icon());
                buf.writeVarInt(b.station());
                buf.writeVarInt(b.x());
                buf.writeVarInt(b.y());
                buf.writeVarInt(b.z());
            }
            buf.writeVarInt(value.jobs.size());
            for (UiJob j : value.jobs) {
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, j.result());
                buf.writeLong(j.totalCount());
                buf.writeVarInt(j.percent());
                buf.writeLong(j.remainingTicks());
                buf.writeUtf(j.owner());
            }
        }

        private static UiData read(RegistryFriendlyByteBuf buf) {
            int bc = buf.readVarInt();
            List<UiBinding> bindings = new ArrayList<>(bc);
            for (int i = 0; i < bc; i++) {
                ItemStack icon = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                int station = buf.readVarInt();
                int x = buf.readVarInt();
                int y = buf.readVarInt();
                int z = buf.readVarInt();
                bindings.add(new UiBinding(icon, station, x, y, z));
            }
            int jc = buf.readVarInt();
            List<UiJob> jobs = new ArrayList<>(jc);
            for (int i = 0; i < jc; i++) {
                ItemStack result = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                long total = buf.readLong();
                int percent = buf.readVarInt();
                long remaining = buf.readLong();
                String owner = buf.readUtf();
                jobs.add(new UiJob(result, total, percent, remaining, owner));
            }
            return new UiData(bindings, jobs);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Client -> server: execute exactly {@code crafts} operations of the recipe.
     * {@code extras} carries concrete stacks for synthetic recipes (brewing potion input + reagent).
     */
    public record CraftRequest(Identifier recipeId, Identifier categoryId, List<ItemStack> extras, int crafts,
                               ItemStack hint, int destination) implements CustomPacketPayload {
        public static final Type<CraftRequest> TYPE = new Type<>(id("craft_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, CraftRequest> CODEC = StreamCodec.of(
                (buf, value) -> {
                    Identifier.STREAM_CODEC.encode(buf, value.recipeId);
                    Identifier.STREAM_CODEC.encode(buf, value.categoryId);
                    writeStacks(buf, value.extras);
                    buf.writeVarInt(value.crafts);
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, value.hint);
                    buf.writeVarInt(value.destination);
                },
                buf -> new CraftRequest(
                        Identifier.STREAM_CODEC.decode(buf),
                        Identifier.STREAM_CODEC.decode(buf),
                        readStacks(buf),
                        buf.readVarInt(),
                        ItemStack.OPTIONAL_STREAM_CODEC.decode(buf),
                        buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
