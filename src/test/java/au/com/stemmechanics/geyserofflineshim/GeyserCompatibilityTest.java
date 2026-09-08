package au.com.stemmechanics.geyserofflineshim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.net.URLClassLoader;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in check against an unmodified official Geyser-Spigot jar; no server is started. */
class GeyserCompatibilityTest {
    @Test
    @EnabledIfSystemProperty(named = "geyser.jar", matches = ".+")
    void currentBinaryHasRequiredInternalsAndCreatesOfflineProfile() throws Exception {
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{
                Path.of(System.getProperty("geyser.jar")).toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> session = Class.forName("org.geysermc.geyser.session.GeyserSession", false, loader);
            assertNotNull(new IdentityBridge(session));
            Class<?> protocol = session.getDeclaredField("protocol").getType();
            Object instance = protocol.getConstructor(String.class).newInstance("STEM01");
            Object profile = protocol.getMethod("getProfile").invoke(instance);
            assertEquals("STEM01", profile.getClass().getMethod("getName").invoke(profile));
            assertNull(protocol.getMethod("getAccessToken").invoke(instance));
        }
    }
}
