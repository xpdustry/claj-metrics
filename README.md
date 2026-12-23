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
metrics: "http://host:4318/v1/metrics"
events: "http://host:4318/v1/logs"
key: "node:secret"
```
Keep the quotes around the urls, as `//` starts a comment.

Stats are sent as metrics and events as logs, with [OTLP/HTTP](https://opentelemetry.io/docs/specs/otlp/) in JSON. Leave
an url empty to not send it.

| Endpoint | `metrics` | `events` |
|---|---|---|
| OpenTelemetry Collector, Grafana Alloy | `http://host:4318/v1/metrics` | `http://host:4318/v1/logs` |
| Mimir, Loki | `http://host:8080/otlp/v1/metrics` | `http://host:3100/otlp/v1/logs` |

VictoriaMetrics and VictoriaLogs don't accept JSON, so they need a collector in front of them.

- `key` is used for basic authentication if it's a `name:secret`, else as a bearer token. Use `headers` for the rest,
  like a tenant.
- If the endpoint doesn't deduce the node from its key, set `node`. It's sent as the `service.instance.id` attribute.
- By default, client IPs are not sent and room ids are replaced by a hash, because a room id is enough to join a room
  without password.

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
| `claj_type_rooms`, `claj_type_clients`, `claj_type_public`, `claj_type_protected` | `type` | Types not in `types` are grouped as `other`. Clients exclude hosts |
| `claj_main_lag_seconds`, `claj_main_queue` | | Best indicators of the load, with `claj_main_tps`. The lag is not measured above one second |
| `claj_gc_total`, `claj_gc_seconds_total` | `name` | For each garbage collector |
| `claj_threads` | | |
| `claj_events_total` | `event`, and `reason`, `rate_limited` or `still_available` | Every event, even dropped or with `send: false` |
| `claj_events_dropped_total` | `event` | Events never sent, because the queue was full or the endpoint refused them |

All numbers of CLaJ's `ClajStateSummary` are also sent, with the name of the field in snake case: `mainTps` is
`claj_main_tps`. Units are the ones of the class, and unknown values are skipped.

### Events
Events are found by reflection, in `ClajEvents` and all plugins, with the entries of `bind`. By default, only the ones of
`ClajEvents` are tracked, so events of other plugins are never sent.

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
    queue: 100
  }
  {
    classes: "com.xpdustry.claj.server.ClajEvents.*Event"
  }
]
```

| Property | Default | |
|---|---|---|
| `classes` | | Regex of the full class names. Only the first entry matching a class is used |
| `name` | Class name | Can use the groups of the regex. Always in snake case, `RoomClosedEvent` is `room_closed` |
| `fields` | All public fields | Names and paths of the values, made of public fields and methods without argument |
| `interval` | `interval` | Seconds between two pushes |
| `queue` | `queue` | Max waiting events of each class |
| `send` | `true` | `false` to only count the events in the metrics |

- If the endpoint is down, events wait in their queue. New ones are dropped when it's full. The last 240 metrics
  pushes are also kept, which is one hour by default.
- The first public enum or boolean field of the class is also a label of `claj_events_total`.
- Use a path to send what is hidden by default, like `connection.saddress` or `room.sid`.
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
