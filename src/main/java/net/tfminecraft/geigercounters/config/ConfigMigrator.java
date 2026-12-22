package net.tfminecraft.geigercounters.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

// ====================================
// Keeps an existing config.yml in step with the one shipped in the jar.
//
// saveDefaultConfig() only writes the file when it is missing, so an install
// that upgrades never sees keys added by a new version. The plugin still runs
// (every getter passes a default), but the new settings are invisible - an
// admin cannot tune what is not in the file.
//
// So: every key present in the packaged config but missing from the live one
// is copied over, comments included, and the file is stamped with the config
// version it now matches. Values the admin already set are never touched, and
// keys the plugin no longer knows about are left alone rather than deleted.
// ====================================
public class ConfigMigrator {

    // Bump when config.yml gains keys that existing installs should receive
    // v2: sound + limits sections
    // v3: messages moved out to messages.yml
    // v4: messages.yml split into player/admin sections
    // v5: drops.tiers -> drops.lists.<name>.tiers, selected by drops.active-list
    // v6: a source per character - source distances, bar section, detection range capped
    // v7: buried caches - burial depths, pinpoint range, ring moved out, collection-distance gone
    // v8: source.mode (player or global), detection range back to 2500
    public static final int CURRENT_VERSION = 8;

    private static final String MESSAGES_FILE = "messages.yml";

    private static final String MESSAGES_SECTION = "messages";

    // Keys that sat at the root of messages.yml before the player/admin split
    private static final String[] LEGACY_ROOT_MESSAGES = {"found-source", "dead-geiger", "limit-reached"};

    public static final String VERSION_PATH = "config-version";

    private final JavaPlugin plugin;

