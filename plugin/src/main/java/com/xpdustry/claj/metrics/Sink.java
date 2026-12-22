package com.xpdustry.claj.metrics;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;

import com.xpdustry.claj.server.plugin.PluginLogger;

import static java.nio.charset.StandardCharsets.UTF_8;


/** HTTP endpoint. Only used by the exporter thread. */
final class Sink {
  final Buf pending = new Buf();

  private final String name, type, auth;
  private final URL url;
  private final byte[] head, tail;
  private final int max, timeout;
  /** Where to count the dropped lines, can be {@code null}. */
  private final Hooks hooks;
  private final PluginLogger logger;
  private volatile String status = "nothing sent yet";

  Sink(String name, String type, String head, String tail, Config config, Config.Endpoint endpoint, Hooks hooks,
       PluginLogger logger) throws MalformedURLException {
    this.name = name;
    this.type = type;
    this.head = head.getBytes(UTF_8);
    this.tail = tail.getBytes(UTF_8);
    this.hooks = hooks;
    this.logger = logger;
    url = new URL(endpoint.url);
    if (url.getHost().isEmpty()) throw new MalformedURLException("invalid url '" + url + "', it must be quoted");
    max = endpoint.buffer << 10;
    timeout = config.timeout * 1000;
    String key = endpoint.key == null ? config.key : endpoint.key;
    auth = key == null || key.isEmpty() ? null : config.scheme + ' ' + key;
  }

  void push() {
    trim(max);
    if (pending.len == 0) return;

    // JSON doesn't allow the last ",\n"
    int body = tail.length == 0 ? pending.len : pending.len - 2;
    String result;
    HttpURLConnection con = null;
    try {
      con = (HttpURLConnection)url.openConnection();
      con.setRequestMethod("POST");
      con.setDoOutput(true);
      con.setInstanceFollowRedirects(false);
      con.setConnectTimeout(timeout);
      con.setReadTimeout(timeout);
      con.setRequestProperty("Content-Type", type);
      if (auth != null) con.setRequestProperty("Authorization", auth);
      con.setFixedLengthStreamingMode(head.length + body + tail.length);
      try (OutputStream out = con.getOutputStream()) {
        out.write(head);
        out.write(pending.data, 0, body);
        out.write(tail);
      }
      int code = con.getResponseCode();
      if (code / 100 == 2) {
        result = "ok";
        pending.len = 0;
      } else {
        result = code + " " + con.getResponseMessage();
        // Other errors are permanent, so retrying is useless
        if (code < 500 && code != 429 && code != 408) trim(0);
      }
    } catch (IOException e) {
      result = e.toString();
    } finally {
      if (con != null) con.disconnect();
    }

    if (result.equals(status)) return;
    status = result;
    if (result.equals("ok")) logger.info("Pushing @ to @.", name, url.getHost());
    else logger.warn("Unable to push @ to @: @", name, url.getHost(), result);
  }

  /** Drops the oldest lines until {@code max} bytes are left. */
  void trim(int max) {
    int cut = 0;
    while (pending.len - cut > max) {
      if (hooks != null) hooks.dropped(pending.data, cut);
      while (pending.data[cut++] != '\n');
    }
    if (cut > 0) System.arraycopy(pending.data, cut, pending.data, 0, pending.len -= cut);
  }

  @Override
  public String toString() {
    return name + ": " + status + ", " + pending.len + " bytes pending";
  }
}
