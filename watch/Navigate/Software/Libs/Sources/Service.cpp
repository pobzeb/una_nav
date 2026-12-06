#include "Service.hpp"

#include "SDK/Messages/MessageGuard.hpp"
#include "SDK/Messages/SensorLayerMessages.hpp"
#include "SDK/SensorLayer/DataParsers/SensorDataParserGpsLocation.hpp"

#include <cstdio>
#include <cstring>
#include <utility>

#define LOG_MODULE_PRX      "Service"
#define LOG_MODULE_LEVEL    LOG_LEVEL_DEBUG
#include "SDK/UnaLogger/Logger.h"

namespace {

// Two routes of tens of KB each: static storage, not the stack.
Nav::Route sRouteA;
Nav::Route sRouteB;

const char* stateName(Nav::NavState s)
{
    switch (s) {
        case Nav::NavState::NoFix:    return "nofix";
        case Nav::NavState::OnRoute:  return "on";
        case Nav::NavState::OffRoute: return "off";
        case Nav::NavState::Arrived:  return "arrived";
        case Nav::NavState::Idle:
        default:                      return "idle";
    }
}

int32_t toE6(float degrees)
{
    const double e6 = static_cast<double>(degrees) * 1e6;
    return static_cast<int32_t>(e6 >= 0 ? e6 + 0.5 : e6 - 0.5);
}

} // namespace

Service::Service(SDK::Kernel& kernel)
    : mKernel(SDK::KernelProviderService::GetInstance().getKernel())
    , mSensorGPS(SDK::Sensor::Type::GPS_LOCATION, 0, 0)
    , mActive(&sRouteA)
    , mIncoming(&sRouteB)
    , mRejectedId(0)
    , mGpsOn(false)
    , mGUIStarted(false)
    , mHasFix(false)
    , mLatE6(0)
    , mLonE6(0)
    , mReportedState(Nav::NavState::Idle)
    , mReportedRoute(0)
    , mReportedStep(0)
    , mReportedAtMs(0)
{
    (void)kernel;
    mActive->clear();
    mIncoming->clear();
}

void Service::run()
{
    LOG_INFO("thread started\n");

    // A route left in route.txt from before (a restart, or the app opened by
    // hand) is loaded but never opens the screen by itself.
    mResidency.start(Nav::peekRouteId(mKernel.fs, kRouteFile));
    checkRoute();
    writeStatusIfChanged(true);

    uint32_t lastRouteCheckMs = mKernel.sys.getTimeMs();

    while (true) {
        SDK::MessageBase* msg;
        if (mKernel.comm.getMessage(msg, mResidency.checkIntervalMs())) {
            switch (msg->getType()) {
                case SDK::MessageType::COMMAND_APP_STOP:
                    LOG_INFO("Force exit from the application\n");
                    setGps(false);
                    // We must release message because this is the last event.
                    mKernel.comm.releaseMessage(msg);
                    return;

                case SDK::MessageType::COMMAND_APP_NOTIF_GUI_RUN:
                    LOG_INFO("GUI is now running\n");
                    onGuiRunning();
                    break;

                case SDK::MessageType::COMMAND_APP_NOTIF_GUI_STOP:
                    // The kernel does not stop a service when its GUI closes.
                    // Stay resident for the next route, with the GPS off.
                    LOG_INFO("GUI has stopped, waiting for the next route\n");
                    onGuiStopped();
                    break;

                case CustomMessage::GET_NAV_VIEW:
                    onGuiRunning();
                    break;

                case SDK::MessageType::EVENT_SENSOR_LAYER_DATA: {
                    auto event = static_cast<SDK::Message::Sensor::EventData*>(msg);
                    SDK::Sensor::DataBatch data(event->data, event->count, event->stride);
                    onSdlNewData(event->handle, data);
                } break;

                default:
                    break;
            }
            mKernel.comm.releaseMessage(msg);
        }

        const uint32_t now = mKernel.sys.getTimeMs();
        if (now - lastRouteCheckMs >= mResidency.checkIntervalMs()) {
            lastRouteCheckMs = now;
            checkRoute();
            writeStatusIfChanged(false);
        }
    }
}

