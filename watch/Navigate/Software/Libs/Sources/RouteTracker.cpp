/**
 * @file    RouteTracker.cpp
 * @brief   Following a Route with GPS fixes.
 */
#include "RouteTracker.hpp"

#include <cmath>

namespace Nav {

namespace {
constexpr float    kFarAway      = 1e9f;   ///< "previous distance" before any fix on a step
constexpr float    kWindowBackM  = 50.0f;  ///< metres behind the last match still searched
constexpr float    kWindowAheadM = 100.0f; ///< metres ahead of it, plus how far the user could have gone
constexpr float    kRelocateGain = 1.0f;   ///< a global match must beat the window by this much
} // namespace

TrackerTuning TrackerTuning::forProfile(Profile p)
{
    switch (p) {
        case Profile::Drive: return { 400.0f, 50.0f, 25.0f, 60.0f,  6000, 3000, 40.0f, 45.0f };
        case Profile::Cycle: return { 150.0f, 25.0f, 15.0f, 40.0f,  8000, 3000, 25.0f, 15.0f };
        case Profile::Walk:
        default:             return {  60.0f, 15.0f, 10.0f, 35.0f, 10000, 3000, 20.0f,  5.0f };
    }
}

void RouteTracker::setRoute(const Route* route)
{
    mRoute = (route && !route->isEmpty()) ? route : nullptr;
    mTune = TrackerTuning::forProfile(mRoute ? mRoute->profile : Profile::Walk);
    mState = mRoute ? NavState::NoFix : NavState::Idle;
    mLocated = false;
    mNextStep = 0;
    mAlong = 0;
    mOffsetM = 0;
    mPrevToNextM = kFarAway;
    mStraying = mReturning = false;
    if (mRoute) {
        // Skip what happens at the very start (the depart step).
        while (mNextStep < mRoute->stepCount - 1 && mRoute->stepAlong(mNextStep) <= mTune.passedM) {
            ++mNextStep;
        }
        mToNextM = mRoute->stepAlong(mNextStep);
        mRemainingM = mRoute->along[mRoute->pointCount - 1];
    } else {
        mToNextM = mRemainingM = 0;
    }
}

void RouteTracker::lostFix()
{
    if (mState == NavState::OnRoute || mState == NavState::OffRoute) {
        mState = NavState::NoFix;
        mStraying = mReturning = false;
    }
}

RouteTracker::Match RouteTracker::nearest(float px, float py, float minAlong, float maxAlong) const
{
    const Route& r = *mRoute;
    Match best{ 0, kFarAway };
    for (uint16_t i = 0; i + 1 < r.pointCount; ++i) {
        if (r.along[i + 1] < minAlong || r.along[i] > maxAlong) continue;
        const float ax = r.x[i], ay = r.y[i];
        const float dx = r.x[i + 1] - ax, dy = r.y[i + 1] - ay;
        const float len2 = dx * dx + dy * dy;
        float t = 0;
        if (len2 > 0) {
            t = ((px - ax) * dx + (py - ay) * dy) / len2;
            t = t < 0 ? 0 : (t > 1 ? 1 : t);
        }
        const float qx = ax + t * dx - px, qy = ay + t * dy - py;
        const float d = std::sqrt(qx * qx + qy * qy);
        if (d < best.distance) {
            best = { r.along[i] + t * std::sqrt(len2), d };
        }
    }
    return best;
}

void RouteTracker::advanceSteps()
{
    const uint16_t last = static_cast<uint16_t>(mRoute->stepCount - 1);
    bool moved = false;
    // A maneuver is done once the user is passedM beyond it.
    while (mNextStep < last && mRoute->stepAlong(mNextStep) + mTune.passedM <= mAlong) {
        ++mNextStep;
        moved = true;
    }
    if (moved) {
        mPrevToNextM = kFarAway;   // a new maneuver: its alerts are still to come
    }
}

Alert RouteTracker::update(int32_t latE6, int32_t lonE6, uint32_t nowMs)
{
    if (!mRoute || mState == NavState::Arrived) {
        return Alert::None;
    }
    const Route& r = *mRoute;

    float px, py;
    r.toLocal(latE6, lonE6, px, py);

    // Search only the stretch of route the user can have reached since the
    // last fix, so a route that doubles back on itself is followed in order.
    // Search everywhere before the first match, after straying, or when
    // nothing in that stretch is close (the user really did jump ahead).
    Match m;
    if (!mLocated || mState == NavState::OffRoute) {
        m = nearest(px, py, -kFarAway, kFarAway);
    } else {
        const float elapsedS = static_cast<float>(nowMs - mLastFixMs) / 1000.0f;
        m = nearest(px, py, mAlong - kWindowBackM, mAlong + kWindowAheadM + mTune.maxSpeedMps * elapsedS);
        if (m.distance > mTune.offRouteM) {
            const Match g = nearest(px, py, -kFarAway, kFarAway);
            if (g.distance + kRelocateGain < m.distance) m = g;
        }
    }
    mLastFixMs = nowMs;
    mLocated = true;
    mOffsetM = m.distance;
    mAlong = m.along;

    Alert alert = Alert::None;
    const bool far = m.distance > mTune.offRouteM;

    if (mState == NavState::OffRoute) {
        if (!far) {
            if (!mReturning) { mReturning = true; mReturnStartMs = nowMs; }
            else if (nowMs - mReturnStartMs >= mTune.backOnMs) { mState = NavState::OnRoute; mReturning = false; }
        } else {
            mReturning = false;
        }
    } else {
        mState = NavState::OnRoute;
        if (far) {
            if (!mStraying) { mStraying = true; mStrayStartMs = nowMs; }
            else if (nowMs - mStrayStartMs >= mTune.offRouteMs) {
                mState = NavState::OffRoute;
                mStraying = false;
                alert = Alert::OffRoute;
            }
        } else {
            mStraying = false;
        }
    }

    if (mState == NavState::OnRoute) {
        advanceSteps();
    }

    const float stepAt = r.stepAlong(mNextStep);
    mToNextM = stepAt > mAlong ? stepAt - mAlong : 0;
    const float end = r.along[r.pointCount - 1];
    mRemainingM = end > mAlong ? end - mAlong : 0;

    if (mState == NavState::OnRoute && alert == Alert::None) {
        const bool lastStep = mNextStep == r.stepCount - 1;
        if (lastStep && mToNextM <= mTune.arriveM) {
            mState = NavState::Arrived;
            alert = Alert::Arrived;
        } else if (mPrevToNextM > mTune.turnNowM && mToNextM <= mTune.turnNowM) {
            alert = Alert::TurnNow;
        } else if (mPrevToNextM > mTune.approachM && mToNextM <= mTune.approachM) {
            alert = Alert::Approaching;
        }
    }
    if (mState == NavState::OnRoute || mState == NavState::Arrived) {
        mPrevToNextM = mToNextM;
    }
    return alert;
}

} // namespace Nav
