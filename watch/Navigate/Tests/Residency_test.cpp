#include <gtest/gtest.h>

#include "Residency.hpp"

using Nav::Residency;

TEST(Residency, ANewRouteOpensTheScreen)
{
    Residency r;
    r.start(0);
    EXPECT_TRUE(r.routeLoaded(7, true));
}

TEST(Residency, TheRouteFromBeforeTheStartDoesNot)
{
    Residency r;
    r.start(7);                       // left in route.txt before a restart
    EXPECT_FALSE(r.routeLoaded(7, true));
    EXPECT_TRUE(r.routeLoaded(8, true));   // the phone's next route does
}

TEST(Residency, NoRouteNeverOpensIt)
{
    Residency r;
    r.start(0);
    EXPECT_FALSE(r.routeLoaded(9, false));   // the phone stopped navigating
    EXPECT_FALSE(r.routeLoaded(0, true));
}

TEST(Residency, EachRouteOpensItOnce)
{
    Residency r;
    r.start(0);
    EXPECT_TRUE(r.routeLoaded(7, true));
    EXPECT_FALSE(r.routeLoaded(7, true));    // the user closed it: not again for the same route
    EXPECT_TRUE(r.routeLoaded(8, true));     // a reroute is a new route
}

TEST(Residency, AsksEvenWithTheScreenLoaded)
{
    // The screen may be suspended behind another app; the service cannot tell.
    Residency r;
    r.start(0);
    r.setGuiRunning(true);
    EXPECT_TRUE(r.routeLoaded(7, true));
}

TEST(Residency, GpsAndCheckingFollowTheScreen)
{
    Residency r;
    r.start(0);
    EXPECT_FALSE(r.gpsWanted());
    EXPECT_EQ(r.checkIntervalMs(), Residency::kIdleCheckMs);
    EXPECT_EQ(Residency::kIdleCheckMs, 5000u);
    r.setGuiRunning(true);
    EXPECT_TRUE(r.gpsWanted());
    EXPECT_EQ(r.checkIntervalMs(), Residency::kActiveCheckMs);
    r.setGuiRunning(false);
    EXPECT_FALSE(r.gpsWanted());
}