    public ConfigMigrator(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    // ====================================
    // Add any missing keys to the live config, then stamp the version.
    // Safe to call on every startup - it does nothing when already current.
    // ====================================
    public void migrate() {
        migrateMessages();

        File configFile = new File(plugin.getDataFolder(), "config.yml");
        if (!configFile.exists()) {
            // Fresh install: saveDefaultConfig() already wrote the current file
            return;
        }

        YamlConfiguration packaged = loadPackagedYaml("config.yml");
        if (packaged == null) {
            return;
        }

        FileConfiguration live = plugin.getConfig();
        int liveVersion = live.getInt(VERSION_PATH, 1);

        if (liveVersion > CURRENT_VERSION) {
            plugin.getLogger().warning("config.yml reports version " + liveVersion + " but this build expects "
                + CURRENT_VERSION + ". Leaving it untouched - downgrading the plugin does not downgrade the config.");
            return;
        }

        boolean movedDropList = migrateDropLists(live);

        List<String> addedKeys = copyMissingKeys(packaged, live);
        if (liveVersion < 7) {
            moveRingOut(live);
        }
        if (liveVersion < 8) {
            raiseDefault(live, "detection.max-detection-distance", 1000.0, 2500.0);
        }
        boolean versionChanged = liveVersion != CURRENT_VERSION;

        if (addedKeys.isEmpty() && !versionChanged && !movedDropList) {
            return;
        }

        // Keep a copy of what the admin had before the file is rewritten
        backup(configFile, liveVersion);

        live.set(VERSION_PATH, CURRENT_VERSION);
        copyComments(packaged, live, VERSION_PATH);

        plugin.saveConfig();

        if (addedKeys.isEmpty()) {
            plugin.getLogger().info("config.yml stamped as version " + CURRENT_VERSION + " (no new keys).");
        } else {
            plugin.getLogger().info("config.yml updated to version " + CURRENT_VERSION + ", added "
                + addedKeys.size() + " new key(s): " + String.join(", ", addedKeys));
        }
    }

    // ====================================
    // Bring wording from two older layouts into messages.yml, under the keys
    // it has now: a messages section in config.yml (config v2) and keys at the
    // root of messages.yml (v3).
    //
    // messages.yml only holds the texts a server changed; the rest comes from
    // the jar. So nothing is ever added to it here, and a file without old
    // wording, or one that cannot be read, is not written at all.
    // ====================================
    private void migrateMessages() {
        File messagesFile = new File(plugin.getDataFolder(), MESSAGES_FILE);
        FileConfiguration live = plugin.getConfig();
        ConfigurationSection oldSection = live.getConfigurationSection(MESSAGES_SECTION);

        YamlConfiguration messages = new YamlConfiguration();
        List<String> moved = new ArrayList<>();
        try {
            if (messagesFile.exists()) {
                messages.load(messagesFile);
            }

            if (oldSection != null) {
                for (String key : oldSection.getKeys(true)) {
                    if (!oldSection.isConfigurationSection(key)) {
                        messages.set(key, oldSection.get(key));
                        moved.add(key);
                    }
                }
            }

            // These sat at the root in both layouts. A text already under
            // player. was written later, so it wins.
            for (String key : LEGACY_ROOT_MESSAGES) {
                if (!messages.contains(key)) {
                    continue;
                }
                if (!messages.contains("player." + key)) {
                    messages.set("player." + key, messages.get(key));
                }
                messages.set(key, null);
                moved.add(key);
            }

            if (moved.isEmpty()) {
                return;
            }
            // Written beside it first, so a full disk or a crash cannot cut the file short
            Path written = messagesFile.toPath().resolveSibling(MESSAGES_FILE + ".tmp");
            Files.writeString(written, messages.saveToString());
            Files.move(written, messagesFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().warning("Left " + MESSAGES_FILE + " as it is: " + e.getMessage());
            return;
        }

        if (oldSection != null) {
            live.set(MESSAGES_SECTION, null);
            plugin.saveConfig();
        }
        plugin.getLogger().info("Moved older texts within " + MESSAGES_FILE + " or out of config.yml: "
            + String.join(", ", new LinkedHashSet<>(moved)));
    }

    // ====================================
    // Move the single drops.tiers list into drops.lists.default.
    //
    // Runs before the default merge: lists count as leaves there, so once the
    // admin's tiers sit under default the packaged default list is skipped
    // and their items survive the upgrade.
    // ====================================
    private boolean migrateDropLists(FileConfiguration live) {
        ConfigurationSection oldTiers = live.getConfigurationSection("drops.tiers");
        if (oldTiers == null || live.isConfigurationSection("drops.lists")) {
            return false;
        }

        for (String tier : oldTiers.getKeys(false)) {
            live.set("drops.lists.default.tiers." + tier, oldTiers.get(tier));
        }
        live.set("drops.active-list", "default");
        live.set("drops.tiers", null);

        plugin.getLogger().info("Moved drops.tiers to drops.lists.default and set drops.active-list to 'default'.");
        return true;
    }

    // ====================================
    // v6 shipped a 150-500 block ring, which proved too close. Only values
    // still at those defaults move; a ring the admin chose is kept. Caches are
    // opened by hand now, so collection-distance no longer means anything.
    // ====================================
    private void moveRingOut(FileConfiguration live) {
        raiseDefault(live, "source.min-distance", 150.0, 300.0);
        raiseDefault(live, "source.max-distance", 500.0, 600.0);
        if (live.contains("detection.collection-distance", true)) {
            live.set("detection.collection-distance", null);
            plugin.getLogger().info("Removed detection.collection-distance - caches are dug up and opened now.");
        }
    }

    private void raiseDefault(FileConfiguration live, String path, double oldDefault, double newDefault) {
        if (live.getDouble(path) != oldDefault) {
            return;
        }
        live.set(path, newDefault);
        plugin.getLogger().info("Raised " + path + " from " + oldDefault + " to " + newDefault + ".");
    }

    // ====================================
    // Copy every leaf key the packaged config has and the live one lacks.
    //
    // Sections are skipped - setting a leaf creates its parents anyway, and
    // treating a section as a value would overwrite the admin's children.
    // Lists count as leaves: a list the admin edited already exists, so it is
    // never reached, and one they deleted outright is restored on purpose.
    // ====================================
    private List<String> copyMissingKeys(YamlConfiguration packaged, FileConfiguration live) {
        List<String> added = new ArrayList<>();

        for (String key : packaged.getKeys(true)) {
            if (packaged.isConfigurationSection(key) || live.contains(key, true)) {
                continue;
            }

            live.set(key, packaged.get(key));
            copyComments(packaged, live, key);
            added.add(key);
        }

        // Comments for a brand new section sit on the section itself, not on
        // its first child, so those need a second pass
        for (String key : packaged.getKeys(true)) {
            if (packaged.isConfigurationSection(key) && live.isConfigurationSection(key)) {
                copyComments(packaged, live, key);
            }
        }

        return added;
    }

    // Only fills in comments the live file does not already carry
    private void copyComments(FileConfiguration packaged, FileConfiguration live, String key) {
        List<String> comments = packaged.getComments(key);
        if (!comments.isEmpty() && live.getComments(key).isEmpty()) {
            live.setComments(key, comments);
        }

        List<String> inline = packaged.getInlineComments(key);
        if (!inline.isEmpty() && live.getInlineComments(key).isEmpty()) {
            live.setInlineComments(key, inline);
        }
    }

    private YamlConfiguration loadPackagedYaml(String resource) {
        InputStream stream = plugin.getResource(resource);
        if (stream == null) {
            plugin.getLogger().warning("No " + resource + " packaged in the jar - skipping its migration.");
            return null;
        }
        try (stream) {
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return YamlConfiguration.loadConfiguration(reader);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to read the packaged " + resource + ": " + e.getMessage());
            return null;
        }
    }

    // ====================================
    // Snapshot the file before rewriting it, so a bad merge is recoverable
    // ====================================
    private void backup(File configFile, int fromVersion) {
        File backup = new File(plugin.getDataFolder(), "config-v" + fromVersion + ".yml.bak");

        try {
            Files.copy(configFile.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
            plugin.getLogger().info("Backed up the previous config.yml to " + backup.getName());
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to back up config.yml before migrating: " + e.getMessage());
        }
    }
}
