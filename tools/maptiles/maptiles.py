#!/usr/bin/env python3
"""The map the phone sends to the Navigate watch app with each route (routemap.bin).

The phone app builds this file itself, from OpenStreetMap data it fetches for
each route. This tool is the reference implementation: it builds the same file
from a Geofabrik .osm.pbf extract and a route.txt, for the simulator and to
check the phone's output against, and previews a routemap.bin as PNGs.
Formats: docs/watch-files.md ("routemap.bin").

    maptiles.py route   --pbf minnesota-latest.osm.pbf --route route.txt --out routemap.bin
    maptiles.py preview --map routemap.bin --png preview.png

Needs Pillow and pyosmium (pip install pillow osmium). Map data (c) OpenStreetMap
contributors, ODbL.
"""

from __future__ import annotations

import argparse
import math
import shutil
import struct
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path

# --- Shared with the watch (Libs/Header/MapTiles.hpp, Route.hpp, MapProjection.hpp) ---

TILE_MAGIC = b"NVT1"
PACK_MAGIC = b"NVP1"
MAP_MAGIC = b"NVR1"
PACK_HEADER = struct.Struct("<4sHHiiHH")   # magic, tile size, reserved, col0, row0, cols, rows
PACK_ENTRY = struct.Struct("<I")           # offset of a tile from the pack's start, 0 if none
# magic, routeId, origin lat, origin lon, close-up m/px, reserved, overview lat, overview lon,
# overview mm/px, overview offset, pack offset, file size
MAP_HEADER = struct.Struct("<4sIiiHHiiIIII")
METRES_PER_E6_LAT = 0.111195
CLOSE_UP_MPP = 2                 # kZoomMetresPerPixel[0]
SCREEN_SIZE = 240                # kScreenSize: also the overview's size
SCREEN_CENTRE = SCREEN_SIZE // 2
WHOLE_ROUTE_RADIUS_PX = 96.0     # MapProjection.cpp: the framed route fits in this circle
MIN_METRES_PER_PIXEL = 0.5
GEOFABRIK_URL = "https://download.geofabrik.de/{region}-latest.osm.pbf"

# Chosen here (and in the phone app), read by the watch from the file.
ROUTE_TILE_SIZE = 128
CORRIDOR_REACH_PX = 180          # tiles within this of the route: the screen's half-width plus a margin
CORRIDOR_STEP_PX = 16            # the route is sampled this often when choosing tiles

# Run-length codes (see TileDecoder in MapTiles.hpp).
CODE_SHORT_RUN = 0x40
CODE_LONG_RUN = 0x80
SHORT_RUN_MAX = 64
LONG_RUN_UNIT = 64
LONG_RUN_MAX = 64 * LONG_RUN_UNIT


def metres_per_e6_lon(lat_e6: int) -> float:
    return METRES_PER_E6_LAT * math.cos(math.radians(lat_e6 * 1e-6))


def colour(r: int, g: int, b: int) -> int:
    """Tile colour from 2-bit levels (0..3): bits 5-4 blue, 3-2 green, 1-0 red."""
    return (b << 4) | (g << 2) | r


# --- Route and frame ------------------------------------------------------------

@dataclass(frozen=True)
class Frame:
    """The route's flat local frame: metres east/north of its first point (Route::toLocal)."""
    origin_lat_e6: int
    origin_lon_e6: int

    def to_metres(self, lat: float, lon: float) -> tuple[float, float]:
        lat_e6, lon_e6 = round(lat * 1e6), round(lon * 1e6)
        return ((lon_e6 - self.origin_lon_e6) * metres_per_e6_lon(self.origin_lat_e6),
                (lat_e6 - self.origin_lat_e6) * METRES_PER_E6_LAT)


    def from_e6(self, lat_e6: int, lon_e6: int) -> tuple[float, float]:
        return ((lon_e6 - self.origin_lon_e6) * metres_per_e6_lon(self.origin_lat_e6),
                (lat_e6 - self.origin_lat_e6) * METRES_PER_E6_LAT)

    def to_e6(self, x: float, y: float) -> tuple[int, int]:
        return (self.origin_lat_e6 + round(y / METRES_PER_E6_LAT),
                self.origin_lon_e6 + round(x / metres_per_e6_lon(self.origin_lat_e6)))


