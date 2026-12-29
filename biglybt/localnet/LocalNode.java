import com.biglybt.core.config.COConfigurationManager;
import com.biglybt.core.dht.DHT;
import com.biglybt.core.dht.DHTLogger;
import com.biglybt.core.dht.transport.DHTTransportContact;
import com.biglybt.core.dht.transport.udp.DHTTransportUDP;
import com.biglybt.core.util.AENetworkClassifier;
import com.biglybt.net.udp.uc.PRUDPPacketHandlerFactory;
import com.biglybt.pif.PluginInterface;
import com.biglybt.pif.logging.LoggerChannel;
import com.biglybt.pifimpl.local.ddb.DDBaseImpl;
import com.biglybt.plugin.dht.*;
import com.biglybt.plugin.dht.impl.DHTPluginImpl;
import com.vuze.plugins.azmsgsync.MsgSyncPlugin;
import org.gudy.bouncycastle.jce.provider.BouncyCastleProvider;
import org.pbh.bigly.Bridge;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Security;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static com.biglybt.core.dht.transport.DHTTransportStats.STAT_RECEIVED;

/** One JVM, profile, DHT, azmsgsync instance and HTTP endpoint per test peer. */
public final class LocalNode {
    private static final String IP = "127.0.0.1";

    /** Headless plugin host. Only the desktop UI, log channels and lifecycle services are stubbed. */
    private static final class Host implements InvocationHandler {
        final Path profile;
        final Properties properties = new Properties();
        DDBaseImpl db;

        Host(Path profile) { this.profile = profile; }

