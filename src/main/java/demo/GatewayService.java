package demo;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.sql.SQLException;
import java.time.Duration;

public final class GatewayService {
    public record Reply(RateLimitRepository.Decision quota, byte[] body) { }
    private final RateLimitRepository repository;
    private final URI backend;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    public GatewayService(RateLimitRepository repository, String backendUrl) {
        this.repository = repository;
        this.backend = URI.create(backendUrl);
        if (!"http".equals(backend.getScheme()) || backend.getHost() == null
                || !"/products".equals(backend.getPath()) || backend.getUserInfo() != null
                || backend.getRawQuery() != null || backend.getFragment() != null) {
            throw new IllegalArgumentException("BACKEND_URL must be an http /products URL");
        }
    }

    public Reply execute(String key) {
        RateLimitRepository.Decision decision;
        try {
            decision = repository.admit(key);
        } catch (SQLException error) {
            System.err.println("Quota database failure; SQLSTATE=" + error.getSQLState());
            throw new Web.ApiError(503, "quota_unavailable", "Cannot safely check quota");
        }
        if (!decision.allowed()) {
            return new Reply(decision, null);
        }
        // The URL is operator configuration, and the API key never leaves the gateway.
        HttpRequest request = HttpRequest.newBuilder(backend)
                .timeout(Duration.ofSeconds(2)).header("Accept", "application/json").GET().build();
        try {
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new Web.ApiError(502, "bad_gateway", "Backend returned an unexpected status");
            }
            return new Reply(decision, response.body());
        } catch (HttpTimeoutException error) {
            throw new Web.ApiError(504, "backend_timeout", "Backend did not respond in time");
        } catch (IOException error) {
            throw new Web.ApiError(502, "bad_gateway", "Backend could not be reached");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new Web.ApiError(503, "interrupted", "Request interrupted");
        }
    }
}
