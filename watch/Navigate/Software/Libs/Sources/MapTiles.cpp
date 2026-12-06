/**
 * @file    MapTiles.cpp
 * @brief   Offline map tiles: grid, set file and tile decoding.
 */
#include "MapTiles.hpp"

#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace Nav {

namespace {

constexpr size_t   kMaxSetFile    = 256;
constexpr uint8_t  kCodeMask      = 0xC0;
constexpr uint8_t  kCodeLiteral   = 0x00;
constexpr uint8_t  kCodeShortRun  = 0x40;
constexpr uint8_t  kCodeLongRun   = 0x80;
constexpr uint8_t  kValueMask     = 0x3F;
constexpr uint32_t kLongRunUnit   = 64;
constexpr uint8_t  kTileMagic[4]  = { 'N', 'V', 'T', '1' };
constexpr uint8_t  kPackMagic[4]  = { 'N', 'V', 'P', '1' };
constexpr uint8_t  kChannelLevel  = 85;   ///< 8-bit step between the 4 levels of a 2-bit channel

int32_t roundToInt(float v) { return static_cast<int32_t>(v >= 0 ? v + 0.5f : v - 0.5f); }

/// Floor division, also for negative values.
int32_t floorDiv(int32_t a, int32_t b)
{
    const int32_t q = a / b;
    return (a % b != 0 && (a < 0) != (b < 0)) ? q - 1 : q;
}

/// Next space-separated integer on the line; false if there is none.
bool nextInt(const char*& p, long& out)
{
    while (*p == ' ') ++p;
    if (*p == '\0' || *p == '\n' || *p == '\r') return false;
    char* end = nullptr;
    out = std::strtol(p, &end, 10);
    if (end == p || (*end != ' ' && *end != '\0' && *end != '\n' && *end != '\r')) return false;
    p = end;
    return true;
}

/// Advance @p p past the current line; false at the end of the text.
bool nextLine(const char*& p)
{
    while (*p && *p != '\n') ++p;
    if (*p == '\0') return false;
    ++p;
    return true;
}

bool startsWith(const char* p, const char* word)
{
    const size_t n = std::strlen(word);
    return std::strncmp(p, word, n) == 0 && (p[n] == ' ' || p[n] == '\0' || p[n] == '\n' || p[n] == '\r');
}

} // namespace

// --- Tile set ----------------------------------------------------------------

bool parseTileSet(const char* text, TileSet& out)
{
    // NAVTILES <version> <tileSize> <originLat> <originLon>
    // S <metresPerPixel> ...
    out = TileSet{};
    const char* p = text;
    if (!startsWith(p, "NAVTILES")) return false;
    p += std::strlen("NAVTILES");
    long version = 0, size = 0, lat = 0, lon = 0;
    if (!nextInt(p, version) || !nextInt(p, size) || !nextInt(p, lat) || !nextInt(p, lon)) return false;
    if (version != static_cast<long>(kTileSetVersion)) return false;
    if (size < kMinTileSize || size > kMaxTileSize) return false;
    if (lat < -90000000L || lat > 90000000L || lon < -180000000L || lon > 180000000L) return false;
    out.tileSize    = static_cast<int32_t>(size);
    out.originLatE6 = static_cast<int32_t>(lat);
    out.originLonE6 = static_cast<int32_t>(lon);

    while (nextLine(p)) {
        if (!startsWith(p, "S")) continue;   // unknown lines are for later versions
        ++p;
        long mpp = 0;
        while (nextInt(p, mpp)) {
            for (int z = 0; z < kZoomSteps; ++z) {
                if (static_cast<long>(kZoomMetresPerPixel[z]) == mpp) out.zoomMask |= 1u << z;
            }
        }
    }
    return true;
}

