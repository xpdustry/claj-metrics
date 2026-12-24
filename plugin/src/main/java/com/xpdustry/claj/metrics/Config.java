package com.xpdustry.claj.metrics;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import arc.struct.OrderedMap;
import arc.util.serialization.Json;
import arc.util.serialization.Jval;


public final class Config {
  public boolean enabled = true;
  /** Full OTLP/HTTP urls. Empty to disable. */
  public String metrics = "", events = "";
  /** {@code name:secret} or a token. */
  public String key = "", node = "";
  public OrderedMap<String, String> headers = new OrderedMap<>();
  /** In seconds. */
  public int timeout = 5, interval = 15;
  /** Max waiting events of each class, and max waiting metrics pushes. */
  public int queue = 8192, samples = 240;
  /** Regexes of the state and CLaJ config fields to send. */
  public String stats = ".*", settings = ".*";
  /** The first one matching a class is used. */
  public Binding[] bind = {};

  public static final class Binding {
    /** Regex of full class names. */
    public String classes = "";
    /** Can use the groups of {@link #classes}. {@code null} to use the class name. */
    public String name;
    /** Paths of the values to send, by name. {@code null} to send all public fields. */
    public OrderedMap<String, String> fields;
    /** {@code 0} to use the ones of {@link Config}. */
    public int interval, queue;
    public boolean send = true;
    private transient Pattern pattern;

    Matcher matcher(String className) {
      if (pattern == null) pattern = Pattern.compile(classes);
      return pattern.matcher(className);
    }
  }

  static Config load(String hjson) {
    Json json = new Json();
    json.setIgnoreUnknownFields(false);
    return json.fromJson(Config.class, Jval.read(hjson).toString(Jval.Jformat.plain));
  }
}
