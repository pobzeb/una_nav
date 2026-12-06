#!/usr/bin/env python3
"""Offline map tiles for the Navigate watch app.

Renders OpenStreetMap data (a Geofabrik .osm.pbf extract) into the watch's
tile format for a bounding box (one pack file per zoom step), previews them,
and copies them to the watch over USB. Formats: docs/watch-files.md ("Map tiles").

    maptiles.py build   --pbf monaco-latest.osm.pbf --bbox 7.40 43.72 7.44 43.75 --out build/tiles-set
    maptiles.py preview --set build/tiles-set --zoom 2 --png preview.png
    maptiles.py install --set build/tiles-set --watch "/Volumes/UNA WATCH"

Needs Pillow and pyosmium (pip install pillow osmium). Map data (c) OpenStreetMap
contributors, ODbL.
"""

from __future__ import annotations

import argparse
import math
import os
import shutil
import struct
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path

# --- Shared with the watch (Libs/Header/MapTiles.hpp, Route.hpp, MapProjection.hpp) ---

TILE_SET_VERSION = 1
TILE_SIZE = 256
TILE_MAGIC = b"NVT1"
PACK_MAGIC = b"NVP1"
PACK_HEADER = struct.Struct("<4sHHiiHH")   # magic, tile size, reserved, col0, row0, cols, rows
PACK_ENTRY = struct.Struct("<I")           # offset of a tile from the file start, 0 if none
ZOOM_METRES_PER_PIXEL = (1, 2, 4, 8, 16, 32)
METRES_PER_E6_LAT = 0.111195
SET_FILE = "set.txt"
TILE_DIR = "tiles"                     # under the watch app's folder
WATCH_APP_DIR = Path("Apps") / "Navigate"
GEOFABRIK_URL = "https://download.geofabrik.de/{region}-latest.osm.pbf"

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


# --- Tile grid ----------------------------------------------------------------

@dataclass(frozen=True)
class Frame:
    """The tile set's flat local frame: metres east/north of the origin."""
    origin_lat_e6: int
    origin_lon_e6: int

    def to_metres(self, lat: float, lon: float) -> tuple[float, float]:
        lat_e6, lon_e6 = round(lat * 1e6), round(lon * 1e6)
        return ((lon_e6 - self.origin_lon_e6) * metres_per_e6_lon(self.origin_lat_e6),
                (lat_e6 - self.origin_lat_e6) * METRES_PER_E6_LAT)


