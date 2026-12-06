/**
 * @file    Route.hpp
 * @brief   The route the phone sends (route.txt), as the watch holds it.
 *          Format: docs/watch-files.md at the repository root.
 */
#pragma once

#include <cstddef>
#include <cstdint>

#include "SDK/Interfaces/IFileSystem.hpp"

namespace Nav {

constexpr uint32_t kFormatVersion = 1;
constexpr size_t   kMaxPoints     = 1000;
constexpr size_t   kMaxSteps      = 200;
constexpr size_t   kMaxStepText   = 80;
constexpr size_t   kMaxLine       = 128;   ///< longest line accepted in route.txt
constexpr float    kMetresPerE6Lat = 0.111195f;   ///< 1 microdegree of latitude, in metres

/// Metres per microdegree of longitude at @p latE6 (the local flat frame's east scale).
float metresPerE6Lon(int32_t latE6);

enum class Profile : uint8_t { None = 0, Walk, Cycle, Drive };
enum class Units : uint8_t { Metric = 0, Imperial };

/// Maneuver types, OpenRouteService numbering.
enum ManeuverType : uint8_t {
    LEFT = 0, RIGHT, SHARP_LEFT, SHARP_RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, STRAIGHT,
    ENTER_ROUNDABOUT, EXIT_ROUNDABOUT, U_TURN, ARRIVE, DEPART, KEEP_LEFT, KEEP_RIGHT,
    MANEUVER_COUNT
};

struct Step {
    uint8_t  type;
    uint16_t pointIndex;
    char     text[kMaxStepText + 1];
};

/**
 * A route as read from route.txt, plus a local flat projection of its line
 * (metres east/north of the first point) and the distance along the line to
 * each point, filled in by prepare().
 */
struct Route {
    uint32_t id         = 0;
    Profile  profile    = Profile::None;
    Units    units      = Units::Metric;
    uint32_t totalM     = 0;
    uint16_t pointCount = 0;
    uint16_t stepCount  = 0;

    int32_t latE6[kMaxPoints];
    int32_t lonE6[kMaxPoints];
    Step    steps[kMaxSteps];

    // Derived by prepare()
    float x[kMaxPoints];      ///< metres east of point 0
    float y[kMaxPoints];      ///< metres north of point 0
    float along[kMaxPoints];  ///< metres along the line from point 0

    bool isEmpty() const { return profile == Profile::None || pointCount < 2 || stepCount == 0; }

    void clear();

    /// Fill x, y and along from latE6/lonE6.
    void prepare();

    /// Project a position into this route's local frame.
    void toLocal(int32_t latE6, int32_t lonE6, float& outX, float& outY) const;

    float stepAlong(uint16_t step) const { return along[steps[step].pointIndex]; }

    /// East scale of the local frame, set by prepare().
    float localMetresPerE6Lon() const { return mMetresPerE6Lon; }

private:
    float mMetresPerE6Lon = 0;
};

/// Result of reading route.txt.
enum class LoadResult : uint8_t {
    Ok,          ///< a complete route (possibly the empty "no route")
    NoFile,
    Incomplete,  ///< cut short: probably still being written; try again later
    Invalid,     ///< malformed or an unsupported version
};

/**
 * Line-by-line parser for route.txt. Feed it every line (without the newline),
 * then call finish().
 */
class RouteParser {
public:
    explicit RouteParser(Route& out) : mOut(out) {}

    void begin();
    void feedLine(const char* line);
    LoadResult finish();

private:
    Route&   mOut;
    bool     mHeader   = false;
    bool     mEnded    = false;
    bool     mBad      = false;
    uint16_t mExpectPoints = 0;
    uint16_t mExpectSteps  = 0;
};

/// Read and parse a whole route file.
LoadResult loadRoute(SDK::Interface::IFileSystem& fs, const char* path, Route& out);

/// Read only the header's routeId (0 if the file is missing or unreadable).
uint32_t peekRouteId(SDK::Interface::IFileSystem& fs, const char* path);

} // namespace Nav
