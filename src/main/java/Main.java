import com.sun.net.httpserver.HttpServer;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.Executors;


public class Main {
  // Config
  private static final String URL = "https://github.com/xpdustry/claj/blob/main/public-servers.hjson?raw=true";
  private static final long TTL = 3_600_000; // 1 hour
  private static final int PORT = 8080;

  // Caches
  private static final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                                                     .followRedirects(HttpClient.Redirect.NORMAL).build();
  private static final HttpRequest request = HttpRequest.newBuilder(URI.create(URL)).build();
  private static final HttpResponse.BodyHandler<String> handler = HttpResponse.BodyHandlers.ofString();
  private static volatile byte[] cache;
  private static volatile long lastFetch = 0;

  public static void main(String[] args) throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);

    server.createContext("/nodes", ex -> {
      try {
        System.out.println("Request from " + ex.getRemoteAddress().toString() + " with method " + ex.getRequestMethod() + ".");
        if (!"GET".equals(ex.getRequestMethod())) {
          ex.sendResponseHeaders(405, -1);
        } else {
          if (cache == null || System.currentTimeMillis() - lastFetch > TTL) {
            synchronized (Main.class) {
              if (cache == null || System.currentTimeMillis() - lastFetch > TTL) {
                System.out.println("Cache outdated, updating...");
                String content = client.send(request, handler).body();
                System.out.println("Result: '" + content + "'");
                content = HjsonConverter.convert(content);
                System.out.println("Converted: '" + content + "'");
                cache = content.getBytes();
                lastFetch = System.currentTimeMillis();
              }
            }
          }
          ex.getResponseHeaders().set("Content-Type", "application/json");
          ex.sendResponseHeaders(200, cache.length);
          ex.getResponseBody().write(cache);
        }
      } catch (Exception e) {
        System.err.println(e.toString() + ".");
        try {
          byte[] err = (e.getClass().getSimpleName() + ": " + e.getLocalizedMessage()).getBytes();
          ex.getResponseHeaders().set("Content-Type", "text/plain");
          ex.sendResponseHeaders(500, err.length);
          ex.getResponseBody().write(err);
        } catch (Exception ignored) {} // In case of
      } finally {
        ex.close();
      }
    });

    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.start();
    System.out.println("HTTP server started on port " + PORT + ".");
  }
}
