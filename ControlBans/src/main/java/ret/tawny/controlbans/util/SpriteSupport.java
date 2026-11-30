package ret.tawny.controlbans.util;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Renders 1.21.9+ inline textures ("item sprites") and player heads inside a
 * text component.
 *
 * <p><b>Everything here goes through reflection on purpose.</b> The object
 * component only exists in Adventure 4.25.0 and newer, which in turn only
 * ships with Minecraft 1.21.9 and newer. The plugin still has to run on
 * 1.21.6 - 1.21.8, where those classes are simply absent, so a direct call
 * would throw {@link NoSuchMethodError} at runtime. Reflecting keeps the
 * class loadable everywhere: on an old server the lookups fail and the
 * method returns {@code null}, which the caller turns into the normal
 * material icon.</p>
 *
 * <p>Malformed references are rejected before they reach the client — a
 * broken sprite or head can stop a dialog from opening entirely.</p>
 */
public final class SpriteSupport {

    private static final Logger LOGGER = Logger.getLogger("ControlBans-Sprite");

    private static final String OBJECT_CONTENTS = "net.kyori.adventure.text.object.ObjectContents";

    /** Player names that are safe to put into a player-head component. */
    private static final Pattern VALID_NAME = Pattern.compile("^[A-Za-z0-9_]{3,16}$");

    private SpriteSupport() {
    }

    /** Whether the server can render inline sprites at all (Minecraft 1.21.9+). */
    public static boolean isSupported() {
        return ServerVersion.get().supportsObjectComponent();
    }

    /**
     * Builds an inline sprite component.
     *
     * @param ref the parsed sprite reference
     * @return the component, or {@code null} when the server cannot render it
     */
    public static Component sprite(SpriteRef ref) {
        if (ref == null || !ref.isValid()) return null;
        if (!isSupported()) return null;
        try {
            Key atlas = Key.key(ref.atlas());
            Key sprite = Key.key(ref.sprite());
            Object contents = invokeSprite(atlas, sprite);
            if (contents == null) return null;
            return invokeObject(contents);
        } catch (Throwable t) {
            LOGGER.fine("[Sprite] Could not build the sprite " + ref.atlas() + ":" + ref.sprite() + " — " + t);
            return null;
        }
    }

    /**
     * Builds an inline player-head component.
     *
     * @param name the player name whose skin should be shown
     * @return the component, or {@code null} when the server cannot render it
     */
    public static Component playerHead(String name) {
        if (name == null) return null;
        String trimmed = name.trim();
        if (trimmed.isEmpty() || !VALID_NAME.matcher(trimmed).matches()) return null;
        if (!isSupported()) return null;
        try {
            Class<?> contentsClass = Class.forName(OBJECT_CONTENTS);
            Method factory = contentsClass.getMethod("playerHead", String.class);
            Object contents = factory.invoke(null, trimmed);
            if (contents == null) return null;
            return invokeObject(contents);
        } catch (Throwable t) {
            LOGGER.fine("[Sprite] Could not build the player head for '" + trimmed + "' — " + t);
            return null;
        }
    }

    /**
     * Builds an inline player-head component for a UUID.
     * The client resolves the skin itself, so this works for offline players.
     */
    public static Component playerHead(UUID uuid) {
        if (uuid == null || !isSupported()) return null;
        try {
            Class<?> contentsClass = Class.forName(OBJECT_CONTENTS);
            Method factory = contentsClass.getMethod("playerHead", UUID.class);
            Object contents = factory.invoke(null, uuid);
            if (contents == null) return null;
            return invokeObject(contents);
        } catch (Throwable t) {
            LOGGER.fine("[Sprite] Could not build the player head for " + uuid + " — " + t);
            return null;
        }
    }

    /** Calls {@code ObjectContents.sprite(atlas, sprite)}, falling back to the single-argument form. */
    private static Object invokeSprite(Key atlas, Key sprite) throws Exception {
        Class<?> contentsClass = Class.forName(OBJECT_CONTENTS);
        try {
            Method twoArg = contentsClass.getMethod("sprite", Key.class, Key.class);
            return twoArg.invoke(null, atlas, sprite);
        } catch (NoSuchMethodException ignored) {
            // Older builds only know the single-argument form, which uses the
            // default atlas — that is exactly the case the explicit atlas was
            // meant to avoid, so it is only used as a last resort.
            Method oneArg = contentsClass.getMethod("sprite", Key.class);
            return oneArg.invoke(null, sprite);
        }
    }

    /** Calls {@code Component.object(ObjectContents)}. */
    private static Component invokeObject(Object contents) throws Exception {
        Class<?> contentsClass = Class.forName(OBJECT_CONTENTS);
        Method object = Component.class.getMethod("object", contentsClass);
        return (Component) object.invoke(null, contents);
    }
}