bool loadTileSet(SDK::Interface::IFileSystem& fs, const char* path, TileSet& out)
{
    out = TileSet{};
    auto file = fs.file(path);
    if (!file || !file->open()) return false;
    char text[kMaxSetFile + 1];
    size_t len = 0;
    bool ok = true;
    while (len < kMaxSetFile) {
        size_t got = 0;
        if (!file->read(text + len, kMaxSetFile - len, got)) { ok = false; break; }
        if (got == 0) break;
        len += got;
    }
    file->close();
    text[len] = '\0';
    return ok && parseTileSet(text, out);
}

// --- Grid --------------------------------------------------------------------

MapPixel viewCentrePixel(const TileSet& set, const Route& route, const MapView& view)
{
    const float setMetresPerE6Lon = metresPerE6Lon(set.originLatE6);
    const float routeMetresPerE6Lon = route.localMetresPerE6Lon() > 0 ? route.localMetresPerE6Lon() : setMetresPerE6Lon;

    // Both frames are flat around their own origins: shift by the origins'
    // difference (integers first, for precision) and rescale east.
    const float east = static_cast<float>(route.lonE6[0] - set.originLonE6) * setMetresPerE6Lon +
                       view.centreX * (setMetresPerE6Lon / routeMetresPerE6Lon);
    const float north = static_cast<float>(route.latE6[0] - set.originLatE6) * kMetresPerE6Lat + view.centreY;
    return { roundToInt(east / view.metresPerPixel), roundToInt(-north / view.metresPerPixel) };
}

size_t visibleTiles(MapPixel centre, int32_t tileSize, TilePlacement* out, size_t cap)
{
    if (tileSize <= 0) return 0;
    // Screen pixel s shows map pixel centre + s - kScreenCentre.
    const int32_t left = centre.x - kScreenCentre;
    const int32_t top  = centre.y - kScreenCentre;
    const int32_t col0 = floorDiv(left, tileSize), col1 = floorDiv(left + kScreenSize - 1, tileSize);
    const int32_t row0 = floorDiv(top, tileSize),  row1 = floorDiv(top + kScreenSize - 1, tileSize);
    size_t n = 0;
    for (int32_t row = row0; row <= row1; ++row) {
        for (int32_t col = col0; col <= col1; ++col) {
            if (n >= cap) return n;
            out[n++] = { col, row, col * tileSize - left, row * tileSize - top };
        }
    }
    return n;
}

bool tilePackPath(char* out, size_t cap, int zoom)
{
    if (zoom < 0 || zoom >= kZoomSteps) return false;
    const int written = snprintf(out, cap, "tiles/%d.pack", static_cast<int>(kZoomMetresPerPixel[zoom]));
    return written > 0 && static_cast<size_t>(written) < cap;
}

uint32_t readU32(const uint8_t* b)
{
    return static_cast<uint32_t>(b[0]) | (static_cast<uint32_t>(b[1]) << 8) | (static_cast<uint32_t>(b[2]) << 16) |
           (static_cast<uint32_t>(b[3]) << 24);
}

bool parsePackHeader(const uint8_t (&b)[kPackHeaderSize], TilePackHeader& out)
{
    out = TilePackHeader{};
    if (std::memcmp(b, kPackMagic, sizeof(kPackMagic)) != 0) return false;
    const int32_t size = b[4] | (b[5] << 8);
    const int32_t cols = b[16] | (b[17] << 8);
    const int32_t rows = b[18] | (b[19] << 8);
    if (size < kMinTileSize || size > kMaxTileSize || cols == 0 || rows == 0) return false;
    out.tileSize = size;
    out.col0 = static_cast<int32_t>(readU32(b + 8));
    out.row0 = static_cast<int32_t>(readU32(b + 12));
    out.cols = cols;
    out.rows = rows;
    return true;
}

bool packIndexPosition(const TilePackHeader& pack, int32_t col, int32_t row, uint32_t& position)
{
    const int32_t c = col - pack.col0, r = row - pack.row0;
    if (c < 0 || r < 0 || c >= pack.cols || r >= pack.rows) return false;
    position = static_cast<uint32_t>(kPackHeaderSize + (static_cast<size_t>(r) * static_cast<size_t>(pack.cols) +
                                                        static_cast<size_t>(c)) * kPackIndexEntry);
    return true;
}

