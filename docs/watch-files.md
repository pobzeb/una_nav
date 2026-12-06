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

## Map tiles — computer → watch over USB

The map screen draws an offline map under the route from tiles in
`/Apps/Navigate/tiles/`. `tools/maptiles/maptiles.py` renders them from an
OpenStreetMap extract and copies them over the watch's USB drive. They are not
sent over BLE. The watch reads `set.txt` when the app starts.

```text
tiles/set.txt
tiles/<metresPerPixel>.pack          one per zoom step: 1.pack, 2.pack … 32.pack
```

Each zoom step is a single pack file rather than a file per tile. A copy of
about 6,000 tile files damaged the watch's exFAT volume as macOS writes it
over USB.

`set.txt`:

```text
NAVTILES 1 <tileSize> <originLat> <originLon>
S <metresPerPixel> ...
```

| Field | Meaning |
|---|---|
| `1` | Format version. The watch ignores other versions. |
| `tileSize` | Tile width and height in pixels, 128 to 512 (the tool writes 256). |
| `originLat`, `originLon` | Origin of the set's flat frame, in microdegrees. |
| `S` | The zoom steps the set has, out of the watch's 1, 2, 4, 8, 16 and 32 m/px. |

The tiles use the same flat local frame as the route: x metres east is
`(lon − originLon) × 0.111195 × cos(originLat)`, y metres north is
`(lat − originLat) × 0.111195`, with coordinates in microdegrees. At a step of
`m` metres per pixel, map pixel `(px, py)` is centred on `(px × m, −py × m)`.
Tile `(col, row)` holds map pixels `col × tileSize` up to, but not including,
`(col + 1) × tileSize`, and the same for rows. Columns and rows may be
negative. A missing tile is drawn black.

A `.pack` file is little-endian throughout:

| Bytes | Meaning |
|---|---|
| 0–3 | `NVP1` |
| 4–5 | Tile size in pixels (must match `set.txt`). |
| 6–7 | Reserved, 0. |
| 8–11, 12–15 | `col0`, `row0` (int32): the grid's first column and row. |
| 16–17, 18–19 | `cols`, `rows` (uint16): the grid's size. |
| 20… | Index: a uint32 per grid cell, in row order. It holds the tile's offset from the start of the file, or 0 for no tile (the tile is drawn black). |
| then | The tiles, each a tile record as below. |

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
