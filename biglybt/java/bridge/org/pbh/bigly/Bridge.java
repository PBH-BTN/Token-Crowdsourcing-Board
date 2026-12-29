package org.pbh.bigly;

import com.biglybt.pif.ddb.DistributedDatabase;
import com.biglybt.pif.ddb.DistributedDatabaseException;
import com.biglybt.pif.ipc.IPCException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vuze.plugins.azmsgsync.MsgSyncPlugin;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.pbh.bigly.BiglyClient.JSON;
import static org.pbh.bigly.Problem.require;

/** Loopback transport only. The live node is read-only unless explicitly enabled. */
public final class Bridge implements AutoCloseable {
    private static final int MAX_REQUEST = 128 * 1024;
    private final HttpServer server;
    private final Service service;
    private final byte[] authorization;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ExecutorService http = pool();
    private final ExecutorService operations = pool();

    private static ExecutorService pool() {
        return new ThreadPoolExecutor(12, 12, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32));
    }

    private Bridge(int port, String token, Service service) throws IOException {
        this.service = service;
        authorization = ("Bearer " + token).getBytes(UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 32);
        server.setExecutor(http);
        server.createContext("/", this::handle);
        server.start();
    }

    private static void check(int port, String token) {
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Invalid BIGLYBT_PORT");
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,}")) {
            throw new IllegalArgumentException("Invalid BIGLYBT_TOKEN");
        }
    }

    /** Actual local port, including when the caller requested an ephemeral port with 0. */
    public int port() { return server.getAddress().getPort(); }

    public static Bridge memory(int port, String token) throws IOException {
        check(port, token);
        return new Bridge(port, token, new Service("memory", true, new Store.Memory(), new Rooms(null), null));
    }

    /** For the isolated localnet test fixture. The caller owns the underlying test node. */
    public static Bridge loopback(int port, String token, DistributedDatabase db) throws IOException {
        return loopback(port, token, db, null);
    }

    public static Bridge loopback(int port, String token, DistributedDatabase db, MsgSyncPlugin sync) throws IOException {
        check(port, token);
        return new Bridge(port, token, new Service("loopback", true, new DhtStore(db),
            sync == null ? null : new Rooms(sync), null));
    }

    public static Bridge biglybt(int port, String token, Path profile, boolean allowWrite) throws IOException {
        check(port, token);
        var live = Live.open(profile);
        try {
            return new Bridge(port, token, new Service("biglybt", allowWrite, new DhtStore(live.db()),
                new Rooms(live.sync()), live));
        } catch (IOException | RuntimeException e) {
            live.close();
            throw e;
        }
    }

    private Object request(HttpExchange exchange) throws Exception {
        var headers = exchange.getRequestHeaders();
        String auth = headers.getFirst("Authorization");
        if (auth == null || !MessageDigest.isEqual(authorization, auth.getBytes(UTF_8))) {
            throw new Problem(401, "UNAUTHORIZED", "Missing or invalid token");
        }
        String path = exchange.getRequestURI().getRawPath();
        require("POST".equals(exchange.getRequestMethod()) && path.startsWith("/v1/"), "Use POST /v1/<method>");
        String type = headers.getFirst("Content-Type");
        require(type != null && type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT).equals("application/json"),
            "Expected application/json");
        byte[] data = exchange.getRequestBody().readNBytes(MAX_REQUEST + 1);
        require(data.length <= MAX_REQUEST, "Request is too large");
        JsonObject json = JSON.fromJson(new String(data, UTF_8), JsonObject.class);
        require(json != null, "Expected a JSON object");
        var params = new Request(json);
        int ms = params.timeoutMs();
        var job = operations.submit(() -> service.execute(path.substring(4), params));
        try {
            // Allow the native DDB timeout callback to return partial values first.
            return job.get(ms + 1000L, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            job.cancel(true);
            throw Problem.timeout();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) throw cause;
            throw e;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            int status = 200;
            Object envelope;
            try {
                envelope = Map.of("result", request(exchange));
            } catch (Exception e) {
                Problem problem;
                if (e instanceof Problem known) {
                    problem = known;
                } else if (e instanceof JsonParseException) {
                    problem = new Problem(400, "INVALID_ARGUMENT", "Malformed JSON");
                } else if (e instanceof IPCException || e instanceof DistributedDatabaseException) {
                    problem = Problem.notReady();
                } else {
                    problem = new Problem(500, "INTERNAL", "Local operation failed");
                    System.err.println("Bridge error: " + e.getClass().getSimpleName());
                }
                status = problem.httpStatus;
                envelope = Map.of("error", Map.of("code", problem.code, "message", problem.getMessage()));
            }
            byte[] response = JSON.toJson(envelope).getBytes(UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    @Override public void close() {
        if (closed.compareAndSet(false, true)) {
            server.stop(0);
            http.shutdownNow();
            operations.shutdownNow();
            service.close();
        }
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv("BIGLYBT_PORT"));
        String token = System.getenv("BIGLYBT_TOKEN");
        Bridge bridge;
        if (args.length == 1 && args[0].equals("memory")) {
            // Keep any diagnostics from upstream codecs away from the desktop profile.
            Live.isolate(Path.of("build", "memory"));
            bridge = memory(port, token);
        } else if ((args.length == 2 || args.length == 3 && args[2].equals("--allow-write"))
                && args[0].equals("biglybt")) {
            bridge = biglybt(port, token, Path.of(args[1]), args.length == 3);
        } else {
            throw new IllegalArgumentException("Expected: memory | biglybt <profile-directory> [--allow-write]");
        }
        Runtime.getRuntime().addShutdownHook(new Thread(bridge::close, "bridge-stop"));
        System.out.printf("BiglyBT bridge on 127.0.0.1:%d (%s, writable=%s)%n",
            bridge.port(), bridge.service.mode(), bridge.service.writable());
    }
}
