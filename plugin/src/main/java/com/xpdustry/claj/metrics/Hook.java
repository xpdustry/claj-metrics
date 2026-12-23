package com.xpdustry.claj.metrics;

import java.lang.reflect.*;
import java.util.Arrays;

import arc.Events;
import arc.func.Cons;
import arc.struct.OrderedMap;
import arc.struct.Seq;
import arc.util.*;

import com.xpdustry.claj.server.ClajConnection;
import com.xpdustry.claj.server.ClajRoom;
import com.xpdustry.claj.server.plugin.PluginLogger;


/** Counts and queues the events of a class, from any thread. Kept by reloads, as removing an arc listener is unsafe. */
final class Hook implements Cons<Object> {
  volatile String name;
  volatile long dropped;
  int interval;
  /** Name and values of the first enum or boolean field, used to split the count. The last value is {@code null}. */
  final String label;
  final Object[] values;

  private final Class<?> type;
  private final Field field;
  private final long[] counts;
  private long count;
  private final Seq<String> keys = new Seq<>();
  private final Seq<Member[]> paths = new Seq<>();
  private Seq<String[]> queue = new Seq<>();
  private int max;

  @SuppressWarnings("unchecked")
  Hook(Class<?> type) {
    this.type = type;
    field = Structs.find(type.getFields(), f -> f.getType().isEnum() || f.getType() == boolean.class);
    label = field == null ? null : Main.snake(field.getName());
    values = field == null ? new Object[1] : field.getType().isEnum() ?
      Arrays.copyOf(field.getType().getEnumConstants(), field.getType().getEnumConstants().length + 1, Object[].class) :
      new Object[] {false, true, null};
    counts = new long[values.length];
    if (field != null) field.setAccessible(true);
    Events.on((Class<Object>)type, this);
  }

  synchronized void bind(String name, Config config, Config.Binding binding, PluginLogger logger) {
    this.name = name;
    interval = binding.interval > 0 ? binding.interval : config.interval;
    max = !binding.send || config.events.isEmpty() ? 0 : binding.queue > 0 ? binding.queue : config.queue;
    keys.clear();
    paths.clear();

    OrderedMap<String, String> fields = binding.fields;
    if (fields == null) {
      fields = new OrderedMap<>();
      for (Field f : type.getFields()) {
        if (!Modifier.isStatic(f.getModifiers())) fields.put(Main.snake(f.getName()), f.getName());
      }
    }
    fields.each((key, path) -> {
      try {
        paths.add(resolve(path.split("\\.")));
        keys.add(key);
      } catch (ReflectiveOperationException | RuntimeException e) {
        logger.err("No '@' in event '@', skipping: @", path, name, e);
      }
    });
  }

  /** Events are still counted. */
  synchronized void unbind() {
    max = 0;
  }

  private Member[] resolve(String[] names) throws ReflectiveOperationException {
    Member[] path = new Member[names.length];
    Class<?> owner = type;
    for (int i=0; i<names.length; i++) {
      if (names[i].endsWith("()")) {
        Method m = owner.getMethod(names[i].substring(0, names[i].length() - 2));
        owner = m.getReturnType();
        path[i] = m;
      } else {
        Field f = owner.getField(names[i]);
        owner = f.getType();
        path[i] = f;
      }
      ((AccessibleObject)path[i]).setAccessible(true);
    }
    return path;
  }

  /** An event is its time, then its keys and values. Rooms are mutable, so values must be read now. */
  @Override
  public synchronized void get(Object event) {
    count++;
    Object value = field == null ? null : Reflect.get(event, field);
    counts[value == null ? values.length - 1 : value instanceof Enum<?> e ? e.ordinal() : (boolean)value ? 1 : 0]++;
    if (max == 0) return;
    if (queue.size >= max) {
      dropped++;
      return;
    }

    String[] out = new String[paths.size * 2 + 3];
    // Loki drops same events having the same time, so the count is used as nanoseconds
    out[0] = Long.toString(Time.millis() * 1_000_000 + count % 1_000_000);
    out[1] = "event";
    out[2] = name;
    for (int i=0; i<paths.size; i++) {
      out[i * 2 + 3] = keys.get(i);
      out[i * 2 + 4] = read(event, paths.get(i));
    }
    queue.add(out);
  }

  private static String read(Object o, Member[] path) {
    try {
      for (Member m : path) {
        if (o == null) return null;
        o = m instanceof Field f ? f.get(o) : ((Method)m).invoke(o);
      }
      if (o instanceof ClajConnection c) return c.sid;
      // The real id is enough to join the room
      if (o instanceof ClajRoom r) return Integer.toHexString(Long.hashCode(r.id));
      return o == null ? null : o.toString();
    // An exception here would stop the server
    } catch (Exception e) { return Strings.getSimpleMessage(e); }
  }

  synchronized long[] counts() {
    return counts.clone();
  }

  synchronized Seq<String[]> take() {
    Seq<String[]> events = queue;
    queue = new Seq<>();
    return events;
  }

  /** Puts back the taken events, or drops them. */
  synchronized void restore(Seq<String[]> events, boolean keep) {
    if (!keep) {
      dropped += events.size;
      return;
    }
    queue = events.addAll(queue);
    dropped += Math.max(queue.size - max, 0);
    queue.truncate(max);
  }
}
