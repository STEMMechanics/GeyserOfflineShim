package au.com.stemmechanics.geyserofflineshim;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import org.geysermc.geyser.api.network.AuthType;
import org.geysermc.geyser.api.network.RemoteServer;
import java.lang.reflect.Proxy;
import static org.junit.jupiter.api.Assertions.*;

class IdentityBridgeTest {
    public record Auth(String name, UUID uuid, String xuid, long issuedAt, String playFabId, int futureField) { }
    public record Client(String username) { public String getUsername() { return username; } }
    public record Profile(String name) { public String getName() { return name; } }
    public static class Protocol {
        private Profile profile;
        String token;
        public Protocol(String name) { profile = new Profile(name); }
        public Profile getProfile() { return profile; }
        public String getAccessToken() { return token; }
    }
    public static class Session {
        AuthType mode = AuthType.OFFLINE;
        public RemoteServer remoteServer() {
            return (RemoteServer) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{RemoteServer.class},
                    (proxy, method, args) -> method.getName().equals("authType") ? mode : null);
        }
        Auth auth = new Auth("", UUID.randomUUID(), "", 123L, "playfab", 42);
        Client client = new Client("STEM 01!");
        Protocol protocol = new Protocol("");
        public Auth getAuthData() { return auth; }
        public void setAuthData(Auth auth) { this.auth = auth; }
        public Client getClientData() { return client; }
        public Protocol getProtocol() { return protocol; }
    }
    @Test void earlyIdentityAllowsSecondUnsignedClientPastXuidCheck() throws Exception {
        IdentityBridge bridge = new IdentityBridge(Session.class);
        Session first = new Session(); first.client = new Client("Makena"); first.protocol = null;
        Auth before = first.auth;
        assertEquals("Makena", bridge.initialize(first).javaName());
        Session second = new Session(); second.client = new Client("STEM02"); second.protocol = null;
        // These are the comparisons made by Geyser's pending/active session lookup.
        assertNotEquals(first.auth.xuid(), second.auth.xuid());
        bridge.initialize(second);
        assertNotEquals(first.auth.xuid(), second.auth.xuid());
        assertEquals(before.uuid(), first.auth.uuid());
        assertEquals(before.issuedAt(), first.auth.issuedAt());
        assertEquals(before.playFabId(), first.auth.playFabId());
        assertEquals(before.futureField(), first.auth.futureField());
        assertTrue(Long.parseLong(first.auth.xuid()) < 0);
        assertEquals(first.auth.xuid(), IdentityBridge.syntheticXuid("Makena"));
        assertNull(bridge.initialize(first));
    }
    @Test void earlyIdentityLeavesSignedAndNonOfflineSessionsAlone() throws Exception {
        IdentityBridge bridge = new IdentityBridge(Session.class);
        for (AuthType mode : new AuthType[]{AuthType.ONLINE, AuthType.FLOODGATE}) {
            Session s = new Session(); s.mode = mode; Auth before = s.auth;
            assertNull(bridge.initialize(s)); assertSame(before, s.auth);
        }
        Session signed = new Session(); signed.auth = new Auth("", UUID.randomUUID(), "123", 1, "p", 2);
        Auth before = signed.auth;
        assertNull(bridge.initialize(signed)); assertSame(before, signed.auth);
    }
    @Test void restoresBothNamesAndPreservesOtherComponentsAndProtocol() throws Exception {
        Session s = new Session(); Auth before = s.auth; Protocol protocol = s.protocol;
        assertEquals("STEM_01_", new IdentityBridge(Session.class).restore(s).javaName());
        assertEquals(new Auth("STEM_01_", before.uuid(), before.xuid(), before.issuedAt(), before.playFabId(), 42), s.auth);
        assertSame(protocol, s.protocol);
        assertEquals("STEM_01_", s.protocol.getProfile().getName());
        assertNull(new IdentityBridge(Session.class).restore(s));
    }
    @Test void leavesNamedAndXboxUsersUntouched() throws Exception {
        for (Auth auth : new Auth[]{new Auth("Signed In", UUID.randomUUID(), "123", 1, "p", 2),
                new Auth("", UUID.randomUUID(), "123", 1, "p", 2),
                new Auth("Local", UUID.randomUUID(), "", 1, "p", 2)}) {
            Session s = new Session(); s.auth = auth; Profile profile = s.protocol.profile;
            assertNull(new IdentityBridge(Session.class).restore(s));
            assertSame(auth, s.auth); assertSame(profile, s.protocol.profile);
        }
    }
    @Test void acceptsNullAndZeroUnsignedIdentity() throws Exception {
        for (String xuid : new String[]{null, "0"}) {
            Session s = new Session(); s.auth = new Auth(null, UUID.randomUUID(), xuid, 1, "p", 2);
            assertNotNull(new IdentityBridge(Session.class).restore(s));
        }
    }
    @Test void restoresWhitespaceNameAlreadyConvertedToUnderscores() throws Exception {
        Session s = new Session();
        s.auth = new Auth("   ", UUID.randomUUID(), "", 1, "p", 2);
        s.protocol = new Protocol("___");
        assertEquals("STEM_01_", new IdentityBridge(Session.class).restore(s).javaName());
        assertEquals("STEM_01_", s.protocol.getProfile().getName());
    }
    @Test void rejectsMissingNameWithoutMutation() throws Exception {
        Session s = new Session(); s.client = new Client(" \n"); Auth auth = s.auth; Profile profile = s.protocol.profile;
        assertThrows(IllegalArgumentException.class, () -> new IdentityBridge(Session.class).restore(s));
        assertSame(auth, s.auth); assertSame(profile, s.protocol.profile);
    }
    @Test void rejectsAlreadyNamedOrAuthenticatedJavaProfile() {
        for (boolean named : new boolean[]{true, false}) {
            Session s = new Session(); Auth auth = s.auth;
            if (named) s.protocol = new Protocol("Existing"); else s.protocol.token = "token";
            assertThrows(IllegalStateException.class, () -> new IdentityBridge(Session.class).restore(s));
            assertSame(auth, s.auth);
        }
    }
    @Test void sanitizesDeterministicallyByCodePoint() {
        assertEquals("STEM01", IdentityBridge.sanitize(" STEM01 "));
        assertEquals("abcdefghijklmnop", IdentityBridge.sanitize("abcdefghijklmnopXYZ"));
        assertEquals("A_B___", IdentityBridge.sanitize("A B!😀é"));
        assertEquals("a_Z09", IdentityBridge.sanitize("a_Z09"));
        assertThrows(IllegalArgumentException.class, () -> IdentityBridge.sanitize(null));
    }
    @Test void rollsBackProfileWhenAuthSetterFails() throws Exception {
        FailingSession s = new FailingSession(); Profile profile = s.protocol.profile;
        assertThrows(ReflectiveOperationException.class, () -> new IdentityBridge(FailingSession.class).restore(s));
        assertSame(profile, s.protocol.profile);
    }
    public static class FailingSession extends Session {
        @Override public void setAuthData(Auth auth) { throw new IllegalStateException("test failure"); }
    }
}
