/**
 ******************************************************************************
 * @file    MapScreen.hpp
 * @brief   The map: the whole route as a line, the user's position, the next
 *          maneuver and the destination, north up, following the user, over
 *          the offline map tiles when there are some (MapTileLayer).
 *          L1/L2 zoom in/out (the farthest step frames the whole route),
 *          R1 switches to the turn screen, R2 exits.
 ******************************************************************************
 */

#ifndef MAP_SCREEN_HPP
#define MAP_SCREEN_HPP

#include <cstdint>
#include <memory>

#include "lvgl.h"

#include "SDK/GUI/LVGL/Buttons.hpp"

#include "Commands.hpp"
#include "MapProjection.hpp"
#include "Route.hpp"
#include "SDK/Interfaces/IFileSystem.hpp"
#include "gui/screens/ScreenHost.hpp"
#include "gui/widgets/MapTileLayer.hpp"

class MapScreen
{
public:
    MapScreen(ScreenHost& host, SDK::Interface::IFileSystem& fs);
    ~MapScreen();

    MapScreen(const MapScreen&)            = delete;
    MapScreen& operator=(const MapScreen&) = delete;

    lv_obj_t* root() const { return mRoot; }

    /// The route to draw (nullptr: none). Must stay unchanged while shown.
    void setRoute(const Nav::Route* route);

    void update(const CustomMessage::NavViewData& view);

    /// Whether the map is the screen shown: the tiles are only read while it is.
    void setVisible(bool visible);

private:
    void onKey(uint8_t code);
    static void keyEventCb(lv_event_t* e);

    void redraw();
    void place(lv_obj_t* marker, int32_t size, const Nav::ScreenPoint& p);

    ScreenHost&       mHost;
    const Nav::Route* mRoute = nullptr;
    int               mZoom = Nav::kDefaultZoom;
    bool              mVisible = false;

    // Latest view from the service.
    bool     mHasView = false;
    CustomMessage::NavViewData mView;

    lv_obj_t* mRoot      = nullptr;
    std::unique_ptr<MapTileLayer> mTiles;   ///< under everything else
    lv_obj_t* mLine      = nullptr;   ///< the route
    lv_obj_t* mNext      = nullptr;   ///< ring on the next maneuver
    lv_obj_t* mEnd       = nullptr;   ///< square on the destination
    lv_obj_t* mUser      = nullptr;   ///< dot on the user
    lv_obj_t* mScaleLine = nullptr;
    lv_obj_t* mScaleText = nullptr;
    lv_obj_t* mTop       = nullptr;   ///< next maneuver and distance
    lv_obj_t* mMessage   = nullptr;   ///< "No route" and the like

    lv_point_precise_t mScalePoints[2];
    std::unique_ptr<SDK::LVGL::Buttons> mButtons;
};

#endif // MAP_SCREEN_HPP
