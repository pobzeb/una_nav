/**
 * @file    Residency.cpp
 * @brief   When the resident service opens its screen.
 */
#include "Residency.hpp"

namespace Nav {

void Residency::start(uint32_t routeIdAtStart)
{
    mStartRouteId = routeIdAtStart;
    mOpenedFor = 0;
    mGuiRunning = false;
}

bool Residency::routeLoaded(uint32_t routeId, bool hasRoute)
{
    if (!hasRoute || routeId == 0) return false;
    if (routeId == mStartRouteId || routeId == mOpenedFor) return false;
    mOpenedFor = routeId;
    return true;
}

} // namespace Nav
