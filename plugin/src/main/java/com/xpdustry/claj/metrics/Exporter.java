package com.xpdustry.claj.metrics;

import java.io.IOException;
import java.io.StringWriter;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.*;

import arc.Core;
import arc.struct.*;
import arc.util.*;
import arc.util.serialization.Base64Coder;
import arc.util.serialization.JsonWriter;

import com.xpdustry.claj.common.status.ClajType;
import com.xpdustry.claj.server.*;
import com.xpdustry.claj.server.plugin.PluginLogger;


/** Sends the stats and the events in OTLP/JSON, from its own thread. */
final class Exporter {
  /** Numbers of {@link ClajStateSummary}, so new ones are sent without changes here. */
  private static final Seq<Field> stats = Seq.with(ClajStateSummary.class.getFields())
                                             .retainAll(f -> f.getType().isPrimitive() && f.getType() != boolean.class);
  private static final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
  private static final String[] typeStats = {"type_rooms", "type_clients", "type_public", "type_protected"};
  /** Max metrics requests kept when the endpoint is down. */
  private static final int maxSamples = 240;

  private final Config config;
  private final Seq<Hook> hooks;
  private final Seq<ClajType> types;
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
    types = Seq.with(config.types).map(ClajType::new);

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

  private void pushMetrics() throws Exception {
    ClajStateSummary state = ClajStateSummary.now();
    time = Time.millis() + "000000";
    open("resourceMetrics", "scopeMetrics", "metrics");
    boolean closed = ClajVars.relay.isClosed();
    gauge("up", closed ? 0 : 1);
    gauge("info", 1, "version", state.version.toString(), "java", state.javaVersion);
    gauge("max_rooms", ClajConfig.maxRooms.get());
    gauge("max_connections", ClajConfig.maxConnections.get());
    for (Field f : stats) {
      double value = f.getDouble(state);
      // Negative if unknown
      if (value >= 0) gauge(Main.snake(f.getName()), value);
    }
    gauge("create_blocked", ClajVars.relay.blockCreate ? 1 : 0);
    gauge("join_blocked", ClajVars.relay.blockJoin ? 1 : 0);
    gauge("threads", ManagementFactory.getThreadMXBean().getThreadCount());
    metric("gc_total", true);
    for (GarbageCollectorMXBean gc : collectors) point(gc.getCollectionCount(), "name", gc.getName());
    end();
    metric("gc_seconds_total", true);
    for (GarbageCollectorMXBean gc : collectors) point(gc.getCollectionTime() / 1e3, "name", gc.getName());
    end();
    if (!closed) sampleRooms();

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
    while (samples.any()) {
      Throwable error = post(config.metrics, samples.first());
      if (error != null && !refused(error)) break;
      samples.remove(0);
    }
    if (samples.size > maxSamples) samples.remove(0);
  }

  /** Rooms can only be read by the main thread, so the time it takes to answer is also sent. */
  private void sampleRooms() throws Exception {
    // The first one is for the other types
    int[][] totals = new int[types.size + 1][typeStats.length];
    FutureTask<?> task = new FutureTask<>(() -> ClajVars.relay.rooms.eachValue(r -> {
      int[] total = totals[types.indexOf(r.type) + 1];
      total[0]++;
      total[1] += r.clients();
      if (r.isPublic) total[2]++;
      if (r.isProtected) total[3]++;
    }), null);

    gauge("main_queue", ((ServerApplication)Core.app).waitingTasks());
    long start = Time.nanos();
    Core.app.post(task);
    try { task.get(1, TimeUnit.SECONDS); }
    catch (TimeoutException e) { task.cancel(false); }
    gauge("main_lag_seconds", (Time.nanos() - start) / 1e9);
    if (task.isCancelled()) return;

    for (int i=0; i<typeStats.length; i++) {
      metric(typeStats[i], false);
      for (int t=0; t<totals.length; t++) point(totals[t][i], "type", t == 0 ? "other" : types.get(t - 1).type());
      end();
    }
  }

  private void pushEvents(Seq<Hook> hooks) throws IOException {
    Seq<Seq<String[]>> batches = hooks.map(Hook::take);
    if (!batches.contains(Seq::any)) return;

    open("resourceLogs", "scopeLogs", "logRecords");
    for (Seq<String[]> batch : batches) {
      for (int i=0; i<batch.size; i++) {
        String[] event = batch.get(i);
        json.object().set("timeUnixNano", event[0]).set("severityNumber", 9);
        json.object("body").set("stringValue", event[2]).pop();
        attributes(1, event);
        json.pop();
      }
    }

    Throwable error = post(config.events, close());
    if (error == null) return;
    for (int i=0; i<batches.size; i++) hooks.get(i).restore(batches.get(i), !refused(error));
  }

  /** Opens a request. */
  private void open(String resources, String scopes, String items) throws IOException {
    json = new JsonWriter(new StringWriter());
    json.object().array(resources).object().object("resource");
    attributes(0, "service.name", "claj", "service.instance.id", config.node.isEmpty() ? null : config.node);
    json.pop().array(scopes).object().array(items);
  }

  /** @return the content of the request. */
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
  private Throwable post(String url, String content) {
    Throwable[] error = {null};
    Http.HttpRequest request = Http.post(url, content).timeout(config.timeout * 1000);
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
