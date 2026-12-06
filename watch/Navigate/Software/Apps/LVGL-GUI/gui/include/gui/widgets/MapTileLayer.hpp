/**
 * @file    MapTileLayer.hpp
 * @brief   The offline map under the route: a full-screen image built from the
 *          tile files around the current view (see MapTiles.hpp). Missing
 *          tiles stay black. The image is rebuilt only when the zoom step or
 *          the centre pixel changes.
 */
#pragma once

#include <cstdint>

#include "lvgl.h"

#include "SDK/Interfaces/IFileSystem.hpp"

#include "MapProjection.hpp"
#include "MapTiles.hpp"
#include "Route.hpp"

class MapTileLayer
{
public:
    /// Creates the image as the next child of @p parent: create it before what goes on top.
    MapTileLayer(lv_obj_t* parent, SDK::Interface::IFileSystem& fs);

    MapTileLayer(const MapTileLayer&)            = delete;
    MapTileLayer& operator=(const MapTileLayer&) = delete;

    /// Show the tiles under @p view at zoom step @p zoom, or hide the layer if the set has none.
    void show(const Nav::Route& route, const Nav::MapView& view, int zoom);

    void hide();

private:
    void reloadSet();
    void rebuild(int zoom, Nav::MapPixel centre);
    /// Decode one tile from the open @p file into the buffer; false if the pack has no such tile or it is bad.
    bool drawTile(SDK::Interface::IFile& file, const Nav::TilePackHeader& pack, const Nav::TilePlacement& tile,
                  uint32_t& bytesRead);
    void writeStats();

    SDK::Interface::IFileSystem& mFs;
    lv_obj_t*      mImage = nullptr;
    lv_image_dsc_t mDsc{};
    Nav::TileSet   mSet;
    bool           mHaveSet = false;

    // What the buffer holds.
    bool           mBuilt = false;
    int            mBuiltZoom = -1;
    Nav::MapPixel  mBuiltCentre{ 0, 0 };

    // Rebuild timing, for checking speed on the watch.
    uint32_t       mRebuilds = 0;
    uint32_t       mLastMs = 0;
    uint32_t       mMaxMs = 0;
    uint32_t       mTotalMs = 0;
    uint32_t       mLastTiles = 0;
    uint32_t       mLastBytes = 0;
};
