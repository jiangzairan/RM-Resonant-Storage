package com.jiangzairan.rsiv.dev;

import com.jiangzairan.rsiv.RsiVanillaMod;
import com.jiangzairan.rsiv.binding.Binding;
import com.jiangzairan.rsiv.binding.BindingKind;
import com.jiangzairan.rsiv.binding.BindingManager;
import com.jiangzairan.rsiv.binding.NetworkData;
import com.jiangzairan.rsiv.binding.StationKind;
import com.jiangzairan.rsiv.craft.CraftPlan;
import com.jiangzairan.rsiv.craft.CraftPlanner;
import com.jiangzairan.rsiv.craft.CraftService;
import com.jiangzairan.rsiv.craft.ItemKey;
import com.jiangzairan.rsiv.craft.RecipeIndex;
import com.jiangzairan.rsiv.craft.RecipeInfo;
import com.jiangzairan.rsiv.craft.RecipeKind;
import com.jiangzairan.rsiv.craft.Stock;
import com.jiangzairan.rsiv.craft.StorageView;
import com.jiangzairan.rsiv.network.RsiPayloads;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * In-world integration self test, enabled with -Drsi.selftest=true.
 * Verifies binding classification, saved data, storage view, recipe index and the recursive planner.
 */
public final class SelfTest {
    private static int passed;
    private static int failed;

    private static ServerLevel level;
    private static NetworkData data;
    private static RecipeIndex index;
    private static Set<StationKind> stations;
    private static StorageView storage;
    private static Map<StationKind, Integer> stationCounts = new EnumMap<>(StationKind.class);
    private static Container chest;
    private static Container barrel;
    private static Container trapped;
    private static final Map<StationKind, BlockPos> STATION_POS = new EnumMap<>(StationKind.class);
    private static final Map<Item, Container> STORAGE_BY_ITEM = new LinkedHashMap<>();

    private SelfTest() {
    }

