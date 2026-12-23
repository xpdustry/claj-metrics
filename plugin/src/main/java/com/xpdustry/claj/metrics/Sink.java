package com.xpdustry.claj.metrics;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Base64;

import com.xpdustry.claj.server.plugin.PluginLogger;

import static java.nio.charset.StandardCharsets.UTF_8;


/** An OTLP/HTTP endpoint. Only used by the exporter thread. */
final class Sink {
  /** Metrics or logs, which have the same field number in their request. */
  final Buf pending = new Buf();

  private final String name, auth;
  private final URL url;
  private final Buf head = new Buf(), resource;
  private final int max;
  private final Config config;
  /** Where to count the dropped events, can be {@code null}. */
  private final Hooks hooks;
  private final PluginLogger logger;
  private volatile String status = "nothing sent yet";

  Sink(String name, Buf resource, Config config, Config.Endpoint endpoint, Hooks hooks, PluginLogger logger)
  throws MalformedURLException {
    this.name = name;
    this.resource = resource;
    this.config = config;
    this.hooks = hooks;
    this.logger = logger;
    url = new URL(endpoint.url);
    if (url.getHost().isEmpty()) throw new MalformedURLException("invalid url '" + url + "', it must be quoted");
    max = endpoint.buffer << 10;
    boolean basic = config.scheme.equalsIgnoreCase("Basic");
    auth = endpoint.key.isEmpty() ? null : config.scheme + ' ' +
           (basic ? Base64.getEncoder().encodeToString(endpoint.key.getBytes(UTF_8)) : endpoint.key);
  }

  void push() {
    if (pending.len == 0) return;

    head.len = 0;
    int request = head.open(1), scope = head.put(resource.data, resource.len).open(2);
    head.close(scope, pending.len);
    head.close(request, head.len - request + pending.len);

    String result;
    int kept = max;
    HttpURLConnection con = null;
    try {
      con = (HttpURLConnection)url.openConnection();
      con.setRequestMethod("POST");
      con.setDoOutput(true);
      con.setInstanceFollowRedirects(false);
      con.setConnectTimeout(config.timeout * 1000);
      con.setReadTimeout(config.timeout * 1000);
      con.setRequestProperty("Content-Type", "application/x-protobuf");
      if (auth != null) con.setRequestProperty("Authorization", auth);
      config.headers.each(con::setRequestProperty);
      con.setFixedLengthStreamingMode(head.len + pending.len);
      try (OutputStream out = con.getOutputStream()) {
        out.write(head.data, 0, head.len);
        out.write(pending.data, 0, pending.len);
      }
      int code = con.getResponseCode();
      if (code / 100 == 2) {
        result = "ok";
        pending.len = 0;
      } else {
        result = code + " " + con.getResponseMessage();
        // Other errors are permanent, so retrying is useless
        if (code < 500 && code != 429 && code != 408) kept = 0;
      }
    } catch (IOException e) {
      result = e.toString();
    } finally {
      if (con != null) con.disconnect();
    }
    trim(kept);

    if (result.equals(status)) return;
    status = result;
    if (result.equals("ok")) logger.info("Pushing @ to @.", name, url.getHost());
    else logger.warn("Unable to push @ to @: @", name, url.getHost(), result);
  }

  /** Drops the oldest metrics or events until {@code max} bytes are left. */
  void trim(int max) {
    int cut = 0;
    while (pending.len - cut > max) {
      if (hooks != null) hooks.dropped(pending.data, cut);
      cut = pending.skip(cut);
    }
    if (cut > 0) System.arraycopy(pending.data, cut, pending.data, 0, pending.len -= cut);
  }

  @Override
  public String toString() {
    return name + ": " + status + ", " + pending.len + " bytes pending";
  }
}
