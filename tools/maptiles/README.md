# maptiles

Offline map tiles for the Navigate watch app, rendered from OpenStreetMap data.
The format is described in [docs/watch-files.md](../../docs/watch-files.md#map-tiles--computer--watch-over-usb).

```bash
pip install pillow osmium          # into the venv you use

# Render a box (min lon, min lat, max lon, max lat) at all six zoom steps. --geofabrik downloads the
# extract once into build/osm/; --pbf uses a file you already have.
python tools/maptiles/maptiles.py build --geofabrik europe/monaco --bbox 7.405 43.723 7.440 43.752 --out build/tiles

# Look at the result: decodes the tiles around a point into a PNG.
python tools/maptiles/maptiles.py preview --set build/tiles --zoom 2 --png preview.png

# With the watch on USB: replaces /Apps/Navigate/tiles (set.txt and 6 packs) and removes macOS ._* files.
python tools/maptiles/maptiles.py install --set build/tiles --watch "/Volumes/UNA WATCH"

python -m unittest discover tools/maptiles
```

Pick the smallest [Geofabrik extract](https://download.geofabrik.de/) that covers the box. The
whole extract is read, and only what touches the box is kept. Each zoom step becomes one `.pack`
file. A 20 × 20 km city area at all six steps is 6,138 tiles and 22 MB, rendered in about 80 s.
Tiles that would be all black are left out of the packs.

The sea is not drawn. The OSM coastline is not part of a regional extract's areas, so the sea is
black like land. Map data © OpenStreetMap contributors, ODbL.
