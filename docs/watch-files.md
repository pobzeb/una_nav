# Phone ↔ watch files

The phone app and the watch app talk only through two small text files in the
watch app's folder (`/Apps/Navigate/` on the watch). The phone reads and writes
them over the BLE File Transfer Service; the watch app reads and writes them
with its own file system.

All files are ASCII, one record per line, `\n` line endings, fields separated
by single spaces. Coordinates are integer **microdegrees** (degrees × 10⁶,
rounded). Only the last field of a line may contain spaces.

## `route.txt` — phone → watch

Written by the phone whenever the route changes (new destination, reroute,
stop). The watch checks it every couple of seconds.

```text
NAVROUTE 1 <routeId> <profile> <units> <totalM> <pointCount> <stepCount>
P <lat> <lon>                                  × pointCount
S <type> <pointIndex> <text>                   × stepCount
END <routeId>
```

| Field | Meaning |
|---|---|
| `1` | Format version. The watch ignores other versions. |
| `routeId` | Positive integer, different for every route the phone sends. |
| `profile` | `walk`, `cycle`, `drive` or `none`. `none` (with zero points and steps) means "no route": the watch stops navigating. |
| `units` | `metric` or `imperial`, for how distances are shown. |
| `totalM` | Route length in whole metres. |
| `P` | Route line, in travel order. At most 1000 points. Every step's maneuver point is one of these points. |
| `type` | Maneuver type, OpenRouteService numbering: 0 left, 1 right, 2 sharp left, 3 sharp right, 4 slight left, 5 slight right, 6 straight, 7 enter roundabout, 8 exit roundabout, 9 U-turn, 10 arrive, 11 depart, 12 keep left, 13 keep right. |
| `pointIndex` | Index into the `P` lines of the point where this maneuver happens. Non-decreasing. |
| `text` | Instruction to show, at most 80 bytes, printable ASCII. |

At most 200 steps. The file is complete only when its last line is
`END <routeId>` with the same id as the header. A file that is cut short (the
watch read it while the phone was still writing) is ignored and read again on
the next check.

## `status.txt` — watch → phone

Written by the watch when its navigation state changes, and every 15 s while
off route. The phone reads it every few seconds.

```text
NAVSTATUS 1 <routeId> <state> <step> <lat> <lon>
```

| Field | Meaning |
|---|---|
| `routeId` | The route the watch is following, 0 if none. |
| `state` | `idle` (no route), `nofix` (route loaded, waiting for GPS), `on` (on route), `off` (off route), `arrived`. |
| `step` | Index of the next maneuver. |
| `lat`, `lon` | Last GPS fix, or `0 0` if none. |

When `state` is `off` and `routeId` matches the route it sent, the phone fetches
a new route from `lat lon` to the destination and writes it.
