/**
 * @file    MapTiles.cpp
 * @brief   The route's map: routemap.bin header, close-up grid, pack and tile decoding.
 */
#include "MapTiles.hpp"

#include <cstring>

namespace Nav {

namespace {

constexpr uint8_t  kCodeMask      = 0xC0;
constexpr uint8_t  kCodeLiteral   = 0x00;
constexpr uint8_t  kCodeShortRun  = 0x40;
constexpr uint8_t  kCodeLongRun   = 0x80;
constexpr uint8_t  kValueMask     = 0x3F;
constexpr uint32_t kLongRunUnit   = 64;
constexpr uint8_t  kTileMagic[4]  = { 'N', 'V', 'T', '1' };
constexpr uint8_t  kPackMagic[4]  = { 'N', 'V', 'P', '1' };
constexpr uint8_t  kMapMagic[4]   = { 'N', 'V', 'R', '1' };
constexpr uint8_t  kChannelLevel  = 85;    ///< 8-bit step between the 4 levels of a 2-bit channel
constexpr float    kMmPerMetre    = 1000.0f;

int32_t roundToInt(float v) { return static_cast<int32_t>(v >= 0 ? v + 0.5f : v - 0.5f); }

/// Floor division, also for negative values.
int32_t floorDiv(int32_t a, int32_t b)
{
    const int32_t q = a / b;
    return (a % b != 0 && (a < 0) != (b < 0)) ? q - 1 : q;
}

uint16_t readU16(const uint8_t* b) { return static_cast<uint16_t>(b[0] | (b[1] << 8)); }

} // namespace

// --- routemap.bin ------------------------------------------------------------

bool RouteMapHeader::matches(const Route& route) const
{
    return route.pointCount > 0 && routeId == route.id && originLatE6 == route.latE6[0] &&
           originLonE6 == route.lonE6[0];
}

bool parseRouteMapHeader(const uint8_t (&b)[kRouteMapHeaderSize], RouteMapHeader& out)
{
    // "NVR1", routeId, originLat, originLon, metresPerPixel (u16), reserved (u16), overviewLat,
    // overviewLon, overview mm per pixel, overviewOffset, packOffset, fileSize.
    out = RouteMapHeader{};
    if (std::memcmp(b, kMapMagic, sizeof(kMapMagic)) != 0) return false;
    RouteMapHeader h;
    h.routeId        = readU32(b + 4);
    h.originLatE6    = static_cast<int32_t>(readU32(b + 8));
    h.originLonE6    = static_cast<int32_t>(readU32(b + 12));
    h.metresPerPixel = readU16(b + 16);
    h.overviewLatE6  = static_cast<int32_t>(readU32(b + 20));
    h.overviewLonE6  = static_cast<int32_t>(readU32(b + 24));
    h.overviewMetresPerPixel = static_cast<float>(readU32(b + 28)) / kMmPerMetre;
    h.overviewOffset = readU32(b + 32);
    h.packOffset     = readU32(b + 36);
    h.fileSize       = readU32(b + 40);
    const bool offsetsOk = (h.overviewOffset == 0 || (h.overviewOffset >= kRouteMapHeaderSize && h.overviewOffset < h.fileSize)) &&
                           (h.packOffset == 0 || (h.packOffset >= kRouteMapHeaderSize && h.packOffset < h.fileSize));
    if (h.routeId == 0 || h.metresPerPixel <= 0 || !offsetsOk) return false;
    if (h.hasOverview() && h.overviewMetresPerPixel <= 0) return false;
    out = h;
    return true;
}

// --- Grid --------------------------------------------------------------------

MapPixel viewCentrePixel(const MapView& view)
{
    return { roundToInt(view.centreX / view.metresPerPixel), roundToInt(-view.centreY / view.metresPerPixel) };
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
