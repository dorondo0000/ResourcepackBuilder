package kr.dorondo.resourcepackbuilder;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 서버 리소스팩 폴더를 GitHub 릴리즈에 올리고 플레이어에게 보낸다.
 * /build 올리기(비동기, 보스바로 진행도), /r [플레이어] 보내기, /dr 접속 때 자동으로 보내기 켜기·끄기.
 * 파일 이름에 내용 해시를 넣고 SHA-1 도 같이 보내서, 클라는 바뀌었을 때만 다시 받는다.
 */
public final class ResourcepackBuilder extends JavaPlugin implements Listener {
    private final Uploader uploader = new Uploader();
    private UUID packId;
    private String url, sha1;
    private volatile boolean busy;
    private volatile double progress;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        YamlConfiguration state = YamlConfiguration.loadConfiguration(stateFile());
        url = state.getString("url");
        sha1 = state.getString("sha1");
        packId = UUID.nameUUIDFromBytes(("ResourcepackBuilder:" + getConfig().getString("repository") + "/" + getConfig().getString("release"))
                .getBytes(StandardCharsets.UTF_8));
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (getConfig().getBoolean("send-on-join", true)) send(e.getPlayer());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "build" -> build(sender);
            case "r" -> {
                if (url == null) {
                    say(sender, ChatColor.RED + "올린 리소스팩이 없습니다. /build 를 먼저 하세요.");
                } else if (args.length > 0) {
                    Player p = Bukkit.getPlayerExact(args[0]);
                    if (p == null) {
                        say(sender, ChatColor.RED + "플레이어를 찾을 수 없습니다: " + args[0]);
                    } else {
                        send(p);
                        say(sender, ChatColor.GREEN + p.getName() + "에게 보냈습니다.");
                    }
                } else {
                    Bukkit.getOnlinePlayers().forEach(this::send);
                    say(sender, ChatColor.GREEN + "모두에게 보냈습니다.");
                }
            }
            case "dr" -> {
                boolean on = !getConfig().getBoolean("send-on-join", true);
                getConfig().set("send-on-join", on);
                saveConfig();
                say(sender, ChatColor.YELLOW + "접속할 때 자동으로 보내기: " + (on ? "켜짐" : "꺼짐"));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void send(Player p) {
        if (url != null) p.setResourcePack(packId, url, HexFormat.of().parseHex(sha1), (Component) null, false);
    }

    /** 묶고 올리기는 다른 스레드에서. 명령을 친 사람(콘솔이면 접속한 OP)에게 보스바로 진행도. */
    private void build(CommandSender sender) {
        if (busy) {
            say(sender, ChatColor.GRAY + "이미 올리는 중입니다.");
            return;
        }
        String repo = getConfig().getString("repository", ""), release = getConfig().getString("release", "");
        if (!repo.contains("/") || release.isBlank()) {
            say(sender, ChatColor.RED + "config.yml 의 repository(소유자/이름)와 release 를 정하세요.");
            return;
        }
        Path folder = Path.of(getConfig().getString("folder", "pack")).toAbsolutePath();
        String configToken = getConfig().getString("token", "");
        busy = true;
        progress = 0;
        BossBar bar = BossBar.bossBar(Component.text("진행도 0%"), 0f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
        List<Player> viewers = sender instanceof Player p ? List.of(p)
                : Bukkit.getOnlinePlayers().stream().filter(Player::isOp).map(x -> (Player) x).toList();
        viewers.forEach(v -> v.showBossBar(bar));
        int[] shown = {-1};
        BukkitTask task = Bukkit.getScheduler().runTaskTimer(this, () -> {
            int pct = (int) Math.round(progress * 100);
            if (pct == shown[0]) return;
            shown[0] = pct;
            bar.name(Component.text("진행도 " + pct + "%"));
            bar.progress((float) Math.max(0, Math.min(1, progress)));
        }, 0L, 2L);
        String previous = url == null ? null : sha1;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            String msg;
            try {
                Uploader.Result r = uploader.publish(repo, release, folder, token(configToken), previous, v -> progress = v);
                if (r == null) {
                    msg = ChatColor.GRAY + "바뀐 게 없어 올리지 않았습니다. (/r 로 보내기)";
                } else {
                    url = r.url();
                    sha1 = r.sha1();
                    YamlConfiguration state = new YamlConfiguration();
                    state.set("url", url);
                    state.set("sha1", sha1);
                    state.save(stateFile());
                    getLogger().info("올림: " + url);
                    msg = ChatColor.GREEN + String.format("올렸습니다 (%.1fMB). /r 로 보내기", r.size() / 1e6);
                }
            } catch (Exception e) {
                getLogger().warning("올리기 실패: " + e.getMessage());
                msg = ChatColor.RED + "올리기 실패: " + ChatColor.GRAY + e.getMessage();
            }
            String done = msg;
            Bukkit.getScheduler().runTask(this, () -> {
                busy = false;
                task.cancel();
                viewers.forEach(v -> v.hideBossBar(bar));
                say(sender, done);
            });
        });
    }

    /** config 의 token, 비어 있으면 GITHUB_TOKEN 환경 변수, 그것도 없으면 로그인된 GitHub CLI(gh auth token). */
    private static String token(String configToken) throws Exception {
        if (configToken != null && !configToken.isBlank()) return configToken.strip();
        String t = System.getenv("GITHUB_TOKEN");
        if (t != null && !t.isBlank()) return t.strip();
        try {
            Process p = new ProcessBuilder("gh", "auth", "token").redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0 && !out.isEmpty()) return out;
        } catch (IOException ignored) {
        }
        throw new IOException("GitHub 토큰이 없습니다. config.yml 의 token 에 넣거나 gh auth login 하세요.");
    }

    private File stateFile() { return new File(getDataFolder(), "state.yml"); }

    private static void say(CommandSender s, String msg) { s.sendMessage("[ResourcepackBuilder] " + msg); }
}
