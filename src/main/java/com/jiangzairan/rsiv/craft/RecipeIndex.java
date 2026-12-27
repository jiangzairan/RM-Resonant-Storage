package com.jiangzairan.rsiv.craft;

import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Index of all supported recipes, keyed by output item and by recipe id.
 */
public final class RecipeIndex {
    private final Map<Item, List<RecipeInfo>> byOutput = new HashMap<>();
    private final Map<Identifier, RecipeInfo> byId = new LinkedHashMap<>();
    private final RecipeManager manager;

    private RecipeIndex(RecipeManager manager) {
        this.manager = manager;
    }

    public static RecipeIndex build(RecipeManager manager) {
        RecipeIndex index = new RecipeIndex(manager);
        List<RecipeHolder<?>> holders = new ArrayList<>(manager.getRecipes());
        holders.sort(Comparator.comparing(holder -> holder.id().identifier().toString()));
        for (RecipeHolder<?> holder : holders) {
            Identifier id = holder.id().identifier();
            // recipe ids are unique; skip duplicates defensively
            if (index.byId.containsKey(id)) {
                continue;
            }
            RecipeInfo info;
            try {
                info = RecipeInfo.describe(holder);
            } catch (RuntimeException e) {
                info = null;
            }
            if (info == null) {
                continue;
            }
            index.byId.put(id, info);
            for (Item item : info.outputItems()) {
                index.byOutput.computeIfAbsent(item, key -> new ArrayList<>()).add(info);
            }
        }
        return index;
    }

    public RecipeManager manager() {
        return manager;
    }

    public List<RecipeInfo> candidates(Item item) {
        return byOutput.getOrDefault(item, Collections.emptyList());
    }

    public RecipeInfo byId(Identifier id) {
        return byId.get(id);
    }

    public Collection<RecipeInfo> all() {
        return byId.values();
    }
}
