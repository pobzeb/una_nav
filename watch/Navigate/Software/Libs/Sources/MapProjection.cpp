/**
 * @file    MapProjection.cpp
 * @brief   Placing a Route on the screen.
 */
#include "MapProjection.hpp"

#include <cmath>
#include <cstdio>

namespace Nav {

namespace {
/// The panel is round: a framed route must fit inside this radius around the centre.
constexpr float kWholeRouteRadiusPx = 96.0f;
constexpr float kMinMetresPerPixel  = 0.5f;
constexpr float kMetresPerFoot      = 0.3048f;
constexpr float kMetresPerMile      = 1609.344f;

int32_t roundToInt(float v) { return static_cast<int32_t>(v >= 0 ? v + 0.5f : v - 0.5f); }
} // namespace

ScreenPoint MapView::toScreen(float x, float y) const
{
    return { kScreenCentre + roundToInt((x - centreX) / metresPerPixel),
             kScreenCentre - roundToInt((y - centreY) / metresPerPixel) };
}

MapView makeView(const Route& route, int zoom, bool hasUser, float userX, float userY)
{
    MapView v;
    float minX = route.x[0], maxX = minX, minY = route.y[0], maxY = minY;
    for (uint16_t i = 1; i < route.pointCount; ++i) {
        if (route.x[i] < minX) minX = route.x[i];
        if (route.x[i] > maxX) maxX = route.x[i];
        if (route.y[i] < minY) minY = route.y[i];
        if (route.y[i] > maxY) maxY = route.y[i];
    }

    if (zoom >= kZoomWholeRoute || zoom < 0) {
        v.centreX = (minX + maxX) / 2;
        v.centreY = (minY + maxY) / 2;
        // The box's corners must be inside the circle, so fit its diagonal.
        const float spanX = maxX - minX, spanY = maxY - minY;
        const float diagonal = std::sqrt(spanX * spanX + spanY * spanY);
        const float mpp = diagonal / (2 * kWholeRouteRadiusPx);
        v.metresPerPixel = mpp > kMinMetresPerPixel ? mpp : kMinMetresPerPixel;
        return v;
    }

    v.metresPerPixel = kZoomMetresPerPixel[zoom];
    if (hasUser) {
        v.centreX = userX;
        v.centreY = userY;
    } else {
        v.centreX = (minX + maxX) / 2;
        v.centreY = (minY + maxY) / 2;
    }
    return v;
}

bool showWholeRoute(int zoom, float wholeRouteMpp)
{
    if (zoom >= kZoomWholeRoute || zoom < 0) return true;
    return wholeRouteMpp <= kZoomMetresPerPixel[zoom];
}

size_t projectRoute(const Route& route, const MapView& view, ScreenPoint* out, size_t cap, int32_t minStepPx)
{
    if (cap == 0 || route.pointCount == 0) return 0;
    size_t n = 0;
    out[n++] = view.toScreen(route.x[0], route.y[0]);
    const uint16_t last = static_cast<uint16_t>(route.pointCount - 1);
    for (uint16_t i = 1; i <= last && n < cap; ++i) {
        const ScreenPoint p = view.toScreen(route.x[i], route.y[i]);
        const int32_t dx = p.x - out[n - 1].x, dy = p.y - out[n - 1].y;
        const bool farEnough = dx * dx + dy * dy >= minStepPx * minStepPx;
        if (farEnough || i == last) {
            if (i == last && !farEnough && n > 1) {
                out[n - 1] = p;   // replace rather than add a near-duplicate end point
            } else {
                out[n++] = p;
            }
        }
    }
    return n;
}

ScaleBar scaleBar(float metresPerPixel, Units units, int32_t targetPx)
{
    // Candidate lengths, smallest first. The bar takes the largest one no
    // longer than 1.5 x the target width (or the smallest if none is).
    struct Candidate { float metres; const char* label; };
    static const Candidate kMetric[] = {
        { 10, "10 m" }, { 20, "20 m" }, { 50, "50 m" }, { 100, "100 m" }, { 200, "200 m" },
        { 500, "500 m" }, { 1000, "1 km" }, { 2000, "2 km" }, { 5000, "5 km" }, { 10000, "10 km" },
    };
    static const Candidate kImperial[] = {
        { 50 * kMetresPerFoot, "50 ft" }, { 100 * kMetresPerFoot, "100 ft" },
        { 200 * kMetresPerFoot, "200 ft" }, { 500 * kMetresPerFoot, "500 ft" },
        { 1000 * kMetresPerFoot, "1000 ft" }, { 0.5f * kMetresPerMile, "0.5 mi" },
        { kMetresPerMile, "1 mi" }, { 2 * kMetresPerMile, "2 mi" }, { 5 * kMetresPerMile, "5 mi" },
    };
    const Candidate* list = units == Units::Imperial ? kImperial : kMetric;
    const size_t count = units == Units::Imperial ? sizeof(kImperial) / sizeof(kImperial[0])
                                                  : sizeof(kMetric) / sizeof(kMetric[0]);

    const float limit = metresPerPixel * static_cast<float>(targetPx) * 1.5f;
    const Candidate* best = &list[0];
    for (size_t i = 1; i < count; ++i) {
        if (list[i].metres <= limit) best = &list[i];
    }

    ScaleBar bar{};
    bar.pixels = roundToInt(best->metres / metresPerPixel);
    snprintf(bar.label, sizeof(bar.label), "%s", best->label);
    return bar;
}

} // namespace Nav
