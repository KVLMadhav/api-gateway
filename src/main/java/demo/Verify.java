package demo;

import java.net.URI;
import java.net.http.*;
import java.sql.*;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

public final class Verify {
    private static final Config CONFIG = Config.load();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    public static void main(String[] args) throws Exception {
        String[] gateways = args.length == 0 ? new String[]{"http://localhost:8080"} : args;
        reset();
        check(request(gateways[0], "GET", null, "").statusCode() == 401, "missing key");
        check(request(gateways[0], "GET", "unknown-key", "").statusCode() == 401, "unknown key");
        check(request(gateways[0], "GET", "bad!", "").statusCode() == 400, "malformed key");
        check(request(gateways[0], "POST", "demo-key-a", "").statusCode() == 405, "wrong method");
        check(request(gateways[0], "GET", "demo-key-a", "?x=1").statusCode() == 400, "unsupported query");
        check(used() == 0, "invalid requests consume no quota");
        HttpResponse<String> normal = request(gateways[0], "GET", "demo-key-a", "");
        check(normal.statusCode() == 200 && normal.body().contains("Notebook"), "forwarded catalog");
        check(normal.headers().firstValue("X-RateLimit-Remaining").orElse("").equals("4"), "remaining quota");

        boolean completed = false;
        for (int attempt = 0; attempt < 3 && !completed; attempt++) {
            // This executable is for the learning database: it deliberately resets Alice and Bob.
            Instant before = dbTime();
            long secondsLeft = 60 - before.getEpochSecond() % 60;
            if (secondsLeft < 12) {
                Thread.sleep((secondsLeft + 1) * 1000);
            }
            reset();
            Instant window = dbTime().truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
            ExecutorService workers = Executors.newFixedThreadPool(40);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<HttpResponse<String>>> results = new ArrayList<>();
            try {
                for (int i = 0; i < 40; i++) {
                    String gateway = gateways[i % gateways.length];
                    results.add(workers.submit(() -> {
                        start.await();
                        return request(gateway, "GET", "demo-key-a", "");
                    }));
                }
                start.countDown();
                int allowed = 0;
                int denied = 0;
                for (Future<HttpResponse<String>> result : results) {
                    HttpResponse<String> response = result.get(20, TimeUnit.SECONDS);
                    if (response.statusCode() == 200) allowed++;
                    else if (response.statusCode() == 429) {
                        denied++;
                        check(Long.parseLong(response.headers().firstValue("Retry-After").orElse("0")) > 0,
                                "retry delay");
                    } else throw new AssertionError("Unexpected status: " + response.statusCode());
                }
                if (!dbTime().truncatedTo(java.time.temporal.ChronoUnit.MINUTES).equals(window)) {
                    System.out.println("Minute changed during test; repeating the concurrency check");
                    continue;
                }
                check(allowed == 5 && denied == 35 && used() == 5,
                        "40 concurrent requests: exactly 5 admitted and 35 rejected");
                completed = true;
            } finally {
                workers.shutdownNow();
            }
        }
        check(completed, "concurrency test finished within one minute bucket");
        check(request(gateways[0], "GET", "demo-key-b", "").statusCode() == 200, "Bob has a separate quota");

        try (Connection connection = CONFIG.connect(); Statement statement = connection.createStatement()) {
            try {
                statement.executeUpdate("UPDATE api_client SET admitted = 6 WHERE client_id = 'alice'");
                throw new AssertionError("Database accepted an impossible counter");
            } catch (SQLException expected) {
                check("23514".equals(expected.getSQLState()), "database check constraint");
            }
            connection.setAutoCommit(false);
            statement.executeQuery("SELECT client_id FROM api_client WHERE client_id = 'alice' FOR UPDATE").close();
            check(request(gateways[0], "GET", "demo-key-a", "").statusCode() == 503, "lock timeout fails closed");
            connection.rollback();
        }
        System.out.println("PASS: validation, proxying, quota headers, concurrency, client isolation, constraint and lock timeout");
    }

    private static HttpResponse<String> request(String gateway, String method, String key, String query)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(gateway + "/api/products" + query))
                .timeout(Duration.ofSeconds(10)).method(method, HttpRequest.BodyPublishers.noBody());
        if (key != null) builder.header("X-API-Key", key);
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void reset() throws SQLException {
        try (Connection connection = CONFIG.connect(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE api_client SET window_start = 'epoch', admitted = 0");
        }
    }

    private static int used() throws SQLException {
        try (Connection connection = CONFIG.connect(); Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery("SELECT admitted FROM api_client WHERE client_id = 'alice'")) {
            row.next();
            return row.getInt(1);
        }
    }

    private static Instant dbTime() throws SQLException {
        try (Connection connection = CONFIG.connect(); Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery("SELECT clock_timestamp()")) {
            row.next();
            return row.getObject(1, OffsetDateTime.class).toInstant();
        }
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("OK: " + description);
    }
}
