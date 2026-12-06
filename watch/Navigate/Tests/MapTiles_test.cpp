#include <gtest/gtest.h>

#include <cmath>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "KernelTestDoubles.hpp"
#include "MapTiles.hpp"
#include "TestRoutes.hpp"

using namespace Nav;

namespace {

std::unique_ptr<Route> loadL()
{
    auto r = std::make_unique<Route>();
    SDK::TestSupport::KernelFixture f;
    f.fileSystem.seedFile("route.txt", TestRoutes::lRoute());
    EXPECT_EQ(loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Ok);
    return r;
}

TileSet setAt(int32_t lat, int32_t lon, int32_t size = 256)
{
    TileSet s;
    s.originLatE6 = lat;
    s.originLonE6 = lon;
    s.tileSize = size;
    s.zoomMask = 0x3F;
    return s;
}

/// Identity-like table: RGB565 value = colour index, so tests read colours back directly.
struct IndexTable {
    uint16_t v[kTileColours];
    IndexTable() { for (size_t i = 0; i < kTileColours; ++i) v[i] = static_cast<uint16_t>(i); }
};

std::vector<uint8_t> header(uint16_t w, uint16_t h)
{
    return { 'N', 'V', 'T', '1', static_cast<uint8_t>(w & 0xFF), static_cast<uint8_t>(w >> 8),
             static_cast<uint8_t>(h & 0xFF), static_cast<uint8_t>(h >> 8) };
}

constexpr uint16_t kUntouched = 0xFFFF;

} // namespace

// --- set.txt -----------------------------------------------------------------

TEST(MapTiles, ParsesTheSetFile)
{
    TileSet s;
    ASSERT_TRUE(parseTileSet("NAVTILES 1 256 45000000 -93000000\nS 1 2 4 8 16 32\n", s));
    EXPECT_EQ(s.tileSize, 256);
    EXPECT_EQ(s.originLatE6, 45000000);
    EXPECT_EQ(s.originLonE6, -93000000);
    for (int z = 0; z < kZoomSteps; ++z) EXPECT_TRUE(s.hasZoom(z)) << z;
    EXPECT_FALSE(s.hasZoom(kZoomWholeRoute));
    EXPECT_FALSE(s.hasZoom(-1));
}

TEST(MapTiles, SetFileListsOnlySomeSteps)
{
    TileSet s;
    ASSERT_TRUE(parseTileSet("NAVTILES 1 128 1 2\r\nX future line\r\nS 2 32 3\r\n", s));
    EXPECT_FALSE(s.hasZoom(0));
    EXPECT_TRUE(s.hasZoom(1));    // 2 m/px
    EXPECT_FALSE(s.hasZoom(2));
    EXPECT_TRUE(s.hasZoom(5));    // 32 m/px
}

TEST(MapTiles, RejectsBadSetFiles)
{
    TileSet s;
    EXPECT_FALSE(parseTileSet("", s));
    EXPECT_FALSE(parseTileSet("NAVTILES 2 256 0 0\n", s));          // version
    EXPECT_FALSE(parseTileSet("NAVTILES 1 100 0 0\n", s));          // tile size
    EXPECT_FALSE(parseTileSet("NAVTILES 1 1024 0 0\n", s));
    EXPECT_FALSE(parseTileSet("NAVTILES 1 256 0\n", s));            // missing field
    EXPECT_FALSE(parseTileSet("NAVTILES 1 256 91000000 0\n", s));   // latitude
    EXPECT_FALSE(parseTileSet("NAVTILES 1 256 1x 0\n", s));
    EXPECT_FALSE(parseTileSet("NAVTILESX 1 256 0 0\n", s));
}

TEST(MapTiles, LoadsTheSetFromTheFileSystem)
{
    SDK::TestSupport::KernelFixture f;
    TileSet s;
    EXPECT_FALSE(loadTileSet(f.fileSystem, kTileSetFile, s));
    f.fileSystem.seedFile(kTileSetFile, "NAVTILES 1 256 45000000 -93000000\nS 4\n");
    ASSERT_TRUE(loadTileSet(f.fileSystem, kTileSetFile, s));
    EXPECT_TRUE(s.hasZoom(2));
    EXPECT_FALSE(s.hasZoom(1));
}

