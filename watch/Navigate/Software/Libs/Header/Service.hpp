#ifndef __SERVICE_HPP__
#define __SERVICE_HPP__

#include "Commands.hpp"
#include "Heading.hpp"
#include "Residency.hpp"
#include "Route.hpp"
#include "RouteTracker.hpp"

#include "SDK/Kernel/KernelProviderService.hpp"
#include "SDK/SensorLayer/SensorConnection.hpp"
#include "SDK/SensorLayer/SensorDataBatch.hpp"

/**
 * Navigate's background logic. The phone writes route.txt into this app's
 * folder; the service picks up each new route, follows it with the watch's
 * own GPS, buzzes before turns, and reports its state in status.txt so the
 * phone can reroute. File formats: docs/watch-files.md.
 *
 * It starts at boot (APP_AUTOSTART) and stays resident with the GPS off,
 * looking at route.txt every few seconds; a new route from the phone opens the
 * app's screen (see Residency). Closing the screen turns the GPS off again.
 */
class Service
{
public:
    Service(SDK::Kernel& kernel);

    virtual ~Service() = default;

    void run();

private:
    static constexpr const char* kRouteFile         = "route.txt";
    static constexpr const char* kStatusFile        = "status.txt";
    static constexpr uint32_t    kOffRouteReportMs  = 15000;

    void checkRoute();
    void onGuiRunning();
    void onGuiStopped();
    void setGps(bool on);
    void requestGui();
    void onSdlNewData(uint16_t handle, SDK::Sensor::DataBatch& data);
    void onAlert(Nav::Alert alert);
    void vibrate(SDK::Message::RequestVibroPlay::Effect effect, uint8_t repeats);
    void writeStatusIfChanged(bool force);
    void sendView();

    SDK::Kernel&            mKernel;
    SDK::Sensor::Connection mSensorGPS;
    Nav::RouteTracker       mTracker;
    Nav::Heading            mHeading;
    Nav::Route*             mActive;     ///< the route being followed
    Nav::Route*             mIncoming;   ///< scratch for reading a new one
    uint32_t                mRejectedId; ///< a route that failed to parse (don't retry it)
    Nav::Residency          mResidency;
    bool                    mGpsOn;

    bool     mGUIStarted;
    bool     mHasFix;
    int32_t  mLatE6;
    int32_t  mLonE6;

    // Last status written, to write only on change.
    Nav::NavState mReportedState;
    uint32_t      mReportedRoute;
    uint16_t      mReportedStep;
    uint32_t      mReportedAtMs;
};

#endif
