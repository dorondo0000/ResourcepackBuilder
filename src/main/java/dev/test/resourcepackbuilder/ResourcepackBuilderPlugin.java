package dev.test.resourcepackbuilder;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HexFormat;
import java.util.logging.Level;

public final class ResourcepackBuilderPlugin extends JavaPlugin implements Listener {
    private MetadataStore metadata;
    private PackManager packManager;
    private DropboxUploader dropbox;
    private PackWebServer webServer;
    private volatile String detectedPublicBaseUrl = "";
    private volatile long publicAddressGeneration;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            Files.createDirectories(getDataFolder().toPath());
            metadata = new MetadataStore(new File(getDataFolder(), "packs.yml"));
            packManager = new PackManager(
                getDataFolder().toPath().resolve("resourcepacks"),
                getDataFolder().toPath().resolve("builds"),
                metadata
            );
            dropbox = new DropboxUploader(this);
            webServer = new PackWebServer(this);

            BuilderCommand handler = new BuilderCommand(this);
            PluginCommand command = getCommand("resourcepackbuilder");
            if (command == null) throw new IllegalStateException("plugin.yml command is missing");
            command.setExecutor(handler);
            command.setTabCompleter(handler);
            getServer().getPluginManager().registerEvents(this, this);
            webServer.start();
            refreshPublicAddress();
            getLogger().info("ResourcepackBuilder enabled. Use /rb help");
        } catch (Exception exception) {
            getLogger().log(Level.SEVERE, "ResourcepackBuilder failed to start", exception);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        publicAddressGeneration++;
        if (webServer != null) webServer.stop();
    }

    public void reloadPlugin() throws IOException {
        reloadConfig();
        if (webServer != null) webServer.stop();
        webServer = new PackWebServer(this);
        webServer.start();
        refreshPublicAddress();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        String pack = getConfig().getString("delivery.send-on-join-pack", "");
        if (pack == null || pack.isBlank()) return;
        String mode = getConfig().getString("delivery.default-mode", "dropbox");
        long delay = Math.max(0, getConfig().getLong("delivery.send-on-join-delay-ticks", 1));
        getServer().getScheduler().runTaskLater(this, () -> {
            if (event.getPlayer().isOnline()) sendPack(event.getPlayer(), pack, mode);
        }, delay);
    }

    public boolean sendPack(Player player, String name, String mode) {
        PackMetadata data = metadata.get(name);
        Path zip = packManager.build(name);
        if (data == null || data.sha1().isBlank() || !Files.isRegularFile(zip)) {
            player.sendMessage(prefix() + ChatColor.RED + "리소스팩이 아직 빌드되지 않았습니다: " + name);
            return false;
        }
        String url;
        if (mode.equalsIgnoreCase("dropbox")) {
            if (data.dropboxUrl().isBlank()) {
                player.sendMessage(prefix() + ChatColor.RED + "Dropbox 링크가 없습니다: " + name);
                return false;
            }
            // Minecraft's HttpURLConnection does not follow an HTTP -> HTTPS
            // redirect. Start on Dropbox HTTPS directly to keep downloads off
            // the Minecraft server's network connection.
            url = data.dropboxUrl();
        } else {
            url = publicUrl("packs", name);
        }
        try {
            byte[] hash = HexFormat.of().parseHex(data.sha1());
            String prompt = getConfig().getString("delivery.prompt", "서버 리소스팩을 적용해주세요.");
            boolean required = getConfig().getBoolean("delivery.required", true);
            player.setResourcePack(data.uuid(), url, hash, prompt, required);
            return true;
        } catch (RuntimeException exception) {
            getLogger().log(Level.WARNING, "Failed to send pack " + name + " to " + player.getName(), exception);
            return false;
        }
    }

    public String publicUrl(String route, String name) {
        String base = getConfig().getString("web-server.public-base-url", "");
        if (base == null || base.isBlank()) base = detectedPublicBaseUrl;
        if (base == null || base.isBlank()) {
            throw new IllegalStateException("공인 IP를 아직 자동 감지하지 못했습니다. 잠시 후 다시 시도하거나 public-base-url을 설정하세요.");
        }
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + "/" + route + "/" + name + ".zip";
    }

    private void refreshPublicAddress() {
        long generation = ++publicAddressGeneration;
        String configured = getConfig().getString("web-server.public-base-url", "");
        if (configured != null && !configured.isBlank()) {
            detectedPublicBaseUrl = configured.trim();
            return;
        }
        int port = getConfig().getInt("web-server.port", 8080);
        detectedPublicBaseUrl = "";
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            try {
                HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
                HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.ipify.org"))
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", "ResourcepackBuilder/1.0")
                    .GET()
                    .build();
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                String ip = response.body() == null ? "" : response.body().trim();
                if (response.statusCode() != 200 || !validIpv4(ip)) {
                    throw new IOException("invalid response (HTTP " + response.statusCode() + ")");
                }
                if (generation != publicAddressGeneration || !isEnabled()) return;
                detectedPublicBaseUrl = "http://" + ip + ":" + port;
                getLogger().info("Public resource-pack address detected automatically.");
            } catch (Exception exception) {
                getLogger().warning("Could not detect the public IP automatically. Set web-server.public-base-url in config.yml. Cause: " + exception.getMessage());
            }
        });
    }

    private static boolean validIpv4(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) return false;
            }
            int number;
            try { number = Integer.parseInt(part); }
            catch (NumberFormatException ignored) { return false; }
            if (number < 0 || number > 255) return false;
        }
        return true;
    }

    public void message(CommandSender sender, String message) {
        Runnable action = () -> sender.sendMessage(prefix() + message);
        if (getServer().isPrimaryThread()) action.run();
        else getServer().getScheduler().runTask(this, action);
    }

    public void failure(CommandSender sender, String action, Exception exception) {
        getLogger().log(Level.WARNING, action + " failed", exception);
        message(sender, ChatColor.RED + action + " 실패: " + exception.getMessage());
    }

    private String prefix() {
        return ChatColor.DARK_AQUA + "[RB] " + ChatColor.RESET;
    }

    public MetadataStore metadata() { return metadata; }
    public PackManager packManager() { return packManager; }
    public DropboxUploader dropbox() { return dropbox; }
}
