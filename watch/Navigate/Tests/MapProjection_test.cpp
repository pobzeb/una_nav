#include <gtest/gtest.h>

#include <memory>
#include <string>

#include "KernelTestDoubles.hpp"
#include "MapProjection.hpp"
#include "TestRoutes.hpp"

using namespace Nav;

namespace {
std::unique_ptr<Route> loadL()
{
    auto r = std::make_unique<Route>();
    SDK::TestSupport::KernelFixture f;
    f.fileSystem.seedFile("route.txt", TestRoutes::lRoute());
    EXPECT_EQ(loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Ok);
    return r;
}
} // namespace

TEST(MapProjection, NorthUpScreenAxes)
{
    MapView v;
    v.centreX = 100;
    v.centreY = 100;
    v.metresPerPixel = 2;
    const ScreenPoint c = v.toScreen(100, 100);
    EXPECT_EQ(c.x, 120);
    EXPECT_EQ(c.y, 120);
    const ScreenPoint ne = v.toScreen(120, 140);   // 20 m east, 40 m north
    EXPECT_EQ(ne.x, 130);
    EXPECT_EQ(ne.y, 100);
}

TEST(MapProjection, ShortRoutesShowTheWholeRouteAtBothSteps)
{
    EXPECT_TRUE(showWholeRoute(kZoomWholeRoute, 40.0f));                         // the whole-route step
    EXPECT_FALSE(showWholeRoute(0, 40.0f));                                     // a long route: close-up
    EXPECT_TRUE(showWholeRoute(0, 1.5f));                                       // shorter than the close-up's span
    EXPECT_TRUE(showWholeRoute(0, kZoomMetresPerPixel[0]));                     // equal: no point zooming
}

TEST(MapProjection, ZoomedViewFollowsTheUser)
{
    auto r = loadL();
    const MapView v = makeView(*r, 0, true, 10, 250);
    EXPECT_FLOAT_EQ(v.metresPerPixel, kZoomMetresPerPixel[0]);
    EXPECT_FLOAT_EQ(v.centreX, 10);
    EXPECT_FLOAT_EQ(v.centreY, 250);
}

TEST(MapProjection, WholeRouteFitsOnTheRoundScreen)
{
    auto r = loadL();
    const MapView v = makeView(*r, kZoomWholeRoute, true, 0, 0);
    ScreenPoint pts[64];
    const size_t n = projectRoute(*r, v, pts, 64);
    ASSERT_GE(n, 3u);
    // Every point, the corner included, is inside the visible circle.
    for (size_t i = 0; i < n; ++i) {
        const int32_t dx = pts[i].x - kScreenCentre, dy = pts[i].y - kScreenCentre;
        EXPECT_LE(dx * dx + dy * dy, 100 * 100) << i;
    }
    // Start bottom-left, end top-right, and the route uses most of the circle.
    EXPECT_LT(pts[0].x, kScreenCentre - 50);
    EXPECT_GT(pts[0].y, kScreenCentre + 50);
    EXPECT_GT(pts[n - 1].x, kScreenCentre + 50);
    EXPECT_LT(pts[n - 1].y, kScreenCentre - 50);
}

TEST(MapProjection, DropsPointsThatShareAPixel)
{
    auto r = loadL();   // a point every 50 m
    MapView far;
    far.metresPerPixel = 100;   // 50 m is half a pixel
    ScreenPoint pts[64];
    const size_t n = projectRoute(*r, far, pts, 64);
    EXPECT_LE(n, 12u);
    EXPECT_GE(n, 2u);
    // The end point is kept exactly.
    const ScreenPoint end = far.toScreen(r->x[r->pointCount - 1], r->y[r->pointCount - 1]);
    EXPECT_EQ(pts[n - 1].x, end.x);
    EXPECT_EQ(pts[n - 1].y, end.y);

    MapView close;
    close.metresPerPixel = 1;
    EXPECT_EQ(projectRoute(*r, close, pts, 64), r->pointCount);
}

TEST(MapProjection, RespectsCapacity)
{
    auto r = loadL();
    MapView v;
    v.metresPerPixel = 1;
    ScreenPoint pts[5];
    EXPECT_EQ(projectRoute(*r, v, pts, 5), 5u);
}

TEST(MapProjection, ScaleBarMetric)
{
    // 2 m/px, 60 px target: 120 m; largest round value <= 180 m is 100 m.
    ScaleBar b = scaleBar(2.0f, Units::Metric);
    EXPECT_STREQ(b.label, "100 m");
    EXPECT_EQ(b.pixels, 50);

    b = scaleBar(32.0f, Units::Metric);   // 1920 m target
    EXPECT_STREQ(b.label, "2 km");
    EXPECT_EQ(b.pixels, 63);
}

TEST(MapProjection, ScaleBarImperial)
{
    ScaleBar b = scaleBar(2.0f, Units::Imperial);   // 120 m target, limit 180 m
    EXPECT_STREQ(b.label, "500 ft");               // 152 m
    EXPECT_EQ(b.pixels, 76);

    b = scaleBar(32.0f, Units::Imperial);           // limit 2880 m
    EXPECT_STREQ(b.label, "1 mi");
}
