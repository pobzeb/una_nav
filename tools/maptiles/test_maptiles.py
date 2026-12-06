"""Tests for maptiles.py: run with  python -m unittest discover tools/maptiles"""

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

    def test_tile_range_uses_floor_division(self):
        # Map x from -300 to 300 px, y (south) from -100 to 50 px at 2 m/px.
        cols, rows = mt.tile_range((-600, -100), (600, 200), 2)
        self.assertEqual(list(cols), [-2, -1, 0, 1])
        self.assertEqual(list(rows), [-1, 0])

    def test_paths_and_set_file(self):
        self.assertEqual(mt.pack_name(32), "32.pack")
        text = mt.set_file_text(mt.Frame(43737500, 7422500), [1, 2, 4])
        self.assertEqual(text, "NAVTILES 1 256 43737500 7422500\nS 1 2 4\n")
        frame, size, steps = mt.parse_set_file(text)
        self.assertEqual((frame.origin_lat_e6, size, steps), (43737500, 256, [1, 2, 4]))


class RenderTest(unittest.TestCase):
    def test_line_lands_on_the_expected_pixels(self):
        style = mt.LINE_STYLES[("highway", "primary")]
        # A west-east road 100 m north of the origin, at 1 m/px: map y = -100, i.e. tile row -1, pixel row 156.
        f = mt.Feature(style.order, "line", style, (-50, 99, 50, 101), [[(-50, 100), (50, 100)]])
        pixels = mt.render_tile([f], [0], 1, 0, -1)
        row = 256 - 100
        self.assertEqual(pixels[row * 256 + 10], style.colour)
        self.assertEqual(pixels[(row - 20) * 256 + 10], mt.BLACK)
        self.assertEqual(pixels[row * 256 + 100], mt.BLACK)   # past the road's east end

    def test_holes_stay_black(self):
        style = mt.AREA_STYLES[("leisure", "park")]
        outer = [(0, 0), (200, 0), (200, -200), (0, -200)]
        hole = [(50, -50), (150, -50), (150, -150), (50, -150)]
        f = mt.Feature(style.order, "area", style, (0, -200, 200, 0), [outer], [hole])
        pixels = mt.render_tile([f], [0], 1, 0, 0)
        self.assertEqual(pixels[20 * 256 + 20], style.colour)
        self.assertEqual(pixels[100 * 256 + 100], mt.BLACK)

    def test_coarse_steps_hide_small_features(self):
        style = mt.AREA_STYLES[("building", "*")]
        f = mt.Feature(style.order, "area", style, (0, -50, 50, 0), [[(0, 0), (50, 0), (50, -50), (0, -50)]])
        self.assertTrue(any(mt.render_tile([f], [0], 1, 0, 0)))
        self.assertFalse(any(mt.render_tile([f], [0], 4, 0, 0)))


if __name__ == "__main__":
    unittest.main()
