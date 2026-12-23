package com.xpdustry.claj.metrics;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.zip.ZipFile;

import arc.Events;
import arc.files.Fi;
import arc.func.Cons;
import arc.struct.Seq;
import arc.util.Structs;

import com.xpdustry.claj.server.ClajVars;
import com.xpdustry.claj.server.plugin.PluginLogger;
import com.xpdustry.claj.server.plugin.Plugins.LoadedPlugin;

import static java.nio.charset.StandardCharsets.ISO_8859_1;


/** Counts and formats the events matching the bindings of a config. Events can come from any thread. */
final class Hooks {
  /** Position of the event name in a log record, after its length. */
  private static final int nameOffset = Buf.header + 9 + 2 + Buf.header + 2;
  /** Registered once and redirected to the current hooks, as removing an arc event while it's fired is unsafe. */
  private static final Map<Class<?>, Listener> listeners = new HashMap<>();

  volatile boolean sending;
  final boolean identifiers;
  final PluginLogger logger;
  private final Queue[] queues;
  // Not an arc map, because it's iterated by several threads
  private final Map<String, Hook> hooks = new LinkedHashMap<>();

  /** @param previous the hooks to continue the counters of, can be {@code null}. */
  Hooks(Config.Events config, Hooks previous, PluginLogger logger) throws Exception {
    this.logger = logger;
    identifiers = config.identifiers;
    queues = Arrays.stream(config.bind).map(b -> new Queue(b, config)).toArray(Queue[]::new);
    scan(new File(ClajVars.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
         ClajVars.class.getClassLoader(), previous);
    for (LoadedPlugin p : ClajVars.plugins.list()) {
      if (p.main != null) scan(p.file.file(), p.loader, previous);
    }
    logger.info("Tracking @ events: @.", hooks.size(), String.join(", ", hooks.keySet()));
  }

  private void scan(File file, ClassLoader loader, Hooks previous) throws IOException {
    Seq<String> paths = new Seq<>();
    if (file.isDirectory()) {
      Fi root = new Fi(file);
      root.walk(f -> paths.add(f.absolutePath().substring(root.absolutePath().length() + 1)));
    } else try (ZipFile zip = new ZipFile(file)) { zip.stream().forEach(e -> paths.add(e.getName())); }

    for (String path : paths) {
      if (!path.endsWith(".class")) continue;
      String className = path.substring(0, path.length() - 6).replace('/', '.');
      Queue queue = Structs.find(queues, q -> q.classes.matcher(className).matches());
      if (queue == null || !queue.config.count && !queue.config.send) continue;
      try {
        Class<?> type = Class.forName(className, false, loader);
        if (!type.isEnum() && !Modifier.isAbstract(type.getModifiers())) bind(type, queue, previous);
      } catch (ClassNotFoundException | LinkageError e) { logger.err("Unable to load event '@': @", className, e); }
    }
  }

  private void bind(Class<?> type, Queue queue, Hooks previous) {
    Matcher matcher = queue.classes.matcher(type.getName());
    String name = snake(queue.config.name == null ? type.getSimpleName().replaceAll("Event$", "") :
                        matcher.replaceFirst(queue.config.name));
    Hook old = hooks.get(name);
    if (!name.matches("\\w{1,127}")) logger.err("Invalid name '@' for event '@', skipping.", name, type.getName());
    else if (old == null) hooks.put(name,
      new Hook(type, name, queue, this, previous == null ? null : previous.hooks.get(name)));
    else logger.err("Event '@' has the same name as '@', skipping. Rename it in the config.", type.getName(),
                    old.type.getName());
  }

  static String snake(String name) {
    return name.replaceAll("(?<=[a-z0-9])[A-Z]", "_$0").toLowerCase(Locale.ROOT);
  }

  /** Replaces the previous hooks. */
  @SuppressWarnings("unchecked")
  void register() {
    Map<Class<?>, Hook> types = new HashMap<>();
    for (Hook h : hooks.values()) {
      types.put(h.type, h);
      if (listeners.containsKey(h.type)) continue;
      Listener listener = new Listener();
      listeners.put(h.type, listener);
      Events.on((Class<Object>)h.type, listener);
    }
    listeners.forEach((type, listener) -> listener.hook = types.get(type));
  }

  IntStream intervals() {
    return Arrays.stream(queues).mapToInt(q -> q.interval).distinct();
  }

  /**
   * The first bindings are written last, as the sink drops from the start.
   * @param interval of the queues to drain, or {@code 0} for all.
   */
  void drain(Buf out, int interval) {
    for (int i=queues.length-1; i>=0; i--) {
      Queue q = queues[i];
      if (interval != 0 && interval != q.interval) continue;
      synchronized (q) {
        out.put(q.front.data, q.front.len);
        q.front.len = 0;
      }
    }
  }

  /** Counts the log record at this position as dropped. */
  void dropped(byte[] data, int record) {
    int name = record + nameOffset;
    hooks.get(new String(data, name, data[name - 1], ISO_8859_1)).dropped.getAndIncrement();
  }

  void encode(Sample sample) {
    sample.open("events_total", true);
    for (Hook h : hooks.values()) {
      if (!h.queue.config.count) continue;
      int n = h.values.length;
      for (int i=0; i<n; i++) sample.point(h.counts.get(i), "event", h.name, h.labelKey, h.values[i]);
      if (n == 0 || h.counts.get(n) > 0) sample.point(h.counts.get(n), "event", h.name);
    }
    sample.close().open("events_dropped_total", true);
    for (Hook h : hooks.values()) sample.point(h.dropped.get(), "event", h.name);
    sample.close();
  }


  private static final class Listener implements Cons<Object> {
    volatile Hook hook;

    @Override
    public void get(Object event) {
      Hook h = hook;
      if (h != null) h.get(event);
    }
  }


  /** Formatted events of a binding, waiting to be sent. */
  static final class Queue {
    final Config.Binding config;
    final Pattern classes;
    final int interval, max;
    final Buf front = new Buf();
    /** In ns. Always increasing, as Loki drops same events having the same time. */
    long last;

    Queue(Config.Binding config, Config.Events defaults) {
      this.config = config;
      classes = Pattern.compile(config.classes);
      interval = config.interval == 0 ? defaults.interval : config.interval;
      max = (config.buffer == 0 ? defaults.buffer : config.buffer) << 10;
    }
  }
}
