package demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class Web {
    private Web() { }

    public static final class ApiError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final int status;
        public final String code;

        public ApiError(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    public static HttpHandler safe(HttpHandler handler) {
        return exchange -> {
            try {
                handler.handle(exchange);
            } catch (ApiError error) {
                if (error.status == 401) {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "ApiKey realm=\"gateway\"");
                }
                // Messages are fixed by our code; no request text or secrets enter this JSON.
                send(exchange, error.status, "{\"error\":\"" + error.code
                        + "\",\"message\":\"" + error.getMessage() + "\"}");
            } catch (Exception error) {
                System.err.println("Unhandled failure: " + error.getClass().getSimpleName());
                send(exchange, 500, "{\"error\":\"internal_error\",\"message\":\"Unexpected failure\"}");
            } finally {
                exchange.close();
            }
        };
    }

    public static void requireGet(HttpExchange exchange) {
        if (!exchange.getRequestMethod().equals("GET")) {
            exchange.getResponseHeaders().set("Allow", "GET");
            throw new ApiError(405, "method_not_allowed", "Use GET");
        }
        if (exchange.getRequestURI().getRawQuery() != null) {
            throw new ApiError(400, "invalid_request", "Query parameters are not supported");
        }
        String length = exchange.getRequestHeaders().getFirst("Content-Length");
        if (exchange.getRequestHeaders().containsKey("Transfer-Encoding")
                || (length != null && !length.equals("0"))) {
            throw new ApiError(400, "invalid_request", "Request bodies are not supported");
        }
    }

    public static void send(HttpExchange exchange, int status, String json) throws IOException {
        send(exchange, status, json.getBytes(StandardCharsets.UTF_8));
    }

    public static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}
