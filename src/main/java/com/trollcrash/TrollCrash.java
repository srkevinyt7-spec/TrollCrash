package com.trollcrash;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TrollCrash - simula errores de cliente y desconecta, con secuencias de reconexión.
 * Incluye auto-actualización desde GitHub (descarga el jar nueva versión y, si se
 * configura, reinicia el servidor solo para aplicarla).
 */
public final class TrollCrash extends JavaPlugin implements CommandExecutor, TabCompleter, Listener {

    private static final String VERSION = "3.0.3";
    private static final String RELEASE_API = "https://api.github.com/repos/srkevinyt7-spec/TrollCrash/releases/latest";
    private static final Pattern TAG_PATTERN = Pattern.compile("\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ASSET_PATTERN = Pattern.compile("\"browser_download_url\"\\s*:\\s*\"([^\"]+\\.jar)\"");
    private static final Pattern DURACION_PATTERN = Pattern.compile("(?i)^(\\d+)(ms|s|m)$");

    private final ConcurrentHashMap<UUID, CrashSession> sessions = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private volatile boolean actualizando = false;

    // ───────────────────────────── ciclo de vida ─────────────────────────────

    @Override
    public void onEnable() {
        if (getCommand("crash") != null) {
            getCommand("crash").setExecutor(this);
            getCommand("crash").setTabCompleter(this);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        configurarDefaults();
        getLogger().info("TrollCrash " + VERSION + " activado. /crash <jugador> [veces <n> tiempo <duración>] | /crash update");
        if (getConfig().getBoolean("update.auto-check", true)) {
            long retraso = getConfig().getLong("update.retraso-inicial-segundos", 5L) * 20L;
            long periodo = Math.max(1L, getConfig().getLong("update.intervalo-horas", 6L)) * 60L * 60L * 20L;
            Bukkit.getScheduler().runTaskLaterAsynchronously(this, () -> chequearYDescargar(null), Math.max(1L, retraso));
            Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> chequearYDescargar(null), periodo, periodo);
        }
    }

    @Override
    public void onDisable() {
        sessions.clear();
    }

    private void configurarDefaults() {
        var cfg = getConfig();
        cfg.options().copyDefaults(true);
        cfg.addDefault("update.auto-check", true);
        cfg.addDefault("update.intervalo-horas", 6);
        cfg.addDefault("update.retraso-inicial-segundos", 5);
        // notify = solo avisa | restart = reinicia el servidor solo para aplicar
        cfg.addDefault("update.auto-aplicar", "notify");
        cfg.addDefault("update.reinicio-cuenta-atras-segundos", 120);
        cfg.addDefault("sesion-expira-minutos", 15);
        saveConfig();
    }

