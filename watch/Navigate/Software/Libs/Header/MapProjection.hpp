/**
 * @file    MapProjection.hpp
 * @brief   Placing a Route on the 240 x 240 screen: the view (centre and
 *          scale), zoom steps, projecting the route line to pixels and the
 *          scale-bar label. Pure logic, so it is unit-tested on the PC; the
 *          GUI draws what it returns.
 */
#pragma once

#include <cstddef>
#include <cstdint>

#include "Route.hpp"

namespace Nav {

constexpr int32_t kScreenSize   = 240;
constexpr int32_t kScreenCentre = kScreenSize / 2;

struct ScreenPoint {
    int32_t x;
    int32_t y;
};

/// Zoom steps, metres per pixel. Index 0 is the closest. One close-up step: the phone sends
/// map tiles for it (routemap.bin); the other view frames the whole route.
constexpr float kZoomMetresPerPixel[] = { 2.0f };
constexpr int   kZoomSteps = sizeof(kZoomMetresPerPixel) / sizeof(kZoomMetresPerPixel[0]);
constexpr int   kDefaultZoom = 0;
/// A zoom level past the farthest step: the whole route fills the screen.
constexpr int   kZoomWholeRoute = kZoomSteps;

/// North-up view: which point of the route's local frame is at the screen
/// centre, and how many metres one pixel covers.
struct MapView {
    float centreX = 0;   ///< metres east, in the route's local frame
    float centreY = 0;   ///< metres north
    float metresPerPixel = kZoomMetresPerPixel[kDefaultZoom];

    ScreenPoint toScreen(float x, float y) const;
};

/// View for @p zoom: centred on the user when @p hasUser, else on the route;
/// kZoomWholeRoute frames the whole route instead.
MapView makeView(const Route& route, int zoom, bool hasUser, float userX, float userY);

/**
 * Whether zoom step @p zoom shows the whole-route framing: the whole-route
 * step itself, or a close-up that would be wider than the whole route (a short
 * route, whose framing @p wholeRouteMpp is closer than the close-up).
 */
bool showWholeRoute(int zoom, float wholeRouteMpp);

/**
 * Project the route line, dropping points closer than @p minStepPx to the
 * last kept one. Writes at most @p cap points and returns how many. The first
 * and last points are always kept.
 */
size_t projectRoute(const Route& route, const MapView& view, ScreenPoint* out, size_t cap, int32_t minStepPx = 2);

/**
 * A round distance for a scale bar about @p targetPx wide: its length in
 * pixels and its label ("200 m", "1 km", "500 ft", "1 mi").
 */
struct ScaleBar {
    int32_t pixels;
    char    label[12];
};
ScaleBar scaleBar(float metresPerPixel, Units units, int32_t targetPx = 60);

} // namespace Nav
