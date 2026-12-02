package demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.util.List;

public final class GatewayHandler implements HttpHandler {
    private final GatewayService service;

    public GatewayHandler(GatewayService service) {
        this.service = service;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        if (!path.equals("/health") && !path.equals("/api/products")) {
            throw new Web.ApiError(404, "not_found", "Route does not exist");
        }
        Web.requireGet(exchange);
        if (path.equals("/health")) {
            Web.send(exchange, 200, "{\"status\":\"up\"}");
            return;
        }
        List<String> keys = exchange.getRequestHeaders().get("X-API-Key");
        if (keys == null) {
            throw new Web.ApiError(401, "unauthorized", "Missing or invalid API key");
        }
        if (keys.size() != 1 || !keys.get(0).matches("[A-Za-z0-9_-]{8,128}")) {
            throw new Web.ApiError(400, "invalid_request", "Provide one validly formatted API key");
        }
        GatewayService.Reply reply = service.execute(keys.get(0));
        RateLimitRepository.Decision quota = reply.quota();
        exchange.getResponseHeaders().set("X-RateLimit-Limit", Integer.toString(quota.limit()));
        exchange.getResponseHeaders().set("X-RateLimit-Remaining", Integer.toString(quota.remaining()));
        if (!quota.allowed()) {
            exchange.getResponseHeaders().set("Retry-After", Long.toString(quota.retryAfter()));
            throw new Web.ApiError(429, "rate_limited", "Minute quota exhausted");
        }
        Web.send(exchange, 200, reply.body());
    }
}