    // ───────────────────────────── /crash ─────────────────────────────

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("update")) {
            if (!sender.hasPermission("trollcrash.update")) {
                sender.sendMessage("§cNo tienes permiso: trollcrash.update");
                return true;
            }
            sender.sendMessage("§eBuscando actualizaciones de TrollCrash en GitHub...");
            chequearYDescargar(sender);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("update") && args[1].equalsIgnoreCase("restart")) {
            if (!sender.hasPermission("trollcrash.update")) {
                sender.sendMessage("§cNo tienes permiso: trollcrash.update");
                return true;
            }
            sender.sendMessage("§eBuscando actualización y reiniciando si hay una nueva...");
            chequearYDescargar(sender, true);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("stop")) {
            if (!sender.hasPermission("trollcrash.use")) {
                sender.sendMessage("§cNo tienes permiso para usar este comando.");
                return true;
            }
            Player objetivo = Bukkit.getPlayerExact(args[1]);
            CrashSession ses = objetivo != null ? sessions.remove(objetivo.getUniqueId()) : null;
            sender.sendMessage(ses != null
                    ? "§aSecuencia de §f" + objetivo.getName() + " §acancelada."
                    : "§eEse jugador no tiene una secuencia activa.");
            return true;
        }
        if (!sender.hasPermission("trollcrash.use")) {
            sender.sendMessage("§cNo tienes permiso para usar este comando.");
            return true;
        }

        // Formatos aceptados: <jugador> | <jugador> <veces> <tiempo> | <jugador> veces <n> tiempo <tiempo>
        String objetivo;
        int veces = 1;
        long intervalo = 20L;
        if (args.length == 1) {
            objetivo = args[0];
        } else if (args.length == 3) {
            objetivo = args[0];
            try {
                veces = Integer.parseInt(args[1]);
                intervalo = parseDurationTicks(args[2]);
                validarRango(veces);
            } catch (IllegalArgumentException e) {
                sender.sendMessage("§cCantidad o tiempo inválido. Ejemplos de tiempo: 500ms, 2s, 1m. Cantidad: 1-100.");
                return true;
            }
        } else if (args.length == 5) {
            objetivo = args[0];
            if (!args[1].equalsIgnoreCase("veces") || !args[3].equalsIgnoreCase("tiempo")) {
                sender.sendMessage("§cFormato incorrecto. Usa: /crash <jugador> veces <n> tiempo <duración>");
                return true;
            }
            try {
                veces = Integer.parseInt(args[2]);
                intervalo = parseDurationTicks(args[4]);
                validarRango(veces);
            } catch (IllegalArgumentException e) {
                sender.sendMessage("§cCantidad o tiempo inválido. Ejemplos de tiempo: 500ms, 2s, 1m. Cantidad: 1-100.");
                return true;
            }
        } else {
            sender.sendMessage("§eUso: /crash <jugador> [veces <1-100> tiempo <500ms|2s|1m>]");
            sender.sendMessage("§7También: /crash <jugador> <veces> <tiempo>   |   /crash stop <jugador>   |   /crash update");
            sender.sendMessage("§7Ejemplo: /crash Sr_KevinYT veces 5 tiempo 1s");
            return true;
        }

        Player player = Bukkit.getPlayerExact(objetivo);
        if (player == null || !player.isOnline()) {
            sender.sendMessage("§cEse jugador no está conectado.");
            return true;
        }
        if (sessions.containsKey(player.getUniqueId())) {
            sender.sendMessage("§eEse jugador ya tiene una secuencia activa. Usa §f/crash stop " + player.getName() + "§e para cancelarla.");
            return true;
        }
        CrashSession sesion = new CrashSession(player.getUniqueId(), sender.getName(), veces, intervalo);
        sessions.put(player.getUniqueId(), sesion);
        sender.sendMessage("§aSecuencia iniciada para §f" + player.getName() + "§a: " + veces + " intento(s).");
        disparar(player, sesion);
        return true;
    }

    private void validarRango(int veces) {
        if (veces < 1 || veces > 100) {
            throw new IllegalArgumentException();
        }
    }

    private long parseDurationTicks(String texto) {
        Matcher m = DURACION_PATTERN.matcher(texto);
        if (!m.matches()) throw new IllegalArgumentException();
        long valor = Long.parseLong(m.group(1));
        if (valor < 1L) throw new IllegalArgumentException();
        long ms = switch (m.group(2).toLowerCase()) {
            case "ms" -> valor;
            case "s" -> Math.multiplyExact(valor, 1000L);
            case "m" -> Math.multiplyExact(valor, 60000L);
            default -> throw new IllegalArgumentException();
        };
        return Math.max(1L, (ms + 49L) / 50L);
    }

    /** Entrega un intento de la secuencia y actualiza su estado. */
    private void disparar(Player player, CrashSession sesion) {
        if (sesion.hechos >= sesion.total) {
            sessions.remove(player.getUniqueId());
            player.sendMessage("§aLa secuencia de TrollCrash terminó.");
            return;
        }
        sesion.hechos++;
        int actual = sesion.hechos;
        int total = sesion.total;

        player.sendTitle("§cFATAL ERROR", "§7Minecraft has stopped responding", 5, 50, 10);
        player.sendMessage("§c[System] §7A fatal client error has occurred...");
        player.sendMessage("§c[System] §7Saving crash report...");
        player.sendMessage("§7Simulación de error " + actual + "/" + total + ". Desconectando...");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (player.isOnline()) {
                player.kickPlayer("§cInternal Exception: java.lang.RuntimeException\n§7Connection closed.");
            }
        }, 60L);

        // Si no vuelve a entrar en X minutos, la secuencia caduca sola.
        long expiraMin = Math.max(1L, getConfig().getLong("sesion-expira-minutos", 15L));
        BukkitTask limpieza = Bukkit.getScheduler().runTaskLater(this, () -> {
            if (sessions.get(player.getUniqueId()) == sesion && sesion.hechos < sesion.total) {
                sessions.remove(player.getUniqueId());
                getLogger().info("Secuencia de TrollCrash para " + player.getName() + " caducada (no volvió a entrar).");
            }
        }, expiraMin * 60L * 20L);
        sesion.limpiar = limpieza;
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        CrashSession sesion = sessions.get(player.getUniqueId());
        if (sesion == null) return;
        if (sesion.hechos >= sesion.total) {
            sessions.remove(player.getUniqueId());
            player.sendMessage("§aLa secuencia de TrollCrash terminó.");
            return;
        }
        if (sesion.limpiar != null) sesion.limpiar.cancel();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline() || sessions.get(player.getUniqueId()) != sesion) return;
            disparar(player, sesion);
        }, sesion.intervaloTicks);
    }

    // ───────────────────────────── actualizador ─────────────────────────────

    private void chequearYDescargar(CommandSender avisar) {
        chequearYDescargar(avisar, false);
    }

    private void chequearYDescargar(CommandSender avisar, boolean reiniciarSiActualiza) {
        if (actualizando) {
            if (avisar != null) avisar.sendMessage("§eYa hay una comprobación de actualización en curso.");
            return;
        }
        actualizando = true;
        HttpRequest request = HttpRequest.newBuilder(URI.create(RELEASE_API))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TrollCrash-Updater")
                .GET().build();
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(resp -> {
                    if (resp.statusCode() != 200) throw new IllegalStateException("GitHub respondió HTTP " + resp.statusCode());
                    return resp.body();
                })
                .thenAccept(cuerpo -> {
                    Matcher tag = TAG_PATTERN.matcher(cuerpo);
                    Matcher asset = ASSET_PATTERN.matcher(cuerpo);
                    String mejorAsset = null;
                    while (asset.find()) {
                        String url = asset.group(1);
                        if (mejorAsset == null || url.toLowerCase().contains("trollcrash")) mejorAsset = url;
                    }
                    if (!tag.find() || mejorAsset == null) {
                        throw new IllegalStateException("No hay una Release publicada con un archivo .jar adjunto.");
                    }
                    String nuevaVersion = tag.group(1).replaceFirst("^[vV]", "");
                    if (compararVersiones(nuevaVersion, VERSION) <= 0) {
                        aviso(avisar, "§aYa tienes la última versión disponible (" + VERSION + ").");
                        return;
                    }
                    descargarJar(mejorAsset, nuevaVersion, avisar, reiniciarSiActualiza);
                })
                .exceptionally(t -> {
                    Throwable causa = t.getCause() != null ? t.getCause() : t;
                    aviso(avisar, "§cNo se pudo actualizar: " + causa.getMessage());
                    return null;
                })
                .whenComplete((r, t) -> actualizando = false);
    }

    private void descargarJar(String url, String nuevaVersion, CommandSender avisar, boolean reiniciarSiActualiza) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(120))
                .header("User-Agent", "TrollCrash-Updater")
                .GET().build();
        byte[] bytes;
        try {
            HttpResponse<byte[]> resp = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() != 200 || resp.body().length < 100 || resp.body()[0] != 80 || resp.body()[1] != 75) {
                throw new IOException("El archivo descargado no parece ser un JAR válido.");
            }
            bytes = resp.body();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            aviso(avisar, "§cNo se pudo descargar la actualización: " + e.getMessage());
            return;
        }

        Path destino;
        try {
            Path propio = Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isDirectory(propio) || propio.getFileName() == null) {
                throw new IOException("Ruta del plugin no válida");
            }
            Path temp = propio.resolveSibling("TrollCrash.jar.tmp");
            Files.write(temp, bytes);
            try {
                Files.move(temp, propio, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, propio, StandardCopyOption.REPLACE_EXISTING);
            }
            destino = propio;
        } catch (Exception e) {
            // Windows bloquea el jar en uso: guardamos en plugins/update/
            try {
                Path updateDir = Path.of("plugins", "update");
                Files.createDirectories(updateDir);
                destino = updateDir.resolve("TrollCrash.jar");
                Files.write(destino, bytes);
            } catch (IOException io) {
                aviso(avisar, "§cNo se pudo guardar la actualización: " + io.getMessage());
                return;
            }
        }
        aviso(avisar, "§aActualización " + nuevaVersion + " descargada: §f" + destino);
        aviso(avisar, "§eSe aplicará al reiniciar el servidor.");
        if (reiniciarSiActualiza || "restart".equalsIgnoreCase(getConfig().getString("update.auto-aplicar", "notify"))) {
            programarReinicio(nuevaVersion);
        }
    }

    private void programarReinicio(String version) {
        long segundos = Math.max(30L, getConfig().getLong("update.reinicio-cuenta-atras-segundos", 120L));
        Bukkit.getScheduler().runTask(this, () -> {
            Bukkit.broadcastMessage("§c[LegadoMC] §eEl servidor se reiniciará en §f" + segundos + "s §epara aplicar una actualización. Guardando datos...");
            Bukkit.getScheduler().runTaskLater(this, () -> {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    p.kickPlayer("§eServidor reiniciando para aplicar una actualización. Vuelve en unos segundos.");
                }
                Bukkit.shutdown();
            }, segundos * 20L);
        });
    }

    private void aviso(CommandSender sender, String mensaje) {
        if (sender == null) {
            getLogger().info(mensaje.replaceAll("§.", ""));
        } else {
            Bukkit.getScheduler().runTask(this, () -> sender.sendMessage(mensaje));
        }
    }

    private int compararVersiones(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int na = i < pa.length ? parsePart(pa[i]) : 0;
            int nb = i < pb.length ? parsePart(pb[i]) : 0;
            if (na != nb) return Integer.compare(na, nb);
        }
        return 0;
    }

    private int parsePart(String parte) {
        Matcher m = Pattern.compile("^(\\d+)").matcher(parte);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> opciones = new ArrayList<>();
        if (args.length == 1) {
            opciones.add("update");
            for (Player p : Bukkit.getOnlinePlayers()) opciones.add(p.getName());
        } else if (args.length == 2) {
            opciones.add("veces");
            opciones.add("stop");
            opciones.add("restart");
        } else if (args.length == 3 && args[1].equalsIgnoreCase("veces")) {
            opciones.add("1");
            opciones.add("5");
            opciones.add("10");
        } else if (args.length == 4) {
            opciones.add("tiempo");
        } else if (args.length == 5) {
            opciones.add("500ms");
            opciones.add("1s");
            opciones.add("1m");
        }
        String actual = args.length > 0 ? args[args.length - 1].toLowerCase() : "";
        opciones.removeIf(o -> !o.toLowerCase().startsWith(actual));
        return opciones;
    }

    private static final class CrashSession {
        private final UUID objetivo;
        private final String iniciadoPor;
        private final int total;
        private final long intervaloTicks;
        private int hechos;
        private BukkitTask limpiar;

        private CrashSession(UUID objetivo, String iniciadoPor, int total, long intervaloTicks) {
            this.objetivo = objetivo;
            this.iniciadoPor = iniciadoPor;
            this.total = total;
            this.intervaloTicks = intervaloTicks;
        }
    }
}
