/**
 * @file    NavFormat.hpp
 * @brief   Text for the screen: maneuver labels and distances. Header-only so
 *          the GUI process (which does not link Software/Libs sources) can use
 *          it. No floating-point printf: the watch's C library may lack it.
 */
#pragma once

#include <cstddef>
#include <cstdint>
#include <cstdio>

#include "Route.hpp"

namespace Nav {

/// Short label for a maneuver, sized for one line of a large font.
inline const char* maneuverLabel(uint8_t type)
{
    switch (type) {
        case LEFT:             return "LEFT";
        case RIGHT:            return "RIGHT";
        case SHARP_LEFT:       return "SHARP LEFT";
        case SHARP_RIGHT:      return "SHARP RIGHT";
        case SLIGHT_LEFT:      return "BEAR LEFT";
        case SLIGHT_RIGHT:     return "BEAR RIGHT";
        case STRAIGHT:         return "STRAIGHT";
        case ENTER_ROUNDABOUT: return "ROUNDABOUT";
        case EXIT_ROUNDABOUT:  return "EXIT";
        case U_TURN:           return "U-TURN";
        case ARRIVE:           return "ARRIVE";
        case DEPART:           return "START";
        case KEEP_LEFT:        return "KEEP LEFT";
        case KEEP_RIGHT:       return "KEEP RIGHT";
        default:               return "";
    }
}

/**
 * Distance as shown on the watch:
 * - metric: "40 m" (10 m steps), "1.2 km" from 1 km, "12 km" from 10 km;
 * - imperial: "300 ft" (50 ft steps) below 0.1 mi, then "0.4 mi", "12 mi" from 10 mi.
 */
inline void formatDistance(float metres, Units units, char* out, size_t cap)
{
    if (metres < 0) metres = 0;
    if (units == Units::Imperial) {
        const float feet = metres * 3.28084f;
        if (feet < 528.0f) {
            const unsigned ft = static_cast<unsigned>((feet + 25.0f) / 50.0f) * 50u;
            snprintf(out, cap, "%u ft", ft);
            return;
        }
        const unsigned tenths = static_cast<unsigned>(metres / 160.9344f + 0.5f);
        if (tenths < 100) snprintf(out, cap, "%u.%u mi", tenths / 10, tenths % 10);
        else snprintf(out, cap, "%u mi", (tenths + 5) / 10);
        return;
    }
    if (metres < 995.0f) {
        const unsigned m = static_cast<unsigned>((metres + 5.0f) / 10.0f) * 10u;
        snprintf(out, cap, "%u m", m);
        return;
    }
    const unsigned tenths = static_cast<unsigned>(metres / 100.0f + 0.5f);
    if (tenths < 100) snprintf(out, cap, "%u.%u km", tenths / 10, tenths % 10);
    else snprintf(out, cap, "%u km", (tenths + 5) / 10);
}

} // namespace Nav