def read_route(text: str) -> tuple[int, list[tuple[int, int]]]:
    """Route id and points (microdegrees) of a route.txt."""
    route_id, points = 0, []
    for line in text.splitlines():
        f = line.split()
        if f and f[0] == "NAVROUTE":
            route_id = int(f[2])
        elif f and f[0] == "P":
            points.append((int(f[1]), int(f[2])))
    if route_id == 0 or len(points) < 2:
        raise ValueError("not a route")
    return route_id, points


def whole_route_view(points_m: list[tuple[float, float]]) -> tuple[float, float, float]:
    """Centre (metres) and metres per pixel framing the whole route, as the watch's makeView does."""
    xs = [p[0] for p in points_m]
    ys = [p[1] for p in points_m]
    cx, cy = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
    diagonal = math.hypot(max(xs) - min(xs), max(ys) - min(ys))
    return cx, cy, max(diagonal / (2 * WHOLE_ROUTE_RADIUS_PX), MIN_METRES_PER_PIXEL)


def corridor_tiles(points_m: list[tuple[float, float]], mpp: float, size: int = ROUTE_TILE_SIZE,
                   reach_px: float = CORRIDOR_REACH_PX, step_px: float = CORRIDOR_STEP_PX) -> set[tuple[int, int]]:
    """Tiles with any part within reach_px of the route line (sampled every step_px)."""
    samples = []
    for (x0, y0), (x1, y1) in zip(points_m, points_m[1:]):
        px0, py0, px1, py1 = x0 / mpp, -y0 / mpp, x1 / mpp, -y1 / mpp
        n = max(1, math.ceil(math.hypot(px1 - px0, py1 - py0) / step_px))
        samples.extend((px0 + (px1 - px0) * i / n, py0 + (py1 - py0) * i / n) for i in range(n))
    samples.append((points_m[-1][0] / mpp, -points_m[-1][1] / mpp))
    tiles = set()
    for px, py in samples:
        for col in range(math.floor((px - reach_px) / size), math.floor((px + reach_px) / size) + 1):
            for row in range(math.floor((py - reach_px) / size), math.floor((py + reach_px) / size) + 1):
                # Distance from the sample to the tile's square.
                dx = max(col * size - px, 0, px - (col + 1) * size)
                dy = max(row * size - py, 0, py - (row + 1) * size)
                if dx * dx + dy * dy <= reach_px * reach_px:
                    tiles.add((col, row))
    return tiles


# --- Tile file ----------------------------------------------------------------

