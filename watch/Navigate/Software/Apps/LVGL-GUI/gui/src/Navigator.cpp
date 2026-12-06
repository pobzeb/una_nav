/**
 * @file    Navigator.cpp
 * @brief   Screen switching and the GUI's copy of the route.
 */
#include "gui/Navigator.hpp"

#include "Route.hpp"

#define LOG_MODULE_PRX      "Navigator"
#define LOG_MODULE_LEVEL    LOG_LEVEL_DEBUG
#include "SDK/UnaLogger/Logger.h"

namespace
{
constexpr const char* kRouteFile = "route.txt";

// The map's copy of the route (tens of KB): static storage, not the stack.
Nav::Route sRoute;
} // namespace

Navigator::Navigator(Model& model)
    : mModel(model)
    , mStep(*this)
    , mMap(*this, model.fileSystem())
{
    sRoute.clear();
}

void Navigator::start()
{
    bind(&mModel);
    mModel.bind(this);
    lv_screen_load(mStep.root());
    mModel.requestNavView();
}

void Navigator::syncRoute(uint32_t routeId)
{
    if (routeId == mRouteId) {
        return;
    }
    if (routeId == 0) {
        mRouteId = 0;
        mMap.setRoute(nullptr);
        return;
    }
    // The service has loaded a new route: read the same file. If the phone has
    // already replaced it with a newer one, try again on a later update.
    mMap.setRoute(nullptr);
    if (Nav::loadRoute(mModel.fileSystem(), kRouteFile, sRoute) == Nav::LoadResult::Ok && sRoute.id == routeId) {
        mRouteId = routeId;
        mMap.setRoute(&sRoute);
        LOG_INFO("map route %lu: %u points\n", static_cast<unsigned long>(routeId), sRoute.pointCount);
    } else {
        mRouteId = 0;
    }
}

void Navigator::onNavView(const CustomMessage::NavViewData& view)
{
    syncRoute(view.routeId);
    mStep.update(view);
    mMap.update(view);
}

void Navigator::switchScreen()
{
    mMapShown = !mMapShown;
    lv_screen_load(mMapShown ? mMap.root() : mStep.root());
    mMap.setVisible(mMapShown);
}

void Navigator::exitApp()
{
    mModel.exitApp();
}
