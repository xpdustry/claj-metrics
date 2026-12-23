package com.xpdustry.claj.metrics;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

import arc.struct.Seq;
import arc.util.Reflect;

import com.xpdustry.claj.common.status.ClajType;
import com.xpdustry.claj.metrics.Hooks.Queue;
import com.xpdustry.claj.server.ClajConnection;
import com.xpdustry.claj.server.ClajRoom;


/** Counts and formats an event class. */
final class Hook {
  /** Around the time of a log record. */
  static final String prefix = "{\"timeUnixNano\":\"";
  static final String infix = "\",\"severityNumber\":9,\"body\":{\"stringValue\":\"";

  final Class<?> type;
  final String name;
  final Queue queue;
  private final Hooks hooks;
  private final Seq<String> keys = new Seq<>(), ipKeys = new Seq<>();
  private final Seq<Getter> getters = new Seq<>();
  /** The first public enum or boolean field, used as label of the counter. */
  private Field label;
  String labelKey;
  final String[] values;
  /** One for each value, then one for the events without value. */
  final AtomicLongArray counts;
  final AtomicLong dropped;
  private boolean failed;

  /** @param old the hook to continue the counters of, can be {@code null}. */
  Hook(Class<?> type, String name, Queue queue, Hooks hooks, Hook old) {
    this.type = type;
    this.name = name;
    this.queue = queue;
    this.hooks = hooks;

    for (Field f : type.getFields()) {
      if (Modifier.isStatic(f.getModifiers())) continue;
      String key = Hooks.snake(f.getName());
      if (queue.config.fields == null) add(key, f.getName());
      if (label != null || !f.getType().isEnum() && f.getType() != boolean.class) continue;
      label = f;
      label.setAccessible(true);
      labelKey = key;
    }
    if (queue.config.fields != null) queue.config.fields.each(this::add);

    if (label == null) values = new String[0];
    else if (label.getType() == boolean.class) values = new String[] {"false", "true"};
    else values = Seq.with(label.getType().getEnumConstants()).map(v -> ((Enum<?>)v).name()).toArray(String.class);
    boolean reuse = old != null && old.type == type;
    counts = reuse ? old.counts : new AtomicLongArray(values.length + 1);
    dropped = reuse ? old.dropped : new AtomicLong();
  }

  private void add(String key, String path) {
    if (!key.matches("\\w+")) {
      hooks.logger.err("Invalid field name '@' for event '@', skipping.", key, name);
      return;
    }
    try {
      getters.add(new Getter(type, path));
      keys.add(key);
      ipKeys.add(key + "_ip");
    } catch (ReflectiveOperationException | RuntimeException e) {
      hooks.logger.err("Field '@' of event '@' not found, skipping: @", path, name, e);
    }
  }

  void get(Object event) {
    if (queue.config.count) counts.getAndIncrement(valueOf(event));
    if (hooks.sending && queue.config.send) format(event);
  }

  private int valueOf(Object event) {
    Object v = label == null ? null : Reflect.get(event, label);
    if (v == null) return values.length;
    return v instanceof Enum<?> e ? e.ordinal() : (boolean)v ? 1 : 0;
  }

  private void format(Object event) {
    long now = System.currentTimeMillis() * 1_000_000;
    Buf out = queue.front;
    synchronized (queue) {
      if (out.len >= queue.max) {
        dropped.getAndIncrement();
        return;
      }
      queue.last = Math.max(queue.last + 1, now);
      out.put(prefix).put(queue.last).put(infix).put(name).put("\"},\"attributes\":[").attribute("event", name);
      for (int i=0; i<keys.size; i++) {
        int start = out.len;
        // A method of the path can fail, and an exception here would stop the server
        try { write(out, i, event); }
        catch (Throwable t) {
          out.len = start;
          if (!failed)
            hooks.logger.err("Unable to read '@' of event '@', next errors will be hidden: @", keys.get(i), name, t);
          failed = true;
        }
      }
      out.put("]},\n");
    }
  }

  /** Null values and unknown types are skipped. */
  private void write(Buf out, int field, Object event) throws Throwable {
    String key = keys.get(field);
    Getter getter = getters.get(field);
    Object parent = getter.parent(event);
    if (parent == null) return;
    if (getter.isInteger) {
      out.put(',').attribute(key, getter.getLong(parent));
      return;
    }

    Object value = getter.get(parent);
    if (value instanceof ClajConnection con) {
      out.put(',').attribute(key, con.sid);
      if (hooks.identifiers) out.put(',').attribute(ipKeys.get(field), con.saddress);
    } else if (value instanceof ClajRoom room) {
      if (hooks.identifiers) out.put(',').attribute(key, room.sid);
      else out.put(',').attribute(key, Long.hashCode(room.id) & 0xffffffffL);
    } else if (value instanceof String || value instanceof Enum || value instanceof Boolean ||
               value instanceof Number || value instanceof ClajType)
      out.put(',').attribute(key, value.toString());
  }
}
