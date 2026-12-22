package com.xpdustry.claj.metrics;

import arc.files.Fi;
import arc.util.CommandHandler;
import arc.util.Strings;

import com.xpdustry.claj.common.status.ClajVersion;
import com.xpdustry.claj.server.ClajVars;
import com.xpdustry.claj.server.plugin.Plugin;
import com.xpdustry.claj.server.plugin.PluginLogger;


public class Main implements Plugin {
  private final PluginLogger logger = getLogger();
  private Hooks hooks;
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
      hooks = new Hooks(config.events, hooks, logger);
      hooks.register();
      if (!force && !config.enabled) logger.info("Disabled in the config, nothing will be sent.");
      else if (config.metrics.enabled() || config.events.enabled()) exporter = new Exporter(config, hooks, logger);
      else logger.warn("No endpoint configured in '@', nothing will be sent.", file.path());
    } catch (Exception e) {
      logger.err("Failed to load '@', nothing will be sent: @", file.path(), Strings.getSimpleMessages(e));
    }
  }

  @Override
  public void registerCommands(CommandHandler handler) {
    handler.register("metrics", "[push|on|off|reload]", "Display or control the metrics exporter.", args -> {
      switch (args.length == 0 ? "" : args[0]) {
        case "" -> logger.info(exporter == null ? "Disabled." : exporter);
        case "push" -> {
          if (exporter == null) logger.err("Disabled, nothing to push.");
          else exporter.push();
        }
        case "on", "reload" -> {
          dispose();
          start(args[0].equals("on"));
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
    exporter.stop();
    exporter = null;
  }
}
