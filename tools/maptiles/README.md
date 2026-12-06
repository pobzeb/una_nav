# maptiles

The reference implementation of `routemap.bin`, the map the phone sends to the watch with each
route. Its format is described in [docs/watch-files.md](../../docs/watch-files.md). The phone app
builds the same file from OpenStreetMap data fetched along the route. This tool builds it from a
Geofabrik extract instead, for the simulator and to check the phone's output.

```bash
pip install pillow osmium          # into the venv you use

# Build the map for a route.txt. --geofabrik downloads the extract once into build/osm/;
# --pbf uses a file you already have.
python tools/maptiles/maptiles.py route --geofabrik north-america/us/minnesota --route route.txt --out routemap.bin

# Look at it: the overview, plus the close-up around the route's start (or --centre-e6 LAT LON).
python tools/maptiles/maptiles.py preview --map routemap.bin --png preview.png

python -m unittest discover tools/maptiles
```

For the simulator, put `route.txt` and `routemap.bin` in the folder you pass with `--fs-root`.

The close-up is 2 m/px. It holds only the 128 px tiles within 180 px of the route. A 3.8 km route
through a city's downtown comes to about 310 KB. The sea is not drawn, because the coastline is
not part of a regional extract's areas. Map data © OpenStreetMap contributors, ODbL.
