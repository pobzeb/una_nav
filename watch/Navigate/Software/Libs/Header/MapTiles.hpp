/**
 * @file    MapTiles.hpp
 * @brief   Offline map tiles under the route map: the tile set's grid, which
 *          tiles cover the screen, finding a tile in its zoom step's pack file
 *          and decoding it. Pure logic, so it
 *          is unit-tested on the PC; the GUI reads the files and shows the
 *          pixels. File formats: docs/watch-files.md at the repository root.
 *
 * The tiles use the same flat local frame as the route (metres east and north
 * of an origin, see Route::toLocal), only around the tile set's own origin.
 * At zoom step z one map pixel is kZoomMetresPerPixel[z] metres, so tiles are
 * drawn 1:1 with no scaling. Map pixels count east (x) and south (y) from the
 * origin; tile (col, row) holds map pixels [col * size, (col + 1) * size) and
 * [row * size, (row + 1) * size).
 */
#pragma once

#include <cstddef>
#include <cstdint>

#include "MapProjection.hpp"
#include "Route.hpp"
#include "SDK/Interfaces/IFileSystem.hpp"

namespace Nav {

constexpr uint32_t kTileSetVersion = 1;
constexpr int32_t  kMinTileSize    = 128;
constexpr int32_t  kMaxTileSize    = 512;
constexpr size_t   kTileHeaderSize = 8;    ///< "NVT1", width and height (uint16, little-endian)
constexpr size_t   kPackHeaderSize = 20;   ///< "NVP1", tile size, reserved, col0, row0, cols, rows
constexpr size_t   kPackIndexEntry = 4;    ///< uint32 offset of a tile from the file start, 0 if none
constexpr size_t   kTileColours    = 64;   ///< 2 bits per channel
constexpr size_t   kMaxTilePath    = 24;
/// Tiles that can touch the screen: 240 px cross at most 3 tiles of kMinTileSize per axis.
constexpr size_t   kMaxVisibleTiles = 9;

constexpr const char* kTileSetFile = "tiles/set.txt";

/// Contents of tiles/set.txt.
struct TileSet {
    int32_t  originLatE6 = 0;
    int32_t  originLonE6 = 0;
    int32_t  tileSize    = 0;
    uint32_t zoomMask    = 0;   ///< bit z set: the set has tiles for kZoomMetresPerPixel[z]

    bool hasZoom(int zoom) const { return zoom >= 0 && zoom < kZoomSteps && (zoomMask & (1u << zoom)) != 0; }
};

/// Parse the whole text of tiles/set.txt. False if it is malformed or another version.
bool parseTileSet(const char* text, TileSet& out);

/// Read and parse tiles/set.txt (or @p path). False if missing or invalid.
bool loadTileSet(SDK::Interface::IFileSystem& fs, const char* path, TileSet& out);

/// A map pixel at one zoom step: x east, y south, from the tile set's origin.
struct MapPixel {
    int32_t x;
    int32_t y;
};

/// The map pixel at the centre of @p view, whose centre is in @p route's local frame.
MapPixel viewCentrePixel(const TileSet& set, const Route& route, const MapView& view);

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

/// "tiles/<metres per pixel>.pack". False if @p zoom has no step or @p cap is too small.
bool tilePackPath(char* out, size_t cap, int zoom);

/**
 * Header of a pack file: one per zoom step, holding a grid of cols x rows
 * tiles starting at (col0, row0). After the header comes the index, a uint32
 * offset per tile in row order (0: no tile), then the tiles, each a tile record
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

/// File position of tile (col, row)'s index entry; false if the pack's grid does not hold it.
bool packIndexPosition(const TilePackHeader& pack, int32_t col, int32_t row, uint32_t& position);

/// A little-endian uint32 (an index entry).
uint32_t readU32(const uint8_t* bytes);

/// RGB565 value of a tile colour: bits 5-4 blue, 3-2 green, 1-0 red (ABGR2222 without alpha).
uint16_t tileColourToRgb565(uint8_t colour);

/// tileColourToRgb565 for every colour.
void fillRgb565Table(uint16_t (&table)[kTileColours]);

/**
 * Streaming decoder for one tile record into part of a pixel buffer (clipped to
 * it). The record is the 8-byte header, then a run-length stream of the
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

    /// Start a tile. @p expectedSize: the tile set's size (the header must match), or 0 for any.
    void begin(const Target& target, const uint16_t* rgb565Table, int32_t expectedSize);

    /// Feed the next bytes of the file. Returns false once the data is invalid.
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