def encode_tile(pixels: bytes, width: int, height: int) -> bytes:
    """Header plus run-length stream of @pixels (one colour 0..63 per byte, row order)."""
    if len(pixels) != width * height:
        raise ValueError("pixel count does not match the size")
    out = bytearray(TILE_MAGIC + struct.pack("<HH", width, height))
    i, n = 0, len(pixels)
    while i < n:
        c = pixels[i]
        if c > 0x3F:
            raise ValueError(f"colour {c} is not 6-bit")
        j = i + 1
        while j < n and pixels[j] == c:
            j += 1
        out.append(c)
        more = j - i - 1
        while more >= LONG_RUN_UNIT:
            units = min(more // LONG_RUN_UNIT, LONG_RUN_MAX // LONG_RUN_UNIT)
            out.append(CODE_LONG_RUN | (units - 1))
            more -= units * LONG_RUN_UNIT
        if more > 0:
            out.append(CODE_SHORT_RUN | (more - 1))
        i = j
    return bytes(out)


def decode_tile(data: bytes) -> tuple[int, int, bytes]:
    """Inverse of encode_tile (for previews and tests). Bytes after the record are ignored."""
    if data[:4] != TILE_MAGIC:
        raise ValueError("not a tile")
    width, height = struct.unpack("<HH", data[4:8])
    out = bytearray()
    for b in data[8:]:
        code, value = b & 0xC0, b & 0x3F
        if code == 0:
            out.append(value)
        elif code == CODE_SHORT_RUN:
            out.extend(out[-1:] * (value + 1))
        elif code == CODE_LONG_RUN:
            out.extend(out[-1:] * ((value + 1) * LONG_RUN_UNIT))
        else:
            raise ValueError("reserved code")
        if len(out) >= width * height:
            break   # a record in a pack is followed by the next one
    if len(out) != width * height:
        raise ValueError("wrong pixel count")
    return width, height, bytes(out)


def encode_pack(tiles: dict[tuple[int, int], bytes], cols: range, rows: range, size: int) -> bytes:
    """One zoom step's pack: header, index (row order, 0 = no tile), then the tile records."""
    if len(cols) > 0xFFFF or len(rows) > 0xFFFF:
        raise ValueError("grid too large for a pack")
    header = PACK_HEADER.pack(PACK_MAGIC, size, 0, cols.start, rows.start, len(cols), len(rows))
    offset = len(header) + PACK_ENTRY.size * len(cols) * len(rows)
    index, body = bytearray(), bytearray()
    for row in rows:
        for col in cols:
            data = tiles.get((col, row))
            if data is None:
                index += PACK_ENTRY.pack(0)
            else:
                index += PACK_ENTRY.pack(offset + len(body))
                body += data
    if offset + len(body) > 0xFFFFFFFF:
        raise ValueError("pack larger than 4 GB")
    return header + bytes(index) + bytes(body)


def pack_tile(pack: bytes, col: int, row: int) -> bytes | None:
    """The tile record of tile (col, row) in @pack, or None (for previews and tests)."""
    magic, size, _, col0, row0, cols, rows = PACK_HEADER.unpack_from(pack)
    if magic != PACK_MAGIC:
        raise ValueError("not a pack")
    c, r = col - col0, row - row0
    if not (0 <= c < cols and 0 <= r < rows):
        return None
    (offset,) = PACK_ENTRY.unpack_from(pack, PACK_HEADER.size + PACK_ENTRY.size * (r * cols + c))
    if offset == 0:
        return None
    # A record's length is only known by decoding it: hand over the rest of the file.
    return pack[offset:]


def tile_colour_to_rgb(c: int) -> tuple[int, int, int]:
    return ((c & 3) * 85, ((c >> 2) & 3) * 85, ((c >> 4) & 3) * 85)


def encode_route_map(route_id: int, frame: Frame, mpp: int,
                     overview: tuple[int, int, int, bytes] | None, pack: bytes | None) -> bytes:
    """routemap.bin: header, then the overview record (centre lat, lon, mm per pixel, record), then the pack."""
    body = bytearray()
    overview_offset = pack_offset = 0
    ov_lat = ov_lon = ov_mm = 0
    if overview is not None:
        ov_lat, ov_lon, ov_mm, record = overview
        overview_offset = MAP_HEADER.size + len(body)
        body += record
    if pack is not None:
        pack_offset = MAP_HEADER.size + len(body)
        body += pack
    size = MAP_HEADER.size + len(body)
    header = MAP_HEADER.pack(MAP_MAGIC, route_id, frame.origin_lat_e6, frame.origin_lon_e6, mpp, 0,
                             ov_lat, ov_lon, ov_mm, overview_offset, pack_offset, size)
    return header + bytes(body)


def parse_route_map(data: bytes) -> dict:
    (magic, route_id, lat, lon, mpp, _, ov_lat, ov_lon, ov_mm, ov_off, pack_off, size) = MAP_HEADER.unpack_from(data)
    if magic != MAP_MAGIC or size != len(data):
        raise ValueError("not a complete routemap.bin")
    return dict(route_id=route_id, frame=Frame(lat, lon), mpp=mpp, overview_e6=(ov_lat, ov_lon),
                overview_mpp=ov_mm / 1000, overview=data[ov_off:] if ov_off else None,
                pack=data[pack_off:] if pack_off else None)


# --- Style ----------------------------------------------------------------------
# 64 colours on a black watch face. The route is cyan, the user white, the next
# turn yellow and the destination red, so the map avoids those.

# The coarsest scale the style is tuned for. The overview of a long route can be coarser still:
# there, what shows at this scale keeps showing, instead of the map going blank.
COARSEST_MPP = 32.0


def visible(max_mpp: float, mpp: float) -> bool:
    """Whether something hidden at scales coarser than max_mpp is drawn at mpp."""
    return min(mpp, COARSEST_MPP) <= max_mpp


BLACK = colour(0, 0, 0)
WATER = colour(0, 0, 1)
GREEN = colour(0, 1, 0)
BUILDING = colour(1, 1, 1)
RAIL = colour(1, 1, 1)
PATH = colour(2, 1, 1)
MINOR = colour(2, 2, 2)
MAJOR = colour(3, 2, 0)


@dataclass(frozen=True)
class LineStyle:
    colour: int
    width_m: float       # real width, drawn at width_m / mpp pixels
    min_px: int          # never thinner than this
    max_mpp: float       # hidden at coarser steps
    order: int           # drawing order: higher on top


@dataclass(frozen=True)
class AreaStyle:
    colour: int
    max_mpp: float
    order: int


LINE_STYLES = {
    ("highway", "motorway"): LineStyle(MAJOR, 16, 2, 32, 60),
    ("highway", "trunk"): LineStyle(MAJOR, 14, 2, 32, 59),
    ("highway", "primary"): LineStyle(MAJOR, 12, 2, 32, 58),
    ("highway", "motorway_link"): LineStyle(MAJOR, 8, 1, 8, 57),
    ("highway", "trunk_link"): LineStyle(MAJOR, 8, 1, 8, 57),
    ("highway", "primary_link"): LineStyle(MAJOR, 8, 1, 8, 57),
    ("highway", "secondary"): LineStyle(MINOR, 11, 2, 32, 55),
    ("highway", "secondary_link"): LineStyle(MINOR, 7, 1, 8, 54),
    ("highway", "tertiary"): LineStyle(MINOR, 9, 1, 32, 53),
    ("highway", "tertiary_link"): LineStyle(MINOR, 6, 1, 8, 52),
    ("highway", "residential"): LineStyle(MINOR, 6, 1, 16, 50),
    ("highway", "unclassified"): LineStyle(MINOR, 6, 1, 16, 50),
    ("highway", "living_street"): LineStyle(MINOR, 5, 1, 8, 49),
    ("highway", "pedestrian"): LineStyle(MINOR, 5, 1, 8, 49),
    ("highway", "road"): LineStyle(MINOR, 5, 1, 8, 49),
    ("highway", "service"): LineStyle(MINOR, 3, 1, 4, 48),
    ("highway", "track"): LineStyle(PATH, 3, 1, 8, 45),
    ("highway", "cycleway"): LineStyle(PATH, 2, 1, 8, 45),
    ("highway", "footway"): LineStyle(PATH, 2, 1, 4, 44),
    ("highway", "path"): LineStyle(PATH, 2, 1, 8, 44),
    ("highway", "bridleway"): LineStyle(PATH, 2, 1, 4, 44),
    ("highway", "steps"): LineStyle(PATH, 2, 1, 4, 44),
    ("railway", "rail"): LineStyle(RAIL, 3, 1, 32, 40),
    ("railway", "light_rail"): LineStyle(RAIL, 2, 1, 8, 40),
    ("railway", "tram"): LineStyle(RAIL, 2, 1, 4, 40),
    ("waterway", "river"): LineStyle(WATER, 15, 2, 32, 20),
    ("waterway", "canal"): LineStyle(WATER, 8, 1, 16, 19),
    ("waterway", "stream"): LineStyle(WATER, 3, 1, 8, 18),
}

AREA_STYLES = {
    ("natural", "water"): AreaStyle(WATER, 32, 10),
    ("waterway", "riverbank"): AreaStyle(WATER, 32, 10),
    ("landuse", "reservoir"): AreaStyle(WATER, 32, 10),
    ("landuse", "basin"): AreaStyle(WATER, 32, 10),
    ("natural", "wood"): AreaStyle(GREEN, 32, 5),
    ("landuse", "forest"): AreaStyle(GREEN, 32, 5),
    ("leisure", "park"): AreaStyle(GREEN, 32, 6),
    ("leisure", "nature_reserve"): AreaStyle(GREEN, 32, 4),
    ("leisure", "golf_course"): AreaStyle(GREEN, 32, 6),
    ("landuse", "grass"): AreaStyle(GREEN, 16, 6),
    ("landuse", "meadow"): AreaStyle(GREEN, 16, 6),
    ("landuse", "recreation_ground"): AreaStyle(GREEN, 16, 6),
    ("landuse", "cemetery"): AreaStyle(GREEN, 16, 6),
    ("natural", "scrub"): AreaStyle(GREEN, 16, 5),
    ("natural", "grassland"): AreaStyle(GREEN, 16, 5),
    ("building", "*"): AreaStyle(BUILDING, 2, 30),
}

FILTER_KEYS = ("highway", "railway", "waterway", "building", "landuse", "natural", "leisure")


def line_style(tags) -> LineStyle | None:
    for key in ("highway", "railway", "waterway"):
        value = tags.get(key)
        if value is not None:
            style = LINE_STYLES.get((key, value))
            if style is not None:
                return style
    return None


def area_style(tags) -> AreaStyle | None:
    building = tags.get("building")
    if building is not None and building != "no":
        return AREA_STYLES[("building", "*")]
    for key in ("natural", "waterway", "landuse", "leisure"):
        value = tags.get(key)
        if value is not None:
            style = AREA_STYLES.get((key, value))
            if style is not None:
                return style
    return None


# --- Map data -------------------------------------------------------------------

@dataclass
class Feature:
    order: int
    kind: str                        # "line" or "area"
    style: LineStyle | AreaStyle
    bbox: tuple[float, float, float, float]   # min x, min y, max x, max y (metres)
    lines: list[list[tuple[float, float]]] = field(default_factory=list)   # line, or outer ring
    holes: list[list[tuple[float, float]]] = field(default_factory=list)


def _bbox(points) -> tuple[float, float, float, float]:
    xs = [p[0] for p in points]
    ys = [p[1] for p in points]
    return min(xs), min(ys), max(xs), max(ys)


def _overlaps(a, b) -> bool:
    return a[0] <= b[2] and b[0] <= a[2] and a[1] <= b[3] and b[1] <= a[3]


def load_features(pbf: Path, frame: Frame, box_m: tuple[float, float, float, float]) -> list[Feature]:
    """Styled lines and areas of @pbf that touch @box_m (frame metres), in drawing order."""
    import osmium

    def ring(nodes):
        pts = []
        for n in nodes:
            loc = n.location
            if loc.valid():
                pts.append(frame.to_metres(loc.lat, loc.lon))
        return pts

    features: list[Feature] = []
    fp = (osmium.FileProcessor(str(pbf))
          .with_areas()
          .with_filter(osmium.filter.KeyFilter(*FILTER_KEYS)))
    for obj in fp:
        if obj.is_area():
            style = area_style(obj.tags)
            if style is None:
                continue
            for outer in obj.outer_rings():
                pts = ring(outer)
                if len(pts) < 3:
                    continue
                bbox = _bbox(pts)
                if not _overlaps(bbox, box_m):
                    continue
                holes = [h for h in (ring(inner) for inner in obj.inner_rings(outer)) if len(h) >= 3]
                features.append(Feature(style.order, "area", style, bbox, [pts], holes))
        elif obj.is_way():
            style = line_style(obj.tags)
            if style is None:
                continue
            pts = ring(obj.nodes)
            if len(pts) < 2:
                continue
            bbox = _bbox(pts)
            if _overlaps(bbox, box_m):
                features.append(Feature(style.order, "line", style, bbox, [pts]))
    features.sort(key=lambda f: f.order)
    return features


class GridIndex:
    """Feature ids by grid cell, for finding what touches a tile."""

    def __init__(self, features: list[Feature], cell_m: float):
        self.cell = cell_m
        self.cells: dict[tuple[int, int], list[int]] = {}
        for i, f in enumerate(features):
            for key in self._keys(f.bbox):
                self.cells.setdefault(key, []).append(i)

    def _keys(self, bbox):
        c = self.cell
        for cx in range(math.floor(bbox[0] / c), math.floor(bbox[2] / c) + 1):
            for cy in range(math.floor(bbox[1] / c), math.floor(bbox[3] / c) + 1):
                yield cx, cy

    def query(self, bbox) -> list[int]:
        ids: set[int] = set()
        for key in self._keys(bbox):
            ids.update(self.cells.get(key, ()))
        return sorted(ids)


# --- Rendering ------------------------------------------------------------------

def render_image(features: list[Feature], ids: list[int], mpp: float, left: float, top: float,
                 width: int, height: int) -> bytes:
    """Pixels (a colour 0..63 per byte, row order) of the map pixels from (left, top) at mpp.

    Map pixel (px, py) is centred on (px * mpp east, -py * mpp north) of the frame's origin.
    """
    from PIL import Image, ImageDraw

    img = Image.new("L", (width, height), BLACK)
    draw = ImageDraw.Draw(img)

    def to_px(points):
        return [(x / mpp - left, -y / mpp - top) for x, y in points]

    for i in ids:
        f = features[i]
        style = f.style
        if not visible(style.max_mpp, mpp):
            continue
        if f.kind == "line":
            line_width = max(style.min_px, round(style.width_m / mpp))
            draw.line(to_px(f.lines[0]), fill=style.colour, width=line_width,
                      joint="curve" if line_width > 2 else None)
        elif not f.holes:
            draw.polygon(to_px(f.lines[0]), fill=style.colour)
        else:
            mask = Image.new("1", (width, height), 0)
            mdraw = ImageDraw.Draw(mask)
            mdraw.polygon(to_px(f.lines[0]), fill=1)
            for hole in f.holes:
                mdraw.polygon(to_px(hole), fill=0)
            img.paste(style.colour, (0, 0, width, height), mask)
    return img.tobytes()


def render_tile(features: list[Feature], ids: list[int], mpp: float, col: int, row: int, size: int) -> bytes:
    return render_image(features, ids, mpp, col * size, row * size, size, size)


def build_route_map(features: list[Feature], route_id: int, frame: Frame,
                    points_m: list[tuple[float, float]]) -> tuple[bytes, dict]:
    """routemap.bin for a route, and some numbers about it."""
    mpp, size = CLOSE_UP_MPP, ROUTE_TILE_SIZE
    index = GridIndex(features, size * mpp)
    tiles = {}
    for col, row in sorted(corridor_tiles(points_m, mpp, size)):
        box = (col * size * mpp - mpp, -(row + 1) * size * mpp - mpp, (col + 1) * size * mpp + mpp, -row * size * mpp + mpp)
        pixels = render_tile(features, index.query(box), mpp, col, row, size)
        if any(pixels):
            tiles[(col, row)] = encode_tile(pixels, size, size)
    pack = None
    if tiles:
        cols = range(min(c for c, _ in tiles), max(c for c, _ in tiles) + 1)
        rows = range(min(r for _, r in tiles), max(r for _, r in tiles) + 1)
        pack = encode_pack(tiles, cols, rows, size)

    cx, cy, ov_mpp = whole_route_view(points_m)
    ov_lat, ov_lon = frame.to_e6(cx, cy)
    ov_mm = math.ceil(ov_mpp * 1000)
    ov_mpp = ov_mm / 1000
    cx, cy = frame.from_e6(ov_lat, ov_lon)   # draw at exactly what the watch will read back
    left, top = cx / ov_mpp - SCREEN_CENTRE, -cy / ov_mpp - SCREEN_CENTRE
    half = SCREEN_CENTRE * ov_mpp
    ids = [i for i, f in enumerate(features) if _overlaps(f.bbox, (cx - half, cy - half, cx + half, cy + half))]
    overview = encode_tile(render_image(features, ids, ov_mpp, left, top, SCREEN_SIZE, SCREEN_SIZE),
                           SCREEN_SIZE, SCREEN_SIZE)
    data = encode_route_map(route_id, frame, mpp, (ov_lat, ov_lon, ov_mm, overview), pack)
    return data, dict(tiles=len(tiles), overview_mpp=ov_mpp, overview_bytes=len(overview))


def route_command(args) -> int:
    route_id, points_e6 = read_route(Path(args.route).read_text())
    frame = Frame(*points_e6[0])
    points_m = [frame.from_e6(lat, lon) for lat, lon in points_e6]
    cx, cy, ov_mpp = whole_route_view(points_m)
    reach = CORRIDOR_REACH_PX * CLOSE_UP_MPP + ROUTE_TILE_SIZE * CLOSE_UP_MPP
    half = max(SCREEN_CENTRE * math.ceil(ov_mpp * 1000) / 1000, 0)
    xs = [p[0] for p in points_m] + [cx - half, cx + half]
    ys = [p[1] for p in points_m] + [cy - half, cy + half]
    box = (min(xs) - reach, min(ys) - reach, max(xs) + reach, max(ys) + reach)
    pbf = Path(args.pbf) if args.pbf else fetch_geofabrik(args.geofabrik, Path(args.cache))
    t0 = time.monotonic()
    features = load_features(pbf, frame, box)
    print(f"{len(features)} features from {pbf.name} in {time.monotonic() - t0:.1f} s")
    t0 = time.monotonic()
    data, info = build_route_map(features, route_id, frame, points_m)
    Path(args.out).write_bytes(data)
    print(f"route {route_id}: {info['tiles']} tiles, overview {info['overview_mpp']:.3f} m/px "
          f"({info['overview_bytes']} B), {len(data) / 1024:.1f} KB in {time.monotonic() - t0:.1f} s -> {args.out}")
    return 0


def fetch_geofabrik(region: str | None, cache: Path) -> Path:
    if not region:
        sys.exit("give --pbf FILE or --geofabrik REGION (for example europe/monaco)")
    cache.mkdir(parents=True, exist_ok=True)
    path = cache / (region.replace("/", "_") + "-latest.osm.pbf")
    if not path.exists():
        url = GEOFABRIK_URL.format(region=region)
        print(f"downloading {url}")
        tmp = path.with_suffix(".part")
        # curl rather than urllib: python.org's macOS Python ships without CA certificates.
        subprocess.run(["curl", "-fL", "--progress-bar", "-o", str(tmp), url], check=True)
        tmp.rename(path)
        print(f"{path.stat().st_size / 1e6:.1f} MB")
    return path


# --- Preview ----------------------------------------------------------------------

def _rgb_image(width: int, height: int, pixels: bytes):
    from PIL import Image
    img = Image.new("RGB", (width, height))
    img.putdata([tile_colour_to_rgb(c) for c in pixels])
    return img


def preview(args) -> int:
    """The overview, and the close-up tiles around the route's first point, side by side."""
    from PIL import Image

    m = parse_route_map(Path(args.map).read_bytes())
    out = Image.new("RGB", (SCREEN_SIZE + 10 + args.size, max(SCREEN_SIZE, args.size)), (255, 255, 255))
    if m["overview"] is not None:
        w, h, pixels = decode_tile(m["overview"])
        out.paste(_rgb_image(w, h, pixels), (0, 0))
    if m["pack"] is not None:
        pack = m["pack"]
        _, size, _, col0, row0, cols, rows = PACK_HEADER.unpack_from(pack)
        cx, cy = (m["frame"].from_e6(*args.centre_e6) if args.centre_e6 else (0.0, 0.0))
        left, top = round(cx / m["mpp"]) - args.size // 2, round(-cy / m["mpp"]) - args.size // 2
        close = Image.new("RGB", (args.size, args.size))
        for col in range(left // size, (left + args.size - 1) // size + 1):
            for row in range(top // size, (top + args.size - 1) // size + 1):
                record = pack_tile(pack, col, row)
                if record is not None:
                    w, h, pixels = decode_tile(record)
                    close.paste(_rgb_image(w, h, pixels), (col * size - left, row * size - top))
        out.paste(close, (SCREEN_SIZE + 10, 0))
    out.save(args.png)
    print(f"route {m['route_id']}: overview {m['overview_mpp']} m/px; wrote {args.png}")
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)

    r = sub.add_parser("route", help="build routemap.bin for a route.txt")
    src = r.add_mutually_exclusive_group(required=True)
    src.add_argument("--pbf", help="OpenStreetMap extract (.osm.pbf) covering the route")
    src.add_argument("--geofabrik", metavar="REGION", help="download this Geofabrik extract, e.g. europe/monaco")
    r.add_argument("--cache", default="build/osm", help="where downloaded extracts are kept")
    r.add_argument("--route", required=True, help="the route.txt the map is for")
    r.add_argument("--out", required=True, help="routemap.bin to write")
    r.set_defaults(func=route_command)

    v = sub.add_parser("preview", help="decode a routemap.bin into a PNG")
    v.add_argument("--map", required=True)
    v.add_argument("--centre-e6", type=int, nargs=2, metavar=("LAT", "LON"),
                   help="close-up centre in microdegrees (default: the route's first point)")
    v.add_argument("--size", type=int, default=480)
    v.add_argument("--png", required=True)
    v.set_defaults(func=preview)

    args = p.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
