/**
 * @file    MapTiles.hpp
 * @brief   The map the phone sends with each route (routemap.bin): its header,
 *          which close-up tiles cover the screen, finding a tile in the
 *          file's pack, and decoding a tile. Pure logic, so it is unit-tested
 *          on the PC; the GUI reads the file and shows the pixels. File
 *          format: docs/watch-files.md at the repository root.
 *
 * The close-up tiles use the route's own local frame (metres east and north of
 * its first point, see Route::toLocal) at kZoomMetresPerPixel[0], so they are
 * drawn 1:1 with no scaling. Map pixels count east (x) and south (y) from that
 * point; tile (col, row) holds map pixels [col * size, (col + 1) * size) and
 * [row * size, (row + 1) * size). The overview is one screen-sized image of
 * the whole route, with its own centre and scale.
 */
#pragma once

#include <cstddef>
#include <cstdint>

#include "MapProjection.hpp"
#include "Route.hpp"

namespace Nav {

constexpr int32_t  kMinTileSize        = 128;
constexpr int32_t  kMaxTileSize        = 512;
constexpr size_t   kTileHeaderSize     = 8;    ///< "NVT1", width and height (uint16, little-endian)
constexpr size_t   kPackHeaderSize     = 20;   ///< "NVP1", tile size, reserved, col0, row0, cols, rows
constexpr size_t   kPackIndexEntry     = 4;    ///< uint32 offset of a tile from the pack's start, 0 if none
constexpr size_t   kRouteMapHeaderSize = 44;
constexpr size_t   kTileColours        = 64;   ///< 2 bits per channel
/// Tiles that can touch the screen: 240 px cross at most 3 tiles of kMinTileSize per axis.
constexpr size_t   kMaxVisibleTiles    = 9;

constexpr const char* kRouteMapFile = "routemap.bin";

/// The header of routemap.bin.
struct RouteMapHeader {
    uint32_t routeId                = 0;
    int32_t  originLatE6            = 0;   ///< the route's first point: the close-up grid's origin
    int32_t  originLonE6            = 0;
    int32_t  metresPerPixel         = 0;   ///< close-up scale
    int32_t  overviewLatE6          = 0;   ///< the overview's centre
    int32_t  overviewLonE6          = 0;
    float    overviewMetresPerPixel = 0;
    uint32_t overviewOffset         = 0;   ///< 0: no overview
    uint32_t packOffset             = 0;   ///< 0: no close-up tiles
    uint32_t fileSize               = 0;   ///< the whole file: if the watch has less, it is still arriving

    bool hasOverview() const { return overviewOffset != 0; }
    bool hasTiles() const { return packOffset != 0; }

    /// Whether this map belongs to @p route: same id and first point.
    bool matches(const Route& route) const;
};

/// Parse the first kRouteMapHeaderSize bytes of routemap.bin. False if it is not one.
bool parseRouteMapHeader(const uint8_t (&bytes)[kRouteMapHeaderSize], RouteMapHeader& out);

/// A map pixel at the close-up scale: x east, y south, from the route's first point.
struct MapPixel {
    int32_t x;
    int32_t y;
};

/// The map pixel at the centre of @p view (in the route's local frame).
MapPixel viewCentrePixel(const MapView& view);

/// A tile and where its top-left corner falls on the screen.
struct TilePlacement {
    int32_t col;
    int32_t row;
    int32_t screenX;
    int32_t screenY;
};

/**
 * The tiles that cover the kScreenSize square around @p centre (drawn at the
 * screen centre), row by row. Writes at most @p cap and returns how many.
 */
size_t visibleTiles(MapPixel centre, int32_t tileSize, TilePlacement* out, size_t cap);

/**
 * Header of a pack: a grid of cols x rows tiles starting at (col0, row0).
 * After the header comes the index, a uint32 offset per tile from the pack's
 * start, in row order (0: no tile), then the tiles, each a tile record
 * (TileDecoder). All values little-endian.
 */
struct TilePackHeader {
    int32_t tileSize = 0;
    int32_t col0 = 0;
    int32_t row0 = 0;
    int32_t cols = 0;
    int32_t rows = 0;
};

/// Parse the first kPackHeaderSize bytes of a pack. False if it is not a pack.
bool parsePackHeader(const uint8_t (&bytes)[kPackHeaderSize], TilePackHeader& out);

/// Position of tile (col, row)'s index entry from the pack's start; false if the grid does not hold it.
bool packIndexPosition(const TilePackHeader& pack, int32_t col, int32_t row, uint32_t& position);

/// A little-endian uint32.
uint32_t readU32(const uint8_t* bytes);

/// RGB565 value of a tile colour: bits 5-4 blue, 3-2 green, 1-0 red (ABGR2222 without alpha).
uint16_t tileColourToRgb565(uint8_t colour);

/// tileColourToRgb565 for every colour.
void fillRgb565Table(uint16_t (&table)[kTileColours]);

/**
 * Streaming decoder for one tile record into part of a pixel buffer (clipped
 * to it). The record is the 8-byte header, then a run-length stream of the
 * width x height pixels in row order:
 *   00cccccc   one pixel of colour c
 *   01nnnnnn   the previous colour n + 1 more times (1..64)
 *   10nnnnnn   the previous colour (n + 1) x 64 more times (64..4096)
 *   11xxxxxx   invalid
 * Runs may cross rows.
 */
class TileDecoder {
public:
    struct Target {
        uint16_t* pixels;   ///< width x height RGB565, row order
        int32_t   width;
        int32_t   height;
        int32_t   x;        ///< where the tile's top-left pixel goes (may be off the buffer)
        int32_t   y;
    };

    /// Start a tile. @p expectedSize: the width and height the header must have, or 0 for any.
    void begin(const Target& target, const uint16_t* rgb565Table, int32_t expectedSize);

    /// Feed the next bytes of the record. Returns false once the data is invalid.
    bool feed(const uint8_t* data, size_t size);

    /// Every pixel that can reach the target is out: stop reading.
    bool done() const { return mDone; }
    /// The data was invalid (bad header, unknown code, too many pixels).
    bool failed() const { return mFailed; }

private:
    void emit(uint32_t count);

    Target          mTarget{};
    const uint16_t* mTable = nullptr;
    int32_t         mExpectedSize = 0;
    uint8_t         mHeader[kTileHeaderSize]{};
    size_t          mHeaderGot = 0;
    int32_t         mWidth = 0;
    int32_t         mHeight = 0;
    uint32_t        mTotal = 0;
    uint32_t        mPos = 0;
    uint16_t        mColour = 0;
    bool            mHaveColour = false;
    bool            mDone = false;
    bool            mFailed = false;
};

} // namespace Nav