// --- Grid --------------------------------------------------------------------

TEST(MapTiles, SameOriginMapsTheViewCentreDirectly)
{
    auto r = loadL();
    const TileSet s = setAt(TestRoutes::kLat0, TestRoutes::kLon0);
    MapView v;
    v.centreX = 100;    // 100 m east
    v.centreY = 250;    // 250 m north
    v.metresPerPixel = 2;
    const MapPixel p = viewCentrePixel(s, *r, v);
    EXPECT_EQ(p.x, 50);
    EXPECT_EQ(p.y, -125);   // north is up: negative map y
}

TEST(MapTiles, DifferentOriginShiftsByTheOriginsDistance)
{
    auto r = loadL();
    // Set origin 1000 m south and 400 m west of the route's first point.
    const TileSet s = setAt(TestRoutes::latAt(-1000), TestRoutes::lonAt(-400));
    MapView v;
    v.centreX = 0;
    v.centreY = 0;
    v.metresPerPixel = 4;
    const MapPixel p = viewCentrePixel(s, *r, v);
    EXPECT_NEAR(p.x, 100, 1);
    EXPECT_NEAR(p.y, -250, 1);

    v.centreX = 500;
    v.centreY = 500;
    const MapPixel q = viewCentrePixel(s, *r, v);
    EXPECT_NEAR(q.x, 225, 1);
    EXPECT_NEAR(q.y, -375, 1);
}

TEST(MapTiles, TheRouteLineAndTheTilesAgreeOnScreen)
{
    // A route point drawn by MapView::toScreen falls on the screen pixel that
    // shows the same place on the tiles, at every zoom step.
    auto r = loadL();
    const TileSet s = setAt(TestRoutes::latAt(-3000), TestRoutes::lonAt(2000));
    for (int z = 0; z < kZoomSteps; ++z) {
        const MapView v = makeView(*r, z, true, 30, 260);
        const MapPixel c = viewCentrePixel(s, *r, v);
        const uint16_t i = 10;   // the corner, 500 m north of the first point
        const ScreenPoint onScreen = v.toScreen(r->x[i], r->y[i]);
        const float mpp = kZoomMetresPerPixel[z];
        // The corner in the set's frame: 2000 m west and 3500 m north of its origin.
        const int32_t mapX = static_cast<int32_t>(std::lround(-2000 / mpp));
        const int32_t mapY = static_cast<int32_t>(std::lround(-3500 / mpp));
        EXPECT_NEAR(onScreen.x, kScreenCentre + mapX - c.x, 1) << "zoom " << z;
        EXPECT_NEAR(onScreen.y, kScreenCentre + mapY - c.y, 1) << "zoom " << z;
    }
}

TEST(MapTiles, AlignedCentreNeedsFourTiles)
{
    TilePlacement t[kMaxVisibleTiles];
    // Centre on a tile corner: the screen is split evenly over 4 tiles.
    const size_t n = visibleTiles({ 256, 256 }, 256, t, kMaxVisibleTiles);
    ASSERT_EQ(n, 4u);
    EXPECT_EQ(t[0].col, 0); EXPECT_EQ(t[0].row, 0);
    EXPECT_EQ(t[0].screenX, -136); EXPECT_EQ(t[0].screenY, -136);
    EXPECT_EQ(t[3].col, 1); EXPECT_EQ(t[3].row, 1);
    EXPECT_EQ(t[3].screenX, 120); EXPECT_EQ(t[3].screenY, 120);
}

