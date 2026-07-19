package dev.test.resourcepackbuilder;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class MetadataStore {
    private final File file;
    private final Map<String, PackMetadata> entries = new HashMap<>();

    public MetadataStore(File file) {
        this.file = file;
        load();
    }

    private synchronized void load() {
        entries.clear();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection packs = yaml.getConfigurationSection("packs");
        if (packs == null) return;
        for (String name : packs.getKeys(false)) {
            ConfigurationSection section = packs.getConfigurationSection(name);
            if (section == null) continue;
            PackMetadata data = new PackMetadata(name);
            try {
                data.uuid(UUID.fromString(section.getString("uuid", data.uuid().toString())));
            } catch (IllegalArgumentException ignored) {
                // Keep a newly generated UUID if the stored value is invalid.
            }
            data.sha1(section.getString("sha1", ""));
            data.size(section.getLong("size", 0));
            data.builtAt(section.getLong("built-at", 0));
            data.dropboxPath(section.getString("dropbox.path", ""));
            data.dropboxUrl(section.getString("dropbox.url", ""));
            entries.put(name.toLowerCase(), data);
        }
    }

    public synchronized PackMetadata getOrCreate(String name) {
        return entries.computeIfAbsent(name.toLowerCase(), ignored -> new PackMetadata(name));
    }

    public synchronized PackMetadata get(String name) {
        return entries.get(name.toLowerCase());
    }

    public synchronized void save() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        for (PackMetadata data : entries.values()) {
            String base = "packs." + data.name() + ".";
            yaml.set(base + "uuid", data.uuid().toString());
            yaml.set(base + "sha1", data.sha1());
            yaml.set(base + "size", data.size());
            yaml.set(base + "built-at", data.builtAt());
            yaml.set(base + "dropbox.path", data.dropboxPath());
            yaml.set(base + "dropbox.url", data.dropboxUrl());
        }
        yaml.save(file);
    }
}
