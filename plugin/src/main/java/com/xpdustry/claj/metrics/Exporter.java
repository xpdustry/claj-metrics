package com.xpdustry.claj.metrics;

import java.lang.management.*;
import java.net.MalformedURLException;
import java.util.*;
import java.util.concurrent.*;

import com.sun.management.OperatingSystemMXBean;

import arc.Core;
import arc.func.Cons;
import arc.util.UnsafeRunnable;
import arc.util.serialization.Jval;

import com.xpdustry.claj.common.status.ClajType;
import com.xpdustry.claj.server.*;
import com.xpdustry.claj.server.plugin.PluginLogger;

import static java.nio.charset.StandardCharsets.UTF_8;


/** Samples and pushes everything from its own thread. Only {@link #sample()} runs on the main one. */
final class Exporter {
  private static final RuntimeMXBean jvm = ManagementFactory.getRuntimeMXBean();
  private static final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
  private static final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
  private static final OperatingSystemMXBean os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
  private static final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
  private static final List<BufferPoolMXBean> pools = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);

  private final Hooks hooks;
  private final PluginLogger logger;
  private final Sink metrics, events;
  private final byte[] series;
  // Doesn't use a daemon thread, so the JVM waits for the last push
  private final ScheduledExecutorService executor =
    Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "CLaJ Metrics"));

  private final Map<ClajType, Integer> types = new HashMap<>();
  private final List<String> typeNames = new ArrayList<>();
  /** {@code rooms, clients, public, protected} for each type. Owned by the main thread until {@link #sampled}. */
  private final int[] totals;
  private final Cons<ClajRoom> counter = this::count;
  private final Runnable sampler = this::sample;
  private final Semaphore sampled = new Semaphore(0);
  private boolean sampling;
  private long posted, lag;

  Exporter(Config config, Hooks hooks, PluginLogger logger) throws MalformedURLException {
    this.hooks = hooks;
    this.logger = logger;

    series = (config.node.isEmpty() ? "claj" : "claj,node=" + escape(config.node)).getBytes(UTF_8);
    metrics = config.metrics.enabled() ?
      new Sink("metrics", "text/plain; charset=utf-8", "", "", config, config.metrics, null, logger) : null;
    Jval labels = Jval.newObject().put("job", "claj");
    if (!config.node.isEmpty()) labels.put("node", config.node);
    events = config.events.enabled() ?
      new Sink("events", "application/json", "{\"streams\":[{\"stream\":" + labels.toString(Jval.Jformat.plain) +
               ",\"values\":[", "]}]}", config, config.events, hooks, logger) : null;

    for (String name : config.metrics.types) {
      ClajType type = new ClajType(name);
      if (types.putIfAbsent(type, typeNames.size()) == null) typeNames.add(escape(type.type()));
    }
    types.put(null, typeNames.size());
    typeNames.add("none");
    typeNames.add("other");
    totals = new int[typeNames.size() * 4];

    if (metrics != null)
      executor.scheduleWithFixedDelay(guard(() -> pushMetrics(true)), 1, config.metrics.interval, TimeUnit.SECONDS);
    if (events == null) return;
    hooks.sending = true;
    hooks.intervals().forEach(i ->
      executor.scheduleWithFixedDelay(guard(() -> pushEvents(i)), 1, i, TimeUnit.SECONDS));
  }

  private static String escape(String tag) {
    return tag.replaceAll("[,= ]", "\\\\$0");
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

  private void pushAll(boolean sample) throws InterruptedException {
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
    int i = types.getOrDefault(room.type, typeNames.size() - 1) * 4;
    totals[i]++;
    totals[i + 1] += room.clients();
    if (room.isPublic) totals[i + 2]++;
    if (room.isProtected) totals[i + 3]++;
  }

  private void pushMetrics(boolean sample) throws InterruptedException {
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

  private void encode(boolean fresh, long lag) {
    Buf out = metrics.pending;
    ClajRelay relay = ClajVars.relay;
    long now = System.currentTimeMillis(), gcs = 0, gcTime = 0, direct = 0;
    for (GarbageCollectorMXBean gc : collectors) {
      gcs += gc.getCollectionCount();
      gcTime += gc.getCollectionTime();
    }
    for (BufferPoolMXBean pool : pools) direct += pool.getMemoryUsed();
    MemoryUsage heap = memory.getHeapMemoryUsage();

    out.put(series).put(" up=").put(relay.isClosed() ? 0 : 1).put('i');
    field("uptime_seconds", jvm.getUptime() / 1000);
    field("rooms", relay.rooms.size);
    field("rooms_max", ClajConfig.maxRooms.get());
    field("clients", relay.clientsInRooms());
    field("connections", relay.connections.size);
    field("connections_max", ClajConfig.maxConnections.get());
    field("create_blocked", relay.blockCreate ? 1 : 0);
    field("join_blocked", relay.blockJoin ? 1 : 0);
    field("main_tps", Core.graphics.getFramesPerSecond());
    field("main_queue", ((ServerApplication)Core.app).waitingTasks());
    field("main_lag_seconds", lag / 1e9);
    field("net_tps", relay.getFramesPerSecond());
    if (relay.networkSpeed != null) {
      field("sent_bytes_total", relay.networkSpeed.totalUpload());
      field("received_bytes_total", relay.networkSpeed.totalDownload());
      field("sent_packets_total", relay.packetCounter.totalUpload());
      field("received_packets_total", relay.packetCounter.totalDownload());
    }
    field("heap_used_bytes", heap.getUsed());
    field("heap_max_bytes", heap.getMax());
    field("nonheap_used_bytes", memory.getNonHeapMemoryUsage().getUsed());
    field("direct_used_bytes", direct);
    field("gc_total", gcs);
    field("gc_seconds_total", gcTime / 1e3);
    field("threads", threads.getThreadCount());
    field("cpu_process", os.getProcessCpuLoad());
    field("cpu_system", os.getSystemCpuLoad());
    field("disk_free_bytes", ClajVars.workingDirectory.file().getUsableSpace());
    end(now);

    out.put(series).put(",version=").put(ClajVars.version.toString()).put(",java=")
       .put(System.getProperty("java.version")).put(" info=1i");
    end(now);

    for (int i=0, t=0; fresh && t<typeNames.size(); t++) {
      out.put(series).put(",type=").put(typeNames.get(t)).put(" type_rooms=").put(totals[i++]).put('i');
      field("type_clients", totals[i++]);
      field("type_public", totals[i++]);
      field("type_protected", totals[i++]);
      end(now);
    }
    hooks.encode(out, series, now);
  }

  private void field(String name, long value) {
    metrics.pending.put(',').put(name).put('=').put(value).put('i');
  }

  private void field(String name, double value) {
    metrics.pending.put(',').put(name).put('=').put(value >= 0 ? Double.toString(value) : "0");
  }

  private void end(long now) {
    metrics.pending.put(' ').put(now).put("000000\n");
  }

  @Override
  public String toString() {
    return (metrics == null ? "metrics: disabled" : metrics) + "\n" + (events == null ? "events: disabled" : events);
  }
}
