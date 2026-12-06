#include <gtest/gtest.h>

#include "ArrowGlyphs.hpp"

using namespace Nav;

TEST(ArrowGlyphs, EveryManeuverHasAnArrowInsideTheBox)
{
    for (uint8_t type = 0; type < MANEUVER_COUNT; ++type) {
        const Glyph g = glyphFor(type);
        ASSERT_GE(g.strokes, 1) << int(type);
        ASSERT_LE(g.strokes, kGlyphMaxStrokes) << int(type);
        for (uint8_t s = 0; s < g.strokes; ++s) {
            ASSERT_GE(g.stroke[s].count, 2) << int(type);
            ASSERT_LE(g.stroke[s].count, kGlyphMaxPoints) << int(type);
            for (uint8_t p = 0; p < g.stroke[s].count; ++p) {
                EXPECT_GE(g.stroke[s].points[p].x, 0);
                EXPECT_LE(g.stroke[s].points[p].x, kGlyphSize);
                EXPECT_GE(g.stroke[s].points[p].y, 0);
                EXPECT_LE(g.stroke[s].points[p].y, kGlyphSize);
            }
        }
    }
}

TEST(ArrowGlyphs, LeftMirrorsRight)
{
    const Glyph r = glyphFor(RIGHT);
    const Glyph l = glyphFor(LEFT);
    ASSERT_EQ(r.strokes, l.strokes);
    for (uint8_t s = 0; s < r.strokes; ++s) {
        for (uint8_t p = 0; p < r.stroke[s].count; ++p) {
            EXPECT_EQ(l.stroke[s].points[p].x, kGlyphSize - r.stroke[s].points[p].x);
            EXPECT_EQ(l.stroke[s].points[p].y, r.stroke[s].points[p].y);
        }
    }
    // The right turn's head is on the right.
    EXPECT_GT(r.stroke[1].points[1].x, kGlyphSize / 2);
}
