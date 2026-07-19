package dev.test.resourcepackbuilder;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DecimalFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class BuilderCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBCOMMANDS = List.of(
        "build", "buildall", "upload", "send", "link", "unlink", "list", "info", "reload", "help"
    );
    private final ResourcepackBuilderPlugin plugin;

    public BuilderCommand(ResourcepackBuilderPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("resourcepackbuilder.admin")) {
            plugin.message(sender, ChatColor.RED + "권한이 없습니다.");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            help(sender);
            return true;
        }
        try {
            return switch (args[0].toLowerCase(Locale.ROOT)) {
                case "build" -> build(sender, args);
                case "buildall" -> buildAll(sender);
                case "upload" -> upload(sender, args);
                case "send" -> send(sender, args);
                case "link" -> link(sender, args);
                case "unlink" -> unlink(sender, args);
                case "list" -> list(sender);
                case "info" -> info(sender, args);
                case "reload" -> reload(sender);
                default -> {
                    plugin.message(sender, ChatColor.RED + "알 수 없는 하위 명령어입니다. /rb help");
                    yield true;
                }
            };
        } catch (Exception exception) {
            plugin.message(sender, ChatColor.RED + exception.getMessage());
            return true;
        }
    }

    private boolean build(CommandSender sender, String[] args) throws IOException {
        if (args.length < 2) return usage(sender, "/rb build <pack>");
        String name = resolvePack(args[1]);
        if (name == null) return missing(sender, args[1]);
        plugin.message(sender, ChatColor.YELLOW + name + " 빌드를 시작합니다...");
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                PackManager.BuildResult result = plugin.packManager().buildPack(name);
                plugin.message(sender, ChatColor.GREEN + "빌드 완료: " + result.name() + ".zip (" + size(result.size()) + ")");
                if (plugin.getConfig().getBoolean("dropbox.enabled", false)
                    && plugin.getConfig().getBoolean("dropbox.upload-after-build", true)) {
                    uploadBuilt(sender, name, result.zip(), false);
                }
            } catch (Exception exception) {
                plugin.failure(sender, "빌드", exception);
            }
        });
        return true;
    }

    private boolean buildAll(CommandSender sender) throws IOException {
        List<String> packs = plugin.packManager().listPacks();
        if (packs.isEmpty()) {
            plugin.message(sender, ChatColor.RED + "resourcepacks 폴더에 팩이 없습니다.");
            return true;
        }
        plugin.message(sender, ChatColor.YELLOW.toString() + packs.size() + "개 팩을 순서대로 빌드합니다...");
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            int succeeded = 0;
            for (String name : packs) {
                try {
                    PackManager.BuildResult result = plugin.packManager().buildPack(name);
                    succeeded++;
                    plugin.message(sender, ChatColor.GREEN + "빌드 완료: " + name + " (" + size(result.size()) + ")");
                    if (plugin.getConfig().getBoolean("dropbox.enabled", false)
                        && plugin.getConfig().getBoolean("dropbox.upload-after-build", true)) {
                        uploadBuilt(sender, name, result.zip(), false);
                    }
                } catch (Exception exception) {
                    plugin.failure(sender, name + " 빌드", exception);
                }
            }
            plugin.message(sender, ChatColor.AQUA + "전체 빌드 종료: " + succeeded + "/" + packs.size() + " 성공");
        });
        return true;
    }

    private boolean upload(CommandSender sender, String[] args) throws IOException {
        if (args.length < 2) return usage(sender, "/rb upload <pack>");
        String name = resolvePack(args[1]);
        if (name == null) return missing(sender, args[1]);
        Path zip = plugin.packManager().build(name);
        if (!Files.isRegularFile(zip)) {
            plugin.message(sender, ChatColor.RED + "먼저 /rb build " + name + " 명령어로 빌드하세요.");
            return true;
        }
        plugin.packManager().lock(name);
        plugin.message(sender, ChatColor.YELLOW + name + " Dropbox 업로드를 시작합니다...");
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                uploadBuilt(sender, name, zip, true);
            } finally {
                plugin.packManager().unlock(name);
            }
        });
        return true;
    }

    private void uploadBuilt(CommandSender sender, String name, Path zip, boolean announceStart) {
        try {
            if (announceStart) plugin.message(sender, ChatColor.YELLOW + "Dropbox에 전송 중...");
            DropboxUploader.UploadResult result = plugin.dropbox().upload(name, zip);
            PackMetadata data = plugin.metadata().getOrCreate(name);
            data.dropboxPath(result.path());
            data.dropboxUrl(result.sharedUrl());
            plugin.metadata().save();
            plugin.message(sender, ChatColor.GREEN + "Dropbox 업로드 완료: " + result.path());
            plugin.message(sender, ChatColor.GRAY + "리다이렉트: " + plugin.publicUrl("redirect", name));
        } catch (Exception exception) {
            plugin.failure(sender, "Dropbox 업로드", exception);
        }
    }

    private boolean send(CommandSender sender, String[] args) throws IOException {
        if (args.length < 2) return usage(sender, "/rb send <pack> [player|all] [local|dropbox]");
        String name = resolvePack(args[1]);
        if (name == null) return missing(sender, args[1]);
        String target = args.length >= 3 ? args[2] : (sender instanceof Player player ? player.getName() : "all");
        String mode = args.length >= 4 ? args[3] : plugin.getConfig().getString("delivery.default-mode", "dropbox");
        if (!mode.equalsIgnoreCase("local") && !mode.equalsIgnoreCase("dropbox")) {
            return usage(sender, "/rb send <pack> [player|all] [local|dropbox]");
        }
        int sent = 0;
        if (target.equalsIgnoreCase("all")) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (plugin.sendPack(player, name, mode)) sent++;
            }
        } else {
            Player player = Bukkit.getPlayerExact(target);
            if (player == null) {
                plugin.message(sender, ChatColor.RED + "온라인 플레이어를 찾을 수 없습니다: " + target);
                return true;
            }
            if (plugin.sendPack(player, name, mode)) sent = 1;
        }
        plugin.message(sender, ChatColor.GREEN + name + " 팩을 " + sent + "명에게 전송했습니다. (" + mode + ")");
        return true;
    }

    private boolean link(CommandSender sender, String[] args) throws IOException {
        if (args.length < 3) return usage(sender, "/rb link <pack> <dropbox-direct-url>");
        String name = resolvePack(args[1]);
        if (name == null) return missing(sender, args[1]);
        String url = String.join(" ", Arrays.copyOfRange(args, 2, args.length)).trim();
        if (!url.startsWith("https://")) {
            plugin.message(sender, ChatColor.RED + "HTTPS Dropbox URL을 입력하세요.");
            return true;
        }
        PackMetadata data = plugin.metadata().getOrCreate(name);
        data.dropboxUrl(DropboxUploader.directDownloadUrl(url));
        plugin.metadata().save();
        plugin.message(sender, ChatColor.GREEN + name + " Dropbox 링크를 저장했습니다.");
        plugin.message(sender, ChatColor.GRAY + plugin.publicUrl("redirect", name));
        return true;
    }

    private boolean unlink(CommandSender sender, String[] args) throws IOException {
        if (args.length < 2) return usage(sender, "/rb unlink <pack>");
        String name = resolvePack(args[1]);
        if (name == null) return missing(sender, args[1]);
        PackMetadata data = plugin.metadata().getOrCreate(name);
        data.dropboxUrl("");
        data.dropboxPath("");
        plugin.metadata().save();
        plugin.message(sender, ChatColor.GREEN + name + " Dropbox 링크를 제거했습니다.");
        return true;
    }

    private boolean list(CommandSender sender) throws IOException {
        List<String> packs = plugin.packManager().listPacks();
        plugin.message(sender, ChatColor.AQUA + "리소스팩 (" + packs.size() + "): "
            + (packs.isEmpty() ? "없음" : String.join(", ", packs)));
        return true;
    }

    private boolean info(CommandSender sender, String[] args) throws IOException {
        if (args.length < 2) return usage(sender, "/rb info <pack>");
        String name = resolvePack(args[1]);
        if (name == null) return missing(sender, args[1]);
        PackMetadata data = plugin.metadata().getOrCreate(name);
        Path zip = plugin.packManager().build(name);
        plugin.message(sender, ChatColor.AQUA + "--- " + name + " ---");
        plugin.message(sender, ChatColor.GRAY + "UUID: " + data.uuid());
        plugin.message(sender, ChatColor.GRAY + "ZIP: " + (Files.exists(zip) ? size(Files.size(zip)) : "빌드 안 됨"));
        plugin.message(sender, ChatColor.GRAY + "SHA-1: " + (data.sha1().isBlank() ? "없음" : data.sha1()));
        if (data.builtAt() > 0) {
            String date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(data.builtAt()));
            plugin.message(sender, ChatColor.GRAY + "마지막 빌드: " + date);
        }
        plugin.message(sender, ChatColor.GRAY + "로컬: " + plugin.publicUrl("packs", name));
        plugin.message(sender, ChatColor.GRAY + "리다이렉트: " + plugin.publicUrl("redirect", name));
        plugin.message(sender, ChatColor.GRAY + "Dropbox: " + (data.dropboxUrl().isBlank() ? "미설정" : data.dropboxUrl()));
        return true;
    }

    private boolean reload(CommandSender sender) {
        try {
            plugin.reloadPlugin();
            plugin.message(sender, ChatColor.GREEN + "설정과 웹 서버를 다시 불러왔습니다.");
        } catch (Exception exception) {
            plugin.failure(sender, "리로드", exception);
        }
        return true;
    }

    private void help(CommandSender sender) {
        plugin.message(sender, ChatColor.AQUA + "--- ResourcepackBuilder ---");
        plugin.message(sender, "/rb build <pack> - ZIP 빌드 (설정 시 자동 업로드)");
        plugin.message(sender, "/rb buildall - 모든 팩 빌드");
        plugin.message(sender, "/rb upload <pack> - Dropbox 업로드");
        plugin.message(sender, "/rb send <pack> [player|all] [local|dropbox]");
        plugin.message(sender, "/rb link <pack> <url> - Dropbox 링크 수동 지정");
        plugin.message(sender, "/rb unlink <pack> - Dropbox 링크 제거");
        plugin.message(sender, "/rb list | info <pack> | reload");
    }

    private String resolvePack(String input) throws IOException {
        for (String pack : plugin.packManager().listPacks()) {
            if (pack.equalsIgnoreCase(input)) return pack;
        }
        return null;
    }

    private boolean missing(CommandSender sender, String name) {
        plugin.message(sender, ChatColor.RED + "팩 폴더를 찾을 수 없습니다: " + name);
        return true;
    }

    private boolean usage(CommandSender sender, String usage) {
        plugin.message(sender, ChatColor.YELLOW + "사용법: " + usage);
        return true;
    }

    private static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double value = bytes;
        String[] units = {"B", "KiB", "MiB", "GiB"};
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return new DecimalFormat("0.##").format(value) + " " + units[unit];
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        try {
            if (args.length == 1) return filter(SUBCOMMANDS, args[0]);
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (args.length == 2 && List.of("build", "upload", "send", "link", "unlink", "info").contains(sub)) {
                return filter(plugin.packManager().listPacks(), args[1]);
            }
            if (sub.equals("send") && args.length == 3) {
                List<String> targets = new ArrayList<>();
                targets.add("all");
                Bukkit.getOnlinePlayers().forEach(player -> targets.add(player.getName()));
                return filter(targets, args[2]);
            }
            if (sub.equals("send") && args.length == 4) return filter(List.of("local", "dropbox"), args[3]);
        } catch (IOException ignored) {
        }
        return Collections.emptyList();
    }

    private static List<String> filter(List<String> values, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }
}