        <T> T service(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this));
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getDistributedDatabase" -> db;
                case "getUserDir" -> profile.toString();
                case "getPluginProperties" -> properties;
                case "getPluginUserFile" -> profile.resolve((String) args[0]).toFile();
                case "getPluginIntParameter", "getPluginBooleanParameter" -> args[1];
                case "getLocalisedMessageText" -> args[0];
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> method.getDeclaringClass().getSimpleName();
                case "log" -> {
                    if (args != null) {
                        for (Object arg : args) if (arg instanceof Throwable t) t.printStackTrace();
                    }
                    yield null;
                }
                default -> {
                    Class<?> type = method.getReturnType();
                    if (type == void.class) yield null;
                    if (type == boolean.class) yield false;
                    if (type.isInterface()) yield service(type);
                    throw new UnsupportedOperationException(method.toString());
                }
            };
        }
    }

    /** Use the actual plugin implementation with a single AZ network and no external bootstrap. */
    private static final class LocalDht extends DHTPlugin {
        private final DHTPluginImpl node;

        LocalDht(Host host, int port) throws Exception {
            // Reserve the exact UDP listener before the DHT obtains it from BiglyBT's port registry.
            var ip = InetAddress.getByName(IP);
            var listener = PRUDPPacketHandlerFactory.getHandler(port, ip, null);
            if (!ip.equals(listener.getCurrentBindAddress())) {
                throw new IllegalStateException("UDP listener did not bind to loopback");
            }
            node = new DHTPluginImpl(this, host.service(PluginInterface.class), null, null,
                    DHTTransportUDP.PROTOCOL_VERSION_AZ_MAIN, DHT.NW_AZ_MAIN, false, IP, port,
                    null, null, false, host.service(LoggerChannel.class), host.service(DHTLogger.class)) {
                @Override protected DHTTransportContact importRootSeed() { return null; }
                @Override public void checkForReSeed(boolean force) {}
                @Override public void integrateDHT(boolean first, DHTTransportContact seed) {
                    // Wait for both sockets before importing the one allowed peer.
                }
            };
            if (node.getStatus() != STATUS_RUNNING) throw new IllegalStateException(node.getStatusText());
        }

        void connect(int otherPort) {
            if (node.importSeed(IP, otherPort) == null) throw new IllegalStateException("Peer import failed");
            node.getDHT().integrate(true);
            if (node.getDHT().getTransport().getStats().getPacketsReceived() == 0) {
                throw new IllegalStateException("No UDP response from the other node");
            }
        }

        void stop() {
            var stats = node.getDHT().getTransport().getStats();
            System.out.printf("UDP received=%d store=%d findValue=%d data=%d%n",
                stats.getPacketsReceived(), stats.getStores()[STAT_RECEIVED],
                stats.getFindValues()[STAT_RECEIVED], stats.getData()[STAT_RECEIVED]);
            node.getDHT().destroy();
        }

        @Override public boolean isEnabled() { return true; }
        @Override public boolean isInitialising() { return false; }
        @Override public boolean isSleeping() { return false; }
        @Override public DHT getDHT(int network) {
            return network == DHT.NW_AZ_MAIN ? node.getDHT() : null;
        }
        @Override public DHTPluginContact getLocalAddress() { return node.getLocalAddress(); }
        @Override public DHTPluginContact[] getLocalAddresses() {
            return new DHTPluginContact[]{getLocalAddress()};
        }
        @Override public DHTPluginContact importContact(Map<String, Object> map) {
            var contact = node.importContact(map);
            if (contact == null || !IP.equals(contact.getAddress().getHostString())) return null;
            return contact;
        }
        @Override public void registerHandler(byte[] key, DHTPluginTransferHandler handler, Map<String, Object> options) {
            node.registerHandler(key, handler, options);
        }
        @Override public void unregisterHandler(byte[] key, DHTPluginTransferHandler handler) {
            node.unregisterHandler(key, handler);
        }
        @Override public void put(byte[] key, String desc, byte[] value, byte flags, DHTPluginOperationListener events) {
            node.put(key, desc, value, flags, events);
        }
        @Override public void get(byte[] key, String desc, byte flags, int max, long ms,
                                   boolean exhaustive, boolean priority, DHTPluginOperationListener events) {
            node.get(key, desc, flags, max, ms, exhaustive, priority, events);
        }
        @Override public void remove(byte[] key, String desc, DHTPluginOperationListener events) {
            node.remove(key, desc, (short) 0, events);
        }
        @Override public List<DHTPluginValue> getValues(byte[] key) { return node.getValues(key); }
        @Override public DHTPluginKeyStats decodeStats(DHTPluginValue value) { return node.decodeStats(value); }
    }

    static Path createProfile(String directory) throws Exception {
        Path profile = Files.createDirectory(Path.of(directory).toAbsolutePath());
        System.setProperty("java.awt.headless", "true");
        System.setProperty("azureus.config.path", profile.toString());
        System.setProperty("azureus.install.path", profile.toString());
        System.setProperty("azureus.doc.path", profile.toString());
        System.setProperty("azureus.platform.manager.disable", "true");
        COConfigurationManager.initialise();
        COConfigurationManager.setParameter("Send Version Info", false);
        return profile;
    }

    public static void main(String[] args) throws Exception {
        Path profile = createProfile(args[0]);
        Security.addProvider(new BouncyCastleProvider());

        Host host = new Host(profile);
        LocalDht dht = new LocalDht(host, Integer.parseInt(args[1]));
        var sync = new MsgSyncPlugin();
        var input = new BufferedReader(new InputStreamReader(System.in));
        try {
            System.out.println("BOUND");
            if (!"connect".equals(input.readLine())) return;
            dht.connect(Integer.parseInt(args[2]));
            host.db = new DDBaseImpl(AENetworkClassifier.AT_PUBLIC, dht) {};
            sync.initialize(host.service(PluginInterface.class));
            int port = Integer.parseInt(System.getenv("BIGLYBT_PORT"));
            String token = System.getenv("BIGLYBT_TOKEN");
            try (var bridge = Bridge.loopback(port, token, host.db, sync)) {
                System.out.println("READY " + bridge.port());
                input.readLine(); // A closed pipe also stops the node.
            }
        } finally {
            sync.unload();
            dht.stop();
        }
    }
}
