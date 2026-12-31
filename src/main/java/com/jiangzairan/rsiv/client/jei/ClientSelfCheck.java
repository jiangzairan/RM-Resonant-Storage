package com.jiangzairan.rsiv.client.jei;

import com.jiangzairan.rsiv.RsiVanillaMod;
import com.jiangzairan.rsiv.client.ClientNetworkState;
import com.jiangzairan.rsiv.client.gui.CraftPlanScreen;
import com.jiangzairan.rsiv.binding.StationKind;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;

import java.util.List;

/**
 * Optional client side check (-Drsi.clientcheck=true): builds real JEI layouts for every supported
 * vanilla category, verifies the "+" button, opens the crafting plan screen, changes the craft count
 * and confirms the craft through the real network round trip.
 */
public final class ClientSelfCheck {
    private static final String[] FLOW_RECIPE_IDS = {
            "minecraft:stick",
            "minecraft:iron_ingot_from_smelting_raw_iron"
    };
    private static final int[] FLOW_OUTPUT = {4, 1};
    private static final int[] FLOW_OUTPUT_X2 = {8, 2};

    private static IJeiRuntime runtime;
    private static int stage;
    private static int waitTicks;
    private static int flowIndex;
    private static boolean done;
    private static int passed;
    private static int failed;
    private static CraftPlanScreen screen;
    private static long smeltWait;
    private static int ironBaseline;
    private static boolean sawFurnaceLit;

    private ClientSelfCheck() {
    }

    public static void attach(IJeiRuntime jeiRuntime) {
        if (!Boolean.getBoolean("rsi.clientcheck")) {
            return;
        }
        runtime = jeiRuntime;
        ClientTickEvents.END_CLIENT_TICK.register(ClientSelfCheck::tick);
    }

    private static void tick(Minecraft client) {
        if (done || runtime == null) {
            return;
        }
        if (client.level == null || client.player == null) {
            return;
        }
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
                            screen.debugTotalCount() == FLOW_OUTPUT[flowIndex]);
                    check(flowName() + " max crafts >= 2", screen.debugMaxCrafts() >= 2);
                    check(flowName() + " no carried shulker", screen.debugShulkerCount() == 0);
                    screen.debugSetCount(2);
                    stage = 3;
                    waitTicks = 0;
                } else if (++waitTicks > 120) {
                    check(flowName() + " plan initial response ok", false);
                    finish(client);
                }
            }
            case 3 -> {
                if (screen.debugCrafts() == 2 && screen.debugCanConfirm()) {
                    check(flowName() + " custom count=2 response ok", true);
                    check(flowName() + " output for 2 crafts",
                            screen.debugTotalCount() == FLOW_OUTPUT_X2[flowIndex]);
                    check(flowName() + " default destination is inventory",
                            screen.debugDestination() == OutputDestination.PLAYER_INVENTORY);
                    screen.debugToggleDestination();
                    check(flowName() + " destination toggles to shulker",
                            screen.debugDestination() == OutputDestination.SHULKER_BOX);
                    screen.debugToggleDestination();
                    check(flowName() + " destination toggles back",
                            screen.debugDestination() == OutputDestination.PLAYER_INVENTORY);
                    screen.debugConfirm();
                    stage = 4;
                    waitTicks = 0;
                } else if (++waitTicks > 120) {
                    check(flowName() + " custom count=2 response ok", false);
                    finish(client);
                }
            }
            case 4 -> {
                if (!(client.gui.screen() instanceof CraftPlanScreen)) {
                    check(flowName() + " plan screen closed after confirm", true);
                    if (flowIndex == 1) {
                        // smelting flow: wait for the bound furnace to really cook 2 iron ingots
                        ironBaseline = client.player.getInventory().countItem(Items.IRON_INGOT);
                        smeltWait = 0;
                        sawFurnaceLit = false;
                        stage = 5;
                        waitTicks = 0;
                    } else {
                        flowIndex++;
                        if (flowIndex < FLOW_RECIPE_IDS.length) {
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
                } else if (++waitTicks > 100) {
                    check(flowName() + " plan screen closed after confirm", false);
                    finish(client);
                }
            }
            case 5 -> {
                smeltWait++;
                var state = client.level.getBlockState(new BlockPos(8, 220, 10));
                if (state.is(Blocks.FURNACE) && state.hasProperty(FurnaceBlock.LIT) && state.getValue(FurnaceBlock.LIT)) {
                    sawFurnaceLit = true;
                }
                int now = client.player.getInventory().countItem(Items.IRON_INGOT);
                if (now >= ironBaseline + 2 || smeltWait > 700) {
                    check("smelt delivered 2 iron ingots to player", now >= ironBaseline + 2);
                    check("bound furnace was lit while smelting", sawFurnaceLit);
                    finish(client);
                }
            }
            default -> {
            }
        }
    }

    private static String flowName() {
        return flowIndex == 0 ? "craft" : "smelt";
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
            IRecipeManager recipeManager = runtime.getRecipeManager();
            IGuiHelper guiHelper = runtime.getJeiHelpers().getGuiHelper();
            IFocusGroup emptyFocus = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
            IRecipeType<?> type = index == 0 ? RecipeTypes.CRAFTING : RecipeTypes.SMELTING;
            String targetId = FLOW_RECIPE_IDS[index];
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
            IRecipeCategory category = recipeManager.getRecipeCategory(type);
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
