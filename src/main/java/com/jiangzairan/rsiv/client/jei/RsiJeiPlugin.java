package com.jiangzairan.rsiv.client.jei;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.helpers.IJeiHelpers;
import mezz.jei.api.recipe.advanced.IRecipeButtonControllerFactory;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.Identifier;

@JeiPlugin
public class RsiJeiPlugin implements IModPlugin {
    private static final Identifier UID = Identifier.fromNamespaceAndPath("rsi_vanilla", "jei");

    @Override
    public Identifier getPluginUid() {
        return UID;
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        ClientSelfCheck.attach(jeiRuntime);
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration registration) {
        IJeiHelpers helpers = registration.getJeiHelpers();
        registration.addRecipeButtonFactory(new IRecipeButtonControllerFactory() {
            @Override
            public <T> mezz.jei.api.gui.buttons.IIconButtonController createButtonController(
                    mezz.jei.api.gui.IRecipeLayoutDrawable<T> recipeLayout) {
                return CraftButton.create(recipeLayout, helpers.getGuiHelper());
            }
        });
    }
}
