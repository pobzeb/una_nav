"""Tests for maptiles.py: run with  python -m unittest discover tools/maptiles"""

import math
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import maptiles as mt  # noqa: E402


class TileFileTest(unittest.TestCase):
    def test_matches_the_watch_decoder_test(self):
        # Same bytes as MapTiles.DecodesLiteralsAndRuns in the watch's unit tests.
        data = mt.encode_tile(bytes([3, 3, 3, 12, 12, 12, 12, 12]), 4, 2)
        self.assertEqual(data, b"NVT1\x04\x00\x02\x00" + bytes([0x03, 0x41, 0x0C, 0x43]))

    def test_long_runs(self):
        data = mt.encode_tile(bytes([0x15]) * (128 * 128), 128, 128)
        # Same bytes as MapTiles.LongRunsFillWholeTiles.
        self.assertEqual(data[8:], bytes([0x15, 0xBF, 0xBF, 0xBF, 0xBE, 0x7E]))

    def test_round_trip(self):
        pixels = bytes((i * 7 // 300) % 64 for i in range(256 * 256))
        w, h, back = mt.decode_tile(mt.encode_tile(pixels, 256, 256))
        self.assertEqual((w, h), (256, 256))
        self.assertEqual(back, pixels)

    def test_rejects_bad_input(self):
        with self.assertRaises(ValueError):
            mt.encode_tile(bytes([64]), 1, 1)
        with self.assertRaises(ValueError):
            mt.encode_tile(bytes(3), 2, 2)
        with self.assertRaises(ValueError):
            mt.decode_tile(b"NVT1\x02\x00\x02\x00\x01")   # too few pixels

    def test_colours(self):
        self.assertEqual(mt.colour(3, 0, 0), 0x03)
        self.assertEqual(mt.colour(0, 3, 0), 0x0C)
        self.assertEqual(mt.colour(0, 0, 3), 0x30)
        self.assertEqual(mt.tile_colour_to_rgb(mt.colour(1, 2, 3)), (85, 170, 255))


class PackTest(unittest.TestCase):
    def test_header_and_index_match_the_watch(self):
        a = mt.encode_tile(bytes([1]) * (128 * 128), 128, 128)
        b = mt.encode_tile(bytes([2]) * (128 * 128), 128, 128)
        pack = mt.encode_pack({(-2, -1): a, (1, 1): b}, range(-2, 2), range(-1, 2), size=128)
        header = b"NVP1" + bytes([128, 0, 0, 0]) + (-2).to_bytes(4, "little", signed=True) \
            + (-1).to_bytes(4, "little", signed=True) + bytes([4, 0, 3, 0])
        self.assertEqual(pack[:20], header)
        index_end = 20 + 4 * 12
        self.assertEqual(int.from_bytes(pack[20:24], "little"), index_end)   # first grid cell
        last = 20 + 4 * (2 * 4 + 3)
        self.assertEqual(int.from_bytes(pack[last:last + 4], "little"), index_end + len(a))
        self.assertEqual(int.from_bytes(pack[24:28], "little"), 0)          # no tile

    def test_tiles_come_back_out(self):
        tiles = {(c, r): mt.encode_tile(bytes([(c * 5 + r) % 64]) * (128 * 128), 128, 128)
                 for c in range(-1, 2) for r in range(0, 2) if (c, r) != (0, 1)}
        pack = mt.encode_pack(tiles, range(-1, 2), range(0, 2), size=128)
        for (c, r) in tiles:
            _, _, pixels = mt.decode_tile(mt.pack_tile(pack, c, r))
            self.assertEqual(pixels[0], (c * 5 + r) % 64)
        self.assertIsNone(mt.pack_tile(pack, 0, 1))    # empty cell
        self.assertIsNone(mt.pack_tile(pack, 5, 0))    # outside the grid


class GridTest(unittest.TestCase):
    def test_frame_matches_the_watch(self):
        f = mt.Frame(45000000, -93000000)
        x, y = f.to_metres(45.001, -92.999)
        self.assertAlmostEqual(y, 1000 * mt.METRES_PER_E6_LAT, places=6)
        self.assertAlmostEqual(x, 1000 * mt.METRES_PER_E6_LAT * 0.7071068, places=3)

    def test_frame_round_trip(self):
        f = mt.Frame(45000000, -93000000)
        x, y = f.from_e6(45004497, -92993640)
        self.assertEqual(f.to_e6(x, y), (45004497, -92993640))


class RouteMapTest(unittest.TestCase):
    def test_header_matches_the_watch_test(self):
        # Same bytes as MapTiles.ParsesTheRouteMapHeader in the watch's unit tests.
        b = mt.MAP_HEADER.pack(b"NVR1", 7, 45000000, -93000000, 2, 0, 45002000, -92998000, 12345, 44, 20044, 90000)
        self.assertEqual(len(b), 44)
        self.assertEqual(b[16:20], bytes([2, 0, 0, 0]))
        self.assertEqual(b[28:32], (12345).to_bytes(4, "little"))

    def test_file_round_trip(self):
        frame = mt.Frame(45000000, -93000000)
        overview = mt.encode_tile(bytes([5]) * (240 * 240), 240, 240)
        pack = mt.encode_pack({(0, 0): mt.encode_tile(bytes([7]) * (128 * 128), 128, 128)}, range(0, 1), range(0, 1), 128)
        data = mt.encode_route_map(42, frame, 2, (45001000, -92999000, 3683, overview), pack)
        m = mt.parse_route_map(data)
        self.assertEqual((m["route_id"], m["mpp"], m["overview_e6"]), (42, 2, (45001000, -92999000)))
        self.assertAlmostEqual(m["overview_mpp"], 3.683)
        self.assertEqual(mt.decode_tile(m["overview"])[2][0], 5)
        self.assertEqual(mt.decode_tile(mt.pack_tile(m["pack"], 0, 0))[2][0], 7)
        offsets = mt.MAP_HEADER.unpack_from(data)
        self.assertEqual(offsets[9], 44)                       # overview right after the header
        self.assertEqual(offsets[10], 44 + len(overview))      # then the pack
        self.assertEqual(offsets[11], len(data))
        with self.assertRaises(ValueError):
            mt.parse_route_map(data[:-1])                       # still arriving

    def test_parts_are_optional(self):
        data = mt.encode_route_map(42, mt.Frame(1, 2), 2, None, None)
        self.assertEqual(len(data), 44)
        self.assertIsNone(mt.parse_route_map(data)["pack"])

    def test_read_route(self):
        text = "NAVROUTE 1 9 walk metric 100 2 1\nP 45000000 -93000000\nP 45000900 -93000000\nS 10 1 Arrive\nEND 9\n"
        self.assertEqual(mt.read_route(text), (9, [(45000000, -93000000), (45000900, -93000000)]))

    def test_whole_route_view_matches_the_watch(self):
        # The L route of the watch's tests: 500 m north, then 500 m east.
        cx, cy, mpp = mt.whole_route_view([(0, 0), (0, 500), (500, 500)])
        self.assertEqual((cx, cy), (250, 250))
        self.assertAlmostEqual(mpp, math.hypot(500, 500) / 192)
        self.assertEqual(mt.whole_route_view([(0, 0), (10, 0)])[2], 0.5)   # never closer than 0.5 m/px

    def test_corridor_follows_the_route(self):
        # 1 km straight east at 2 m/px: map x 0..500 px on row 0. 128 px tiles, 180 px reach.
        tiles = mt.corridor_tiles([(0, 0), (1000, 0)], 2)
        cols = sorted({c for c, _ in tiles})
        rows = sorted({r for _, r in tiles})
        self.assertEqual(cols, list(range(-2, 6)))   # -180..680 px
        self.assertEqual(rows, [-2, -1, 0, 1])       # -180..180 px
        self.assertNotIn((-2, -2), tiles)            # corner farther than 180 px from the start
        self.assertIn((0, -2), tiles)


class RenderTest(unittest.TestCase):
    def test_line_lands_on_the_expected_pixels(self):
        style = mt.LINE_STYLES[("highway", "primary")]
        # A west-east road 100 m north of the origin, at 1 m/px: map y = -100, i.e. tile row -1, pixel row 156.
        f = mt.Feature(style.order, "line", style, (-50, 99, 50, 101), [[(-50, 100), (50, 100)]])
        pixels = mt.render_tile([f], [0], 1, 0, -1, 256)
        row = 256 - 100
        self.assertEqual(pixels[row * 256 + 10], style.colour)
        self.assertEqual(pixels[(row - 20) * 256 + 10], mt.BLACK)
        self.assertEqual(pixels[row * 256 + 100], mt.BLACK)   # past the road's east end

    def test_holes_stay_black(self):
        style = mt.AREA_STYLES[("leisure", "park")]
        outer = [(0, 0), (200, 0), (200, -200), (0, -200)]
        hole = [(50, -50), (150, -50), (150, -150), (50, -150)]
        f = mt.Feature(style.order, "area", style, (0, -200, 200, 0), [outer], [hole])
        pixels = mt.render_tile([f], [0], 1, 0, 0, 256)
        self.assertEqual(pixels[20 * 256 + 20], style.colour)
        self.assertEqual(pixels[100 * 256 + 100], mt.BLACK)

    def test_long_route_overviews_keep_the_coarsest_classes(self):
        road = mt.LINE_STYLES[("highway", "motorway")]
        f = mt.Feature(road.order, "line", road, (-5000, -1, 5000, 1), [[(-5000, 0), (5000, 0)]])
        pixels = mt.render_image([f], [0], 80, -120, -120, 240, 240)   # 80 m/px, past the style's 32
        self.assertEqual(pixels[120 * 240 + 120], road.colour)
        street = mt.LINE_STYLES[("highway", "residential")]
        g = mt.Feature(street.order, "line", street, (-5000, -1, 5000, 1), [[(-5000, 0), (5000, 0)]])
        self.assertFalse(any(mt.render_image([g], [0], 80, -120, -120, 240, 240)))

    def test_coarse_steps_hide_small_features(self):
        style = mt.AREA_STYLES[("building", "*")]
        f = mt.Feature(style.order, "area", style, (0, -50, 50, 0), [[(0, 0), (50, 0), (50, -50), (0, -50)]])
        self.assertTrue(any(mt.render_tile([f], [0], 1, 0, 0, 256)))
        self.assertFalse(any(mt.render_tile([f], [0], 4, 0, 0, 256)))


if __name__ == "__main__":
    unittest.main()
