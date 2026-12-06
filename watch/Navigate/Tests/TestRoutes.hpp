#pragma once

#include <cmath>
#include <string>

/// Test routes near 45°N 93°W.
namespace TestRoutes {

constexpr int32_t kLat0 = 45000000;
constexpr int32_t kLon0 = -93000000;
constexpr double  kMetresPerE6Lat = 0.111195;
inline double metresPerE6Lon() { return kMetresPerE6Lat * std::cos(45.0 * 3.14159265358979 / 180.0); }

/// Microdegrees for a point @p north and @p east metres from the origin.
inline int32_t latAt(double north) { return kLat0 + static_cast<int32_t>(std::lround(north / kMetresPerE6Lat)); }
inline int32_t lonAt(double east) { return kLon0 + static_cast<int32_t>(std::lround(east / metresPerE6Lon())); }

/**
 * An L: 500 m north, then 500 m east, a point every 50 m (21 points).
 * Steps: depart at 0, right at point 10 (the corner), arrive at point 20.
 */
inline std::string lRoute(uint32_t id = 7, const char* profile = "walk")
{
    std::string s = "NAVROUTE 1 " + std::to_string(id) + " " + profile + " metric 1000 21 3\n";
    for (int i = 0; i <= 10; ++i) {
        s += "P " + std::to_string(latAt(i * 50.0)) + " " + std::to_string(lonAt(0)) + "\n";
    }
    for (int i = 1; i <= 10; ++i) {
        s += "P " + std::to_string(latAt(500.0)) + " " + std::to_string(lonAt(i * 50.0)) + "\n";
    }
    s += "S 11 0 Head north on Test Street\n";
    s += "S 1 10 Turn right onto Corner Avenue\n";
    s += "S 10 20 Arrive at your destination\n";
    s += "END " + std::to_string(id) + "\n";
    return s;
}

} // namespace TestRoutes