TEST(MapTiles, ScreenInsideOneTile)
{
    TilePlacement t[kMaxVisibleTiles];
    // Map pixels 8..247 on both axes: all inside tile (0, 0).
    const size_t n = visibleTiles({ 128, 128 }, 256, t, kMaxVisibleTiles);
    ASSERT_EQ(n, 1u);
    EXPECT_EQ(t[0].screenX, -8);
    EXPECT_EQ(t[0].screenY, -8);
}

TEST(MapTiles, NegativeTilesUseFloorDivision)
{
    TilePlacement t[kMaxVisibleTiles];
    // Map x -130..109, y -360..-121: columns -1 and 0, rows -2 and -1.
    const size_t n = visibleTiles({ -10, -240 }, 256, t, kMaxVisibleTiles);
    ASSERT_EQ(n, 4u);
    EXPECT_EQ(t[0].col, -1); EXPECT_EQ(t[0].row, -2);
    EXPECT_EQ(t[0].screenX, -256 + 130); EXPECT_EQ(t[0].screenY, -512 + 360);
    EXPECT_EQ(t[1].col, 0);  EXPECT_EQ(t[1].row, -2);
    EXPECT_EQ(t[2].col, -1); EXPECT_EQ(t[2].row, -1);
    EXPECT_EQ(t[3].col, 0);  EXPECT_EQ(t[3].row, -1);
    EXPECT_EQ(t[3].screenX, 130); EXPECT_EQ(t[3].screenY, -256 + 360);
}

TEST(MapTiles, SmallTilesNeedAtMostNine)
{
    TilePlacement t[kMaxVisibleTiles];
    EXPECT_EQ(visibleTiles({ 60, 60 }, kMinTileSize, t, kMaxVisibleTiles), 9u);
    EXPECT_EQ(visibleTiles({ 60, 60 }, kMinTileSize, t, 2), 2u);   // capped
    EXPECT_EQ(visibleTiles({ 0, 0 }, 0, t, kMaxVisibleTiles), 0u);
}

TEST(MapTiles, PackPaths)
{
    char path[kMaxTilePath];
    ASSERT_TRUE(tilePackPath(path, sizeof(path), 0));
    EXPECT_STREQ(path, "tiles/1.pack");
    ASSERT_TRUE(tilePackPath(path, sizeof(path), 5));
    EXPECT_STREQ(path, "tiles/32.pack");
    EXPECT_FALSE(tilePackPath(path, sizeof(path), kZoomWholeRoute));
    EXPECT_FALSE(tilePackPath(path, 8, 0));   // too short
}

namespace {
/// Pack header bytes: 256 px tiles, grid of @p cols x @p rows from (col0, row0).
void packHeader(uint8_t (&b)[kPackHeaderSize], int32_t col0, int32_t row0, uint16_t cols, uint16_t rows)
{
    const uint8_t fixed[8] = { 'N', 'V', 'P', '1', 0x00, 0x01, 0, 0 };
    std::memcpy(b, fixed, sizeof(fixed));
    for (int i = 0; i < 4; ++i) {
        b[8 + i]  = static_cast<uint8_t>(static_cast<uint32_t>(col0) >> (8 * i));
        b[12 + i] = static_cast<uint8_t>(static_cast<uint32_t>(row0) >> (8 * i));
    }
    b[16] = static_cast<uint8_t>(cols); b[17] = static_cast<uint8_t>(cols >> 8);
    b[18] = static_cast<uint8_t>(rows); b[19] = static_cast<uint8_t>(rows >> 8);
}
} // namespace

TEST(MapTiles, ParsesPackHeaders)
{
    uint8_t b[kPackHeaderSize];
    packHeader(b, -40, -3, 80, 300);
    TilePackHeader h;
    ASSERT_TRUE(parsePackHeader(b, h));
    EXPECT_EQ(h.tileSize, 256);
    EXPECT_EQ(h.col0, -40);
    EXPECT_EQ(h.row0, -3);
    EXPECT_EQ(h.cols, 80);
    EXPECT_EQ(h.rows, 300);

    b[3] = '2';
    EXPECT_FALSE(parsePackHeader(b, h));    // magic
    packHeader(b, 0, 0, 0, 1);
    EXPECT_FALSE(parsePackHeader(b, h));    // empty grid
    packHeader(b, 0, 0, 1, 1);
    b[5] = 0x04;                            // 1024 px tiles
    EXPECT_FALSE(parsePackHeader(b, h));
}

