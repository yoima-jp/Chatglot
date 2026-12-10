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
     * Rebuilds an open config screen in place after its definition was replaced.
     *
     * <p>Backed by {@code ModDeckApi.refreshConfigScreen} (ModDeck 0.2.0+), which keeps the same
     * screen instance with its parent, search query, category and scroll position. Callers must
     * be on the render thread: off that thread ModDeck only queues the work and reports
     * {@code true}, so the result would no longer say whether the screen was showing.</p>
     */
    @FunctionalInterface
    public interface Refresher {
        /** @return whether the active screen was showing {@code modId} and has been rebuilt */
        boolean refresh(String modId);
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

    /** See {@link Refresher#refresh}; {@code false} when no refresher is installed. */
    public static boolean refresh(String modId) {
        Refresher current = refresher;
        return current != null && current.refresh(modId);
    }
}
