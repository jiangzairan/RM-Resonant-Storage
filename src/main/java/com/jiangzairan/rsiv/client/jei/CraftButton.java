package com.jiangzairan.rsiv.client.jei;

import com.jiangzairan.rsiv.client.ClientNetworkState;
import com.jiangzairan.rsiv.client.gui.CraftPlanScreen;
import com.jiangzairan.rsiv.craft.RecipeKind;
import com.jiangzairan.rsiv.network.RsiPayloads;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.gui.buttons.IButtonState;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.inputs.IJeiUserInput;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.vanilla.IJeiBrewingRecipe;
import mezz.jei.api.registration.IAdvancedRegistration;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Adds a "one-click craft" button to every supported vanilla JEI recipe.
 */
public final class CraftButton {
    /** 16x16 plus icon drawn procedurally (no texture asset needed). */
    private static final IDrawable PLUS_ICON = new IDrawable() {
        @Override
        public int getWidth() {
            return 16;
        }

        @Override
        public int getHeight() {
            return 16;
        }

        @Override
        public void draw(GuiGraphicsExtractor g, int x, int y) {
            int shadow = 0xFF6E6E6E;
            int main = 0xFFE4E4E4;
            int light = 0xFFFFFFFF;
            // drop shadow
            g.fill(x + 3, y + 7, x + 15, y + 11, shadow);
            g.fill(x + 7, y + 3, x + 11, y + 15, shadow);
            // main plus
            g.fill(x + 2, y + 6, x + 14, y + 10, main);
            g.fill(x + 6, y + 2, x + 10, y + 14, main);
            // subtle top/left highlight
            g.fill(x + 6, y + 2, x + 10, y + 3, light);
            g.fill(x + 2, y + 6, x + 3, y + 10, light);
        }
    };

    private final IRecipeLayoutDrawable<?> layout;
    private final IGuiHelper guiHelper;
    private final RecipeKind kind;
    private final Identifier recipeId;
    private final Identifier categoryId;
    private final List<ItemStack> extras;
    private final ItemStack hint;

    private CraftButton(IRecipeLayoutDrawable<?> layout, IGuiHelper guiHelper, RecipeKind kind,
                        Identifier recipeId, Identifier categoryId, List<ItemStack> extras,
                        ItemStack hint) {
        this.layout = layout;
        this.guiHelper = guiHelper;
        this.kind = kind;
        this.recipeId = recipeId;
        this.categoryId = categoryId;
        this.extras = extras;
        this.hint = hint;
    }

    /** Returns null for recipes that cannot be auto crafted. */
    public static IIconButtonController create(IRecipeLayoutDrawable<?> layout, IGuiHelper guiHelper) {
        Identifier category = layout.getRecipeCategory().getRecipeType().getUid();
        Object recipe = layout.getRecipe();
        RecipeKind kind = kindOf(category);
        if (kind == null) {
            return null;
        }
        Identifier recipeId = null;
        List<ItemStack> extras = new ArrayList<>();
        if (kind == RecipeKind.BREWING) {
            if (recipe instanceof IJeiBrewingRecipe brewing) {
                recipeId = brewing.getUid();
                if (!brewing.getPotionInputs().isEmpty()) {
                    extras.add(brewing.getPotionInputs().get(0).copyWithCount(1));
                }
                if (!brewing.getIngredients().isEmpty()) {
                    extras.add(brewing.getIngredients().get(0).copyWithCount(1));
                }
            }
            if (recipeId == null || extras.size() < 2) {
                return null;
            }
        } else if (recipe instanceof RecipeHolder<?> holder) {
            recipeId = holder.id().identifier();
        } else {
            return null;
        }
        ItemStack hint = outputHint(layout);
        CraftButton button = new CraftButton(layout, guiHelper, kind, recipeId, category, extras, hint);
        return button.controller();
    }

    private static RecipeKind kindOf(Identifier category) {
        if (category.equals(RecipeTypes.CRAFTING.getUid())) return RecipeKind.CRAFTING;
        if (category.equals(RecipeTypes.SMELTING.getUid())) return RecipeKind.SMELTING;
        if (category.equals(RecipeTypes.BLASTING.getUid())) return RecipeKind.BLASTING;
        if (category.equals(RecipeTypes.SMOKING.getUid())) return RecipeKind.SMOKING;
        if (category.equals(RecipeTypes.CAMPFIRE_COOKING.getUid())) return RecipeKind.CAMPFIRE;
        if (category.equals(RecipeTypes.STONECUTTING.getUid())) return RecipeKind.STONECUTTING;
        if (category.equals(RecipeTypes.SMITHING.getUid())) return RecipeKind.SMITHING;
        if (category.equals(RecipeTypes.BREWING.getUid())) return RecipeKind.BREWING;
        return null;
    }

    private static ItemStack outputHint(IRecipeLayoutDrawable<?> layout) {
        for (IRecipeSlotView slot : layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.OUTPUT)) {
            Optional<ItemStack> displayed = slot.getDisplayedItemStack();
            if (displayed.isPresent() && !displayed.get().isEmpty()) {
                return displayed.get().copyWithCount(1);
            }
        }
        return ItemStack.EMPTY;
    }

    private IIconButtonController controller() {
        return new IIconButtonController() {
            @Override
            public void initState(IButtonState state) {
                state.setIcon(PLUS_ICON);
                state.setVisible(true);
                state.setActive(ready());
            }

            @Override
            public void updateState(IButtonState state) {
                state.setActive(ready());
            }

            @Override
            public boolean onPress(IJeiUserInput input) {
                if (!ready()) {
                    return false;
                }
                Minecraft client = Minecraft.getInstance();
                var previous = client.gui.screen();
                client.execute(() -> client.setScreenAndShow(
                        new CraftPlanScreen(recipeId, categoryId, extras, hint, previous)));
                return true;
            }

            @Override
            public void getTooltips(ITooltipBuilder tooltip) {
                tooltip.add(Component.translatable("rsi_vanilla.jei.button.title").withStyle(ChatFormatting.GOLD));
                tooltip.add(Component.translatable("rsi_vanilla.jei.button.station", kind.station.displayName())
                        .withStyle(ChatFormatting.GRAY));
                if (!ClientNetworkState.hasStorage()) {
                    tooltip.add(Component.translatable("rsi_vanilla.jei.button.no_storage")
                            .withStyle(ChatFormatting.RED));
                    tooltip.add(Component.translatable("rsi_vanilla.jei.button.bind_hint")
                            .withStyle(ChatFormatting.GRAY));
                } else if (!ClientNetworkState.hasStation(kind.station)) {
                    tooltip.add(Component.translatable("rsi_vanilla.jei.button.no_station",
                            kind.station.displayName()).withStyle(ChatFormatting.RED));
                    tooltip.add(Component.translatable("rsi_vanilla.jei.button.bind_hint")
                            .withStyle(ChatFormatting.GRAY));
                } else {
                    tooltip.add(Component.translatable("rsi_vanilla.jei.button.hint_click")
                            .withStyle(ChatFormatting.GRAY));
                    tooltip.add(Component.translatable("rsi_vanilla.jei.button.hint_dest")
                            .withStyle(ChatFormatting.DARK_GRAY));
                }
            }
        };
    }

    private boolean ready() {
        return ClientNetworkState.hasStorage()
                && ClientNetworkState.hasStation(kind.station);
    }
}
