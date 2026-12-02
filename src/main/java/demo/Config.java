package demo;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

public record Config(String dbUrl, String dbUser, String dbPassword,
                     String backendUrl, int port) {
    public static Config load() {
        return new Config(env("DB_URL", "jdbc:postgresql://localhost:5432/gateway"),
                env("DB_USER", "gateway"), env("DB_PASSWORD", "learning-only"),
                env("BACKEND_URL", "http://localhost:8081/products"),
                Integer.parseInt(env("PORT", "8080")));
    }

    public Connection connect() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", dbUser);
        properties.setProperty("password", dbPassword);
        properties.setProperty("connectTimeout", "3");
        properties.setProperty("socketTimeout", "5");
        // A busy client's lock should not occupy a worker indefinitely.
        properties.setProperty("options", "-c lock_timeout=1500 -c statement_timeout=2000");
        return DriverManager.getConnection(dbUrl, properties);
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }
}