void Service::checkRoute()
{
    const uint32_t id = Nav::peekRouteId(mKernel.fs, kRouteFile);
    if (id == 0 || id == mActive->id || id == mRejectedId) {
        return;
    }

    const Nav::LoadResult result = Nav::loadRoute(mKernel.fs, kRouteFile, *mIncoming);
    switch (result) {
        case Nav::LoadResult::Ok:
            std::swap(mActive, mIncoming);
            mTracker.setRoute(mActive);
            LOG_INFO("route %lu loaded: %u points, %u steps\n", static_cast<unsigned long>(mActive->id),
                     mActive->pointCount, mActive->stepCount);
            // Place the user on the new route straight away if there is a fix.
            if (mHasFix) {
                onAlert(mTracker.update(mLatE6, mLonE6, mKernel.sys.getTimeMs()));
            }
            vibrate(SDK::Message::RequestVibroPlay::Effect::DOUBLE_CLICK_100, 1);
            writeStatusIfChanged(true);
            sendView();
            if (mResidency.routeLoaded(mActive->id, !mActive->isEmpty())) {
                LOG_INFO("new route: opening the screen\n");
                requestGui();
            }
            break;
        case Nav::LoadResult::Incomplete:
        case Nav::LoadResult::NoFile:
            break;   // the phone is still writing it: look again next time
        case Nav::LoadResult::Invalid:
            LOG_WARNING("route %lu is invalid, ignoring it\n", static_cast<unsigned long>(id));
            mRejectedId = id;
            break;
    }
}

void Service::onGuiRunning()
{
    mGUIStarted = true;
    mResidency.setGuiRunning(true);
    setGps(mResidency.gpsWanted());
    sendView();
}

void Service::onGuiStopped()
{
    mGUIStarted = false;
    mResidency.setGuiRunning(false);
    setGps(mResidency.gpsWanted());
    if (mHasFix) {   // no GPS from here: the phone sees "waiting for GPS", not a stale position
        mHasFix = false;
        mTracker.lostFix();
    }
    mHeading.reset();
    writeStatusIfChanged(false);
}

void Service::setGps(bool on)
{
    if (on == mGpsOn) return;
    if (on) {
        mSensorGPS.connect();
    } else {
        mSensorGPS.disconnect();
    }
    mGpsOn = on;
}

void Service::requestGui()
{
    // The watch loads the GUI and brings it on screen; COMMAND_APP_NOTIF_GUI_RUN
    // follows once it is loaded (fire-and-forget: the default timeout is 0).
    auto* msg = mKernel.comm.allocateMessage<SDK::Message::RequestAppRunGui>();
    if (msg) {
        mKernel.comm.sendMessage(msg);
        mKernel.comm.releaseMessage(msg);
    }
}

void Service::onSdlNewData(uint16_t handle, SDK::Sensor::DataBatch& data)
{
    if (!mSensorGPS.matchesDriver(handle)) {
        return;
    }
    SDK::SensorDataParser::GpsLocation parser(data[0]);
    if (!parser.isDataValid()) {
        return;
    }
    if (!parser.isCoordinatesValid()) {
        // No fix (yet, or lost). Without the second check a fix-less sample
        // reads as 0,0.
        if (mHasFix) {
            mHasFix = false;
            mTracker.lostFix();
            mHeading.reset();
            writeStatusIfChanged(false);
            sendView();
        }
        return;
    }

    mHasFix = true;
    mLatE6 = toE6(parser.getLatitude());
    mLonE6 = toE6(parser.getLongitude());
    mHeading.update(mLatE6, mLonE6, mKernel.sys.getTimeMs());

    onAlert(mTracker.update(mLatE6, mLonE6, mKernel.sys.getTimeMs()));
    writeStatusIfChanged(false);
    sendView();
}

void Service::onAlert(Nav::Alert alert)
{
    using Effect = SDK::Message::RequestVibroPlay::Effect;
    switch (alert) {
        case Nav::Alert::Approaching: vibrate(Effect::STRONG_CLICK_100, 1); break;
        case Nav::Alert::TurnNow:     vibrate(Effect::ALERT_750MS_100, 1);  break;
        case Nav::Alert::OffRoute:    vibrate(Effect::STRONG_BUZZ_100, 3);  break;
        case Nav::Alert::Arrived:     vibrate(Effect::ALERT_1000MS_100, 2); break;
        case Nav::Alert::None:
        default:                      break;
    }
}

