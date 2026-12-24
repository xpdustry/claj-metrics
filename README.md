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
| `claj_info` | `version`, `java_version` | Always `1` |
| `claj_config` | `name` | Numbers and booleans of the CLaJ config matching the regex `settings`, like `name="max-rooms"` |
| `claj_events_total` | `event`, and `reason`, `rate_limited` or `still_available` | Every event, even dropped or with `send: false` |
| `claj_events_dropped_total` | `event` | Events never sent, because the queue was full or the endpoint refused them |

Fields of CLaJ's `ClajStateSummary` matching the regex `stats` are also sent, with their name in snake case: `mainTps`
is `main_tps` in the regex and `claj_main_tps` once sent. Booleans are sent as `0` or `1`, texts as labels of
`claj_info`, and negative values are skipped.

A node is properly stopped if `claj_events_total{event="server_stopping"}` is not `0`. If it crashed, there is just no more
data: `time() - timestamp(claj_uptime) > 60`.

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

- If the endpoint is down, events wait in their queue. New ones are dropped when it's full. The last
  `samples` metrics pushes are also kept, which is one hour by default.
- The first public enum or boolean field of the class is also a label of `claj_events_total`.
- Use a path to send what is hidden by default, like `connection.saddress` or `room.sid`.
- `metrics reload` applies any change, and the found events are displayed.


## Endpoint example
[`claj.alloy`](deploy/claj.alloy) is a config for [Grafana Alloy](https://grafana.com/docs/alloy/latest/). It checks the key
of the node, forces the `node` label with its name, so a node can't write as another one, then sends metrics to Mimir and
events to Loki. The same can be done with any OpenTelemetry Collector.

If Mimir and Loki are multi-tenant, which is their default, add `headers = {"X-Scope-OrgID" = "claj"}` to both `client`
blocks. It must be behind an HTTPS reverse proxy, as keys are sent as is. To add a node, run
`htpasswd -B claj.htpasswd <node>`, and give `<node>:<password>` to its owner as `key`.

## Dashboards
Some [Grafana](https://grafana.com/docs/grafana/latest/) dashboards are in [`deploy/grafana`](deploy/grafana). They need
the `node` label set by the config above.

| Dashboard | |
|---|---|
| [`global.json`](deploy/grafana/global.json) | Private: all nodes, with their load, traffic, rooms by type, disconnections, starts and stops |
| [`node.json`](deploy/grafana/node.json) | Private: everything about one node, with its events, closed rooms and config |
| [`public.json`](deploy/grafana/public.json) | Public status page: status, availability, load, space left, version and history of all nodes. Click on one to see its details |
| [`public-node.json`](deploy/grafana/public-node.json) | Public details of one node, with its limits for the rooms |

To add one, go to `Dashboards > New > Import`, then choose the Prometheus (or Mimir) and Loki data sources.

A node is seen as online if it sent something in the last minute, so `interval` must be lower than that, and shorter
outages are not visible. The space left and the limits come from `settings`, they are `-` if not sent.

### Publish the status page
`Share externally` doesn't support variables, so it can't be used for the details of a node. Use the anonymous access, with
its own organization:
1. In Grafana, create an organization, like `Public`. Only add a Prometheus data source and the two public dashboards.
2. Add this to the config of Grafana:
```ini
[auth.anonymous]
enabled = true
org_name = Public
org_role = Viewer
```

Visitors can run any query on the data sources of this organization, not only the ones of the dashboards. So never add Loki
to it, and if Mimir also stores something else, send the metrics of CLaJ to their own tenant.

## Build
`./gradlew build`. The plugin will be at `plugin/build/libs/claj-metrics-plugin.jar`. <br>
`./gradlew dockerZip` for the mirror, at `server/build/dockerZip/claj-metrics.zip`.