    public static void register() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                run(server);
            } catch (Throwable t) {
                failed++;
                RsiVanillaMod.LOGGER.error("[selftest] crashed", t);
            }
            if (Boolean.getBoolean("rsi.selftest.keep")) {
                server.saveEverything(true, true, true);
            }
            RsiVanillaMod.LOGGER.info("[selftest] RESULT: {} passed, {} failed", passed, failed);
            server.halt(false);
        });
    }

    private static void run(MinecraftServer server) {
        level = server.overworld();
        data = NetworkData.get(server);
        data.clear();
        BlockPos origin = new BlockPos(8, 220, 8);

        // ---- binding classification ----
        BlockPos chestPos = place(origin, Blocks.CHEST);
        BlockPos barrelPos = place(origin.offset(1, 0, 0), Blocks.BARREL);
        BlockPos trappedPos = place(origin.offset(2, 0, 0), Blocks.TRAPPED_CHEST);
        chest = (Container) level.getBlockEntity(chestPos);
        barrel = (Container) level.getBlockEntity(barrelPos);
        trapped = (Container) level.getBlockEntity(trappedPos);

        check("classify chest", firstKind(chestPos) == BindingKind.STORAGE && firstStation(chestPos) == null);
        check("classify barrel", firstKind(barrelPos) == BindingKind.STORAGE);
        check("classify trapped chest", firstKind(trappedPos) == BindingKind.STORAGE);

        Map<StationKind, Block> stationBlocks = new EnumMap<>(StationKind.class);
        stationBlocks.put(StationKind.CRAFTING, Blocks.CRAFTING_TABLE);
        stationBlocks.put(StationKind.FURNACE, Blocks.FURNACE);
        stationBlocks.put(StationKind.BLAST_FURNACE, Blocks.BLAST_FURNACE);
        stationBlocks.put(StationKind.SMOKER, Blocks.SMOKER);
        stationBlocks.put(StationKind.CAMPFIRE, Blocks.CAMPFIRE);
        stationBlocks.put(StationKind.STONECUTTER, Blocks.STONECUTTER);
        stationBlocks.put(StationKind.SMITHING_TABLE, Blocks.SMITHING_TABLE);
        stationBlocks.put(StationKind.BREWING_STAND, Blocks.BREWING_STAND);
        stationBlocks.put(StationKind.ANVIL, Blocks.ANVIL);
        stationBlocks.put(StationKind.GRINDSTONE, Blocks.GRINDSTONE);
        stationBlocks.put(StationKind.LOOM, Blocks.LOOM);
        stationBlocks.put(StationKind.CARTOGRAPHY_TABLE, Blocks.CARTOGRAPHY_TABLE);
        stationBlocks.put(StationKind.FLETCHING_TABLE, Blocks.FLETCHING_TABLE);
        stationBlocks.put(StationKind.COMPOSTER, Blocks.COMPOSTER);
        stationBlocks.put(StationKind.CAULDRON, Blocks.CAULDRON);
        stationBlocks.put(StationKind.LECTERN, Blocks.LECTERN);

        int dx = 0;
        for (Map.Entry<StationKind, Block> entry : stationBlocks.entrySet()) {
            BlockPos pos = place(origin.offset(0, 0, 1 + dx++), entry.getValue());
            STATION_POS.put(entry.getKey(), pos);
            check("classify " + entry.getKey(), firstKind(pos) == BindingKind.STATION && firstStation(pos) == entry.getKey());
            check("bind " + entry.getKey(), BindingManager.bind(level, pos));
        }

        check("not bindable stone", BindingManager.classify(level, place(origin.offset(-1, 0, 0), Blocks.STONE)).isEmpty());
        BlockPos enchanting = place(origin.offset(-2, 0, 0), Blocks.ENCHANTING_TABLE);
        check("enchanting table not bindable", BindingManager.classify(level, enchanting).isEmpty()
                && !BindingManager.bind(level, enchanting));
        check("bind chest", BindingManager.bind(level, chestPos));
        check("bind barrel", BindingManager.bind(level, barrelPos));
        check("bind trapped chest", BindingManager.bind(level, trappedPos));

        Identifier dim = level.dimension().identifier();

        // double chest: both halves must be bound together
        BlockState leftHalf = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, ChestType.LEFT);
        BlockPos dc1 = place(origin.offset(-3, 0, 0), Blocks.CHEST);
        level.setBlockAndUpdate(dc1, leftHalf);
        BlockPos dc2 = dc1.relative(ChestBlock.getConnectedDirection(leftHalf));
        level.setBlockAndUpdate(dc2, Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, ChestType.RIGHT));
        List<BindingManager.Classified> doubleChest = BindingManager.classify(level, dc1);
        check("double chest classify 2", doubleChest.size() == 2
                && doubleChest.get(0).pos().equals(dc1) && doubleChest.get(1).pos().equals(dc2));
        check("double chest bind both", BindingManager.bind(level, dc1)
                && data.find(dim, dc1).isPresent() && data.find(dim, dc2).isPresent());
        check("double chest unbind both", BindingManager.unbind(level, dc1)
                && data.find(dim, dc1).isEmpty() && data.find(dim, dc2).isEmpty());
        level.setBlockAndUpdate(dc1, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(dc2, Blocks.AIR.defaultBlockState());

        int expectedBindings = 3 + stationBlocks.size();
        check("binding count", data.getBindings(dim).size() == expectedBindings);
        var encoded = NetworkData.CODEC.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, data);
        var decoded = encoded.result().flatMap(tag -> NetworkData.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, tag).result());
        check("network codec roundtrip", decoded.isPresent()
                && decoded.get().getBindings().size() == data.getBindings().size()
                && decoded.get().getBindings().stream().anyMatch(b -> b.isStation() && b.station() == StationKind.CRAFTING)
                && decoded.get().getBindings().stream().anyMatch(Binding::isStorage));

        BindingManager.Summary summary = BindingManager.computeSummary(level, data);
        check("summary storage=3", summary.storageCount() == 3);
        for (StationKind kind : stationBlocks.keySet()) {
            check("summary mask " + kind, (summary.stationMask() & (1 << kind.ordinal())) != 0);
        }

        BindingManager.Resolved resolved = BindingManager.resolve(level, data);
        check("resolved storage=3", resolved.storage().size() == 3);
        check("resolved stations", resolved.stations().containsAll(stationBlocks.keySet()));
        stations = resolved.stations();
        stationCounts = resolved.stationCounts();
        storage = StorageView.of(level, resolved.storage());

        // ---- storage view ----
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 5));
        check("storage snapshot", storage.snapshot().count(ItemKey.of(new ItemStack(Items.OAK_LOG))) == 5);
        int got = storage.extract(ItemKey.of(new ItemStack(Items.OAK_LOG)), 3);
        check("storage extract 3", got == 3 && countIn(storage, Items.OAK_LOG) == 2);
        int left = storage.insert(new ItemStack(Items.OAK_LOG, 4));
        check("storage insert 4", left == 0 && countIn(storage, Items.OAK_LOG) == 6);

        // ---- recipe index + planner ----
        index = RecipeIndex.build(level.recipeAccess());
        RsiVanillaMod.LOGGER.info("[selftest] recipe index: {} recipes, {} crafting-output entries",
                index.all().size(), index.candidates(Items.OAK_PLANKS).size());
        check("index non-empty", index.all().size() > 100);
        check("index has stick", index.byId(Identifier.parse("minecraft:stick")) != null);
        check("index has crafting_table", index.byId(Identifier.parse("minecraft:crafting_table")) != null);

        testPlanksAndSticks();
        testCraftingTable();
        testSmelting();
        testIronPickaxeChain();
        testCampfire();
        testStonecutter();
        testBlasting();
        testSmoking();
        testSmithing();
        testBrewing();
        testTransmute();
        testShulkerAndPlanPreview();
        testFailures();
        testUnbind();

        // cleanup (or keep blocks and bindings for the optional client self check)
        clearAll();
        if (Boolean.getBoolean("rsi.selftest.keep")) {
            BlockPos secondFurnace = place(new BlockPos(9, 220, 10), Blocks.FURNACE);
            BindingManager.bind(level, secondFurnace);
            put(chest, new ItemStack(Items.OAK_LOG, 8), new ItemStack(Items.OAK_LOG, 64),
                    new ItemStack(Items.OAK_LOG, 64), new ItemStack(Items.RAW_IRON, 24),
                    new ItemStack(Items.COAL, 4), new ItemStack(Items.STICK, 4), new ItemStack(Items.BEEF, 2));
            RsiVanillaMod.LOGGER.info("[selftest] kept {} bindings and seeded chest for client test",
                    data.getBindings(dim).size());
        } else {
            for (BlockPos pos : STATION_POS.values()) {
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                BindingManager.onBlockBroken(level, pos);
            }
            level.setBlockAndUpdate(chestPos, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(barrelPos, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(trappedPos, Blocks.AIR.defaultBlockState());
            data.clear();
        }
    }

    private static void testPlanksAndSticks() {
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 2));
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.OAK_LOG, 1);
        remaining.put(Items.OAK_PLANKS, 2);
        testCraft("sticks from logs", index.byId(Identifier.parse("minecraft:stick")), 1,
                List.of(), new ItemStack(Items.STICK), Items.STICK, 4, remaining);
    }

    private static void testCraftingTable() {
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 1));
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.OAK_LOG, 0);
        remaining.put(Items.OAK_PLANKS, 0);
        testCraft("crafting table from log", index.byId(Identifier.parse("minecraft:crafting_table")), 1,
                List.of(), new ItemStack(Items.CRAFTING_TABLE), Items.CRAFTING_TABLE, 1, remaining);
    }

    private static void testSmelting() {
        clearAll();
        put(chest, new ItemStack(Items.RAW_IRON, 3), new ItemStack(Items.COAL, 1));
        RecipeInfo root = findAccepting(RecipeKind.SMELTING, Items.IRON_INGOT, new ItemStack(Items.RAW_IRON));
        check("found smelting iron recipe", root != null);
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.RAW_IRON, 0);
        remaining.put(Items.COAL, 0);
        testCraft("smelt 3 iron", root, 3, List.of(), new ItemStack(Items.IRON_INGOT), Items.IRON_INGOT, 3, remaining);
    }

    private static void testIronPickaxeChain() {
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 1), new ItemStack(Items.RAW_IRON, 3), new ItemStack(Items.COAL, 1));
        RecipeInfo root = findCrafting(Items.IRON_PICKAXE);
        check("found iron pickaxe recipe", root != null);
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.OAK_PLANKS, 2);
        remaining.put(Items.STICK, 2);
        remaining.put(Items.OAK_LOG, 0);
        remaining.put(Items.RAW_IRON, 0);
        testCraft("iron pickaxe chain", root, 1, List.of(), new ItemStack(Items.IRON_PICKAXE), Items.IRON_PICKAXE, 1, remaining);
    }

    private static void testCampfire() {
        clearAll();
        put(chest, new ItemStack(Items.BEEF, 2));
        RecipeInfo root = find(RecipeKind.CAMPFIRE, Items.COOKED_BEEF);
        check("found campfire beef recipe", root != null);
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.BEEF, 0);
        testCraft("campfire beef", root, 2, List.of(), new ItemStack(Items.COOKED_BEEF), Items.COOKED_BEEF, 2, remaining);
    }

    private static void testStonecutter() {
        clearAll();
        put(chest, new ItemStack(Items.STONE, 2));
        RecipeInfo root = find(RecipeKind.STONECUTTING, Items.STONE_BRICKS);
        check("found stonecutter bricks recipe", root != null);
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.STONE, 0);
        testCraft("stonecutter bricks", root, 2, List.of(), new ItemStack(Items.STONE_BRICKS), Items.STONE_BRICKS, 2, remaining);
    }

    private static void testBlasting() {
        clearAll();
        put(chest, new ItemStack(Items.RAW_IRON, 1), new ItemStack(Items.COAL, 1));
        RecipeInfo root = findAccepting(RecipeKind.BLASTING, Items.IRON_INGOT, new ItemStack(Items.RAW_IRON));
        check("found blasting iron recipe", root != null);
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.RAW_IRON, 0);
        remaining.put(Items.COAL, 0);
        testCraft("blast iron", root, 1, List.of(), new ItemStack(Items.IRON_INGOT), Items.IRON_INGOT, 1, remaining);
    }

    private static void testSmoking() {
        clearAll();
        put(chest, new ItemStack(Items.BEEF, 1), new ItemStack(Items.COAL, 1));
        RecipeInfo root = find(RecipeKind.SMOKING, Items.COOKED_BEEF);
        check("found smoking beef recipe", root != null);
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.BEEF, 0);
        remaining.put(Items.COAL, 0);
        testCraft("smoke beef", root, 1, List.of(), new ItemStack(Items.COOKED_BEEF), Items.COOKED_BEEF, 1, remaining);
    }

    private static void testSmithing() {
        clearAll();
        put(chest, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 1),
                new ItemStack(Items.DIAMOND_PICKAXE, 1), new ItemStack(Items.NETHERITE_INGOT, 1));
        RecipeInfo root = find(RecipeKind.SMITHING, Items.NETHERITE_PICKAXE);
        check("found netherite pickaxe smithing recipe", root != null);
        Map<Item, Integer> remaining = new LinkedHashMap<>();
        remaining.put(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 0);
        remaining.put(Items.DIAMOND_PICKAXE, 0);
        remaining.put(Items.NETHERITE_INGOT, 0);
        testCraft("smith netherite pickaxe", root, 1, List.of(), new ItemStack(Items.NETHERITE_PICKAXE),
                Items.NETHERITE_PICKAXE, 1, remaining);
    }

    private static void testBrewing() {
        clearAll();
        ItemStack water = PotionContents.createItemStack(Items.POTION, Potions.WATER);
        put(chest, water.copy(), new ItemStack(Items.NETHER_WART, 1), new ItemStack(Items.BLAZE_POWDER, 1));
        RecipeInfo root = null;
        ItemStack awkward = null;
        for (RecipeInfo info : index.all()) {
            if (info.kind == RecipeKind.BREWING && info.fixedResult != null
                    && info.fixedResult.getItem() == Items.POTION) {
                PotionContents contents = info.fixedResult.get(DataComponents.POTION_CONTENTS);
                if (contents != null && contents.is(Potions.AWKWARD)) {
                    root = info;
                    awkward = info.fixedResult.copy();
                    break;
                }
            }
        }
        check("found awkward potion brewing recipe", root != null);
        if (root != null) {
            List<ItemStack> extras = List.of(water.copy(), new ItemStack(Items.NETHER_WART));
            testCraft("brew awkward potion", root, 1, extras, awkward, Items.POTION, 1, new LinkedHashMap<>());
            ItemStack snapshot = currentOutput;
            if (snapshot != null) {
                PotionContents contents = snapshot.get(DataComponents.POTION_CONTENTS);
                check("brewed awkward contents", contents != null && contents.is(Potions.AWKWARD));
            }
            check("brewing consumed nether wart", countIn(storage, Items.NETHER_WART) == 0);
            check("brewing consumed blaze powder", countIn(storage, Items.BLAZE_POWDER) == 0);
            check("brewing consumed water bottle", countPotionItems() == 0);
        }
    }

    private static void testTransmute() {
        Item bundle = Items.BUNDLE;
        Item blackBundle = Items.DYED_BUNDLE.black();
        Item blackDye = Items.DYE.black();
        RecipeInfo dye = index.candidates(blackBundle).stream().filter(RecipeInfo::isTransmute).findFirst().orElse(null);
        check("found bundle transmute recipe", dye != null);
        if (dye != null) {
            clearAll();
            put(chest, new ItemStack(bundle, 1), new ItemStack(blackDye, 1));
            testCraft("dye black bundle", dye, 1, List.of(), new ItemStack(blackBundle), blackBundle, 1, new LinkedHashMap<>());
            check("dye consumed bundle", countIn(storage, bundle) == 0);
            check("dye consumed black dye", countIn(storage, blackDye) == 0);
        }
    }

    private static void testShulkerAndPlanPreview() {
        // --- shulker box as storage source ---
        clearAll();
        ItemStack box = shulkerWith(new ItemStack(Items.OAK_LOG, 3));
        StorageView shulkerView = storage.withShulker(box, () -> {
        });
        check("shulker counted", shulkerView.shulkerCount() == 1);
        check("shulker snapshot", shulkerView.snapshot().count(ItemKey.of(new ItemStack(Items.OAK_LOG))) == 3);
        int taken = shulkerView.extract(ItemKey.of(new ItemStack(Items.OAK_LOG)), 2);
        check("shulker extract", taken == 2 && countShulker(box, Items.OAK_LOG) == 1
                && shulkerView.snapshot().count(ItemKey.of(new ItemStack(Items.OAK_LOG))) == 1);
        int left = shulkerView.insertIntoShulkers(new ItemStack(Items.STICK, 5));
        check("shulker insert", left == 0 && countShulker(box, Items.STICK) == 5);
        check("shulker rejects shulker box item", !shulkerView.canInsertIntoShulkers(new ItemStack(Items.SHULKER_BOX)));

        // --- plan preview (used by the crafting screen) ---
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 3));
        RecipeInfo stick = index.byId(Identifier.parse("minecraft:stick"));
        RsiPayloads.PlanResponse resp = CraftService.buildPlan(level, index, stations, stationCounts, storage, stick, 2,
                List.of(), new ItemStack(Items.STICK), 1, Identifier.parse("minecraft:stick"),
                Identifier.parse("minecraft:crafting"));
        check("plan preview ok", resp.ok() && resp.totalCrafts() == 8 && resp.crafts() == 2);
        check("plan preview max", resp.maxCrafts() == 6);
        check("plan preview materials", resp.materials().size() == 1
                && resp.materials().get(0).stack().getItem() == Items.OAK_LOG
                && resp.materials().get(0).needed() == 1 && resp.materials().get(0).have() == 3);
        check("plan preview steps", resp.steps().size() >= 2
                && resp.steps().stream().anyMatch(s -> s.station() == StationKind.CRAFTING.ordinal()));
        check("plan preview no leftovers for 2 crafts", resp.leftovers().isEmpty());
        RsiPayloads.PlanResponse oneStick = CraftService.buildPlan(level, index, stations, stationCounts, storage, stick, 1,
                List.of(), new ItemStack(Items.STICK), 11, Identifier.parse("minecraft:stick"),
                Identifier.parse("minecraft:crafting"));
        check("plan preview leftovers", oneStick.ok() && oneStick.leftovers().stream()
                .anyMatch(l -> l.stack().getItem() == Items.OAK_PLANKS && l.needed() == 2));

        RsiPayloads.PlanResponse tooMany = CraftService.buildPlan(level, index, stations, stationCounts, storage, stick, 7,
                List.of(), new ItemStack(Items.STICK), 2, Identifier.parse("minecraft:stick"),
                Identifier.parse("minecraft:crafting"));
        check("plan preview too many fails", !tooMany.ok() && tooMany.maxCrafts() == 6
                && tooMany.failType() == RsiPayloads.PlanResponse.FAIL_MISSING);

        // --- plan preview using a carried shulker box as material source ---
        clearAll();
        ItemStack sourceBox = shulkerWith(new ItemStack(Items.OAK_LOG, 2));
        StorageView shulkerOnly = storage.withShulker(sourceBox, () -> {
        });
        RsiPayloads.PlanResponse shulkerPlan = CraftService.buildPlan(level, index, stations, stationCounts, shulkerOnly, stick, 1,
                List.of(), new ItemStack(Items.STICK), 3, Identifier.parse("minecraft:stick"),
                Identifier.parse("minecraft:crafting"));
        check("plan preview uses shulker", shulkerPlan.ok() && shulkerPlan.shulkerCount() == 1
                && shulkerPlan.shulkerCanAccept()
                && shulkerPlan.materials().stream().anyMatch(m -> m.stack().getItem() == Items.OAK_LOG
                && m.needed() == 1 && m.have() == 2));
        CraftPlanner shulkerPlanner = new CraftPlanner(level, index, stations);
        CraftPlan shulkerCraft = shulkerPlanner.planExact(stick, 1, List.of(), new ItemStack(Items.STICK),
                shulkerOnly.snapshot());
        check("shulker-only craft plans", shulkerCraft != null);
        if (shulkerCraft != null) {
            ItemStack shulkerOut = CraftService.extractAndStore(shulkerOnly, shulkerCraft);
            check("shulker-only craft executes", shulkerOut != null && shulkerOut.getItem() == Items.STICK
                    && shulkerOut.getCount() == 4 && countShulker(sourceBox, Items.OAK_LOG) == 1);
        }

        // --- unlimited craft count: previously capped at 256, now 300+ works ---
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 64), new ItemStack(Items.OAK_LOG, 64),
                new ItemStack(Items.OAK_LOG, 64));
        RsiPayloads.PlanResponse big = CraftService.buildPlan(level, index, stations, stationCounts, storage, stick, 300,
                List.of(), new ItemStack(Items.STICK), 21, Identifier.parse("minecraft:stick"),
                Identifier.parse("minecraft:crafting"));
        check("plan preview 300 crafts ok", big.ok() && big.crafts() == 300 && big.totalCrafts() == 1200L);
        check("plan preview 300 max crafts", big.maxCrafts() == 384);
        check("plan preview 300 materials", big.materials().size() == 1
                && big.materials().get(0).stack().getItem() == Items.OAK_LOG
                && big.materials().get(0).needed() == 150);

        // --- timed machine steps: smelting waits for furnace cook time (parallel per bound station) ---
        clearAll();
        put(chest, new ItemStack(Items.RAW_IRON, 3), new ItemStack(Items.COAL, 1));
        RecipeInfo smeltIron = findAccepting(RecipeKind.SMELTING, Items.IRON_INGOT, new ItemStack(Items.RAW_IRON));
        RsiPayloads.PlanResponse smeltPlan = CraftService.buildPlan(level, index, stations, stationCounts, storage,
                smeltIron, 3, List.of(), new ItemStack(Items.IRON_INGOT), 31,
                Identifier.parse("minecraft:iron_ingot_from_smelting_raw_iron"), Identifier.parse("minecraft:smelting"));
        check("smelting 3 needs 600 ticks (1 furnace)", smeltPlan.ok() && smeltPlan.estimatedTicks() == 600L);
        Map<StationKind, Integer> twoFurnaces = new EnumMap<>(StationKind.class);
        twoFurnaces.putAll(stationCounts);
        twoFurnaces.put(StationKind.FURNACE, 2);
        RsiPayloads.PlanResponse smeltFast = CraftService.buildPlan(level, index, stations, twoFurnaces, storage,
                smeltIron, 3, List.of(), new ItemStack(Items.IRON_INGOT), 32,
                Identifier.parse("minecraft:iron_ingot_from_smelting_raw_iron"), Identifier.parse("minecraft:smelting"));
        check("smelting 3 with 2 furnaces needs 400 ticks", smeltFast.ok() && smeltFast.estimatedTicks() == 400L);
        RecipeInfo craftStick = index.byId(Identifier.parse("minecraft:stick"));
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 1));
        RsiPayloads.PlanResponse instantPlan = CraftService.buildPlan(level, index, stations, stationCounts, storage,
                craftStick, 1, List.of(), new ItemStack(Items.STICK), 33,
                Identifier.parse("minecraft:stick"), Identifier.parse("minecraft:crafting"));
        check("crafting table plan has no wait", instantPlan.ok() && instantPlan.estimatedTicks() == 0L);

        // --- smithing table is part of the plan preview as well ---
        clearAll();
        put(chest, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 1),
                new ItemStack(Items.DIAMOND_PICKAXE, 1), new ItemStack(Items.NETHERITE_INGOT, 1));
        RecipeInfo smith = find(RecipeKind.SMITHING, Items.NETHERITE_PICKAXE);
        RsiPayloads.PlanResponse smithPlan = CraftService.buildPlan(level, index, stations, stationCounts, storage, smith, 1,
                List.of(), new ItemStack(Items.NETHERITE_PICKAXE), 4, Identifier.parse("minecraft:netherite_pickaxe_smithing"),
                Identifier.parse("minecraft:smithing"));
        check("smithing plan preview", smith != null && smithPlan.ok()
                && smithPlan.steps().stream().anyMatch(st -> st.station() == StationKind.SMITHING_TABLE.ordinal()));
    }

    private static ItemStack shulkerWith(ItemStack... stacks) {
        ItemStack box = new ItemStack(Items.SHULKER_BOX);
        List<ItemStack> list = new ArrayList<>();
        for (ItemStack stack : stacks) {
            list.add(stack.copy());
        }
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(list));
        return box;
    }

    private static int countShulker(ItemStack box, Item item) {
        ItemContainerContents contents = box.get(DataComponents.CONTAINER);
        if (contents == null) {
            return 0;
        }
        NonNullList<ItemStack> list = NonNullList.withSize(StorageView.SHULKER_SLOTS, ItemStack.EMPTY);
        contents.copyInto(list);
        int total = 0;
        for (ItemStack stack : list) {
            if (stack.getItem() == item) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static void testFailures() {
        // missing material
        clearAll();
        CraftPlanner p1 = new CraftPlanner(level, index, stations);
        CraftPlan plan1 = p1.planExact(index.byId(Identifier.parse("minecraft:stick")), 1, List.of(),
                new ItemStack(Items.STICK), storage.snapshot());
        check("missing material fails", plan1 == null && p1.failure() != null
                && p1.failure().type() == CraftPlanner.FailType.MISSING);

        // missing fuel
        clearAll();
        put(chest, new ItemStack(Items.RAW_IRON, 1));
        CraftPlanner p2 = new CraftPlanner(level, index, stations);
        CraftPlan plan2 = p2.planExact(find(RecipeKind.SMELTING, Items.IRON_INGOT), 1, List.of(),
                new ItemStack(Items.IRON_INGOT), storage.snapshot());
        check("missing fuel fails", plan2 == null && p2.failure() != null
                && p2.failure().type() == CraftPlanner.FailType.NO_FUEL);

        // missing station
        clearAll();
        put(chest, new ItemStack(Items.OAK_LOG, 1));
        CraftPlanner p3 = new CraftPlanner(level, index, EnumSet.noneOf(StationKind.class));
        CraftPlan plan3 = p3.planExact(index.byId(Identifier.parse("minecraft:stick")), 1, List.of(),
                new ItemStack(Items.STICK), storage.snapshot());
        check("missing station fails", plan3 == null && p3.failure() != null
                && p3.failure().type() == CraftPlanner.FailType.NO_STATION);
    }

    private static void testUnbind() {
        Identifier dim = level.dimension().identifier();
        BlockPos trappedPos = trappedPos();
        check("unbind trapped chest", BindingManager.unbind(level, trappedPos));
        check("trapped chest removed", data.find(dim, trappedPos).isEmpty());
        BindingManager.Summary s = BindingManager.computeSummary(level, data);
        check("summary storage now 2", s.storageCount() == 2);
        check("rebind trapped chest", BindingManager.bind(level, trappedPos));
    }

    private static BlockPos trappedPos() {
        return new BlockPos(10, 220, 8);
    }

    // ------------------------------------------------------------------

    private static ItemStack currentOutput;

    private static void testCraft(String name, RecipeInfo root, int crafts, List<ItemStack> extras, ItemStack hint,
                                  Item expectedItem, int expectedCount, Map<Item, Integer> remaining) {
        if (root == null) {
            check(name, false);
            return;
        }
        CraftPlanner planner = new CraftPlanner(level, index, stations);
        CraftPlan plan = planner.planExact(root, crafts, extras, hint, storage.snapshot());
        boolean ok = plan != null;
        check(name + " plan", ok);
        if (!ok) {
            RsiVanillaMod.LOGGER.error("[selftest] {}: failure={}", name, planner.failure());
            return;
        }
        StringBuilder steps = new StringBuilder();
        for (CraftPlan.Step step : plan.steps()) {
            steps.append(step.info().holder.id().identifier()).append(" x").append(step.crafts()).append(" -> ")
                    .append(step.result()).append("; ");
        }
        ItemStack out = CraftService.extractAndStore(storage, plan);
        currentOutput = out;
        boolean outOk = out != null && out.getItem() == expectedItem && out.getCount() == expectedCount;
        check(name + " output", outOk);
        if (!outOk) {
            RsiVanillaMod.LOGGER.error("[selftest] {}: expected {} x{} but got {}", name, expectedItem, expectedCount, out);
        }
        for (Map.Entry<Item, Integer> expect : remaining.entrySet()) {
            int actual = countIn(storage, expect.getKey());
            boolean match = actual == expect.getValue();
            check(name + " remaining " + expect.getKey(), match);
            if (!match) {
                RsiVanillaMod.LOGGER.error("[selftest] {}: expected {} x{} remaining but got {}",
                        name, expect.getKey(), expect.getValue(), actual);
            }
        }
        RsiVanillaMod.LOGGER.info("[selftest] PASS {}: {} (steps: {})", name, out, steps);
    }

    private static RecipeInfo find(RecipeKind kind, Item outputItem) {
        for (RecipeInfo info : index.candidates(outputItem)) {
            if (info.kind == kind) {
                return info;
            }
        }
        return null;
    }

    private static RecipeInfo findAccepting(RecipeKind kind, Item outputItem, ItemStack input) {
        for (RecipeInfo info : index.candidates(outputItem)) {
            if (info.kind == kind && !info.ingredients.isEmpty() && info.ingredients.get(0).test(input)) {
                return info;
            }
        }
        return null;
    }

    private static RecipeInfo findCrafting(Item outputItem) {
        for (RecipeInfo info : index.candidates(outputItem)) {
            if (info.kind == RecipeKind.CRAFTING && !info.isTransmute()) {
                return info;
            }
        }
        return null;
    }

    private static BlockPos place(BlockPos pos, Block block) {
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        return pos.immutable();
    }

    private static BindingKind firstKind(BlockPos pos) {
        List<BindingManager.Classified> list = BindingManager.classify(level, pos);
        return list.isEmpty() ? null : list.get(0).kind();
    }

    private static StationKind firstStation(BlockPos pos) {
        List<BindingManager.Classified> list = BindingManager.classify(level, pos);
        return list.isEmpty() ? null : list.get(0).station();
    }

    private static void clearAll() {
        for (Container container : new Container[]{chest, barrel, trapped}) {
            clear(container);
        }
    }

    private static void clear(Container container) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            container.setItem(i, ItemStack.EMPTY);
        }
        container.setChanged();
    }

    private static void put(Container container, ItemStack... stacks) {
        int slot = 0;
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) {
                continue;
            }
            container.setItem(slot++, stack.copy());
        }
        container.setChanged();
    }

    private static int countIn(StorageView view, Item item) {
        int total = 0;
        Stock stock = view.snapshot();
        for (Map.Entry<ItemKey, Integer> entry : stock.view().entrySet()) {
            if (entry.getKey().item() == item) {
                total += entry.getValue();
            }
        }
        return total;
    }

    private static int countPotionItems() {
        int total = 0;
        Stock stock = storage.snapshot();
        for (Map.Entry<ItemKey, Integer> entry : stock.view().entrySet()) {
            if (entry.getKey().item() == Items.POTION) {
                total += entry.getValue();
            }
        }
        return total;
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            RsiVanillaMod.LOGGER.info("[selftest] OK   {}", name);
        } else {
            failed++;
            RsiVanillaMod.LOGGER.error("[selftest] FAIL {}", name);
        }
    }
}
