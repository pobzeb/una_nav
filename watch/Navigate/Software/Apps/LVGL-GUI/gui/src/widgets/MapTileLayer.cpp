/**
 * @file    MapTileLayer.cpp
 * @brief   The offline map under the route.
 */
#include "gui/widgets/MapTileLayer.hpp"

#include <cstdio>
#include <cstring>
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

#ifdef NAV_TILE_STATS
constexpr const char* kStatsFile = "tiles/stats.txt";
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

    reloadSet();
}

void MapTileLayer::reloadSet()
{
    // Read once at start: tile sets are copied over USB while the app is not running.
    mHaveSet = Nav::loadTileSet(mFs, Nav::kTileSetFile, mSet);
    mBuilt = false;
    if (mHaveSet) {
        LOG_INFO("tile set: %ld px tiles, zoom mask 0x%02lx\n", static_cast<long>(mSet.tileSize),
                 static_cast<unsigned long>(mSet.zoomMask));
    }
}

void MapTileLayer::hide()
{
    Draw::setHidden(mImage, true);
}

void MapTileLayer::show(const Nav::Route& route, const Nav::MapView& view, int zoom)
{
    if (!mHaveSet || !mSet.hasZoom(zoom)) {
        hide();
        return;
    }
    const Nav::MapPixel centre = Nav::viewCentrePixel(mSet, route, view);
    if (!mBuilt || zoom != mBuiltZoom || centre.x != mBuiltCentre.x || centre.y != mBuiltCentre.y) {
        rebuild(zoom, centre);
    }
    Draw::setHidden(mImage, false);
}

void MapTileLayer::rebuild(int zoom, Nav::MapPixel centre)
{
    const uint32_t start = lv_tick_get();

    Nav::TilePlacement tiles[Nav::kMaxVisibleTiles];
    const size_t n = Nav::visibleTiles(centre, mSet.tileSize, tiles, Nav::kMaxVisibleTiles);
    uint32_t drawn = 0, bytes = 0;

    // One pack file per zoom step: open it once for all the tiles.
    char path[Nav::kMaxTilePath];
    std::unique_ptr<SDK::Interface::IFile> pack;
    Nav::TilePackHeader header;
    if (Nav::tilePackPath(path, sizeof(path), zoom)) {
        pack = mFs.file(path);
        uint8_t head[Nav::kPackHeaderSize];
        size_t got = 0;
        const bool ok = pack && pack->open() &&
                        pack->read(reinterpret_cast<char*>(head), sizeof(head), got) && got == sizeof(head) &&
                        Nav::parsePackHeader(head, header) && header.tileSize == mSet.tileSize;
        if (!ok) {
            if (pack && pack->isOpen()) LOG_WARNING("bad pack %s\n", path);
            pack.reset();
        }
    }

    for (size_t i = 0; i < n; ++i) {
        if (pack && drawTile(*pack, header, tiles[i], bytes)) {
            ++drawn;
        } else {
            fillRect(tiles[i].screenX, tiles[i].screenY, mSet.tileSize, mSet.tileSize, kBlack);
        }
    }

    if (pack) pack->close();

    mBuilt = true;
    mBuiltZoom = zoom;
    mBuiltCentre = centre;
    lv_obj_invalidate(mImage);   // an in-memory RGB565 image is drawn straight from the buffer: no cache to drop

    mLastMs = lv_tick_elaps(start);
    mLastTiles = drawn;
    mLastBytes = bytes;
    mTotalMs += mLastMs;
    if (mLastMs > mMaxMs) mMaxMs = mLastMs;
    ++mRebuilds;
    LOG_DEBUG("rebuild: %lu of %u tiles, %lu B, %lu ms\n", static_cast<unsigned long>(drawn),
              static_cast<unsigned>(n), static_cast<unsigned long>(bytes), static_cast<unsigned long>(mLastMs));
#ifdef NAV_TILE_STATS
    writeStats();   // after the timing, so the write is not counted
#endif
}

bool MapTileLayer::drawTile(SDK::Interface::IFile& file, const Nav::TilePackHeader& pack,
                            const Nav::TilePlacement& tile, uint32_t& bytesRead)
{
    uint32_t indexPos = 0;
    if (!Nav::packIndexPosition(pack, tile.col, tile.row, indexPos)) return false;   // outside the set
    uint8_t entry[Nav::kPackIndexEntry];
    size_t got = 0;
    if (!file.seek(indexPos) || !file.read(reinterpret_cast<char*>(entry), sizeof(entry), got) || got != sizeof(entry)) {
        return false;
    }
    const uint32_t offset = Nav::readU32(entry);
    if (offset == 0 || !file.seek(offset)) return false;   // 0: no tile here (nothing but black)

    Nav::TileDecoder decoder;
    decoder.begin({ sPixels, kSize, kSize, tile.screenX, tile.screenY }, sRgb565, mSet.tileSize);
    uint8_t chunk[kReadChunk];
    bool ok = true;
    while (!decoder.done()) {
        got = 0;
        if (!file.read(reinterpret_cast<char*>(chunk), sizeof(chunk), got) || got == 0) {
            ok = false;   // read error, or the file ended early
            break;
        }
        bytesRead += static_cast<uint32_t>(got);
        if (!decoder.feed(chunk, got)) {
            ok = false;
            break;
        }
    }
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
