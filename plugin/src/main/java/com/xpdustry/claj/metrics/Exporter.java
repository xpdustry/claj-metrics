package com.xpdustry.claj.metrics;

import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.util.concurrent.*;
import java.util.regex.Pattern;

import arc.struct.*;
import arc.util.*;
import arc.util.serialization.Base64Coder;
import arc.util.serialization.JsonWriter;

import com.xpdustry.claj.server.ClajConfig;
import com.xpdustry.claj.server.ClajStateSummary;
import com.xpdustry.claj.server.plugin.PluginLogger;


/** Sends the stats and the events in OTLP/JSON, from its own thread. */
final class Exporter {
  private final Config config;
  private final Seq<Hook> hooks;
  private final Pattern stats, settings;
  private final Seq<String> samples = new Seq<>();
  private final PluginLogger logger;
  private final ObjectMap<String, String> headers = new ObjectMap<>(), status = new ObjectMap<>();
  // Threads of arc are daemons, but the JVM must wait for the last push
  private final ScheduledExecutorService executor =
    Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "CLaJ Metrics"));
  private JsonWriter json;
  private String time;

  Exporter(Config config, Seq<Hook> hooks, PluginLogger logger) {
    this.config = config;
    this.hooks = hooks;
    this.logger = logger;
    stats = Pattern.compile(config.stats);
    settings = Pattern.compile(config.settings);

    headers.put("Content-Type", "application/json");
    if (!config.key.isEmpty()) headers.put("Authorization",
      config.key.contains(":") ? "Basic " + Base64Coder.encodeString(config.key) : "Bearer " + config.key);
    headers.putAll(config.headers);

    if (!config.metrics.isEmpty()) schedule(config.interval, this::pushMetrics);
    IntMap<Seq<Hook>> groups = new IntMap<>();
    if (!config.events.isEmpty()) hooks.each(h -> groups.get(h.interval, Seq::new).add(h));
    for (IntMap.Entry<Seq<Hook>> e : groups) {
      Seq<Hook> group = e.value;
      schedule(e.key, () -> pushEvents(group));
    }
  }

  private void schedule(int interval, UnsafeRunnable push) {
    executor.scheduleWithFixedDelay(guard(push), 1, Math.max(interval, 1), TimeUnit.SECONDS);
  }

  private Runnable guard(UnsafeRunnable push) {
    return () -> {
      try { push.run(); }
      catch (Throwable t) { logger.err("Export failed", t); }
    };
  }

  /** Events first, so the metrics count the dropped ones. */
  void push() {
    if (!config.events.isEmpty()) executor.execute(guard(() -> pushEvents(hooks)));
    if (!config.metrics.isEmpty()) executor.execute(guard(this::pushMetrics));
  }

  void print() {
    executor.execute(() -> {
      if (status.isEmpty()) logger.info("Nothing sent yet.");
      status.each((url, result) -> logger.info("@: @", url, result));
    });
  }

  /** Pushes one last time in background. */
  void stop() {
    push();
    executor.shutdown();
  }

  /** Uses all fields of {@link ClajStateSummary} and {@link ClajConfig}, so new ones need no changes here. */
  private void pushMetrics() throws Exception {
    ClajStateSummary state = ClajStateSummary.now();
    time = Time.millis() + "000000";
    open("scopeMetrics", "metrics");

    Seq<String> info = new Seq<>(String.class);
    for (Field f : ClajStateSummary.class.getFields()) {
      String name = Main.snake(f.getName());
      if (!stats.matcher(name).matches()) continue;
      Object value = number(f.get(state));
      if (!(value instanceof Number n)) info.add(name, String.valueOf(value));
      // Negative if unknown
      else if (n.doubleValue() >= 0) gauge(name, n.doubleValue());
    }
    if (info.any()) gauge("info", 1, info.toArray());

    metric("config", false);
    // No iterator, as arc shares it with the main thread
    for (int i=0; i<ClajConfig.all.size; i++) {
      ClajConfig.Field<?> f = ClajConfig.all.get(i);
      if (settings.matcher(f.key).matches() && number(f.get()) instanceof Number n)
        point(n.doubleValue(), "name", f.key);
    }
    end();

    metric("events_total", true);
    for (Hook h : hooks) {
      long[] counts = h.counts();
      int last = counts.length - 1;
      for (int i=0; i<last; i++) point(counts[i], "event", h.name, h.label, h.values[i].toString());
      if (last == 0 || counts[last] > 0) point(counts[last], "event", h.name);
    }
    end();
    metric("events_dropped_total", true);
    for (Hook h : hooks) point(h.dropped, "event", h.name);
    end();

    samples.add(close());
    // In one request, or a collector can send them in the wrong order
    Throwable error = post(config.metrics, "resourceMetrics", samples.toString(","));
    if (error == null || refused(error)) samples.clear();
    else if (samples.size > config.samples) samples.remove(0);
  }

  private static Object number(Object value) {
    return value instanceof Boolean b ? b ? 1 : 0 : value;
  }

  private void pushEvents(Seq<Hook> hooks) throws IOException {
    Seq<Seq<String[]>> batches = hooks.map(Hook::take);
    if (!batches.contains(Seq::any)) return;

    open("scopeLogs", "logRecords");
    for (Seq<String[]> batch : batches) {
      for (int i=0; i<batch.size; i++) {
        String[] event = batch.get(i);
        json.object().set("timeUnixNano", event[0]).set("severityNumber", 9);
        json.object("body").set("stringValue", event[2]).pop();
        attributes(1, event);
        json.pop();
      }
    }

    Throwable error = post(config.events, "resourceLogs", close());
    if (error == null) return;
    for (int i=0; i<batches.size; i++) hooks.get(i).restore(batches.get(i), !refused(error));
  }

  /** Opens the content of a request. */
  private void open(String scopes, String items) throws IOException {
    json = new JsonWriter(new StringWriter());
    json.object().object("resource");
    attributes(0, "service.name", "claj", "service.instance.id", config.node.isEmpty() ? null : config.node);
    json.pop().array(scopes).object().array(items);
  }

  private String close() throws IOException {
    json.close();
    return json.getWriter().toString();
  }

  /** @param pairs names followed by their value, skipped if {@code null}. */
  private void attributes(int start, String... pairs) throws IOException {
    json.array("attributes");
    for (int i=start; i<pairs.length; i+=2) {
      if (pairs[i + 1] == null) continue;
      json.object().set("key", pairs[i]).object("value").set("stringValue", pairs[i + 1]).pop().pop();
    }
    json.pop();
  }

  private void gauge(String name, double value, String... labels) throws IOException {
    metric(name, false);
    point(value, labels);
    end();
  }

  private void metric(String name, boolean isCounter) throws IOException {
    json.object().set("name", "claj_" + name).object(isCounter ? "sum" : "gauge");
    // Cumulative
    if (isCounter) json.set("aggregationTemporality", 2).set("isMonotonic", true);
    json.array("dataPoints");
  }

  private void end() throws IOException {
    json.pop().pop().pop();
  }

  private void point(double value, String... labels) throws IOException {
    json.object().set("timeUnixNano", time).set("asDouble", value);
    attributes(0, labels);
    json.pop();
  }

  /** @return the error, or {@code null} if the request has been sent. */
  private Throwable post(String url, String resources, String content) {
    Throwable[] error = {null};
    Http.HttpRequest request = Http.post(url, "{\"" + resources + "\":[" + content + "]}")
                                        .timeout(config.timeout * 1000);
    request.headers = headers;
    request.error(e -> error[0] = e).block(_ -> {});

    String result = error[0] == null ? "ok" : Strings.getSimpleMessage(error[0]);
    if (result.equals(status.put(url, result))) return error[0];
    if (error[0] == null) logger.info("Pushing to @.", url);
    else logger.warn("Unable to push to @: @", url, result);
    return error[0];
  }

  /** @return whether the content is invalid or too big, so retrying is useless. */
  private static boolean refused(Throwable error) {
    return error instanceof Http.HttpStatusException e &&
           (e.status == Http.HttpStatus.BAD_REQUEST || e.status == Http.HttpStatus.REQUEST_TOO_LONG);
  }
}
