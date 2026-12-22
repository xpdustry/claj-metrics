import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.*;


public class Main {
  // Config (via env variables)
  /** Must returns a json or hjson content. */
  private static String URL = "https://github.com/xpdustry/claj/blob/main/public-servers.hjson?raw=true";
  /** Cache life, in ms. */
  private static long TTL = 3_600_000; // 1 hour
  /** Server port. */
  private static int PORT = 8080;
  /** Header to look if the server is behind a reverse proxy. {@code null} to disable. */
  private static String REMOTE_IP_HEADER;
  /** The trusted IP address/subnet for setting the {@link #REMOTE_IP_HEADER}. {@code null} to not check. */
  private static Subnet REMOTE_TRUSTED_PROXY;
  /**
   * Link to the CLaJ bug report form.
   * We proxing it in case of platform change, to keep compatibility with older CLaJ versions.
   */
  private static String FORM_URL = "https://tally.so/r/xXAlvJ";

  // Caches
  private static final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                                                     .followRedirects(HttpClient.Redirect.NORMAL).build();
  private static final HttpRequest request = HttpRequest.newBuilder(URI.create(URL)).build();
  private static final HttpResponse.BodyHandler<String> handler = HttpResponse.BodyHandlers.ofString();
  private static volatile byte[] cache, cache2 = "404: Not Found".getBytes();
  private static volatile long lastFetch = 0;

  public static void main(String[] args) throws Exception {
    // Load config
    String env;
    if ((env = System.getenv("URL")) != null) URL = env;
    if ((env = System.getenv("TTL")) != null) TTL = Integer.parseInt(env);
    if ((env = System.getenv("PORT")) != null) PORT = Integer.parseInt(env);
    if ((env = System.getenv("REMOTE_IP_HEADER")) != null) REMOTE_IP_HEADER = env;
    if ((env = System.getenv("REMOTE_TRUSTED_PROXY")) != null) {
      REMOTE_TRUSTED_PROXY = Subnet.createInstance(env);
      if (REMOTE_TRUSTED_PROXY == null) throw new RuntimeException("'REMOTE_TRUSTED_PROXY' format is invalid");
    }
    if ((env = System.getenv("FORM_URL")) != null) FORM_URL = env;

    HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);

    HttpHandler def = ex -> {
      ex.getResponseHeaders().set("Connection", "close");
      ex.sendResponseHeaders(404, cache2.length);
      ex.getResponseBody().write(cache2);
      ex.close();
    };

    Filter f = new Filter() {
      @Override
      public void doFilter(HttpExchange ex, Chain chain) throws IOException {
        InetAddress address = ex.getRemoteAddress().getAddress();
        if (REMOTE_IP_HEADER != null) {
          String ip = ex.getRequestHeaders().getFirst(REMOTE_IP_HEADER);
          if (ip != null && REMOTE_TRUSTED_PROXY == null || REMOTE_TRUSTED_PROXY.isInNet(address)) {
            try { address = InetAddress.getByName(ip); }
            catch (UnknownHostException ignored) {}
          }
        }
        System.out.println(address.toString() + ": " + ex.getRequestMethod() + " " +
                           ex.getRequestURI() + " " + ex.getProtocol());

        String ctx = ex.getHttpContext().getPath();
        String req = ex.getRequestURI().getPath();
        if (req.equals(ctx) || req.equals(ctx + "/")) chain.doFilter(ex);
        else def.handle(ex);
      }

      @Override
      public String description() {
        return "Request Logger";
      }
    };

    // Log unknown routes too
    server.createContext("/", def).getFilters().add(f);

    server.createContext("/nodes", ex -> {
      try {
        if (!"GET".equals(ex.getRequestMethod())) ex.sendResponseHeaders(405, -1);
        else {
          if (cache == null || System.currentTimeMillis() - lastFetch > TTL) {
            synchronized (Main.class) {
              if (cache == null || System.currentTimeMillis() - lastFetch > TTL) {
                System.out.println("Cache outdated, updating...");
                String content = client.send(request, handler).body();
                System.out.println("Fetched: '" + content + "'");
                content = HjsonConverter.convert(content);
                System.out.println("Converted: '" + content + "'");
                cache = content.getBytes();
                lastFetch = System.currentTimeMillis();
              }
            }
          }
          ex.getResponseHeaders().set("Content-Type", "application/json");
          ex.getResponseHeaders().set("Connection", "close");
          ex.sendResponseHeaders(200, cache.length);
          ex.getResponseBody().write(cache);
        }
      } catch (Exception e) {
        System.err.println(e.toString() + ".");
        try {
          String msg = (e.getClass().getSimpleName() + ": " + e.getLocalizedMessage());
          String json = "{\"_comment\":\"Fetch failed: " + HjsonConverter.escapeString(msg) + "\"}";
          byte[] err = json.getBytes();
          ex.getResponseHeaders().set("Content-Type", "application/json");
          ex.getResponseHeaders().set("Connection", "close");
          ex.sendResponseHeaders(500, err.length);
          ex.getResponseBody().write(err);
        } catch (Exception ignored) {} // In case of
      } finally {
        ex.close();
      }
    }).getFilters().add(f);

    server.createContext("/form", ex -> {
      String query = ex.getRequestURI().getRawQuery();
      ex.getResponseHeaders().set("Location", FORM_URL + (query == null ? "" : "?" + query));
      ex.getResponseHeaders().set("Connection", "close");
      ex.sendResponseHeaders(308, -1);
      ex.close();
    }).getFilters().add(f);

    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.start();
    System.out.println("HTTP server started on port " + PORT + ".");
  }
}
