package io.github.chatglot.fabric;

import com.yoima.moddeck.api.ConfigCategory;
import com.yoima.moddeck.api.ConfigDefinition;
import com.yoima.moddeck.api.ConfigRegistry;
import com.yoima.moddeck.api.ModDeckApi;
import com.yoima.moddeck.client.screen.ModListScreen;
import io.github.chatglot.ChatglotConstants;
import io.github.chatglot.moddeck.ChatglotModDeckConfig;
import io.github.chatglot.moddeck.ChatglotModDeckScreenOpener;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/**
 * Rebuilds the open Chatglot config screen in place.
 *
 * <p>Reflection is used because ModDeck 0.1.0 has no public API for any of this: it always builds
 * a fresh {@code ModListScreen} with the first category selected, no scroll offset and the
 * caller-supplied parent, and it keeps all of that state in private fields. The replacement screen
 * therefore inherits the original parent (never the screen it replaces), the selected mod, the
 * active category matched by id, and the scroll offset clamped to the rebuilt content. This is a
 * workaround for https://github.com/yoima-jp/ModDeck/issues/1; replace it with the public API once
 * that request is implemented. ModDeck is pinned to 0.1.0 by {@code moddeck_sha1} in
 * {@code gradle.properties}, so the field names below are fixed for this build.</p>
 */
final class ModDeckScreenRefresher implements ChatglotModDeckScreenOpener.Refresher {
    private static final Object UNAVAILABLE = new Object();

    private static volatile Access access;

    @Override
    public boolean isConfigScreenOpen() {
        return activeConfigScreen() != null;
    }

    @Override
    public void refresh() {
        Minecraft client = Minecraft.getInstance();
        ModListScreen previous = activeConfigScreen();
        if (client == null || previous == null) {
            return;
        }
        Access fields = access();
        // The registration refresh below replaces the definition this screen renders, so read
        // everything that describes the current view first.
        Object parentValue = read(fields.parent, previous);
        // Without the original parent the replacement would close back to the screen it replaced.
        Screen parent = parentValue == UNAVAILABLE ? previous : (Screen) parentValue;
        ConfigDefinition previousSelected = readDefinition(fields.selected, previous);
        String categoryId = readCategoryId(previousSelected, readInt(fields.activeCategory, previous, 0));
        int scrollOffset = readInt(fields.scrollOffset, previous, 0);
        int firstVisibleCategory = readInt(fields.firstVisibleCategory, previous, 0);

        ChatglotModDeckConfig.refreshRegistration();

        String modId = previousSelected != null && ConfigRegistry.get(previousSelected.modId()).isPresent()
            ? previousSelected.modId()
            : ChatglotConstants.MOD_ID;
        if (ConfigRegistry.get(modId).isEmpty()) {
            return;
        }
        Screen rebuilt = ModDeckApi.createConfigScreen(modId, parent);
        restoreBeforeInit(rebuilt, modId, categoryId, scrollOffset, firstVisibleCategory);
        client.setScreenAndShow(rebuilt);
        restoreAfterInit(rebuilt);
    }

    private static void restoreBeforeInit(
        Screen rebuilt,
        String modId,
        String categoryId,
        int scrollOffset,
        int firstVisibleCategory
    ) {
        Access fields = access();
        // ModListScreen.init() selects the mod from the modId passed to its constructor, so only the
        // category and the scroll fields have to be in place before the first widget build.
        writeInt(fields.activeCategory, rebuilt, categoryIndex(modId, categoryId));
        writeInt(fields.firstVisibleCategory, rebuilt, Math.max(0, firstVisibleCategory));
        writeInt(fields.scrollOffset, rebuilt, Math.max(0, scrollOffset));
    }

    private static void restoreAfterInit(Screen rebuilt) {
        Access fields = access();
        int firstVisibleBefore = readInt(fields.firstVisibleCategory, rebuilt, 0);
        invoke(fields.ensureActiveCategoryVisible, rebuilt);
        boolean rebuild = readInt(fields.firstVisibleCategory, rebuilt, 0) != firstVisibleBefore;
        int maximum = maxScrollOffset(rebuilt, fields);
        if (readInt(fields.scrollOffset, rebuilt, 0) > maximum) {
            writeInt(fields.scrollOffset, rebuilt, maximum);
            rebuild = true;
        }
        if (rebuild) {
            invoke(fields.rebuildWidgets, rebuilt);
        }
    }

