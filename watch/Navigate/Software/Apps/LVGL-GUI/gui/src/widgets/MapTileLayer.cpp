/**
 * @file    MapTileLayer.cpp
 * @brief   The route's map under the route line.
 */
#include "gui/widgets/MapTileLayer.hpp"

#include <cstdio>
#include <memory>

#include "SDK/GUI/LVGL/Draw.hpp"

#define LOG_MODULE_PRX      "MapTiles"
#define LOG_MODULE_LEVEL    LOG_LEVEL_DEBUG
#include "SDK/UnaLogger/Logger.h"

namespace Draw = SDK::LVGL::Draw;

namespace
{
constexpr int32_t  kSize        = Nav::kScreenSize;
constexpr uint32_t kBytesPerPx  = 2;   // RGB565, LVGL's render format
constexpr size_t   kReadChunk   = 512;
constexpr uint16_t kBlack       = 0;
constexpr uint32_t kRetryMs     = 3000;   ///< how often to look again for a map that has not arrived

#ifdef NAV_TILE_STATS
constexpr const char* kStatsFile = "mapstats.txt";
#endif

// The screen-sized background (115 KB) and the colour table: static, one map.
alignas(4) uint16_t sPixels[kSize * kSize];
uint16_t sRgb565[Nav::kTileColours];

void fillRect(int32_t x, int32_t y, int32_t w, int32_t h, uint16_t colour)
{
    const int32_t x0 = x < 0 ? 0 : x, y0 = y < 0 ? 0 : y;
    const int32_t x1 = x + w > kSize ? kSize : x + w, y1 = y + h > kSize ? kSize : y + h;
    for (int32_t row = y0; row < y1; ++row) {
        for (int32_t col = x0; col < x1; ++col) sPixels[row * kSize + col] = colour;
    }
}
} // namespace

MapTileLayer::MapTileLayer(lv_obj_t* parent, SDK::Interface::IFileSystem& fs)
    : mFs(fs)
{
    Nav::fillRgb565Table(sRgb565);

    mDsc.header.magic  = LV_IMAGE_HEADER_MAGIC;
    mDsc.header.cf     = LV_COLOR_FORMAT_RGB565;
    mDsc.header.w      = kSize;
    mDsc.header.h      = kSize;
    mDsc.header.stride = kSize * kBytesPerPx;
    mDsc.data_size     = sizeof(sPixels);
    mDsc.data          = reinterpret_cast<const uint8_t*>(sPixels);

    mImage = lv_image_create(parent);
    lv_obj_set_pos(mImage, 0, 0);
    lv_image_set_src(mImage, &mDsc);
    Draw::setHidden(mImage, true);
}

void MapTileLayer::setRoute(const Nav::Route* route)
{
    mRoute = route;
    mHaveMap = false;
    mChecked = false;
    mBuilt = false;
}

void MapTileLayer::hide()
{
    Draw::setHidden(mImage, true);
}

bool MapTileLayer::readHeader(SDK::Interface::IFile& file, Nav::RouteMapHeader& out) const
{
    uint8_t bytes[Nav::kRouteMapHeaderSize];
    size_t got = 0;
    return mRoute && file.seek(0) && file.read(reinterpret_cast<char*>(bytes), sizeof(bytes), got) &&
           got == sizeof(bytes) && Nav::parseRouteMapHeader(bytes, out) && out.matches(*mRoute) &&
           file.size() >= out.fileSize;   // smaller: the phone is still writing it
}

void MapTileLayer::checkForMap()
{
    if (!mRoute || mHaveMap || (mChecked && lv_tick_elaps(mLastCheck) < kRetryMs)) return;
    mChecked = true;
    mLastCheck = lv_tick_get();
    auto file = mFs.file(Nav::kRouteMapFile);
    if (!file || !file->open()) return;
    mHaveMap = readHeader(*file, mMap);
    file->close();
    if (mHaveMap) {
        mBuilt = false;
        LOG_INFO("map for route %lu: %lu B, overview %d, tiles %d\n", static_cast<unsigned long>(mMap.routeId),
                 static_cast<unsigned long>(mMap.fileSize), mMap.hasOverview() ? 1 : 0, mMap.hasTiles() ? 1 : 0);
    }
}

bool MapTileLayer::overviewView(Nav::MapView& out)
{
    checkForMap();
    if (!mRoute || !mHaveMap || !mMap.hasOverview()) return false;
    mRoute->toLocal(mMap.overviewLatE6, mMap.overviewLonE6, out.centreX, out.centreY);
    out.metresPerPixel = mMap.overviewMetresPerPixel;
    return true;
}

void MapTileLayer::show(const Nav::MapView& view, bool wholeRoute)
{
    checkForMap();
    const bool available = mHaveMap && (wholeRoute ? mMap.hasOverview()
                                                   : mMap.hasTiles() && view.metresPerPixel == static_cast<float>(mMap.metresPerPixel));
    if (!available) {
        hide();
        return;
    }
    const Nav::MapPixel centre = wholeRoute ? Nav::MapPixel{ 0, 0 } : Nav::viewCentrePixel(view);
    if (!mBuilt || wholeRoute != mBuiltWhole || centre.x != mBuiltCentre.x || centre.y != mBuiltCentre.y) {
        rebuild(wholeRoute, centre);
    }
    Draw::setHidden(mImage, !mHaveMap);
}

