package com.jiangzairan.rsiv.client.jei;

import com.jiangzairan.rsiv.RsiVanillaMod;
import com.jiangzairan.rsiv.binding.StationKind;
import com.jiangzairan.rsiv.client.ClientNetworkState;
import com.jiangzairan.rsiv.client.gui.ControlCenterScreen;
import com.jiangzairan.rsiv.client.gui.CraftPlanScreen;
import com.jiangzairan.rsiv.craft.OutputDestination;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.buttons.IButtonState;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.types.IRecipeType;
import mezz.jei.api.runtime.IJeiRuntime;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional client side check (-Drsi.clientcheck=true): builds real JEI layouts for every supported
 * vanilla category, verifies the "+" button, opens the crafting plan screen, changes the craft count
 * and confirms the craft through the real network round trip. Also checks the crafting center UI,
 * real furnace / campfire processing and that crafted items are never duplicated into the storage.
 */
public final class ClientSelfCheck {
    private record Flow(String name, IRecipeType<?> type, String recipeId, int crafts, int resultPerCraft,
                        Item playerItem) {
    }

    @SuppressWarnings("unchecked")
    private static final Flow[] FLOWS = {
            new Flow("craft", RecipeTypes.CRAFTING, "minecraft:stick", 1, 4, Items.STICK),
            new Flow("bulk", RecipeTypes.CRAFTING, "minecraft:stick", 100, 4, Items.STICK),
            new Flow("smelt", RecipeTypes.SMELTING, "minecraft:iron_ingot_from_smelting_raw_iron", 2, 1, Items.IRON_INGOT),
            new Flow("campfire", RecipeTypes.CAMPFIRE_COOKING, "minecraft:cooked_beef_from_campfire_cooking", 2, 1,
                    Items.COOKED_BEEF)
    };

    private static final BlockPos CHEST_POS = new BlockPos(8, 220, 8);
    private static final BlockPos FURNACE_POS = new BlockPos(8, 220, 10);
    // 3 containers + 15 workstations + 1 extra furnace; the floating anvil placed by the server
    // self test falls down when the world loads, so its stale binding is pruned on join.
    private static final int EXPECTED_BINDINGS = 19;

    private static IJeiRuntime runtime;
    private static int stage;
    private static int waitTicks;
    private static int flowIndex;
    private static boolean done;
    private static int passed;
    private static int failed;
    private static CraftPlanScreen screen;
    private static long flowWait;
    private static int playerBaseline;
    private static boolean sawFurnaceLit;
    private static boolean uiTested;
    private static volatile Map<Item, Integer> chestSnapshot = Map.of();
    private static volatile boolean chestDone;

    private ClientSelfCheck() {
    }

    public static void attach(IJeiRuntime jeiRuntime) {
        if (!Boolean.getBoolean("rsi.clientcheck")) {
            return;
        }
        runtime = jeiRuntime;
        ClientTickEvents.END_CLIENT_TICK.register(ClientSelfCheck::tick);
    }

    private static Flow flow() {
        return FLOWS[flowIndex];
    }

    private static String flowName() {
        return flow().name();
    }

