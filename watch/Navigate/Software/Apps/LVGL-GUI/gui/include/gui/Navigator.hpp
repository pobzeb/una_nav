/**
 * @file    Navigator.hpp
 * @brief   Owns the turn screen and the map, switches between them, and keeps
 *          the GUI's own copy of the route (read from route.txt) for the map.
 */
#pragma once

#include "gui/model/Model.hpp"
#include "gui/model/ModelListener.hpp"
#include "gui/screens/MapScreen.hpp"
#include "gui/screens/ScreenHost.hpp"
#include "gui/screens/StepScreen.hpp"

class Navigator : public ModelListener, public ScreenHost
{
public:
    explicit Navigator(Model& model);

    /// Show the first screen and ask the service for the current state.
    void start();

    // ModelListener
    void onNavView(const CustomMessage::NavViewData& view) override;

    // ScreenHost
    void switchScreen() override;
    void exitApp() override;

private:
    void syncRoute(uint32_t routeId);

    Model&     mModel;
    StepScreen mStep;
    MapScreen  mMap;
    bool       mMapShown = false;
    uint32_t   mRouteId = 0;   ///< id of the route in the GUI's copy, 0 if none
};
