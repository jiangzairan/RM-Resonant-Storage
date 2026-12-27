package com.jiangzairan.rsiv.craft;

import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.Recipe;

import java.lang.reflect.Field;

/**
 * Small reflection helper to read fixed result templates from vanilla recipe classes
 * (the result field is private/protected in several recipe implementations).
 */
public final class RecipeReflection {
    private RecipeReflection() {
    }

    public static ItemStackTemplate resultTemplate(Recipe<?> recipe) {
        return field(recipe, ItemStackTemplate.class, "result");
    }

    public static <T> T field(Object target, Class<T> type, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> current = target.getClass(); current != null && current != Object.class;
             current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                if (!type.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(target);
                return type.isInstance(value) ? type.cast(value) : null;
            } catch (NoSuchFieldException ignored) {
                // keep walking up
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }
}
