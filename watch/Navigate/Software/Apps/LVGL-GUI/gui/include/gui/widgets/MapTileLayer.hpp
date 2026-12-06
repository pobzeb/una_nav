/**
 * @file    MapTileLayer.hpp
 * @brief   The map under the route: a full-screen image built from the
 *          routemap.bin the phone sends with each route (see MapTiles.hpp).
 *          Close up it shows the tiles around the view; the whole-route view
 *          shows the overview. Where there is no tile, and until the route's
 *          map has fully arrived, it stays black. The image is rebuilt only
 *          when the view or the centre pixel changes. It only reads files.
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

    /// The route on the map (nullptr: none). Its routemap.bin is looked for from now on.
    void setRoute(const Nav::Route* route);

    /// The whole-route view the overview was drawn for, in the route's frame; false if there is none (yet).
    bool overviewView(Nav::MapView& out);

    /// Show the map under @p view: the overview when @p wholeRoute, else the close-up tiles.
    void show(const Nav::MapView& view, bool wholeRoute);

    void hide();

private:
    /// Look for the route's map, at most every few seconds while it has not arrived.
    void checkForMap();
    /// Read and check the header of the open file: the current route's, and complete.
    bool readHeader(SDK::Interface::IFile& file, Nav::RouteMapHeader& out) const;
    void rebuild(bool wholeRoute, Nav::MapPixel centre);
    bool drawOverview(SDK::Interface::IFile& file, uint32_t& bytesRead);
    bool drawTile(SDK::Interface::IFile& file, const Nav::TilePackHeader& pack, const Nav::TilePlacement& tile,
                  uint32_t& bytesRead);
    void writeStats();

    SDK::Interface::IFileSystem& mFs;
    lv_obj_t*      mImage = nullptr;
    lv_image_dsc_t mDsc{};

    const Nav::Route*   mRoute = nullptr;
    bool                mHaveMap = false;
    Nav::RouteMapHeader mMap;
    bool                mChecked = false;
    uint32_t            mLastCheck = 0;

    // What the buffer holds.
    bool           mBuilt = false;
    bool           mBuiltWhole = false;
    Nav::MapPixel  mBuiltCentre{ 0, 0 };

    // Rebuild timing, for checking speed on the watch.
    uint32_t       mRebuilds = 0;
    uint32_t       mLastMs = 0;
    uint32_t       mMaxMs = 0;
    uint32_t       mTotalMs = 0;
    uint32_t       mLastTiles = 0;
    uint32_t       mLastBytes = 0;
};
