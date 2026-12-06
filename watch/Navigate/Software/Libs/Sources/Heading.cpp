/**
 * @file    Heading.cpp
 * @brief   Direction of travel from GPS fixes.
 */
#include "Heading.hpp"

#include <cmath>

#include "Route.hpp"

namespace Nav {

namespace {
constexpr float kRadToDeg = 180.0f / 3.14159265358979323846f;
constexpr float kFullCircle = 360.0f;
} // namespace

void Heading::update(int32_t latE6, int32_t lonE6, uint32_t nowMs)
{
    if (!mHaveAnchor) {
        mHaveAnchor = true;
        mAnchorLat = latE6;
        mAnchorLon = lonE6;
        return;
    }
    const float east = static_cast<float>(lonE6 - mAnchorLon) * metresPerE6Lon(mAnchorLat);
    const float north = static_cast<float>(latE6 - mAnchorLat) * kMetresPerE6Lat;
    if (east * east + north * north < kMinMoveM * kMinMoveM) return;

    float deg = std::atan2(east, north) * kRadToDeg;   // clockwise from north
    if (deg < 0) deg += kFullCircle;
    mDegrees = static_cast<int16_t>(static_cast<int>(deg + 0.5f) % 360);
    mAtMs = nowMs;
    mAnchorLat = latE6;
    mAnchorLon = lonE6;
}

void Heading::reset()
{
    mHaveAnchor = false;
    mDegrees = kUnknown;
}

int16_t Heading::degrees(uint32_t nowMs) const
{
    if (mDegrees == kUnknown || nowMs - mAtMs > kMaxAgeMs) return kUnknown;
    return mDegrees;
}

} // namespace Nav