    private static void tick(Minecraft client) {
        if (done || runtime == null) {
            return;
        }
        if (client.level == null || client.player == null) {
            return;
        }
        // Automated run: never let a focus change pause the integrated server mid-test.
        client.options.pauseOnLostFocus = false;
        switch (stage) {
            case 0 -> {
                if (++waitTicks < 40) {
                    return;
                }
                runBaseChecks();
                if (!ClientNetworkState.hasStorage() || !ClientNetworkState.hasStation(StationKind.CRAFTING)
                        || !ClientNetworkState.hasStation(StationKind.SMITHING_TABLE)
                        || !ClientNetworkState.hasStation(StationKind.FURNACE)) {
                    check("network summary synced", false);
                    finish(client);
                    return;
                }
                check("network summary synced", true);
                if (startFlow(client, 0)) {
                    stage = 1;
                    waitTicks = 0;
                } else {
                    finish(client);
                }
            }
            case 1 -> {
                if (client.gui.screen() instanceof CraftPlanScreen opened) {
                    screen = opened;
                    check(flowName() + " plan screen opened", true);
                    stage = 2;
                    waitTicks = 0;
                } else if (++waitTicks > 100) {
                    check(flowName() + " plan screen opened", false);
                    finish(client);
                }
            }
            case 2 -> {
                if (screen.debugCanConfirm()) {
                    check(flowName() + " plan initial response ok", true);
                    check(flowName() + " initial crafts=1", screen.debugCrafts() == 1);
                    check(flowName() + " initial output count",
                            screen.debugTotalCount() == flow().resultPerCraft());
                    check(flowName() + " max crafts >= target", screen.debugMaxCrafts() >= flow().crafts());
                    check(flowName() + " no carried shulker", screen.debugShulkerCount() == 0);
                    screen.debugSetCount(flow().crafts());
                    stage = 3;
                    waitTicks = 0;
                } else if (++waitTicks > 120) {
                    check(flowName() + " plan initial response ok", false);
                    finish(client);
                }
            }
            case 3 -> {
                if (screen.debugCrafts() == flow().crafts() && screen.debugCanConfirm()) {
                    int expected = flow().resultPerCraft() * flow().crafts();
                    check(flowName() + " custom count=" + flow().crafts() + " response ok", true);
                    check(flowName() + " output for custom crafts", screen.debugTotalCount() == expected);
                    check(flowName() + " default destination is inventory",
                            screen.debugDestination() == OutputDestination.PLAYER_INVENTORY);
                    screen.debugToggleDestination();
                    check(flowName() + " destination toggles to shulker",
                            screen.debugDestination() == OutputDestination.SHULKER_BOX);
                    screen.debugToggleDestination();
                    check(flowName() + " destination toggles back",
                            screen.debugDestination() == OutputDestination.PLAYER_INVENTORY);
                    playerBaseline = client.player.getInventory().countItem(flow().playerItem());
                    screen.debugConfirm();
                    stage = 4;
                    waitTicks = 0;
                } else if (++waitTicks > 120) {
                    check(flowName() + " custom count response ok", false);
                    finish(client);
                }
            }
            case 4 -> {
                if (!(client.gui.screen() instanceof CraftPlanScreen)) {
                    check(flowName() + " plan screen closed after confirm", true);
                    flowWait = 0;
                    sawFurnaceLit = false;
                    if ("smelt".equals(flowName()) && !uiTested) {
                        // While the furnace is working, open the crafting center screen (N key UI).
                        client.setScreenAndShow(new ControlCenterScreen());
                        waitTicks = 0;
                        stage = 10;
                    } else {
                        stage = 5;
                    }
                    waitTicks = 0;
                } else if (++waitTicks > 100) {
                    check(flowName() + " plan screen closed after confirm", false);
                    finish(client);
                }
            }
            case 10 -> {
                if (client.gui.screen() instanceof ControlCenterScreen center && center.debugHasData()) {
                    uiTested = true;
                    check("control center opened with bindings", center.debugBindingCount() == EXPECTED_BINDINGS);
                    if (center.debugBindingCount() != EXPECTED_BINDINGS) {
                        RsiVanillaMod.LOGGER.error("[clientcheck] expected {} bindings but got {}",
                                EXPECTED_BINDINGS, center.debugBindingCount());
                    }
                    check("control center lists active job", center.debugJobCount() >= 1);
                    check("control center starts on bindings tab", center.debugTab() == 0);
                    center.debugSwitchTab(1);
                    check("control center switches to jobs tab", center.debugTab() == 1);
                    waitTicks = 0;
                    stage = 11;
                } else if (++waitTicks > 80) {
                    check("control center opened with bindings", false);
                    finish(client);
                }
            }
            case 11 -> {
                if (waitTicks++ < 5) {
                    return;
                }
                if (client.gui.screen() instanceof ControlCenterScreen center) {
                    check("jobs tab still shows running job", center.debugJobCount() >= 1 && center.debugTab() == 1);
                }
                client.gui.setScreen(null);
                stage = 5;
                flowWait = 0;
            }
            case 5 -> {
                flowWait++;
                if ("smelt".equals(flowName())) {
                    BlockState state = client.level.getBlockState(FURNACE_POS);
                    if (state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT)) {
                        sawFurnaceLit = true;
                    }
                }
                int expected = flow().resultPerCraft() * flow().crafts();
                int now = client.player.getInventory().countItem(flow().playerItem());
                int gain = now - playerBaseline;
                if (gain >= expected || flowWait > 900) {
                    check(flowName() + " delivered " + expected + " "
                            + new ItemStack(flow().playerItem()).getHoverName().getString() + " to player",
                            gain == expected);
                    if (gain != expected) {
                        RsiVanillaMod.LOGGER.error("[clientcheck] {} expected +{} but player gained +{}",
                                flowName(), expected, gain);
                    }
                    if ("smelt".equals(flowName())) {
                        check("bound furnace was lit while smelting", sawFurnaceLit);
                    }
                    requestChestSnapshot(client);
                    waitTicks = 0;
                    stage = 6;
                }
            }
            case 6 -> {
                if (!chestDone) {
                    if (++waitTicks > 80) {
                        check(flowName() + " chest snapshot ready", false);
                        finish(client);
                    }
                    return;
                }
                checkChestAfterFlow(flowIndex);
                flowIndex++;
                if (flowIndex < FLOWS.length) {
                    if (startFlow(client, flowIndex)) {
                        stage = 1;
                        waitTicks = 0;
                    } else {
                        finish(client);
                    }
                } else {
                    finish(client);
                }
            }
            default -> {
            }
        }
    }

    /**
     * Absolute chest contents expected after each flow, verifying no item is lost or duplicated.
     * Flow order: 0 = craft 1 stick (leaves 2 planks), 1 = bulk craft 100 sticks (50 logs),
     * 2 = smelt 2 iron (2 raw iron + 1 coal), 3 = campfire cook 2 beef.
     */
    private static void checkChestAfterFlow(int completedFlow) {
        String p = "chest after " + FLOWS[completedFlow].name();
        int expectedLogs = completedFlow == 0 ? 135 : 85;
        int expectedPlanks = 2;
        int expectedRawIron = completedFlow >= 2 ? 22 : 24;
        int expectedCoal = completedFlow >= 2 ? 3 : 4;
        int expectedBeef = completedFlow >= 3 ? 0 : 2;
        check(p + " has " + expectedLogs + " logs", chestCount(Items.OAK_LOG) == expectedLogs);
        check(p + " has exactly the 2 surplus planks", chestCount(Items.OAK_PLANKS) == expectedPlanks);
        check(p + " still has 4 sticks", chestCount(Items.STICK) == 4);
        check(p + " never receives crafted iron ingots", chestCount(Items.IRON_INGOT) == 0);
        check(p + " has " + expectedRawIron + " raw iron", chestCount(Items.RAW_IRON) == expectedRawIron);
        check(p + " has " + expectedCoal + " coal", chestCount(Items.COAL) == expectedCoal);
        check(p + " has " + expectedBeef + " beef", chestCount(Items.BEEF) == expectedBeef);
        check(p + " never receives cooked beef", chestCount(Items.COOKED_BEEF) == 0);
        if (chestCount(Items.OAK_LOG) != expectedLogs || chestCount(Items.OAK_PLANKS) != expectedPlanks
                || chestCount(Items.STICK) != 4 || chestCount(Items.IRON_INGOT) != 0
                || chestCount(Items.RAW_IRON) != expectedRawIron || chestCount(Items.COAL) != expectedCoal
                || chestCount(Items.BEEF) != expectedBeef || chestCount(Items.COOKED_BEEF) != 0) {
            RsiVanillaMod.LOGGER.error("[clientcheck] unexpected chest after {}: log={} planks={} stick={} iron={} rawIron={} coal={} beef={} cookedBeef={}",
                    flowName(), chestCount(Items.OAK_LOG), chestCount(Items.OAK_PLANKS), chestCount(Items.STICK),
                    chestCount(Items.IRON_INGOT), chestCount(Items.RAW_IRON), chestCount(Items.COAL),
                    chestCount(Items.BEEF), chestCount(Items.COOKED_BEEF));
        }
    }

    private static int chestCount(Item item) {
        return chestSnapshot.getOrDefault(item, 0);
    }

    private static void requestChestSnapshot(Minecraft client) {
        chestDone = false;
        MinecraftServer server = client.getSingleplayerServer();
        if (server == null) {
            chestSnapshot = Map.of();
            chestDone = true;
            return;
        }
        server.execute(() -> {
            Map<Item, Integer> map = new HashMap<>();
            if (server.overworld().getBlockEntity(CHEST_POS) instanceof Container container) {
                for (int i = 0; i < container.getContainerSize(); i++) {
                    ItemStack stack = container.getItem(i);
                    if (!stack.isEmpty()) {
                        map.merge(stack.getItem(), stack.getCount(), Integer::sum);
                    }
                }
            }
            chestSnapshot = map;
            chestDone = true;
        });
    }

    private static void finish(Minecraft client) {
        if (done) {
            return;
        }
        done = true;
        RsiVanillaMod.LOGGER.info("[clientcheck] RESULT: {} passed, {} failed", passed, failed);
        client.execute(() -> {
            try {
                client.stop();
            } catch (Throwable ignored) {
            }
        });
    }

    private static boolean startFlow(Minecraft client, int index) {
        try {
            Flow flow = FLOWS[index];
            IRecipeManager recipeManager = runtime.getRecipeManager();
            IGuiHelper guiHelper = runtime.getJeiHelpers().getGuiHelper();
            IFocusGroup emptyFocus = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
            @SuppressWarnings("unchecked")
            IRecipeType<Object> type = (IRecipeType<Object>) flow.type();
            String targetId = flow.recipeId();
            Object target = null;
            for (Object recipe : recipeManager.createRecipeLookup(type).get().toList()) {
                if (recipe instanceof RecipeHolder<?> holder
                        && holder.id().identifier().toString().equals(targetId)) {
                    target = recipe;
                    break;
                }
            }
            if (target == null) {
                check("find recipe " + targetId, false);
                return false;
            }
            @SuppressWarnings("unchecked")
            IRecipeCategory<Object> category = recipeManager.getRecipeCategory(type);
            IRecipeLayoutDrawable<?> layout = (IRecipeLayoutDrawable<?>) recipeManager
                    .createRecipeLayoutDrawable(category, target, emptyFocus).orElse(null);
            if (layout == null) {
                check("layout for " + targetId, false);
                return false;
            }
            IIconButtonController controller = CraftButton.create(layout, guiHelper);
            if (controller == null) {
                check("button for " + targetId, false);
                return false;
            }
            boolean pressed = controller.onPress(null);
            check("press plus for " + targetId, pressed);
            return pressed;
        } catch (Throwable t) {
            failed++;
            RsiVanillaMod.LOGGER.error("[clientcheck] start flow failed", t);
            return false;
        }
    }

    private static void runBaseChecks() {
        IRecipeManager recipeManager = runtime.getRecipeManager();
        IGuiHelper guiHelper = runtime.getJeiHelpers().getGuiHelper();
        IFocusGroup emptyFocus = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
        check("jei runtime available", runtime != null);
        check("our button factory registered", !recipeManager.getRecipeButtonControllerFactories().isEmpty());

        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.CRAFTING);
        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.SMELTING);
        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.BLASTING);
        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.SMOKING);
        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.CAMPFIRE_COOKING);
        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.STONECUTTING);
        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.SMITHING);
        checkCategory(recipeManager, guiHelper, emptyFocus, RecipeTypes.BREWING);

        try {
            List<mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe> anvil = recipeManager
                    .createRecipeLookup(RecipeTypes.ANVIL).get().limit(1).toList();
            if (!anvil.isEmpty()) {
                IRecipeCategory<mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe> category =
                        recipeManager.getRecipeCategory(RecipeTypes.ANVIL);
                IRecipeLayoutDrawable<mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe> layout =
                        recipeManager.createRecipeLayoutDrawable(category, anvil.get(0), emptyFocus).orElse(null);
                if (layout != null) {
                    check("anvil has no craft button", CraftButton.create(layout, guiHelper) == null);
                }
            }
        } catch (Throwable t) {
            failed++;
            RsiVanillaMod.LOGGER.error("[clientcheck] FAIL anvil check", t);
        }
    }

    private static <T> void checkCategory(IRecipeManager recipeManager, IGuiHelper guiHelper,
                                          IFocusGroup emptyFocus, IRecipeType<T> type) {
        String name = type.getUid().toString();
        try {
            IRecipeCategory<T> category = recipeManager.getRecipeCategory(type);
            if (category == null) {
                RsiVanillaMod.LOGGER.info("[clientcheck] skip {} (no category)", name);
                return;
            }
            List<T> recipes = recipeManager.createRecipeLookup(type).get().limit(12).toList();
            boolean created = false;
            for (T recipe : recipes) {
                IRecipeLayoutDrawable<T> layout = recipeManager
                        .createRecipeLayoutDrawable(category, recipe, emptyFocus).orElse(null);
                if (layout == null) {
                    continue;
                }
                IIconButtonController controller = CraftButton.create(layout, guiHelper);
                if (controller == null) {
                    continue;
                }
                created = true;
                FakeButtonState state = new FakeButtonState();
                controller.initState(state);
                controller.updateState(state);
                check(name + " button init", state.icon != null && state.visible
                        && state.icon.getWidth() == 16 && state.icon.getHeight() == 16);
                ITooltipBuilder tooltip = guiHelper.createTooltipBuilder();
                controller.getTooltips(tooltip);
                check(name + " button tooltips", tooltip.getLines().size() >= 3);
                break;
            }
            check(name + " has plus button", created);
        } catch (Throwable t) {
            failed++;
            RsiVanillaMod.LOGGER.error("[clientcheck] FAIL {} threw", name, t);
        }
    }

    private static final class FakeButtonState implements IButtonState {
        IDrawable icon;
        boolean active;
        boolean visible;
        boolean forcePressed;

        @Override
        public void setIcon(IDrawable drawable) {
            this.icon = drawable;
        }

        @Override
        public void setActive(boolean value) {
            this.active = value;
        }

        @Override
        public void setVisible(boolean value) {
            this.visible = value;
        }

        @Override
        public void setForcePressed(boolean value) {
            this.forcePressed = value;
        }
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            RsiVanillaMod.LOGGER.info("[clientcheck] OK   {}", name);
        } else {
            failed++;
            RsiVanillaMod.LOGGER.error("[clientcheck] FAIL {}", name);
        }
    }
}