TEST(MapTiles, PackIndexPositions)
{
    TilePackHeader h;
    h.tileSize = 256; h.col0 = -2; h.row0 = -1; h.cols = 4; h.rows = 3;
    uint32_t pos = 0;
    ASSERT_TRUE(packIndexPosition(h, -2, -1, pos));
    EXPECT_EQ(pos, kPackHeaderSize);
    ASSERT_TRUE(packIndexPosition(h, 1, 1, pos));    // last: row 2, col 3 of the grid
    EXPECT_EQ(pos, kPackHeaderSize + (2 * 4 + 3) * kPackIndexEntry);
    EXPECT_FALSE(packIndexPosition(h, -3, 0, pos));
    EXPECT_FALSE(packIndexPosition(h, 2, 0, pos));
    EXPECT_FALSE(packIndexPosition(h, 0, -2, pos));
    EXPECT_FALSE(packIndexPosition(h, 0, 2, pos));

    const uint8_t entry[4] = { 0x78, 0x56, 0x34, 0x12 };
    EXPECT_EQ(readU32(entry), 0x12345678u);
}

TEST(MapTiles, ColoursFollowTheAbgr2222Order)
{
    EXPECT_EQ(tileColourToRgb565(0x00), 0x0000);
    EXPECT_EQ(tileColourToRgb565(0x3F), 0xFFFF);
    EXPECT_EQ(tileColourToRgb565(0x03), 0xF800);   // red
    EXPECT_EQ(tileColourToRgb565(0x0C), 0x07E0);   // green
    EXPECT_EQ(tileColourToRgb565(0x30), 0x001F);   // blue
    uint16_t table[kTileColours];
    fillRgb565Table(table);
    EXPECT_EQ(table[0x15], tileColourToRgb565(0x15));
}

// --- Decoder -----------------------------------------------------------------

TEST(MapTiles, DecodesLiteralsAndRuns)
{
    // 4 x 2 tile: one red pixel, 2 more red, one green, then 4 green (crossing the row).
    std::vector<uint8_t> f = header(4, 2);
    f.insert(f.end(), { 0x03, 0x41, 0x0C, 0x43 });
    std::vector<uint16_t> px(8, kUntouched);
    IndexTable table;
    TileDecoder d;
    d.begin({ px.data(), 4, 2, 0, 0 }, table.v, 0);
    ASSERT_TRUE(d.feed(f.data(), f.size()));
    EXPECT_TRUE(d.done());
    EXPECT_EQ(px, (std::vector<uint16_t>{ 3, 3, 3, 12, 12, 12, 12, 12 }));
}

TEST(MapTiles, LongRunsFillWholeTiles)
{
    // 128 x 128 = 16384 pixels: 1 literal, then runs of 3 x 4096, 4032 and 63.
    std::vector<uint8_t> f = header(128, 128);
    f.push_back(0x15);                            // 1
    for (int i = 0; i < 3; ++i) f.push_back(0xBF);   // + 3 x 4096
    f.push_back(0xBE);                            // + 4032
    f.push_back(0x7E);                            // + 63 = 16384
    std::vector<uint16_t> px(128 * 128, kUntouched);
    IndexTable table;
    TileDecoder d;
    d.begin({ px.data(), 128, 128, 0, 0 }, table.v, 128);
    ASSERT_TRUE(d.feed(f.data(), f.size()));
    EXPECT_TRUE(d.done());
    for (uint16_t v : px) ASSERT_EQ(v, 0x15);
}

