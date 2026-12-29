package org.pbh.bigly;

import com.biglybt.core.Core;
import com.biglybt.core.CoreFactory;
import com.biglybt.core.config.COConfigurationManager;
import com.biglybt.pif.PluginManager;
import com.biglybt.pif.PluginManagerDefaults;
import com.biglybt.pif.ddb.DistributedDatabase;
import com.biglybt.plugin.dht.DHTPlugin;
import com.vuze.plugins.azmsgsync.MsgSyncPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** One headless Core per JVM. Never point BiglyBT at a desktop profile. */
record Live(Core core, DHTPlugin dht, DistributedDatabase db, MsgSyncPlugin sync) implements AutoCloseable {
    static void isolate(Path parent) throws IOException {
        Path directory = parent.toAbsolutePath().normalize().resolve("sdk-node");
        Path marker = directory.resolve(".bigly-sdk");
        if (Files.notExists(directory)) {
            Files.createDirectories(directory);
            Files.createFile(marker);
        }
        if (!Files.isRegularFile(marker)) throw new IOException("Not an SDK profile: " + directory);
        System.setProperty("java.awt.headless", "true");
        System.setProperty("azureus.config.path", directory.toString());
        System.setProperty("azureus.install.path", directory.toString());
        System.setProperty("azureus.doc.path", directory.toString());
        System.setProperty("azureus.platform.manager.disable", "true");
        System.setProperty("azureus.skipSWTcheck", "1");
        System.setProperty("azureus.disabledownloads", "1");
        System.setProperty("azureus.rcm.publish.disable", "1");
        System.setProperty("azureus.loadplugins", "0");
    }

    static Live open(Path parent) throws IOException {
        isolate(parent);
        COConfigurationManager.initialise();
        COConfigurationManager.setParameter("Send Version Info", false);
        COConfigurationManager.setParameter("TCP.Listen.Port.Enable", false);
        COConfigurationManager.setParameter("Plugin.DHT.dht.torrent_xfer.enable", false);

        var defaults = PluginManager.getDefaults();
        for (var id : defaults.getDefaultPlugins()) {
            defaults.setDefaultPluginEnabled(id, PluginManagerDefaults.PID_DHT.equals(id));
        }
        defaults.setDefaultPluginEnabled(PluginManagerDefaults.PID_PLUGIN_UPDATE_CHECKER, false);
        var sync = new MsgSyncPlugin();
        PluginManager.registerPlugin(sync, "azmsgsync", "azmsgsync");
        var core = CoreFactory.create();
        core.start();
        var plugins = core.getPluginManager();
        var dht = plugins.getPluginInterfaceByClass(DHTPlugin.class);
        if (dht == null || plugins.getPluginInterfaceByID("azmsgsync", true) == null) {
            core.stop();
            throw new IOException("Missing DHT or azmsgsync plugin");
        }
        var db = plugins.getDefaultPluginInterface().getDistributedDatabase();
        return new Live(core, (DHTPlugin) dht.getPlugin(), db, sync);
    }

    @Override public void close() { core.stop(); }
}