void Service::vibrate(SDK::Message::RequestVibroPlay::Effect effect, uint8_t repeats)
{
    constexpr uint32_t kGapMs = 250;
    auto vibro = SDK::make_msg<SDK::Message::RequestVibroPlay>(mKernel);
    if (!vibro) {
        return;
    }
    uint8_t n = 0;
    for (uint8_t i = 0; i < repeats; ++i) {
        if (i > 0) {
            vibro->notes[n].effect = 0;
            vibro->notes[n].pause = kGapMs;
            ++n;
        }
        vibro->notes[n].effect = static_cast<uint8_t>(effect);
        vibro->notes[n].pause = 0;
        ++n;
    }
    vibro->notesCount = n;
    vibro.send();
}

void Service::writeStatusIfChanged(bool force)
{
    const Nav::NavState state = mTracker.state();
    const uint32_t routeId = mTracker.route() ? mActive->id : 0;
    const uint16_t step = mTracker.nextStep();
    const uint32_t now = mKernel.sys.getTimeMs();

    const bool changed = state != mReportedState || routeId != mReportedRoute || step != mReportedStep;
    // While off route, refresh the position so the phone reroutes from where
    // the user is now, not where they first strayed.
    const bool refresh = state == Nav::NavState::OffRoute && now - mReportedAtMs >= kOffRouteReportMs;
    if (!force && !changed && !refresh) {
        return;
    }

    char line[96];
    // The heading (degrees, -1 unknown) lets the phone plan a reroute that starts the way the
    // user is going; without it the planner may assume the opposite direction.
    const int len = snprintf(line, sizeof(line), "NAVSTATUS 1 %lu %s %u %ld %ld %d\n",
                             static_cast<unsigned long>(routeId), stateName(state), step,
                             static_cast<long>(mHasFix ? mLatE6 : 0), static_cast<long>(mHasFix ? mLonE6 : 0),
                             static_cast<int>(mHasFix ? mHeading.degrees(now) : Nav::Heading::kUnknown));
    if (len <= 0 || static_cast<size_t>(len) >= sizeof(line)) {
        return;
    }

    auto file = mKernel.fs.file(kStatusFile);
    if (!file || !file->open(true, true)) {
        LOG_ERROR("cannot open %s\n", kStatusFile);
        return;
    }
    size_t written = 0;
    file->write(line, static_cast<size_t>(len), written);
    file->close();

    mReportedState = state;
    mReportedRoute = routeId;
    mReportedStep = step;
    mReportedAtMs = now;
    LOG_DEBUG("status: %s", line);
}

void Service::sendView()
{
    if (!mGUIStarted) {
        return;
    }
    auto view = SDK::make_msg<CustomMessage::NavView>(mKernel);
    if (!view) {
        return;
    }
    const Nav::Route* route = mTracker.route();
    view->data.hasFix = mHasFix ? 1 : 0;
    view->data.latE6 = mLatE6;
    view->data.lonE6 = mLonE6;
    switch (mTracker.state()) {
        case Nav::NavState::NoFix:    view->data.state = CustomMessage::VIEW_NOFIX;   break;
        case Nav::NavState::OnRoute:  view->data.state = CustomMessage::VIEW_ON;      break;
        case Nav::NavState::OffRoute: view->data.state = CustomMessage::VIEW_OFF;     break;
        case Nav::NavState::Arrived:  view->data.state = CustomMessage::VIEW_ARRIVED; break;
        case Nav::NavState::Idle:
        default:                      view->data.state = CustomMessage::VIEW_IDLE;    break;
    }
    if (route) {
        const Nav::Step& step = route->steps[mTracker.nextStep()];
        // Far from the next turn the screen says "continue" straight ahead, so a turn that is
        // still several intersections away isn't mistaken for the next one.
        const bool continuing = mTracker.state() == Nav::NavState::OnRoute && !mTracker.nextIsNear();
        view->data.continuing = continuing ? 1 : 0;
        view->data.routeId = route->id;
        view->data.maneuver = continuing ? static_cast<uint8_t>(Nav::STRAIGHT) : step.type;
        view->data.units = static_cast<uint8_t>(route->units);
        view->data.step = mTracker.nextStep();
        view->data.stepCount = route->stepCount;
        view->data.toNextM = static_cast<uint32_t>(mTracker.distanceToNextM());
        view->data.remainingM = static_cast<uint32_t>(mTracker.remainingM());
        std::strncpy(view->data.text, continuing ? "" : step.text, Nav::kMaxStepText);
        view->data.text[Nav::kMaxStepText] = '\0';
    }
    view.send();
}
