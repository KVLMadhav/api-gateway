package demo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

public final class RateLimitRepository {
    public record Decision(boolean allowed, int limit, int remaining, long retryAfter) { }
    private final Config config;

    public RateLimitRepository(Config config) {
        this.config = config;
    }

    public Decision admit(String apiKey) throws SQLException {
        try (Connection connection = config.connect()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            connection.setAutoCommit(false);
            try {
                String clientId;
                int limit;
                int used;
                Instant storedWindow;
                try (PreparedStatement query = connection.prepareStatement("""
                        SELECT client_id, request_limit, window_start, admitted
                        FROM api_client WHERE key_hash = ? FOR UPDATE
                        """)) {
                    query.setString(1, hash(apiKey));
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) {
                            throw new Web.ApiError(401, "unauthorized", "Missing or invalid API key");
                        }
                        clientId = row.getString("client_id");
                        limit = row.getInt("request_limit");
                        used = row.getInt("admitted");
                        storedWindow = row.getObject("window_start", OffsetDateTime.class).toInstant();
                    }
                }

                Instant now;
                // Sample the shared clock after the lock wait, so queued requests use fresh time.
                try (Statement query = connection.createStatement();
                     ResultSet row = query.executeQuery("SELECT clock_timestamp()")) {
                    row.next();
                    now = row.getObject(1, OffsetDateTime.class).toInstant();
                }
                Instant window = now.truncatedTo(ChronoUnit.MINUTES);
                if (window.isAfter(storedWindow)) {
                    used = 0;
                } else {
                    // A backward clock adjustment must not reopen an older quota bucket.
                    window = storedWindow;
                }
                boolean allowed = used < limit;
                if (allowed) {
                    used++;
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE api_client SET window_start = ?, admitted = ?
                            WHERE client_id = ?
                            """)) {
                        update.setObject(1, window.atOffset(ZoneOffset.UTC));
                        update.setInt(2, used);
                        update.setString(3, clientId);
                        if (update.executeUpdate() != 1) {
                            throw new SQLException("Client row disappeared");
                        }
                    }
                }
                Duration wait = Duration.between(now, window.plusSeconds(60));
                long retryAfter = Math.max(1, wait.getSeconds() + (wait.getNano() > 0 ? 1 : 0));
                // Commit before contacting the backend: its latency must not hold this row lock.
                connection.commit();
                return new Decision(allowed, limit, limit - used, retryAfter);
            } catch (SQLException | RuntimeException error) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    error.addSuppressed(rollbackError);
                }
                throw error;
            }
        }
    }

    private static String hash(String value) {
        try {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