uint16_t tileColourToRgb565(uint8_t colour)
{
    const uint32_t r = (colour & 0x03u) * kChannelLevel;
    const uint32_t g = ((colour >> 2) & 0x03u) * kChannelLevel;
    const uint32_t b = ((colour >> 4) & 0x03u) * kChannelLevel;
    return static_cast<uint16_t>(((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
}

void fillRgb565Table(uint16_t (&table)[kTileColours])
{
    for (size_t c = 0; c < kTileColours; ++c) table[c] = tileColourToRgb565(static_cast<uint8_t>(c));
}

// --- Decoder -----------------------------------------------------------------

void TileDecoder::begin(const Target& target, const uint16_t* rgb565Table, int32_t expectedSize)
{
    *this = TileDecoder{};
    mTarget = target;
    mTable = rgb565Table;
    mExpectedSize = expectedSize;
}

void TileDecoder::emit(uint32_t count)
{
    if (mTotal - mPos < count) {   // more pixels than the tile has
        mFailed = true;
        return;
    }
    const int32_t w = mWidth;
    while (count > 0) {
        const int32_t tx = static_cast<int32_t>(mPos % static_cast<uint32_t>(w));
        const int32_t ty = static_cast<int32_t>(mPos / static_cast<uint32_t>(w));
        const int32_t dy = mTarget.y + ty;
        if (dy >= mTarget.height) {   // the rest of the tile is below the target
            mDone = true;
            return;
        }
        const uint32_t room = static_cast<uint32_t>(w - tx);
        const uint32_t run = count < room ? count : room;
        if (dy >= 0) {
            int32_t x0 = mTarget.x + tx;
            int32_t x1 = x0 + static_cast<int32_t>(run);
            if (x0 < 0) x0 = 0;
            if (x1 > mTarget.width) x1 = mTarget.width;
            uint16_t* row = mTarget.pixels + static_cast<size_t>(dy) * static_cast<size_t>(mTarget.width);
            for (int32_t x = x0; x < x1; ++x) row[x] = mColour;
        }
        mPos += run;
        count -= run;
    }
    if (mPos == mTotal) mDone = true;
}

bool TileDecoder::feed(const uint8_t* data, size_t size)
{
    size_t i = 0;
    while (mHeaderGot < kTileHeaderSize && i < size) {
        mHeader[mHeaderGot++] = data[i++];
        if (mHeaderGot == kTileHeaderSize) {
            mWidth  = mHeader[4] | (mHeader[5] << 8);
            mHeight = mHeader[6] | (mHeader[7] << 8);
            const bool sizeOk = mWidth > 0 && mHeight > 0 && mWidth <= kMaxTileSize && mHeight <= kMaxTileSize &&
                                (mExpectedSize == 0 || (mWidth == mExpectedSize && mHeight == mExpectedSize));
            if (std::memcmp(mHeader, kTileMagic, sizeof(kTileMagic)) != 0 || !sizeOk) {
                mFailed = true;
                return false;
            }
            mTotal = static_cast<uint32_t>(mWidth) * static_cast<uint32_t>(mHeight);
        }
    }
    for (; i < size && !mDone && !mFailed; ++i) {
        const uint8_t b = data[i];
        const uint8_t value = b & kValueMask;
        switch (b & kCodeMask) {
            case kCodeLiteral:
                mColour = mTable[value];
                mHaveColour = true;
                emit(1);
                break;
            case kCodeShortRun:
            case kCodeLongRun:
                if (!mHaveColour) {
                    mFailed = true;
                    break;
                }
                emit((b & kCodeMask) == kCodeShortRun ? value + 1u : (value + 1u) * kLongRunUnit);
                break;
            default:
                mFailed = true;
                break;
        }
    }
    return !mFailed;
}

} // namespace Nav
