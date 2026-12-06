# Phone ↔ watch files

The phone app and the watch app talk only through files in the
watch app's folder (`/Apps/Navigate/` on the watch). The phone reads and writes
them over the BLE File Transfer Service; the watch app reads and writes them
with its own file system.

The text files are ASCII, one record per line, `\n` line endings, fields separated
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
NAVSTATUS 1 <routeId> <state> <step> <lat> <lon> <heading>
```

| Field | Meaning |
|---|---|
| `routeId` | The route the watch is following, 0 if none. |
| `state` | `idle` (no route), `nofix` (route loaded, waiting for GPS), `on` (on route), `off` (off route), `arrived`. |
| `step` | Index of the next maneuver. |
| `lat`, `lon` | Last GPS fix, or `0 0` if none. |
| `heading` | Direction of travel from the watch's last fixes, in degrees clockwise from north (0–359), or `-1` when unknown (standing still, or no fix). The phone plans a reroute that starts this way. Older watch apps leave the field out. |

When `state` is `off` and `routeId` matches the route it sent, the phone fetches
a new route from `lat lon` to the destination and writes it.

## `routemap.bin` — phone → watch

The map under the route. The phone writes it after each `route.txt`, once
it has drawn the map from OpenStreetMap data along the route. It is a single
binary file, written in place, never renamed or deleted. The watch only
reads it. A map whose header does not match the current route, or that is
shorter than its header's `fileSize` (still arriving), is not drawn. The
watch checks again every few seconds.

All values are little-endian.

| Bytes | Field | Meaning |
|---|---|---|
| 0–3 | `NVR1` | |
| 4–7 | `routeId` (uint32) | The route this map is for. |
| 8–11, 12–15 | `originLat`, `originLon` (int32) | The route's first point, as in `route.txt`. It is the origin of the close-up grid. |
| 16–17 | `metresPerPixel` (uint16) | The close-up scale (2). |
| 18–19 | reserved | 0. |
| 20–23, 24–27 | `overviewLat`, `overviewLon` (int32) | Centre of the overview, in microdegrees. |
| 28–31 | `overviewMmPerPixel` (uint32) | The overview's scale, in millimetres per pixel. |
| 32–35 | `overviewOffset` (uint32) | Where the overview record starts, 0 if there is none. |
| 36–39 | `packOffset` (uint32) | Where the close-up pack starts, 0 if there is none. |
| 40–43 | `fileSize` (uint32) | Size of the whole file. |

**Close-up.** The tiles use the route's own flat frame: x metres east is
`(lon − originLon) × 0.111195 × cos(originLat)` and y metres north is
`(lat − originLat) × 0.111195`, with coordinates in microdegrees, the same as
the watch's `Route::toLocal`. Map pixel `(px, py)` is centred on
`(px × m, −py × m)` metres, where `m` is `metresPerPixel`. Tile `(col, row)`
holds map pixels `col × tileSize` up to, but not including,
`(col + 1) × tileSize`, and the same for rows. Columns and rows may be
negative. The phone sends only the 128 px tiles within 180 px of the route.
The watch draws any other tile black.

**Overview.** A 240 × 240 tile record of the whole route. Its centre pixel
(120, 120) is the overview's centre. The watch frames its whole-route view
with that centre and scale, so the line and the picture always agree.

**Pack.** The close-up tiles:

| Bytes | Meaning |
|---|---|
| 0–3 | `NVP1` |
| 4–5 | Tile size in pixels. |
| 6–7 | Reserved, 0. |
| 8–11, 12–15 | `col0`, `row0` (int32): the grid's first column and row. |
| 16–17, 18–19 | `cols`, `rows` (uint16): the grid's size. |
| 20… | Index: a uint32 per grid cell, in row order. It holds the tile's offset from the start of the pack, or 0 for no tile. |
| then | The tiles, each a tile record. |

A tile record is an 8-byte header followed by run-length coded pixels in row
order. The header is `NVT1`, then width and height as little-endian uint16.
Each pixel is one of 64 colours, with bits 5-4 blue, 3-2 green and 1-0 red
(the panel's ABGR2222 without alpha). Each code is one byte:

| Byte | Meaning |
|---|---|
| `00cccccc` | One pixel of colour `c`. |
| `01nnnnnn` | The previous colour `n + 1` more times (1–64). |
| `10nnnnnn` | The previous colour `(n + 1) × 64` more times (64–4096). |
| `11xxxxxx` | Invalid. |

Runs may cross rows. A tile whose code stream is invalid, or that ends early,
is drawn black.
