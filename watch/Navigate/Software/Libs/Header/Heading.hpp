/**
 * @file    Heading.hpp
 * @brief   The direction of travel from successive GPS fixes (the watch's GPS
 *          gives position only). Pure logic, unit-tested on the PC. The phone
 *          passes it to the route planner on a reroute, so the new route
 *          starts the way the user is going.
 */
#pragma once

#include <cstdint>

namespace Nav {

class Heading {
public:
    /// Moved at least this far since the last anchor: a new heading.
    static constexpr float    kMinMoveM = 15.0f;
    /// A heading older than this is unknown (stopped, or wandering).
    static constexpr uint32_t kMaxAgeMs = 30000;
    static constexpr int16_t  kUnknown  = -1;

    /// A GPS fix.
    void update(int32_t latE6, int32_t lonE6, uint32_t nowMs);

    /// No fix any more: the heading is unknown until the user has moved again.
    void reset();

    /// Degrees clockwise from north, 0..359, or kUnknown.
    int16_t degrees(uint32_t nowMs) const;

private:
    bool     mHaveAnchor = false;
    int32_t  mAnchorLat = 0;
    int32_t  mAnchorLon = 0;
    int16_t  mDegrees = kUnknown;
    uint32_t mAtMs = 0;
};

} // namespace Nav
