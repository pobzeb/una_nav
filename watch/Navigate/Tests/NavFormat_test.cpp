#include <gtest/gtest.h>

#include <string>

#include "NavFormat.hpp"

namespace {
std::string fmt(float m, Nav::Units u)
{
    char buf[16];
    Nav::formatDistance(m, u, buf, sizeof(buf));
    return buf;
}
} // namespace

TEST(NavFormat, Metric)
{
    EXPECT_EQ(fmt(0, Nav::Units::Metric), "0 m");
    EXPECT_EQ(fmt(44, Nav::Units::Metric), "40 m");
    EXPECT_EQ(fmt(45, Nav::Units::Metric), "50 m");
    EXPECT_EQ(fmt(994, Nav::Units::Metric), "990 m");
    EXPECT_EQ(fmt(1000, Nav::Units::Metric), "1.0 km");
    EXPECT_EQ(fmt(1249, Nav::Units::Metric), "1.2 km");
    EXPECT_EQ(fmt(12400, Nav::Units::Metric), "12 km");
    EXPECT_EQ(fmt(-3, Nav::Units::Metric), "0 m");
}

TEST(NavFormat, Imperial)
{
    EXPECT_EQ(fmt(30, Nav::Units::Imperial), "100 ft");     // 98 ft
    EXPECT_EQ(fmt(150, Nav::Units::Imperial), "500 ft");    // 492 ft
    EXPECT_EQ(fmt(200, Nav::Units::Imperial), "0.1 mi");    // 656 ft
    EXPECT_EQ(fmt(1609, Nav::Units::Imperial), "1.0 mi");
    EXPECT_EQ(fmt(20000, Nav::Units::Imperial), "12 mi");
}

TEST(NavFormat, Labels)
{
    EXPECT_STREQ(Nav::maneuverLabel(Nav::RIGHT), "RIGHT");
    EXPECT_STREQ(Nav::maneuverLabel(Nav::ARRIVE), "ARRIVE");
    EXPECT_STREQ(Nav::maneuverLabel(200), "");
}
