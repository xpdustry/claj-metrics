package com.xpdustry.claj.metrics;

import java.util.Locale;

import arc.files.Fi;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.CommandHandler;
import arc.util.Strings;
import arc.util.Structs;

import com.xpdustry.claj.common.status.ClajVersion;
import com.xpdustry.claj.server.ClajEvents;
import com.xpdustry.claj.server.ClajVars;
import com.xpdustry.claj.server.plugin.Plugin;
import com.xpdustry.claj.server.plugin.PluginLogger;
import com.xpdustry.claj.server.plugin.Plugins.LoadedPlugin;


public class Main implements Plugin {
  private final PluginLogger logger = getLogger();
  private final ObjectMap<Class<?>, Hook> hooks = new ObjectMap<>();
  private Exporter exporter;

  @Override
  public void init() {
    start(false);
  }

  private void start(boolean force) {
    // 'minClajVersion' is inverted in CLaJ 2.4.5
    if (ClajVars.version.compareTo(ClajVersion.of(2, 4, 5)) < 0) {
      logger.err("CLaJ 2.4.5 or newer is required, nothing will be sent.");
      return;
    }

    Fi file = getConfigFolder().child("config.hjson");
    // Never let a config error stop the server
    try {
      if (!file.exists()) file.write(Main.class.getResourceAsStream("config.hjson"), false);
      Config config = Config.load(file.readString());
      if (!force && !config.enabled) logger.info("Disabled in the config, nothing will be sent.");
      else if (config.metrics.isEmpty() && config.events.isEmpty())
        logger.warn("No endpoint configured in '@', nothing will be sent.", file.path());
      else exporter = new Exporter(config, bind(config), logger);
    } catch (Exception e) {
      hooks.each((_, h) -> h.unbind());
      logger.err("Failed to load '@', nothing will be sent: @", file.path(), Strings.getSimpleMessages(e));
    }
  }

  /** Finds the events of the server and the plugins matching the config. */
  private Seq<Hook> bind(Config config) {
    Seq<Hook> bound = new Seq<>();
    for (Class<?> c : ClajEvents.class.getClasses()) bind(c.getName(), c.getClassLoader(), config, bound);
    for (LoadedPlugin p : ClajVars.plugins.list()) {
      if (p.main == null) continue;
      int root = p.root.path().length();
      p.root.walk(f -> {
        if (f.extEquals("class")) bind(f.path().substring(root).replaceAll("^/|\\.class$", "").replace('/', '.'),
                                       p.loader, config, bound);
      });
    }
    logger.info("Tracking @ events: @.", bound.size, bound.toString(", ", h -> h.name));
    return bound;
  }

  private void bind(String className, ClassLoader loader, Config config, Seq<Hook> bound) {
    Config.Binding binding = Structs.find(config.bind, b -> b.matcher(className).matches());
    if (binding == null) return;
    try {
      Class<?> type = Class.forName(className, false, loader);
      String name = snake(binding.name == null ? type.getSimpleName().replaceAll("Event$", "") :
                          binding.matcher(className).replaceFirst(binding.name));
      if (bound.contains(h -> h.name.equals(name))) {
        logger.err("Event '@' has the same name as another one, skipping. Rename it in the config.", className);
        return;
      }
      Hook hook = hooks.get(type, () -> new Hook(type));
      hook.bind(name, config, binding, logger);
      bound.add(hook);
    } catch (ClassNotFoundException | LinkageError e) { logger.err("Unable to load event '@': @", className, e); }
  }

  static String snake(String name) {
    return name.replaceAll("(?<=[a-z0-9])[A-Z]", "_$0").toLowerCase(Locale.ROOT);
  }

  @Override
  public void registerCommands(CommandHandler handler) {
    handler.register("metrics", "[push|on|off|reload]", "Display or control the metrics exporter.", args -> {
      String arg = args.length == 0 ? "" : args[0];
      switch (arg) {
        case "", "push" -> {
          if (exporter == null) {
            logger.info("Disabled.");
            return;
          }
          if (!arg.isEmpty()) exporter.push();
          exporter.print();
        }
        case "on", "reload" -> {
          dispose();
          start(arg.equals("on"));
        }
        case "off" -> {
          dispose();
          logger.info("Disabled until 'metrics on', 'metrics reload' or a restart.");
        }
        default -> logger.err("Invalid argument. Must be 'push', 'on', 'off' or 'reload'.");
      }
    });
  }

  @Override
  public void dispose() {
    if (exporter == null) return;
    hooks.each((_, h) -> h.unbind());
    exporter.stop();
    exporter = null;
  }
}
