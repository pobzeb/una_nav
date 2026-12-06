#include <gtest/gtest.h>

#include "Heading.hpp"
#include "TestRoutes.hpp"

using Nav::Heading;
using namespace TestRoutes;

TEST(Heading, UnknownUntilMovedFarEnough)
{
    Heading h;
    EXPECT_EQ(h.degrees(0), Heading::kUnknown);
    h.update(latAt(0), lonAt(0), 1000);
    h.update(latAt(10), lonAt(0), 2000);     // 10 m: not yet
    EXPECT_EQ(h.degrees(2000), Heading::kUnknown);
    h.update(latAt(20), lonAt(0), 3000);     // 20 m north
    EXPECT_EQ(h.degrees(3000), 0);
}

TEST(Heading, CompassDirections)
{
    Heading h;
    h.update(latAt(0), lonAt(0), 0);
    h.update(latAt(0), lonAt(30), 1000);     // east
    EXPECT_EQ(h.degrees(1000), 90);
    h.update(latAt(-30), lonAt(30), 2000);   // then south
    EXPECT_EQ(h.degrees(2000), 180);
    h.update(latAt(-30), lonAt(0), 3000);    // then west
    EXPECT_EQ(h.degrees(3000), 270);
    h.update(latAt(-10), lonAt(-20), 4000);  // then north-west
    EXPECT_EQ(h.degrees(4000), 315);
}

TEST(Heading, GoesStaleAndResets)
{
    Heading h;
    h.update(latAt(0), lonAt(0), 0);
    h.update(latAt(20), lonAt(0), 1000);
    EXPECT_EQ(h.degrees(1000 + Heading::kMaxAgeMs), 0);
    EXPECT_EQ(h.degrees(1001 + Heading::kMaxAgeMs), Heading::kUnknown);   // stopped too long
    h.reset();
    EXPECT_EQ(h.degrees(1500), Heading::kUnknown);
    h.update(latAt(100), lonAt(0), 2000);    // first fix after a reset only anchors
    EXPECT_EQ(h.degrees(2000), Heading::kUnknown);
}