TEST(MapTiles, ClipsToTheTarget)
{
    // A 4 x 4 tile of increasing colours, placed at (-1, 2) on a 3 x 3 target.
    std::vector<uint8_t> f = header(4, 4);
    for (uint8_t i = 0; i < 16; ++i) f.push_back(i);
    std::vector<uint16_t> px(9, kUntouched);
    IndexTable table;
    TileDecoder d;
    d.begin({ px.data(), 3, 3, -1, 2 }, table.v, 0);
    ASSERT_TRUE(d.feed(f.data(), f.size()));
    EXPECT_TRUE(d.done());
    // Only the tile's first row lands, on the target's last row, shifted left by one.
    EXPECT_EQ(px, (std::vector<uint16_t>{ kUntouched, kUntouched, kUntouched, kUntouched, kUntouched, kUntouched,
                                          1, 2, 3 }));
}

TEST(MapTiles, StopsOnceTheRestIsBelowTheTarget)
{
    std::vector<uint8_t> f = header(4, 4);
    for (uint8_t i = 0; i < 16; ++i) f.push_back(i);
    std::vector<uint16_t> px(16, kUntouched);
    IndexTable table;
    TileDecoder d;
    d.begin({ px.data(), 4, 4, 0, 3 }, table.v, 0);   // only the tile's first row shows
    ASSERT_TRUE(d.feed(f.data(), 8 + 5));             // header + the first row + one pixel
    EXPECT_TRUE(d.done());
    EXPECT_EQ(px[12], 0);
    EXPECT_EQ(px[15], 3);
}

TEST(MapTiles, AcceptsTheFileInPieces)
{
    std::vector<uint8_t> f = header(4, 2);
    f.insert(f.end(), { 0x03, 0x41, 0x0C, 0x43 });
    std::vector<uint16_t> px(8, kUntouched);
    IndexTable table;
    TileDecoder d;
    d.begin({ px.data(), 4, 2, 0, 0 }, table.v, 0);
    for (uint8_t b : f) {
        ASSERT_TRUE(d.feed(&b, 1));
    }
    EXPECT_TRUE(d.done());
    EXPECT_EQ(px[7], 12);
}

TEST(MapTiles, RejectsBadTiles)
{
    IndexTable table;
    std::vector<uint16_t> px(16, kUntouched);
    TileDecoder d;

    std::vector<uint8_t> magic = { 'X', 'V', 'T', '1', 4, 0, 4, 0, 0x00 };
    d.begin({ px.data(), 4, 4, 0, 0 }, table.v, 0);
    EXPECT_FALSE(d.feed(magic.data(), magic.size()));

    std::vector<uint8_t> wrongSize = header(4, 4);
    d.begin({ px.data(), 4, 4, 0, 0 }, table.v, 256);
    EXPECT_FALSE(d.feed(wrongSize.data(), wrongSize.size()));

    std::vector<uint8_t> runFirst = header(4, 4);
    runFirst.push_back(0x41);   // a run with no colour yet
    d.begin({ px.data(), 4, 4, 0, 0 }, table.v, 0);
    EXPECT_FALSE(d.feed(runFirst.data(), runFirst.size()));

    std::vector<uint8_t> reserved = header(4, 4);
    reserved.push_back(0xC0);
    d.begin({ px.data(), 4, 4, 0, 0 }, table.v, 0);
    EXPECT_FALSE(d.feed(reserved.data(), reserved.size()));

    std::vector<uint8_t> tooMany = header(4, 4);
    tooMany.insert(tooMany.end(), { 0x01, 0x4F });   // 1 + 16 pixels
    d.begin({ px.data(), 4, 4, 0, 0 }, table.v, 0);
    EXPECT_FALSE(d.feed(tooMany.data(), tooMany.size()));
    EXPECT_TRUE(d.failed());

    std::vector<uint8_t> shortFile = header(4, 4);
    shortFile.push_back(0x01);
    d.begin({ px.data(), 4, 4, 0, 0 }, table.v, 0);
    EXPECT_TRUE(d.feed(shortFile.data(), shortFile.size()));
    EXPECT_FALSE(d.done());   // the caller sees the file ended early
}
