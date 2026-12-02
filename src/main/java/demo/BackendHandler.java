package demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;

public final class BackendHandler implements HttpHandler {
    @Override
    public void handle(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestURI().getRawPath().equals("/products")) {
            throw new Web.ApiError(404, "not_found", "Route does not exist");
        }
        Web.requireGet(exchange);
        // A fixed catalog keeps the lesson about gateway behavior rather than product CRUD.
        Web.send(exchange, 200, "{\"products\":[{\"id\":1,\"name\":\"Notebook\",\"priceCents\":500}]}");
    }
}
