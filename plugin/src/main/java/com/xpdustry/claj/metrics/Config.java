package com.xpdustry.claj.metrics;

import arc.struct.OrderedMap;
import arc.util.serialization.Json;
import arc.util.serialization.Jval;


public final class Config {
  public boolean enabled = true;
  public String key = "", scheme = "Bearer", node = "";
  public int timeout = 5;
  public Metrics metrics = new Metrics();
  public Events events = new Events();

  public static class Endpoint {
    /** Overrides {@link Config#key}. */
    public String key;
    public String url = "";
    public int interval = 15, buffer = 256;

    boolean enabled() {
      return !url.isEmpty();
    }
  }

  public static final class Metrics extends Endpoint {
    public String[] types = {"Mindustry"};
  }

  public static final class Events extends Endpoint {
    public boolean identifiers;
    /** The first one matching a class is used. */
    public Binding[] bind = {new Binding()};
  }

  public static final class Binding {
    /** Regex of full class names. */
    public String classes = "com.xpdustry.claj.server.ClajEvents.*Event";
    /** Can use the groups of {@link #classes}. {@code null} to use the class name. */
    public String name;
    /** Paths of the values to send, by name. {@code null} to send all public fields. */
    public OrderedMap<String, String> fields;
    /** {@code 0} to use the ones of {@link Events}. */
    public int interval, buffer;
    public boolean count = true, send = true;
  }

  static Config load(String hjson) {
    Json json = new Json();
    json.setIgnoreUnknownFields(false);
    Config c = json.fromJson(Config.class, Jval.read(hjson).toString(Jval.Jformat.plain));
    boolean valid = c.timeout > 0 && c.metrics.interval > 0 && c.metrics.buffer > 0 &&
                    c.events.interval > 0 && c.events.buffer > 0;
    for (Binding b : c.events.bind) valid &= b.interval >= 0 && b.buffer >= 0;
    if (!valid) throw new IllegalArgumentException("'timeout', 'interval' and 'buffer' must be positive");
    return c;
  }
}
