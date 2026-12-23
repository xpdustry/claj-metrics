package com.xpdustry.claj.metrics;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Field;
import java.net.MalformedURLException;
import java.util.*;
import java.util.concurrent.*;

import arc.Core;
import arc.func.Cons;
import arc.util.Structs;
import arc.util.UnsafeRunnable;

import com.xpdustry.claj.common.status.ClajType;
import com.xpdustry.claj.server.*;
import com.xpdustry.claj.server.plugin.PluginLogger;


/** Samples and pushes everything from its own thread. Only {@link #sample()} runs on the main one. */
final class Exporter {
  /** Numbers of {@link ClajStateSummary}, so new ones are sent without changes here. */
  private static final Field[] stats = Structs.filter(Field.class, ClajStateSummary.class.getFields(),
    f -> f.getType().isPrimitive() && f.getType() != boolean.class);
  private static final String[] statNames =
    Arrays.stream(stats).map(f -> Hooks.snake(f.getName())).toArray(String[]::new);
  private static final String[] totalNames = {"type_rooms", "type_clients", "type_public", "type_protected"};
  private static final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
  private static final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();

  private final Hooks hooks;
  private final PluginLogger logger;
  private final Sink metrics, events;
  // Doesn't use a daemon thread, so the JVM waits for the last push
  private final ScheduledExecutorService executor =
    Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "CLaJ Metrics"));

  private final Map<ClajType, Integer> types = new HashMap<>();
  private final List<String> typeNames = new ArrayList<>();
  /** Values of {@link #totalNames} for each type. Owned by the main thread until {@link #sampled}. */
  private final int[] totals;
  private final Cons<ClajRoom> counter = this::count;
  private final Runnable sampler = this::sample;
  private final Semaphore sampled = new Semaphore(0);
  private boolean sampling;
  private long posted, lag;

  Exporter(Config config, Hooks hooks, PluginLogger logger) throws MalformedURLException {
    this.hooks = hooks;
    this.logger = logger;

    Buf resource = new Buf().put("{\"attributes\":[").attribute("service.name", "claj");
    if (!config.node.isEmpty()) resource.put(',').attribute("service.instance.id", config.node);
    resource.put("]}");
    metrics = !config.metrics.enabled ? null :
      new Sink("metrics", "/v1/metrics", "{\"resourceMetrics\":[{\"resource\":" + resource +
               ",\"scopeMetrics\":[{\"metrics\":[", config, config.metrics.buffer, null, logger);
    events = !config.events.enabled ? null :
      new Sink("events", "/v1/logs", "{\"resourceLogs\":[{\"resource\":" + resource +
               ",\"scopeLogs\":[{\"logRecords\":[", config, config.events.buffer, hooks, logger);

    for (String name : config.metrics.types) {
      ClajType type = new ClajType(name);
      if (types.putIfAbsent(type, typeNames.size()) == null) typeNames.add(type.type());
    }
    types.put(null, typeNames.size());
    typeNames.add("none");
    typeNames.add("other");
    totals = new int[typeNames.size() * totalNames.length];

    if (metrics != null)
      executor.scheduleWithFixedDelay(guard(() -> pushMetrics(true)), 1, config.metrics.interval, TimeUnit.SECONDS);
    if (events == null) return;
    hooks.sending = true;
    hooks.intervals().forEach(i ->
      executor.scheduleWithFixedDelay(guard(() -> pushEvents(i)), 1, i, TimeUnit.SECONDS));
  }

  /** Pushes one last time in background. */
  void stop() {
    hooks.sending = false;
    executor.execute(guard(() -> {
      pushAll(false);
      if (events != null) events.trim(0);
    }));
    executor.shutdown();
  }

  void push() {
    executor.execute(guard(() -> {
      pushAll(true);
      logger.info(this);
    }));
  }

  private Runnable guard(UnsafeRunnable task) {
    return () -> {
      try { task.run(); }
      catch (Throwable t) { logger.err("Export failed", t); }
    };
  }

  private void pushAll(boolean sample) throws Exception {
    if (metrics != null) pushMetrics(sample);
    if (events != null) pushEvents(0);
  }

  private void sample() {
    lag = System.nanoTime() - posted;
    Arrays.fill(totals, 0);
    ClajVars.relay.rooms.eachValue(counter);
    sampled.release();
  }

  private void count(ClajRoom room) {
    int i = types.getOrDefault(room.type, typeNames.size() - 1) * totalNames.length;
    totals[i]++;
    totals[i + 1] += room.clients();
    if (room.isPublic) totals[i + 2]++;
    if (room.isProtected) totals[i + 3]++;
  }

  private void pushMetrics(boolean sample) throws Exception {
    if (sample && !sampling) {
      sampling = true;
      posted = System.nanoTime();
      Core.app.post(sampler);
    }
    // If the main thread is stuck, the time already waited is sent instead, and the sample is taken next time
    boolean fresh = sample && sampled.tryAcquire(1, TimeUnit.SECONDS);
    if (fresh) sampling = false;
    encode(fresh, fresh ? lag : sample ? System.nanoTime() - posted : 0);
    metrics.push();
  }

  private void pushEvents(int interval) {
    hooks.drain(events.pending, interval);
    events.push();
  }

  private void encode(boolean fresh, long lag) throws IllegalAccessException {
    ClajRelay relay = ClajVars.relay;
    ClajStateSummary state = ClajStateSummary.now();
    Sample sample = new Sample(metrics.pending);
    long gcs = 0, gcTime = 0;
    for (GarbageCollectorMXBean gc : collectors) {
      gcs += gc.getCollectionCount();
      gcTime += gc.getCollectionTime();
    }

    sample.gauge("up", relay.isClosed() ? 0 : 1);
    sample.gauge("info", 1, "version", ClajVars.version.toString(), "java", state.javaVersion);
    for (int i=0; i<stats.length; i++) {
      double value = stats[i].getDouble(state);
      // Negative if unknown
      if (value >= 0) sample.gauge(statNames[i], value);
    }
    sample.gauge("max_rooms", ClajConfig.maxRooms.get());
    sample.gauge("max_connections", ClajConfig.maxConnections.get());
    sample.gauge("create_blocked", relay.blockCreate ? 1 : 0);
    sample.gauge("join_blocked", relay.blockJoin ? 1 : 0);
    sample.gauge("main_queue", ((ServerApplication)Core.app).waitingTasks());
    sample.gauge("main_lag_seconds", lag / 1e9);
    sample.gauge("threads", threads.getThreadCount());
    sample.counter("gc_total", gcs);
    sample.counter("gc_seconds_total", gcTime / 1e3);

    for (int i=0; fresh && i<totalNames.length; i++) {
      sample.open(totalNames[i], false);
      for (int t=0; t<typeNames.size(); t++) sample.point(totals[t * totalNames.length + i], "type", typeNames.get(t));
      sample.close();
    }
    hooks.encode(sample);
    sample.end();
  }

  @Override
  public String toString() {
    return (metrics == null ? "metrics: disabled" : metrics) + "\n" + (events == null ? "events: disabled" : events);
  }
}
