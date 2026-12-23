# CLaJ Metrics
Monitors all CLaJ nodes in a single place.

- [`plugin/`](plugin): CLaJ plugin pushing the stats and events of a node to any OpenTelemetry endpoint.
- [`deploy/`](deploy): example of endpoint identifying each node by its key, with Grafana Alloy.
- [`server/`](server): mirror of the public CLaJ nodes list and redirection to the report form.
  Data available at: https://claj.xpdustry.com/nodes


## Plugin
Requires CLaJ `2.4.5` or newer.

1. Put `claj-metrics-plugin.jar` in the `plugins/` directory of the node and start it.
2. Edit `plugins/claj-metrics/config.hjson`.
3. Run `metrics reload`.

```hjson
url: "https://metrics.example.com"
key: "node:secret"
```
Keep the quotes around the url, as `//` starts a comment.

Everything is sent with [OTLP/HTTP](https://opentelemetry.io/docs/specs/otlp/) in protobuf: stats as metrics, to
`/v1/metrics`, and events as logs, to `/v1/logs`. Each one can be disabled with its `enabled` property, or sent to its own
`url` with its own `key`. Use `headers` if the endpoint needs others, like a tenant or an API key.

| Endpoint | `url` |
|---|---|
| OpenTelemetry Collector, Grafana Alloy | `http://host:4318` |
| Mimir | `metrics.url`: `http://host:8080/otlp/v1/metrics` |
| Loki | `events.url`: `http://host:3100/otlp/v1/logs` |
| VictoriaMetrics | `metrics.url`: `http://host:8428/opentelemetry/v1/metrics` |
| VictoriaLogs | `events.url`: `http://host:9428/insert/opentelemetry/v1/logs` |

If the endpoint doesn't deduce the node from its key, set `node`. It's sent as the `service.instance.id` attribute.

By default, client IPs are not sent and room ids are replaced by a hash, because a room id is enough to join a room
without password. Set `events.identifiers` to `true` to send them.

### Commands
| Command | |
|---|---|
| `metrics` | Displays the state of the exporter |
| `metrics push` | Pushes now, without waiting for the interval, and displays the result |
| `metrics off` | Pushes one last time then stops. Events are still counted, but not sent one by one |
| `metrics on` | Starts again, even with `enabled: false` in the config |
| `metrics reload` | Reloads the config, and follows its `enabled` property |

`on` and `off` are not saved in the config.

### Metrics
| Name | Labels | |
|---|---|---|
| `claj_up` | | `0` when the node was properly stopped, no data if it crashed or after `metrics off` |
| `claj_info` | `version`, `java` | Always `1` |
| `claj_max_rooms`, `claj_max_connections` | | `0` means no limit |
| `claj_create_blocked`, `claj_join_blocked` | | `1` if blocked with the `state` command |
| `claj_type_rooms`, `claj_type_clients`, `claj_type_public`, `claj_type_protected` | `type` | Types not in `metrics.types` are grouped as `other`. Clients exclude hosts |
| `claj_events_total` | `event`, and `reason`, `rate_limited` or `still_available` | Every event, even dropped or with `send: false` |
| `claj_events_dropped_total` | `event` | Events never sent, because the buffer was full or the endpoint refused them |
| `claj_main_lag_seconds`, `claj_main_queue` | | Best indicators of the load, with `claj_main_tps` |
| `claj_gc_total`, `claj_gc_seconds_total`, `claj_threads` | | |

All numbers of CLaJ's `ClajStateSummary` are also sent, with the name of the field in snake case: `mainTps` is
`claj_main_tps`. Units are the ones of the class, and unknown values are skipped.

### Events
Events are found by reflection, in the server and all plugins, with the entries of `events.bind`. By default, only the
ones of `ClajEvents` are tracked, so events of other plugins are never sent.

```hjson
bind: [
  {
    classes: "com.example.MyEvents.(Vote|Kick)Event"
    name: "my_$1"
    fields: {
      player: player.name()
      score: score
    }
    interval: 60
    buffer: 32
  }
  {
    classes: "com.xpdustry.claj.server.ClajEvents.*Event"
  }
]
```

| Property | Default | |
|---|---|---|
| `classes` | The ones of `ClajEvents` | Regex of the full class names. Only the first entry matching a class is used |
| `name` | Class name | Can use the groups of the regex. Always in snake case, `RoomClosedEvent` is `room_closed` |
| `fields` | All public fields | Names and paths of the values, made of public fields and methods without argument |
| `interval` | `events.interval` | Seconds between two pushes |
| `buffer` | `events.buffer` | Max size of the queue between two pushes, in KB. Shared by all classes of the entry |
| `count` | `true` | Whether to count the events in the metrics |
| `send` | `true` | Whether to send the events one by one |

- With `count` and `send` to `false`, the classes are not tracked at all.
- If the endpoint is down for too long, the oldest pushes are dropped first, then the last entries of each one.
- Values can be a connection, a room, a CLaJ type, a string, a number, a boolean or an enum. Others are skipped.
- The first public enum or boolean field of the class is also a label of `claj_events_total`.
- `metrics reload` applies any change, and the found events are displayed.


## Endpoint example
[`claj.alloy`](deploy/claj.alloy) is a config for [Grafana Alloy](https://grafana.com/docs/alloy/latest/). It checks the key
of the node, forces the `node` label with its name, so a node can't write as another one, then sends metrics to Mimir and
events to Loki. The same can be done with any OpenTelemetry Collector.

If Mimir and Loki are multi-tenant, which is their default, add `headers = {"X-Scope-OrgID" = "claj"}` to both `client`
blocks. It must be behind an HTTPS reverse proxy, as keys are sent as is. To add a node, run `htpasswd -B claj.htpasswd <node>`,
and give `<node>:<password>` to its owner as `key`.


## Build
`./gradlew build`. The plugin will be at `plugin/build/libs/claj-metrics-plugin.jar`. <br>
`./gradlew dockerZip` for the mirror, at `server/build/dockerZip/claj-metrics.zip`.
