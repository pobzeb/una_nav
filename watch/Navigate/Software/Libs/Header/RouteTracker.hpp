/**
 * @file    RouteTracker.hpp
 * @brief   Follows a Route with GPS fixes: where along the route the user is,
 *          the next maneuver and its distance, off-route and arrival.
 *          Pure logic: no kernel, so it is unit-tested on the PC.
 */
#pragma once

#include <cstdint>

#include "Route.hpp"

namespace Nav {

enum class NavState : uint8_t { Idle = 0, NoFix, OnRoute, OffRoute, Arrived };

/// Something worth a vibration, returned by update().
enum class Alert : uint8_t { None = 0, Approaching, TurnNow, OffRoute, Arrived };

/// Distances and timings that depend on how fast the user moves.
struct TrackerTuning {
    float    approachM;      ///< "turn coming up" alert
    float    turnNowM;       ///< "turn now" alert
    float    passedM;        ///< a maneuver this far behind counts as done
    float    offRouteM;      ///< further than this from the line is off route...
    uint32_t offRouteMs;     ///< ...for this long
    uint32_t backOnMs;       ///< back within offRouteM this long is on route again
    float    arriveM;        ///< this close to the end is arrived
    float    maxSpeedMps;    ///< fastest plausible speed, to bound the search between fixes

    static TrackerTuning forProfile(Profile p);
};

class RouteTracker {
public:
    /// Start following @p route (nullptr or an empty route: Idle).
    /// The route must stay alive and unchanged while it is followed.
    void setRoute(const Route* route);

    /// A GPS fix. Returns the alert it causes, if any.
    Alert update(int32_t latE6, int32_t lonE6, uint32_t nowMs);

    /// The fix was lost.
    void lostFix();

    NavState state() const { return mState; }
    const Route* route() const { return mRoute; }
    /// Index of the next maneuver (valid unless Idle).
    uint16_t nextStep() const { return mNextStep; }
    /// Metres along the route to the next maneuver.
    float distanceToNextM() const { return mToNextM; }

    /// The next maneuver is within the "coming up" distance (the Approaching alert's):
    /// closer than this the screen shows the turn, further away "continue" straight ahead.
    bool nextIsNear() const { return mToNextM <= mTune.approachM; }
    /// Metres along the route to the end.
    float remainingM() const { return mRemainingM; }
    /// Metres from the route line at the last fix.
    float offsetM() const { return mOffsetM; }

private:
    struct Match { float along; float distance; };

    Match nearest(float x, float y, float minAlong, float maxAlong) const;
    void  advanceSteps();

    const Route*  mRoute = nullptr;
    TrackerTuning mTune{};
    NavState      mState = NavState::Idle;
    bool          mLocated = false;   ///< a fix has been matched to the line
    uint32_t      mLastFixMs = 0;
    uint16_t      mNextStep = 0;
    float         mAlong = 0;
    float         mToNextM = 0;
    float         mRemainingM = 0;
    float         mOffsetM = 0;
    float         mPrevToNextM = 0;
    bool          mStraying = false;     ///< beyond offRouteM, not yet declared off route
    uint32_t      mStrayStartMs = 0;
    bool          mReturning = false;    ///< back within offRouteM, not yet declared on route
    uint32_t      mReturnStartMs = 0;
};

} // namespace Nav
