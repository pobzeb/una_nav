#include <gtest/gtest.h>

#include <memory>

#include "KernelTestDoubles.hpp"
#include "Route.hpp"
#include "TestRoutes.hpp"

using SDK::TestSupport::KernelFixture;
using Nav::LoadResult;

namespace {
// Route is large (tens of KB): keep it off the stack.
std::unique_ptr<Nav::Route> makeRoute() { return std::make_unique<Nav::Route>(); }
} // namespace

TEST(Route, LoadsCompleteFile)
{
    KernelFixture f;
    f.fileSystem.seedFile("route.txt", TestRoutes::lRoute(7));
    auto r = makeRoute();

    ASSERT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Ok);
    EXPECT_EQ(r->id, 7u);
    EXPECT_EQ(r->profile, Nav::Profile::Walk);
    EXPECT_EQ(r->units, Nav::Units::Metric);
    EXPECT_EQ(r->pointCount, 21);
    ASSERT_EQ(r->stepCount, 3);
    EXPECT_EQ(r->steps[1].type, Nav::RIGHT);
    EXPECT_EQ(r->steps[1].pointIndex, 10);
    EXPECT_STREQ(r->steps[1].text, "Turn right onto Corner Avenue");
    EXPECT_FALSE(r->isEmpty());
}

TEST(Route, PrepareMeasuresTheLine)
{
    KernelFixture f;
    f.fileSystem.seedFile("route.txt", TestRoutes::lRoute());
    auto r = makeRoute();
    ASSERT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Ok);

    EXPECT_NEAR(r->along[10], 500.0f, 1.0f);
    EXPECT_NEAR(r->along[20], 1000.0f, 2.0f);
    EXPECT_NEAR(r->x[20], 500.0f, 1.0f);
    EXPECT_NEAR(r->y[20], 500.0f, 1.0f);
}

TEST(Route, MissingFile)
{
    KernelFixture f;
    auto r = makeRoute();
    EXPECT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::NoFile);
    EXPECT_EQ(Nav::peekRouteId(f.fileSystem, "route.txt"), 0u);
}

TEST(Route, CutShortFileIsIncomplete)
{
    KernelFixture f;
    const std::string full = TestRoutes::lRoute();
    auto r = makeRoute();

    // Every cut that ends on a line break, before END, is a write in progress.
    const size_t endPos = full.rfind("END");
    for (size_t cut = full.find('\n') + 1; cut < endPos; cut = full.find('\n', cut) + 1) {
        f.fileSystem.seedFile("route.txt", full.substr(0, cut));
        EXPECT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Incomplete) << "cut at " << cut;
    }
}

TEST(Route, MismatchedEndIsInvalid)
{
    KernelFixture f;
    std::string s = TestRoutes::lRoute(7);
    s.replace(s.rfind("END 7"), 5, "END 8");
    f.fileSystem.seedFile("route.txt", s);
    auto r = makeRoute();
    EXPECT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Invalid);
}

TEST(Route, OtherVersionIsInvalid)
{
    KernelFixture f;
    std::string s = TestRoutes::lRoute(7);
    s.replace(0, 10, "NAVROUTE 2");
    f.fileSystem.seedFile("route.txt", s);
    auto r = makeRoute();
    EXPECT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Invalid);
}

TEST(Route, StepsMustNotGoBackwards)
{
    KernelFixture f;
    std::string s = TestRoutes::lRoute(7);
    s.replace(s.find("S 10 20"), 7, "S 10 05");
    f.fileSystem.seedFile("route.txt", s);
    auto r = makeRoute();
    EXPECT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Invalid);
}

TEST(Route, NoRouteFileClearsNavigation)
{
    KernelFixture f;
    f.fileSystem.seedFile("route.txt", "NAVROUTE 1 9 none metric 0 0 0\nEND 9\n");
    auto r = makeRoute();
    ASSERT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Ok);
    EXPECT_EQ(r->id, 9u);
    EXPECT_TRUE(r->isEmpty());
}

TEST(Route, NonAsciiTextIsReplaced)
{
    KernelFixture f;
    std::string s = TestRoutes::lRoute(7);
    s.replace(s.find("Corner"), 6, "C\xC3\xB6rner");
    f.fileSystem.seedFile("route.txt", s);
    auto r = makeRoute();
    ASSERT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Ok);
    EXPECT_STREQ(r->steps[1].text, "Turn right onto C??rner Avenue");
}

TEST(Route, CrLfLineEndingsAreAccepted)
{
    KernelFixture f;
    std::string s = TestRoutes::lRoute(7), crlf;
    for (char c : s) { if (c == '\n') crlf += '\r'; crlf += c; }
    f.fileSystem.seedFile("route.txt", crlf);
    auto r = makeRoute();
    EXPECT_EQ(Nav::loadRoute(f.fileSystem, "route.txt", *r), LoadResult::Ok);
}

TEST(Route, PeekReadsOnlyTheId)
{
    KernelFixture f;
    f.fileSystem.seedFile("route.txt", TestRoutes::lRoute(1234567));
    EXPECT_EQ(Nav::peekRouteId(f.fileSystem, "route.txt"), 1234567u);
}