    private static int categoryIndex(String modId, String categoryId) {
        if (categoryId == null) {
            return 0;
        }
        ConfigDefinition definition = ConfigRegistry.get(modId).orElse(null);
        if (definition == null) {
            return 0;
        }
        List<ConfigCategory> categories = definition.categories();
        for (int index = 0; index < categories.size(); index++) {
            if (categoryId.equals(categories.get(index).id())) {
                return index;
            }
        }
        return 0;
    }

    private static int maxScrollOffset(Screen rebuilt, Access fields) {
        if (!(read(fields.renderedRowHeights, rebuilt) instanceof List<?> rowHeights)
            || fields.contentTop == null
            || fields.contentBottom == null) {
            return Integer.MAX_VALUE;
        }
        int totalRowHeight = 0;
        for (Object rowHeight : rowHeights) {
            if (!(rowHeight instanceof Integer height)) {
                return Integer.MAX_VALUE;
            }
            totalRowHeight += height;
        }
        // Same formula as ModListScreen.mouseScrolled: the rendered rows plus their 16px padding.
        int viewportHeight = readInt(fields.contentBottom, rebuilt, 0) - readInt(fields.contentTop, rebuilt, 0);
        return Math.max(0, totalRowHeight + 16 - viewportHeight);
    }

    private static ModListScreen activeConfigScreen() {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.gui == null) {
            return null;
        }
        return client.gui.screen() instanceof ModListScreen screen ? screen : null;
    }

    private static Access access() {
        Access current = access;
        if (current == null) {
            current = Access.resolve();
            access = current;
        }
        return current;
    }

    private static Object read(Field field, Object target) {
        if (field == null) {
            return UNAVAILABLE;
        }
        try {
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return UNAVAILABLE;
        }
    }

    private static int readInt(Field field, Object target, int fallback) {
        if (field == null) {
            return fallback;
        }
        try {
            return field.getInt(target);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return fallback;
        }
    }

    private static ConfigDefinition readDefinition(Field field, Object target) {
        return read(field, target) instanceof ConfigDefinition definition ? definition : null;
    }

    private static String readCategoryId(ConfigDefinition definition, int index) {
        if (definition == null) {
            return null;
        }
        List<ConfigCategory> categories = definition.categories();
        return index >= 0 && index < categories.size() ? categories.get(index).id() : null;
    }

    private static void writeInt(Field field, Object target, int value) {
        if (field == null) {
            return;
        }
        try {
            field.setInt(target, value);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            ChatglotFabric.LOGGER.warn("Chatglot could not restore the ModDeck config screen state.", failure);
        }
    }

    private static void invoke(Method method, Object target) {
        if (method == null) {
            return;
        }
        try {
            method.invoke(target);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            ChatglotFabric.LOGGER.warn("Chatglot could not update the rebuilt ModDeck config screen.", failure);
        }
    }

    private record Access(
        Field parent,
        Field selected,
        Field activeCategory,
        Field scrollOffset,
        Field firstVisibleCategory,
        Field renderedRowHeights,
        Field contentTop,
        Field contentBottom,
        Method rebuildWidgets,
        Method ensureActiveCategoryVisible
    ) {
        static Access resolve() {
            List<String> missing = new ArrayList<>();
            Access resolved = new Access(
                field(ModListScreen.class, "parent", missing),
                field(ModListScreen.class, "selected", missing),
                field(ModListScreen.class, "activeCategory", missing),
                field(ModListScreen.class, "scrollOffset", missing),
                field(ModListScreen.class, "firstVisibleCategory", missing),
                field(ModListScreen.class, "renderedRowHeights", missing),
                field(ModListScreen.class, "contentTop", missing),
                field(ModListScreen.class, "contentBottom", missing),
                method(Screen.class, "rebuildWidgets", missing),
                method(ModListScreen.class, "ensureActiveCategoryVisible", missing)
            );
            if (!missing.isEmpty()) {
                ChatglotFabric.LOGGER.warn(
                    "Chatglot could not read ModDeck's private config screen state ({}); a refresh keeps only "
                        + "the state it could read. Update this workaround when ModDeck changes its screen fields.",
                    missing);
            }
            return resolved;
        }
    }

    private static Field field(Class<?> owner, String name, List<String> missing) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException | RuntimeException failure) {
            missing.add(name);
            return null;
        }
    }

    private static Method method(Class<?> owner, String name, List<String> missing) {
        try {
            Method method = owner.getDeclaredMethod(name);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException | RuntimeException failure) {
            missing.add(name + "()");
            return null;
        }
    }
}
