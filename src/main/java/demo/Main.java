package demo;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.*;

public final class Main {
    public static void main(String[] args) throws Exception {
        Config config = Config.load();
        String mode = args.length == 0 ? "gateway" : args[0];
        HttpHandler handler;
        if (mode.equals("backend")) {
            handler = new BackendHandler();
        } else if (mode.equals("gateway")) {
            handler = new GatewayHandler(new GatewayService(new RateLimitRepository(config), config.backendUrl()));
        } else {
            throw new IllegalArgumentException("Mode must be gateway or backend");
        }
        HttpServer server = HttpServer.create(new InetSocketAddress(config.port()), 64);
        ThreadPoolExecutor workers = new ThreadPoolExecutor(16, 16, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(128));
        server.setExecutor(workers);
        server.createContext("/", Web.safe(handler));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(2);
            workers.shutdownNow();
        }));
        server.start();
        System.out.println(mode + " listening on " + config.port());
    }
}
