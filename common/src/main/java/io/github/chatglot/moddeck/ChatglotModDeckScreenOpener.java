package io.github.chatglot.moddeck;

import net.minecraft.client.gui.screens.Screen;

/**
 * Indirection for opening and refreshing a ModDeck config screen.
 *
 * <p>ModDeck's {@code com.yoima.moddeck.api.ModDeckApi} lives in its client source
 * set, which is only visible to Chatglot's fabric module. The common module keeps the
 * screen-opening logic behind these interfaces; the fabric module supplies an
 * implementation via {@link #setOpener} and {@link #setRefresher} during client
 * initialization.</p>
 */
public final class ChatglotModDeckScreenOpener {
    private ChatglotModDeckScreenOpener() {
    }

    @FunctionalInterface
    public interface Opener {
        void open(String modId, Screen parent);
    }

    /**
     * Rebuilds the config screen that is already open instead of opening another one.
     *
     * <p>ModDeck 0.1.0 always builds a fresh screen with the first category selected, no scroll
     * offset and the caller-supplied parent, so the fabric module carries that state over itself.</p>
     */
    public interface Refresher {
        /**
         * Whether the active screen is a ModDeck config screen that {@link #refresh()} can rebuild.
         * Callers capture state that only applies to an open screen after this returns {@code true}.
         */
        boolean isConfigScreenOpen();

        /**
         * Rebuilds the open config screen in place, keeping the selected mod, the active category,
         * the scroll position and the original parent. Does nothing when the active screen is not a
         * ModDeck config screen.
         */
        void refresh();
    }

    private static volatile Opener opener;
    private static volatile Refresher refresher;

    /**
     * Installs the platform-specific screen opener. Called once by the fabric client
     * entry point. Replacing the opener after registration is allowed for tests but
     * should not happen during normal gameplay.
     */
    public static void setOpener(Opener opener) {
        ChatglotModDeckScreenOpener.opener = opener;
    }

    /**
     * Installs the platform-specific in-place screen refresher. Called once by the fabric client
     * entry point.
     */
    public static void setRefresher(Refresher refresher) {
        ChatglotModDeckScreenOpener.refresher = refresher;
    }

    public static void open(String modId, Screen parent) {
        Opener current = opener;
        if (current == null) {
            throw new IllegalStateException("No ChatglotModDeckScreenOpener installed; "
                + "ChatglotFabricClient must initialize the opener on the client side.");
        }
        current.open(modId, parent);
    }

    /** Whether a ModDeck config screen is open; {@code false} when no refresher is installed. */
    public static boolean isConfigScreenOpen() {
        Refresher current = refresher;
        return current != null && current.isConfigScreenOpen();
    }

    public static void refresh() {
        Refresher current = refresher;
        if (current == null) {
            throw new IllegalStateException("No ChatglotModDeckScreenOpener refresher installed; "
                + "ChatglotFabricClient must initialize the refresher on the client side.");
        }
        current.refresh();
    }
}