def tile_range(min_xy: tuple[float, float], max_xy: tuple[float, float], mpp: float,
               size: int = TILE_SIZE) -> tuple[range, range]:
    """Columns and rows of the tiles covering a box given in frame metres.

    Map pixel (px, py) is centred on (px * mpp east, -py * mpp north) and tile
    (col, row) holds map pixels [col * size, (col + 1) * size) on x, likewise y.
    """
    px0, px1 = round(min_xy[0] / mpp), round(max_xy[0] / mpp)
    py0, py1 = round(-max_xy[1] / mpp), round(-min_xy[1] / mpp)
    return range(px0 // size, px1 // size + 1), range(py0 // size, py1 // size + 1)


def pack_name(mpp: int) -> str:
    return f"{mpp}.pack"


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


def encode_pack(tiles: dict[tuple[int, int], bytes], cols: range, rows: range,
                size: int = TILE_SIZE) -> bytes:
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


def set_file_text(frame: Frame, steps: list[int], size: int = TILE_SIZE) -> str:
    return (f"NAVTILES {TILE_SET_VERSION} {size} {frame.origin_lat_e6} {frame.origin_lon_e6}\n"
            f"S {' '.join(str(s) for s in steps)}\n")


def parse_set_file(text: str) -> tuple[Frame, int, list[int]]:
    lines = text.splitlines()
    head = lines[0].split()
    if head[0] != "NAVTILES" or int(head[1]) != TILE_SET_VERSION:
        raise ValueError("not a version 1 tile set")
    steps = []
    for line in lines[1:]:
        parts = line.split()
        if parts and parts[0] == "S":
            steps = [int(p) for p in parts[1:]]
    return Frame(int(head[3]), int(head[4])), int(head[2]), steps


# --- Style ----------------------------------------------------------------------
# 64 colours on a black watch face. The route is cyan, the user white, the next
# turn yellow and the destination red, so the map avoids those.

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

def render_tile(features: list[Feature], ids: list[int], mpp: float, col: int, row: int,
                size: int = TILE_SIZE) -> bytes:
    """One tile's pixels (a colour 0..63 per byte, row order)."""
    from PIL import Image, ImageDraw

    img = Image.new("L", (size, size), BLACK)
    draw = ImageDraw.Draw(img)
    ox, oy = col * size, row * size

    def to_px(points):
        return [(x / mpp - ox, -y / mpp - oy) for x, y in points]

    for i in ids:
        f = features[i]
        style = f.style
        if mpp > style.max_mpp:
            continue
        if f.kind == "line":
            width = max(style.min_px, round(style.width_m / mpp))
            pts = to_px(f.lines[0])
            draw.line(pts, fill=style.colour, width=width, joint="curve" if width > 2 else None)
        elif not f.holes:
            draw.polygon(to_px(f.lines[0]), fill=style.colour)
        else:
            mask = Image.new("1", (size, size), 0)
            mdraw = ImageDraw.Draw(mask)
            mdraw.polygon(to_px(f.lines[0]), fill=1)
            for hole in f.holes:
                mdraw.polygon(to_px(hole), fill=0)
            img.paste(style.colour, (0, 0, size, size), mask)
    return img.tobytes()


def build(args) -> int:
    min_lon, min_lat, max_lon, max_lat = args.bbox
    if not (min_lon < max_lon and min_lat < max_lat):
        sys.exit("bbox must be MIN_LON MIN_LAT MAX_LON MAX_LAT")
    frame = Frame(round((min_lat + max_lat) / 2 * 1e6), round((min_lon + max_lon) / 2 * 1e6))
    lo = frame.to_metres(min_lat, min_lon)
    hi = frame.to_metres(max_lat, max_lon)
    box_m = (lo[0], lo[1], hi[0], hi[1])
    steps = sorted(int(s) for s in args.steps.split(","))
    for s in steps:
        if s not in ZOOM_METRES_PER_PIXEL:
            sys.exit(f"step {s} is not one of the watch's {ZOOM_METRES_PER_PIXEL}")

    pbf = Path(args.pbf) if args.pbf else fetch_geofabrik(args.geofabrik, Path(args.cache))
    print(f"area {hi[0] - lo[0]:.0f} x {hi[1] - lo[1]:.0f} m, origin {frame.origin_lat_e6} {frame.origin_lon_e6}")
    t0 = time.monotonic()
    features = load_features(pbf, frame, box_m)
    print(f"{len(features)} features from {pbf.name} in {time.monotonic() - t0:.1f} s")

    out = Path(args.out)
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    total_tiles = total_bytes = 0
    for mpp in steps:
        t0 = time.monotonic()
        index = GridIndex(features, TILE_SIZE * mpp)
        cols, rows = tile_range(lo, hi, mpp)
        tiles: dict[tuple[int, int], bytes] = {}
        for col in cols:
            for row in rows:
                tile_box = (col * TILE_SIZE * mpp - mpp, -(row + 1) * TILE_SIZE * mpp - mpp,
                            (col + 1) * TILE_SIZE * mpp + mpp, -row * TILE_SIZE * mpp + mpp)
                ids = index.query(tile_box)
                if not ids:
                    continue
                pixels = render_tile(features, ids, mpp, col, row)
                if not any(pixels):
                    continue   # all black: the watch draws black for a missing tile anyway
                tiles[(col, row)] = encode_tile(pixels, TILE_SIZE, TILE_SIZE)
        pack = encode_pack(tiles, cols, rows)
        (out / pack_name(mpp)).write_bytes(pack)
        print(f"{mpp:>2} m/px: {len(tiles):>5} of {len(cols) * len(rows):>5} tiles, "
              f"{len(pack) / 1e6:6.2f} MB, {time.monotonic() - t0:5.1f} s")
        total_tiles += len(tiles)
        total_bytes += len(pack)
    (out / SET_FILE).write_text(set_file_text(frame, steps))
    print(f"total {total_tiles} tiles, {total_bytes / 1e6:.2f} MB in {out}")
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


# --- Preview and install ----------------------------------------------------------

def preview(args) -> int:
    from PIL import Image

    root = Path(args.set)
    frame, size, steps = parse_set_file((root / SET_FILE).read_text())
    mpp = args.zoom
    if mpp not in steps:
        sys.exit(f"the set has steps {steps}")
    if args.centre:
        cx, cy = frame.to_metres(*args.centre)
    else:
        cx = cy = 0.0
    half = args.size // 2
    left, top = round(cx / mpp) - half, round(-cy / mpp) - half
    img = Image.new("RGB", (args.size, args.size))
    pack = (root / pack_name(mpp)).read_bytes()
    for col in range(left // size, (left + args.size - 1) // size + 1):
        for row in range(top // size, (top + args.size - 1) // size + 1):
            record = pack_tile(pack, col, row)
            if record is None:
                continue
            w, h, pixels = decode_tile(record)
            rgb = Image.new("RGB", (w, h))
            rgb.putdata([tile_colour_to_rgb(c) for c in pixels])
            img.paste(rgb, (col * size - left, row * size - top))
    img.save(args.png)
    print(f"wrote {args.png}")
    return 0


def remove_apple_double(root: Path) -> int:
    removed = 0
    for dirpath, _, files in os.walk(root):
        for name in files:
            if name.startswith("._") or name == ".DS_Store":
                os.remove(os.path.join(dirpath, name))
                removed += 1
    return removed


def install(args) -> int:
    src = Path(args.set)
    parse_set_file((src / SET_FILE).read_text())   # refuse anything that is not a tile set
    app = Path(args.watch) / WATCH_APP_DIR
    if not app.is_dir():
        sys.exit(f"{app} not found: is the watch mounted and the Navigate app installed?")
    dest = app / TILE_DIR
    if dest.exists():
        print(f"replacing {dest}")
        shutil.rmtree(dest)
    dest.mkdir()
    t0 = time.monotonic()
    packs = sorted(src.glob("*.pack"))
    # A few large files rather than thousands of small ones: the watch's exFAT volume, as macOS
    # writes it over USB, was damaged by a copy of ~6,000 tile files (and their ._ companions).
    # Plain copies (no metadata), set.txt last so a cut-short copy has no set file.
    for path in packs:
        shutil.copyfile(path, dest / path.name)
    shutil.copyfile(src / SET_FILE, dest / SET_FILE)
    # macOS also leaves ._ companions for the folders it touched, beside them.
    removed = remove_apple_double(app)
    stray = app.parent / ("._" + app.name)
    if stray.exists():
        stray.unlink()
        removed += 1
    os.sync()
    size = sum(p.stat().st_size for p in packs)
    print(f"copied {len(packs)} packs ({size / 1e6:.1f} MB) to {dest} in {time.monotonic() - t0:.1f} s"
          + (f", removed {removed} macOS metadata files" if removed else ""))
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)

    b = sub.add_parser("build", help="render a tile set for a bounding box")
    src = b.add_mutually_exclusive_group(required=True)
    src.add_argument("--pbf", help="OpenStreetMap extract (.osm.pbf) covering the box")
    src.add_argument("--geofabrik", metavar="REGION", help="download this Geofabrik extract, e.g. europe/monaco")
    b.add_argument("--cache", default="build/osm", help="where downloaded extracts are kept")
    # Separate numbers, not one comma-joined value: argparse takes "-108.6,45.6" for an option.
    b.add_argument("--bbox", required=True, type=float, nargs=4,
                   metavar=("MIN_LON", "MIN_LAT", "MAX_LON", "MAX_LAT"))
    b.add_argument("--steps", default=",".join(str(s) for s in ZOOM_METRES_PER_PIXEL),
                   help="metres per pixel, comma-separated (default: all of the watch's)")
    b.add_argument("--out", required=True, help="output folder (replaced)")
    b.set_defaults(func=build)

    v = sub.add_parser("preview", help="decode tiles around a point into a PNG")
    v.add_argument("--set", required=True)
    v.add_argument("--zoom", type=int, required=True, help="metres per pixel")
    v.add_argument("--centre", type=float, nargs=2, metavar=("LAT", "LON"), help="default: the set's origin")
    v.add_argument("--size", type=int, default=720)
    v.add_argument("--png", required=True)
    v.set_defaults(func=preview)

    i = sub.add_parser("install", help="copy a tile set to the watch over USB")
    i.add_argument("--set", required=True)
    i.add_argument("--watch", default="/Volumes/UNA WATCH", help="the watch's USB volume")
    i.set_defaults(func=install)

    args = p.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
