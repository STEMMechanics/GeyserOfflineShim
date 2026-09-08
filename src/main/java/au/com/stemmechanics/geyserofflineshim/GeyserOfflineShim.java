package au.com.stemmechanics.geyserofflineshim;

import org.bukkit.plugin.java.JavaPlugin;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.event.EventRegistrar;
import org.geysermc.geyser.api.event.bedrock.SessionLoginEvent;
import org.geysermc.geyser.api.event.bedrock.SessionInitializeEvent;
import org.geysermc.geyser.api.network.AuthType;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

public final class GeyserOfflineShim extends JavaPlugin implements EventRegistrar {
    private GeyserApi geyser;
    private IdentityBridge bridge;
    private final AtomicBoolean reportedFailure = new AtomicBoolean();

    @Override
    public void onEnable() {
        geyser = GeyserApi.api();
        try {
            ClassLoader loader = getServer().getPluginManager().getPlugin("Geyser-Spigot").getClass().getClassLoader();
            bridge = new IdentityBridge(Class.forName("org.geysermc.geyser.session.GeyserSession", false, loader));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            getLogger().log(Level.SEVERE, "Incompatible Geyser internals. Blank unsigned offline logins will be blocked until the shim is updated or removed.", e);
        }
        geyser.eventBus().subscribe(this, SessionInitializeEvent.class, this::onInitialize);
        geyser.eventBus().subscribe(this, SessionLoginEvent.class, this::onLogin);
        getLogger().info("GeyserOfflineShim enabled; restores blank unsigned names on OFFLINE connections only.");
    }

    private void onInitialize(SessionInitializeEvent event) {
        if (bridge == null) return; // The login handler blocks eligible sessions if initialization failed.
        try {
            IdentityBridge.Mapping mapping = bridge.initialize(event.connection());
            if (mapping != null) {
                getLogger().info("Restored Bedrock local name \"" + logSafe(mapping.localName())
                        + "\" -> Java username \"" + mapping.javaName()
                        + "\" (assigned synthetic offline XUID)");
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // No partial mutation: initialize builds a complete replacement before calling setAuthData.
            // The existing login handler will retry or reject the unchanged blank identity.
            if (reportedFailure.compareAndSet(false, true)) {
                getLogger().log(Level.WARNING, "Early offline identity restoration failed; login validation will follow.", e);
            }
        }
    }

    private void onLogin(SessionLoginEvent event) {
        if (event.isCancelled() || event.remoteServer().authType() != AuthType.OFFLINE) return;
        if (!IdentityBridge.blank(event.connection().bedrockUsername())) return;
        String xuid = event.connection().xuid();
        if (!IdentityBridge.blank(xuid) && !xuid.equals("0")) return;
        if (bridge == null) {
            event.setCancelled(true, "GeyserOfflineShim is incompatible with this Geyser version. Contact the server administrator.");
            return;
        }
        try {
            IdentityBridge.Mapping mapping = bridge.restore(event.connection());
            if (mapping != null) {
                getLogger().info("Restored Bedrock local name \"" + logSafe(mapping.localName())
                        + "\" -> Java username \"" + mapping.javaName() + "\"");
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            event.setCancelled(true, "Could not restore your local name. Set a local profile name or contact the server administrator.");
            if (reportedFailure.compareAndSet(false, true)) {
                getLogger().log(Level.WARNING, "Blocked a login that could not be safely restored (further failures suppressed until restart).", e);
            }
        }
    }

    private static String logSafe(String value) {
        StringBuilder result = new StringBuilder();
        value.codePoints().limit(80).forEach(c -> {
            if (c < 32 || c > 126) result.append('?');
            else if (c == '"' || c == '\\') result.append('\\').append((char) c);
            else result.append((char) c);
        });
        return result.toString();
    }

    @Override
    public void onDisable() {
        if (geyser != null) geyser.eventBus().unregisterAll(this);
    }
}
