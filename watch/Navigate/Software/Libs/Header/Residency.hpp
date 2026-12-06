/**
 * @file    Residency.hpp
 * @brief   When Navigate's service, which starts at boot (APP_AUTOSTART) and
 *          stays resident, should open its screen and keep the GPS on. Pure
 *          logic, unit-tested on the PC; Service acts on it.
 *
 * The service waits with the GPS off, looking at route.txt every
 * kIdleCheckMs. A new route from the phone opens the screen (and the screen
 * turns the GPS on). A route that was already there when the service started
 * (left from before a restart), the "no route" file, or a route the user has
 * already seen never opens it.
 */
#pragma once

#include <cstdint>

namespace Nav {

class Residency {
public:
    /// How often to look at route.txt with the screen closed, and with it open.
    static constexpr uint32_t kIdleCheckMs   = 5000;
    static constexpr uint32_t kActiveCheckMs = 2000;

    /// The service started; @p routeIdAtStart is the route already in route.txt (0 if none).
    void start(uint32_t routeIdAtStart);

    /// The screen was loaded (true) or closed (false).
    void setGuiRunning(bool running) { mGuiRunning = running; }
    bool guiRunning() const { return mGuiRunning; }

    /**
     * A route was loaded from route.txt. @p hasRoute is false for the "no
     * route" file. Returns true when the service should ask for its screen:
     * also when the screen is loaded, since it may be suspended behind another
     * app (the service is not told), and asking for a screen already in front
     * does nothing.
     */
    bool routeLoaded(uint32_t routeId, bool hasRoute);

    /// The GPS is only worth its power while the screen is there to show where you are.
    bool gpsWanted() const { return mGuiRunning; }

    uint32_t checkIntervalMs() const { return mGuiRunning ? kActiveCheckMs : kIdleCheckMs; }

private:
    uint32_t mStartRouteId = 0;
    uint32_t mOpenedFor    = 0;
    bool     mGuiRunning   = false;
};

} // namespace Nav
