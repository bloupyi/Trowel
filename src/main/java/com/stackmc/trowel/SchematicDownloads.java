package com.stackmc.trowel;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * A small web server that hands out exported schematics, and takes in schematics to import:
 * each file gets a secret link that works for {@value #LIFETIME_MINUTES} minutes, an upload link
 * works once.
 */
public final class SchematicDownloads {

    public static final int LIFETIME_MINUTES = 10;
    public static final int MAX_UPLOAD = 32 << 20;

    private record Offer(UUID owner, String file, byte[] bytes, long expires) {
    }

    private record Upload(UUID owner, String name, Consumer<byte[]> received, long expires) {
    }

    private final Map<String, Upload> uploads = new ConcurrentHashMap<>();

    private final JavaPlugin plugin;
    private final Map<String, Offer> offers = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private HttpServer server;
    private String base;

    public SchematicDownloads(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void start(TrowelSettings settings) {
        stop();
        int port = settings.downloadPort();
        if (port <= 0) {
            return;
        }
        try {
            server = HttpServer.create(new InetSocketAddress(port), 0);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Schematic downloads off: port " + port + " unavailable", e);
            return;
        }
        server.createContext("/", this::serve);
        // One thread per request: a slow client does not hold the others.
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        String url = settings.downloadUrl().strip();
        String ip = Bukkit.getIp();
        base = !url.isEmpty() ? url.replaceAll("/+$", "")
                : "http://" + (ip.isBlank() ? "localhost" : ip) + ":" + port;
        plugin.getLogger().info("Schematic downloads on " + base);
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        offers.clear();
        uploads.clear();
    }

    public boolean running() {
        return server != null;
    }

    /** @return the link to this file; the owner's previous link stops working, its file leaves the memory */
    public String offer(UUID owner, String file, byte[] bytes) {
        long now = System.currentTimeMillis();
        offers.values().removeIf(offer -> offer.expires() < now || offer.owner().equals(owner));
        String key = token();
        offers.put(key, new Offer(owner, file, bytes, now + LIFETIME_MINUTES * 60_000L));
        return base + "/" + key + "/" + file;
    }

    /**
     * A link to a page where a file can be sent once; {@code received} gets it on the main thread.
     * The owner's previous upload link stops working.
     *
     * @param name what the page says the file will become
     */
    public String receive(UUID owner, String name, Consumer<byte[]> received) {
        long now = System.currentTimeMillis();
        uploads.values().removeIf(upload -> upload.expires() < now || upload.owner().equals(owner));
        String key = token();
        uploads.put(key, new Upload(owner, name, received, now + LIFETIME_MINUTES * 60_000L));
        return base + "/" + key + "/";
    }

    private String token() {
        byte[] token = new byte[16];
        random.nextBytes(token);
        return HexFormat.of().formatHex(token);
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] parts = exchange.getRequestURI().getPath().split("/");
            Upload upload = parts.length > 1 ? uploads.get(parts[1]) : null;
            if (upload != null && upload.expires() >= System.currentTimeMillis()) {
                upload(exchange, parts[1], upload);
                return;
            }
            Offer offer = parts.length > 1 ? offers.get(parts[1]) : null;
            if (offer == null || offer.expires() < System.currentTimeMillis()
                    || !exchange.getRequestMethod().equals("GET")) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + offer.file() + "\"");
            exchange.sendResponseHeaders(200, offer.bytes().length);
            exchange.getResponseBody().write(offer.bytes());
        }
    }

    private void upload(HttpExchange exchange, String key, Upload upload) throws IOException {
        if (exchange.getRequestMethod().equals("GET")) {
            reply(exchange, 200, "text/html; charset=utf-8", PAGE.replace("{name}", upload.name()));
            return;
        }
        if (!exchange.getRequestMethod().equals("POST")) {
            exchange.sendResponseHeaders(405, -1);
            return;
        }
        // Taken before reading: parallel sends on one link cannot each hold a file in memory.
        if (!uploads.remove(key, upload)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_UPLOAD + 1);
        if (bytes.length > MAX_UPLOAD || bytes.length == 0) {
            reply(exchange, 413, "text/plain; charset=utf-8", (bytes.length == 0 ? "Empty file."
                    : "File too large: " + (MAX_UPLOAD >> 20) + " MB at most.") + " Ask for a new link in game.");
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> upload.received().accept(bytes));
        reply(exchange, 200, "text/plain; charset=utf-8", "Received. Look at the game chat.");
    }

    private static void reply(HttpExchange exchange, int code, String type, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(code, body.length);
        exchange.getResponseBody().write(body);
    }

    /** The upload page: picks a file and sends it as the body of a POST to the same link. */
    private static final String PAGE = """
            <!DOCTYPE html>
            <html><head><meta charset="utf-8"><title>Trowel import</title>
            <style>body{font-family:sans-serif;margin:3em auto;max-width:32em;color:#222}</style></head>
            <body><h2>Import into the schematic library: {name}</h2>
            <p>A WorldEdit schematic (.schem) or a Trowel one (.tsch). The link works once.</p>
            <input type="file" id="file" accept=".schem,.tsch">
            <p id="state"></p>
            <script>
            document.getElementById('file').onchange = async e => {
              const file = e.target.files[0];
              const state = document.getElementById('state');
              state.textContent = 'Sending...';
              try {
                const response = await fetch(location.href, {method: 'POST', body: file});
                state.textContent = await response.text();
              } catch (error) {
                state.textContent = 'Failed: ' + error;
              }
            };
            </script></body></html>
            """;
}
