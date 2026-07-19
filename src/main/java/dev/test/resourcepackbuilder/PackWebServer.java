package dev.test.resourcepackbuilder;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PackWebServer {
    private final ResourcepackBuilderPlugin plugin;
    private HttpServer server;
    private ExecutorService executor;

    public PackWebServer(ResourcepackBuilderPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized void start() throws IOException {
        if (!plugin.getConfig().getBoolean("web-server.enabled", true)) return;
        stop();
        String bind = plugin.getConfig().getString("web-server.bind-address", "0.0.0.0");
        int port = plugin.getConfig().getInt("web-server.port", 8080);
        server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        server.createContext("/packs/", this::servePack);
        server.createContext("/redirect/", this::redirectPack);
        server.createContext("/health", exchange -> text(exchange, 200, "ResourcepackBuilder OK\n"));
        server.createContext("/", exchange -> text(exchange, 404, "ResourcepackBuilder\n"));
        executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "ResourcepackBuilder-Web");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.start();
        plugin.getLogger().info("Web server listening on " + bind + ":" + port);
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(1);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private void servePack(HttpExchange exchange) throws IOException {
        if (!getOrHead(exchange)) return;
        String name = packName(exchange, "/packs/");
        if (name == null) return;
        Path zip = plugin.packManager().build(name);
        if (!Files.isRegularFile(zip)) {
            text(exchange, 404, "Pack has not been built\n");
            return;
        }
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/zip");
        headers.set("Content-Disposition", "attachment; filename=\"" + name + ".zip\"");
        headers.set("Cache-Control", "no-cache");
        long size = Files.size(zip);
        if (exchange.getRequestMethod().equalsIgnoreCase("HEAD")) {
            headers.set("Content-Length", Long.toString(size));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(200, size);
        try (OutputStream out = exchange.getResponseBody()) {
            Files.copy(zip, out);
        }
    }

    private void redirectPack(HttpExchange exchange) throws IOException {
        if (!getOrHead(exchange)) return;
        String name = packName(exchange, "/redirect/");
        if (name == null) return;
        PackMetadata data = plugin.metadata().get(name);
        if (data == null || data.dropboxUrl().isBlank()) {
            text(exchange, 404, "Dropbox link is not configured for this pack\n");
            return;
        }
        Headers headers = exchange.getResponseHeaders();
        headers.set("Location", data.dropboxUrl());
        headers.set("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0");
        headers.set("Pragma", "no-cache");
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private boolean getOrHead(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if (method.equalsIgnoreCase("GET") || method.equalsIgnoreCase("HEAD")) return true;
        exchange.getResponseHeaders().set("Allow", "GET, HEAD");
        text(exchange, 405, "Method Not Allowed\n");
        return false;
    }

    private String packName(HttpExchange exchange, String prefix) throws IOException {
        String raw = exchange.getRequestURI().getPath().substring(prefix.length());
        String decoded = URLDecoder.decode(raw, StandardCharsets.UTF_8);
        if (decoded.endsWith(".zip")) decoded = decoded.substring(0, decoded.length() - 4);
        if (!PackManager.validName(decoded)) {
            text(exchange, 400, "Invalid pack name\n");
            return null;
        }
        return decoded;
    }

    private static void text(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        if (exchange.getRequestMethod().equalsIgnoreCase("HEAD")) {
            exchange.getResponseHeaders().set("Content-Length", Integer.toString(bytes.length));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
