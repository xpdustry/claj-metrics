# CLaJ Metrics
Monitors all CLaJ nodes in a single place.

- [`plugin/`](plugin): CLaJ plugin pushing the stats and events of a node to an endpoint.
- [`deploy/`](deploy): the endpoint, which identifies each node by its API key.
- [`server/`](server): mirror of the public CLaJ nodes list and redirection to the report form.
  Data available at: https://claj.xpdustry.com/nodes


## Plugin
Requires CLaJ `2.4.5` or newer.

1. Put `claj-metrics-plugin.jar` in the `plugins/` directory of the node and start it.
2. Edit `plugins/claj-metrics/config.hjson`.
3. Run `metrics reload`.

```hjson
key: "the key of the node"
metrics: {
  url: "https://metrics.example.com/write"
}
events: {
  url: "https://metrics.example.com/loki/api/v1/push"
}
```
Keep the quotes around urls, as `//` starts a comment.

Metrics use the InfluxDB line protocol and events the Loki push API, so any compatible endpoint works.
`metrics` and `events` can have their own `key`. For Grafana Cloud, keys are `<instance id>:<token>` and `node` must be set.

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
| `claj_uptime_seconds` | | |
| `claj_rooms`, `claj_clients`, `claj_connections` | | Clients include room hosts |
| `claj_rooms_max`, `claj_connections_max` | | `0` means no limit |
| `claj_create_blocked`, `claj_join_blocked` | | `1` if blocked with the `state` command |
| `claj_type_rooms`, `claj_type_clients`, `claj_type_public`, `claj_type_protected` | `type` | Types not in `metrics.types` are grouped as `other`. Clients exclude hosts |
| `claj_events_total` | `event`, and `reason`, `rate_limited` or `still_available` | Every event, even dropped or with `send: false` |
| `claj_events_dropped_total` | `event` | Events never sent, because the buffer was full or the endpoint refused them |
| `claj_main_lag_seconds`, `claj_main_queue`, `claj_main_tps`, `claj_net_tps` | | Best indicators of the load |
| `claj_sent_bytes_total`, `claj_received_bytes_total`, `claj_sent_packets_total`, `claj_received_packets_total` | | |
| `claj_heap_used_bytes`, `claj_heap_max_bytes`, `claj_nonheap_used_bytes`, `claj_direct_used_bytes` | | |
| `claj_gc_total`, `claj_gc_seconds_total`, `claj_threads` | | |
| `claj_cpu_process`, `claj_cpu_system` | | From `0` to `1` |
| `claj_disk_free_bytes` | | |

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
- Values can be a connection, a room, a CLaJ type, a string, a number, a boolean or an enum. Others are skipped.
- The first public enum or boolean field of the class is also a label of `claj_events_total`.
- `metrics reload` applies any change, and the found events are displayed.


## Endpoint
[`vmauth`](https://docs.victoriametrics.com/victoriametrics/vmauth/) checks the key and forces the `node` label,
so a node cannot write as another one. Metrics go to VictoriaMetrics and events to VictoriaLogs.

```bash
cd deploy
openssl rand -hex 32 # key of a node, to put in vmauth.yml
docker compose up -d
```

`vmauth` listens on `127.0.0.1:8427` and must be behind an HTTPS reverse proxy. Changes of `vmauth.yml` are applied
in 30 seconds. To revoke a node, remove its entry.


## Build
`./gradlew build`. The plugin will be at `plugin/build/libs/claj-metrics-plugin.jar`. <br>
`./gradlew dockerZip` for the mirror, at `server/build/dockerZip/claj-metrics.zip`.
