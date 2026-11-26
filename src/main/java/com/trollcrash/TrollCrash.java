package com.trollcrash;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TrollCrash extends JavaPlugin implements CommandExecutor, Listener {
    private static final String VERSION = "3.0.0";
    private static final String RELEASE_API = "https://api.github.com/repos/srkevinyt7-spec/TrollCrash/releases/latest";
    private static final String ASSET_NAME = "TrollCrash-3.0.jar";
    private static final Pattern TAG_PATTERN = Pattern.compile("\\\"tag_name\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"");
    private static final Pattern ASSET_PATTERN = Pattern.compile("\\\"browser_download_url\\\"\\s*:\\s*\\\"([^\\\"]+\\.jar)\\\"");
    private final ConcurrentHashMap<UUID, CrashSession> sessions = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Override
    public void onEnable() {
        if (getCommand("crash") != null) getCommand("crash").setExecutor(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TrollCrash " + VERSION + " enabled. Use /crash <player> [veces <n> tiempo <duracion>] or /crash update.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("update")) {
            if (!sender.hasPermission("trollcrash.update")) {
                sender.sendMessage("§cNo tienes permiso: trollcrash.update");
                return true;
            }
            checkForUpdate(sender);
            return true;
        }
        if (!sender.hasPermission("trollcrash.use")) {
            sender.sendMessage("§cNo tienes permiso para usar este comando.");
            return true;
        }
        if (args.length != 1 && args.length != 5) {
            sender.sendMessage("§eUso: /crash <jugador> [veces <1-100> tiempo <500ms|2s|1m>]");
            sender.sendMessage("§7Ejemplo: /crash Sr_KevinYT veces 5 tiempo 1s");
            return true;
        }

        int total = 1;
        long intervalTicks = 20L;
        if (args.length == 5) {
            if (!args[1].equalsIgnoreCase("veces") || !args[3].equalsIgnoreCase("tiempo")) {
                sender.sendMessage("§cFormato incorrecto. Usa: /crash <jugador> veces <n> tiempo <duracion>");
                return true;
            }
            try {
                total = Integer.parseInt(args[2]);
                if (total < 1 || total > 100) throw new NumberFormatException();
                intervalTicks = parseDurationTicks(args[4]);
            } catch (IllegalArgumentException ex) {
                sender.sendMessage("§cCantidad o tiempo inválido. Ejemplos de tiempo: 500ms, 2s, 1m.");
                return true;
            }
        }

        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null || !target.isOnline()) {
            sender.sendMessage("§cEse jugador no está conectado.");
            return true;
        }
        if (sessions.containsKey(target.getUniqueId())) {
            sender.sendMessage("§eEse jugador ya tiene una secuencia activa.");
            return true;
        }

        CrashSession session = new CrashSession(total - 1, intervalTicks, sender.getName());
        sessions.put(target.getUniqueId(), session);
        sender.sendMessage("§aSecuencia iniciada para §f" + target.getName() + "§a: " + total + " intento(s).");
        triggerCrash(target, session, 1, total);
        return true;
    }

    private long parseDurationTicks(String raw) {
        Matcher m = Pattern.compile("(?i)^(\\d+)(ms|s|m)$").matcher(raw);
        if (!m.matches()) throw new IllegalArgumentException();
        long amount = Long.parseLong(m.group(1));
        if (amount < 1) throw new IllegalArgumentException();
        long millis = switch (m.group(2).toLowerCase()) {
            case "ms" -> amount;
            case "s" -> Math.multiplyExact(amount, 1000L);
            case "m" -> Math.multiplyExact(amount, 60_000L);
            default -> throw new IllegalArgumentException();
        };
        return Math.max(1L, (millis + 49L) / 50L);
    }

    private void triggerCrash(Player player, CrashSession session, int attempt, int total) {
        player.sendTitle("§cFATAL ERROR", "§7Minecraft has stopped responding", 5, 50, 10);
        player.sendMessage("§c[System] §7A fatal client error has occurred...");
        player.sendMessage("§c[System] §7Saving crash report...");
        player.sendMessage("§7Simulación de error " + attempt + "/" + total + ". Desconectando...");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (player.isOnline()) player.kickPlayer("§cInternal Exception: java.lang.RuntimeException\n§7Connection closed.");
        }, 60L);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        CrashSession session = sessions.get(player.getUniqueId());
        if (session == null) return;
        if (session.remaining <= 0) {
            sessions.remove(player.getUniqueId());
            player.sendMessage("§aLa secuencia de TrollCrash terminó.");
            return;
        }
        int total = session.total;
        int attempt = total - session.remaining + 1;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline() || sessions.get(player.getUniqueId()) != session) return;
            session.remaining--;
            triggerCrash(player, session, attempt, total);
        }, session.intervalTicks);
    }

    private void checkForUpdate(CommandSender sender) {
        sender.sendMessage("§eBuscando actualizaciones de TrollCrash en GitHub...");
        HttpRequest request = HttpRequest.newBuilder(URI.create(RELEASE_API))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TrollCrash-Updater")
                .GET().build();
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> {
                    if (response.statusCode() != 200) throw new IllegalStateException("GitHub respondió HTTP " + response.statusCode());
                    return response.body();
                })
                .thenAccept(json -> {
                    Matcher tagMatcher = TAG_PATTERN.matcher(json);
                    Matcher assetMatcher = ASSET_PATTERN.matcher(json);
                    if (!tagMatcher.find() || !assetMatcher.find()) throw new IllegalStateException("No hay una Release publicada con un archivo .jar adjunto.");
                    String latest = tagMatcher.group(1).replaceFirst("^[vV]", "");
                    if (compareVersions(latest, VERSION) <= 0) {
                        send(sender, "§aYa tienes la última versión disponible (" + VERSION + ").");
                        return;
                    }
                    String downloadUrl = assetMatcher.group(1);
                    HttpRequest download = HttpRequest.newBuilder(URI.create(downloadUrl))
                            .timeout(Duration.ofSeconds(60)).header("User-Agent", "TrollCrash-Updater").GET().build();
                    try {
                        HttpResponse<byte[]> file = http.send(download, HttpResponse.BodyHandlers.ofByteArray());
                        if (file.statusCode() != 200 || file.body().length < 100 || file.body()[0] != 'P' || file.body()[1] != 'K')
                            throw new IOException("El archivo descargado no parece ser un JAR válido.");
                        Path updateDir = Path.of("plugins", "update");
                        Files.createDirectories(updateDir);
                        Path destination = updateDir.resolve("TrollCrash.jar");
                        Files.write(destination, file.body());
                        send(sender, "§aActualización " + latest + " descargada en plugins/update/TrollCrash.jar.");
                        send(sender, "§eReinicia el servidor para instalarla. Paper no permite reemplazar con seguridad el plugin mientras está ejecutándose.");
                    } catch (IOException | InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new java.util.concurrent.CompletionException(ex);
                    }
                })
                .exceptionally(error -> {
                    String message = error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
                    send(sender, "§cNo se pudo actualizar: " + message);
                    return null;
                });
    }

    private void send(CommandSender sender, String message) {
        Bukkit.getScheduler().runTask(this, () -> sender.sendMessage(message));
    }

    private int compareVersions(String a, String b) {
        String[] aa = a.split("\\."), bb = b.split("\\.");
        for (int i = 0; i < Math.max(aa.length, bb.length); i++) {
            int x = i < aa.length ? parsePart(aa[i]) : 0;
            int y = i < bb.length ? parsePart(bb[i]) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private int parsePart(String value) {
        Matcher m = Pattern.compile("^(\\d+)").matcher(value);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static final class CrashSession {
        private int remaining;
        private final int total;
        private final long intervalTicks;
        @SuppressWarnings("unused") private final String startedBy;
        private CrashSession(int remaining, long intervalTicks, String startedBy) {
            this.remaining = remaining;
            this.total = remaining + 1;
            this.intervalTicks = intervalTicks;
            this.startedBy = startedBy;
        }
    }
}
