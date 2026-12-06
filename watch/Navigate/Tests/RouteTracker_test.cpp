#include <gtest/gtest.h>

#include <memory>
#include <vector>

#include "KernelTestDoubles.hpp"
#include "RouteTracker.hpp"
#include "TestRoutes.hpp"

using Nav::Alert;
using Nav::NavState;
using namespace TestRoutes;

namespace {

class Tracker : public ::testing::Test {
protected:
    void SetUp() override { load(lRoute(7, "walk")); }

    void load(const std::string& text)
    {
        SDK::TestSupport::KernelFixture f;
        f.fileSystem.seedFile("route.txt", text);
        ASSERT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *route), Nav::LoadResult::Ok);
        tracker.setRoute(route.get());
    }

    /// Fix at @p north/@p east metres; time advances 1 s per fix.
    Alert at(double north, double east)
    {
        nowMs += 1000;
        return tracker.update(latAt(north), lonAt(east), nowMs);
    }

    /// Walk the route's own line from @p fromM to @p toM metres along it,
    /// 5 m per fix, collecting alerts.
    std::vector<Alert> walk(double fromM, double toM)
    {
        std::vector<Alert> alerts;
        for (double d = fromM; d <= toM + 0.01; d += 5.0) {
            const double north = d <= 500 ? d : 500;
            const double east = d <= 500 ? 0 : d - 500;
            const Alert a = at(north, east);
            if (a != Alert::None) alerts.push_back(a);
        }
        return alerts;
    }

    std::unique_ptr<Nav::Route> route = std::make_unique<Nav::Route>();
    Nav::RouteTracker tracker;
    uint32_t nowMs = 0;
};

} // namespace

TEST_F(Tracker, WaitsForFixAndSkipsDepart)
{
    EXPECT_EQ(tracker.state(), NavState::NoFix);
    EXPECT_EQ(tracker.nextStep(), 1);   // the turn, not "head north"
    at(0, 0);
    EXPECT_EQ(tracker.state(), NavState::OnRoute);
    EXPECT_NEAR(tracker.distanceToNextM(), 500.0f, 2.0f);
    EXPECT_NEAR(tracker.remainingM(), 1000.0f, 3.0f);
}

TEST_F(Tracker, CountsDownToTheTurn)
{
    at(100, 0);
    EXPECT_NEAR(tracker.distanceToNextM(), 400.0f, 2.0f);
    at(450, 3);   // a few metres off the line still projects onto it
    EXPECT_NEAR(tracker.distanceToNextM(), 50.0f, 2.0f);
    EXPECT_NEAR(tracker.offsetM(), 3.0f, 0.5f);
}

TEST_F(Tracker, NearTheTurnOnlyWithinTheApproachDistance)
{
    // Walking: the "coming up" distance is 60 m, so the screen says "continue" until then.
    walk(0, 400);
    EXPECT_FALSE(tracker.nextIsNear());    // 100 m to the corner
    walk(405, 445);
    EXPECT_TRUE(tracker.nextIsNear());     // 55 m to the corner
}

TEST_F(Tracker, AlertsOnceEachBeforeTheTurnThenArrives)
{
    const auto alerts = walk(0, 1000);
    // walk tuning: approaching at 60 m, turn now at 15 m, for the corner and
    // for the destination; then arrival (20 m) replaces the last "turn now".
    const std::vector<Alert> expected = {
        Alert::Approaching, Alert::TurnNow,     // the corner
        Alert::Approaching, Alert::Arrived,     // the destination
    };
    EXPECT_EQ(alerts, expected);
    EXPECT_EQ(tracker.state(), NavState::Arrived);
}

TEST_F(Tracker, MovesToNextStepAfterTheCorner)
{
    walk(0, 495);
    EXPECT_EQ(tracker.nextStep(), 1);
    walk(500, 530);
    EXPECT_EQ(tracker.nextStep(), 2);
    EXPECT_NEAR(tracker.distanceToNextM(), 470.0f, 3.0f);
}

TEST_F(Tracker, OffRouteOnlyAfterStrayingLongEnough)
{
    at(200, 0);
    // walk tuning: more than 35 m from the line for 10 s.
    for (int i = 0; i < 10; ++i) {
        EXPECT_EQ(at(200, 80), Alert::None) << i;
        EXPECT_EQ(tracker.state(), NavState::OnRoute);
    }
    EXPECT_EQ(at(200, 80), Alert::OffRoute);
    EXPECT_EQ(tracker.state(), NavState::OffRoute);
}

TEST_F(Tracker, ShortStrayIsForgiven)
{
    at(200, 0);
    for (int i = 0; i < 5; ++i) at(200, 80);
    at(205, 0);
    for (int i = 0; i < 8; ++i) at(210, 80);
    EXPECT_EQ(tracker.state(), NavState::OnRoute);
}

TEST_F(Tracker, BackOnRouteAfterReturning)
{
    at(200, 0);
    for (int i = 0; i < 12; ++i) at(200, 80);
    ASSERT_EQ(tracker.state(), NavState::OffRoute);
    at(210, 0);
    at(215, 0);
    at(220, 0);
    EXPECT_EQ(tracker.state(), NavState::OffRoute);   // 2 s back: not yet
    at(225, 0);
    EXPECT_EQ(tracker.state(), NavState::OnRoute);    // 3 s back
}

TEST_F(Tracker, DoesNotSkipAheadToANearbyLaterPart)
{
    // A U-shaped route: north 300 m, east 40 m, back south 300 m. The way back
    // runs 40 m from the way out.
    std::string s = "NAVROUTE 1 3 walk metric 640 15 4\n";
    for (int i = 0; i <= 6; ++i) s += "P " + std::to_string(latAt(i * 50.0)) + " " + std::to_string(lonAt(0)) + "\n";
    s += "P " + std::to_string(latAt(300)) + " " + std::to_string(lonAt(40)) + "\n";
    for (int i = 6; i >= 0; --i) s += "P " + std::to_string(latAt(i * 50.0)) + " " + std::to_string(lonAt(40)) + "\n";
    s += "S 11 0 Go\nS 1 6 Right\nS 1 7 Right\nS 10 14 Arrive\nEND 3\n";
    load(s);

    for (int n = 0; n <= 150; n += 10) at(n, 0);
    // Drifting 22 m east is nearer the way back (18 m) than the way out, but
    // the user is still on the way out.
    at(160, 22);
    EXPECT_EQ(tracker.nextStep(), 1);
    EXPECT_NEAR(tracker.distanceToNextM(), 140.0f, 3.0f);
}

TEST_F(Tracker, LostFixAndNewRoute)
{
    at(100, 0);
    tracker.lostFix();
    EXPECT_EQ(tracker.state(), NavState::NoFix);
    at(105, 0);
    EXPECT_EQ(tracker.state(), NavState::OnRoute);

    tracker.setRoute(nullptr);
    EXPECT_EQ(tracker.state(), NavState::Idle);
    EXPECT_EQ(at(110, 0), Alert::None);
}