void MapTileLayer::rebuild(bool wholeRoute, Nav::MapPixel centre)
{
    const uint32_t start = lv_tick_get();
    auto file = mFs.file(Nav::kRouteMapFile);
    Nav::RouteMapHeader header;
    if (!file || !file->open() || !readHeader(*file, header) || header.fileSize != mMap.fileSize) {
        // Replaced or being rewritten since it was found (a new route): look for it again.
        if (file && file->isOpen()) file->close();
        mHaveMap = false;
        mChecked = false;
        return;
    }

    uint32_t drawn = 0, bytes = 0;
    size_t wanted = 1;
    if (wholeRoute) {
        if (drawOverview(*file, bytes)) {
            drawn = 1;
        } else {
            fillRect(0, 0, kSize, kSize, kBlack);
        }
    } else {
        Nav::TilePlacement tiles[Nav::kMaxVisibleTiles];
        Nav::TilePackHeader pack;
        uint8_t head[Nav::kPackHeaderSize];
        size_t got = 0;
        const bool packOk = file->seek(mMap.packOffset) &&
                            file->read(reinterpret_cast<char*>(head), sizeof(head), got) && got == sizeof(head) &&
                            Nav::parsePackHeader(head, pack);
        if (!packOk) LOG_WARNING("bad tile pack\n");
        wanted = packOk ? Nav::visibleTiles(centre, pack.tileSize, tiles, Nav::kMaxVisibleTiles) : 0;
        if (!packOk) fillRect(0, 0, kSize, kSize, kBlack);
        for (size_t i = 0; i < wanted; ++i) {
            if (drawTile(*file, pack, tiles[i], bytes)) {
                ++drawn;
            } else {
                fillRect(tiles[i].screenX, tiles[i].screenY, pack.tileSize, pack.tileSize, kBlack);
            }
        }
    }
    file->close();

    mBuilt = true;
    mBuiltWhole = wholeRoute;
    mBuiltCentre = centre;
    lv_obj_invalidate(mImage);   // an in-memory RGB565 image is drawn straight from the buffer: no cache to drop

    mLastMs = lv_tick_elaps(start);
    mLastTiles = drawn;
    mLastBytes = bytes;
    mTotalMs += mLastMs;
    if (mLastMs > mMaxMs) mMaxMs = mLastMs;
    ++mRebuilds;
    LOG_DEBUG("rebuild %s: %lu of %u, %lu B, %lu ms\n", wholeRoute ? "overview" : "tiles",
              static_cast<unsigned long>(drawn), static_cast<unsigned>(wanted), static_cast<unsigned long>(bytes),
              static_cast<unsigned long>(mLastMs));
#ifdef NAV_TILE_STATS
    writeStats();   // after the timing, so the write is not counted
#endif
}

namespace
{
/// Stream one tile record from the file's current position into the buffer.
bool decodeRecord(SDK::Interface::IFile& file, const Nav::TileDecoder::Target& target, int32_t expectedSize,
                  uint32_t& bytesRead)
{
    Nav::TileDecoder decoder;
    decoder.begin(target, sRgb565, expectedSize);
    uint8_t chunk[kReadChunk];
    while (!decoder.done()) {
        size_t got = 0;
        if (!file.read(reinterpret_cast<char*>(chunk), sizeof(chunk), got) || got == 0) return false;   // ended early
        bytesRead += static_cast<uint32_t>(got);
        if (!decoder.feed(chunk, got)) return false;
    }
    return true;
}
} // namespace

bool MapTileLayer::drawOverview(SDK::Interface::IFile& file, uint32_t& bytesRead)
{
    const bool ok = file.seek(mMap.overviewOffset) &&
                    decodeRecord(file, { sPixels, kSize, kSize, 0, 0 }, kSize, bytesRead);
    if (!ok) LOG_WARNING("bad overview\n");
    return ok;
}

bool MapTileLayer::drawTile(SDK::Interface::IFile& file, const Nav::TilePackHeader& pack,
                            const Nav::TilePlacement& tile, uint32_t& bytesRead)
{
    uint32_t indexPos = 0;
    if (!Nav::packIndexPosition(pack, tile.col, tile.row, indexPos)) return false;   // outside the grid
    uint8_t entry[Nav::kPackIndexEntry];
    size_t got = 0;
    if (!file.seek(mMap.packOffset + indexPos) || !file.read(reinterpret_cast<char*>(entry), sizeof(entry), got) ||
        got != sizeof(entry)) {
        return false;
    }
    const uint32_t offset = Nav::readU32(entry);
    if (offset == 0) return false;   // no tile here: away from the route
    const bool ok = file.seek(mMap.packOffset + offset) &&
                    decodeRecord(file, { sPixels, kSize, kSize, tile.screenX, tile.screenY }, pack.tileSize, bytesRead);
    if (!ok) LOG_WARNING("bad tile %ld,%ld\n", static_cast<long>(tile.col), static_cast<long>(tile.row));
    return ok;
}

void MapTileLayer::writeStats()
{
#ifdef NAV_TILE_STATS
    char text[160];
    const int len = snprintf(text, sizeof(text), "rebuilds %lu\nlast_ms %lu\nmax_ms %lu\navg_ms %lu\nlast_tiles %lu\nlast_bytes %lu\n",
                             static_cast<unsigned long>(mRebuilds), static_cast<unsigned long>(mLastMs),
                             static_cast<unsigned long>(mMaxMs), static_cast<unsigned long>(mTotalMs / mRebuilds),
                             static_cast<unsigned long>(mLastTiles), static_cast<unsigned long>(mLastBytes));
    auto file = mFs.file(kStatsFile);
    if (file && len > 0 && file->open(true, true)) {
        size_t written = 0;
        file->write(text, static_cast<size_t>(len), written);
        file->close();
    }
#endif
}
