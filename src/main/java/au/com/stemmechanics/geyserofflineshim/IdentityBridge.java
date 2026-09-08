package au.com.stemmechanics.geyserofflineshim;

import java.lang.reflect.*;
import java.util.Arrays;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import org.geysermc.geyser.api.network.AuthType;
import org.geysermc.geyser.api.network.RemoteServer;

/** All unsupported Geyser/MCProtocolLib access is isolated here. */
final class IdentityBridge {
    private final Method getAuth, setAuth, getClient, getUsername, getProfile, getToken;
    private final Method getProfileName, name, xuid, remoteServer;
    private final RecordComponent[] components;
    private final Constructor<?> authConstructor, protocolConstructor;
    private final Field protocolField, profileField;

    IdentityBridge(Class<?> session) throws ReflectiveOperationException {
        remoteServer = session.getMethod("remoteServer");
        getAuth = session.getMethod("getAuthData");
        Class<?> auth = getAuth.getReturnType();
        if (!auth.isRecord()) throw new IllegalStateException("AuthData is no longer a record");
        components = auth.getRecordComponents();
        name = auth.getMethod("name");
        xuid = auth.getMethod("xuid");
        authConstructor = auth.getDeclaredConstructor(Arrays.stream(components)
                .map(RecordComponent::getType).toArray(Class<?>[]::new));
        setAuth = session.getMethod("setAuthData", auth);
        getClient = session.getMethod("getClientData");
        getUsername = getClient.getReturnType().getMethod("getUsername");
        protocolField = findField(session, "protocol");
        if (!protocolField.trySetAccessible()) throw new IllegalStateException("Session protocol is not accessible");
        Class<?> protocol = protocolField.getType();
        getProfile = protocol.getMethod("getProfile");
        getProfileName = getProfile.getReturnType().getMethod("getName");
        getToken = protocol.getMethod("getAccessToken");
        protocolConstructor = protocol.getConstructor(String.class);
        profileField = findField(protocol, "profile");
        if (Modifier.isFinal(profileField.getModifiers()) || Modifier.isStatic(profileField.getModifiers())
                || profileField.getType() != getProfile.getReturnType() || !profileField.trySetAccessible()) {
            throw new IllegalStateException("Protocol profile is not safely writable");
        }
    }

    /** Runs immediately after Geyser adds the session to its pending set. */
    Mapping initialize(Object session) throws ReflectiveOperationException {
        if (((RemoteServer) remoteServer.invoke(session)).authType() != AuthType.OFFLINE) return null;
        Object auth = getAuth.invoke(session);
        if (auth == null || !blank((String) name.invoke(auth))) return null;
        String originalXuid = (String) xuid.invoke(auth);
        if (!blank(originalXuid) && !"0".equals(originalXuid)) return null;
        Object client = getClient.invoke(session);
        String local = client == null ? null : (String) getUsername.invoke(client);
        String restored = sanitize(local);
        // Negative decimal values are local-only identifiers, not real Xbox IDs.
        String localId = syntheticXuid(restored);
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            values[i] = switch (components[i].getName()) {
                case "name" -> restored;
                case "xuid" -> localId;
                default -> components[i].getAccessor().invoke(auth);
            };
        }
        setAuth.invoke(session, authConstructor.newInstance(values));
        return new Mapping(local, restored);
    }

    static String syntheticXuid(String javaName) {
        UUID id = UUID.nameUUIDFromBytes(("GeyserOfflineShim:" + javaName).getBytes(StandardCharsets.UTF_8));
        return Long.toString(id.getMostSignificantBits() | Long.MIN_VALUE);
    }

    /** Returns a mapping only when this session was changed. Caller must gate on OFFLINE auth. */
    Mapping restore(Object session) throws ReflectiveOperationException {
        Object auth = getAuth.invoke(session);
        if (auth == null) throw new IllegalStateException("Missing AuthData at login");
        String originalName = (String) name.invoke(auth);
        if (!blank(originalName)) return null;
        // An Xbox identity is never rewritten, even if its display name is malformed.
        String xboxId = (String) xuid.invoke(auth);
        if (!blank(xboxId) && !xboxId.equals("0")) return null;
        Object client = getClient.invoke(session);
        String local = client == null ? null : (String) getUsername.invoke(client);
        String restored = sanitize(local);
        Object protocol = protocolField.get(session);
        Object oldProfile = getProfile.invoke(protocol);
        String javaName = oldProfile == null ? null : (String) getProfileName.invoke(oldProfile);
        // authenticate() has already changed ASCII spaces in the original blank name into underscores.
        String expectedName = originalName == null ? "" : originalName.replace(' ', '_');
        if (!blank((String) getToken.invoke(protocol)) || oldProfile == null
                || !(blank(javaName) || expectedName.equals(javaName))) {
            throw new IllegalStateException("Java profile already authenticated or named; refusing to overwrite it");
        }
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            values[i] = components[i].getName().equals("name") ? restored : components[i].getAccessor().invoke(auth);
        }
        Object replacement = authConstructor.newInstance(values);
        // Use MCProtocolLib's own offline profile creation, retaining the existing protocol and codec.
        Object newProfile = getProfile.invoke(protocolConstructor.newInstance(restored));
        profileField.set(protocol, newProfile);
        try {
            setAuth.invoke(session, replacement);
        } catch (ReflectiveOperationException | RuntimeException e) {
            profileField.set(protocol, oldProfile);
            throw e;
        }
        return new Mapping(local, restored);
    }

    static String sanitize(String local) {
        if (blank(local)) throw new IllegalArgumentException("Bedrock local profile name is empty");
        StringBuilder result = new StringBuilder(16);
        local.strip().codePoints().limit(16).forEach(c -> result.append(
                c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_'
                        ? (char) c : '_'));
        return result.toString();
    }

    static boolean blank(String value) { return value == null || value.isBlank(); }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try { return current.getDeclaredField(name); } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    record Mapping(String localName, String javaName) { }
}
