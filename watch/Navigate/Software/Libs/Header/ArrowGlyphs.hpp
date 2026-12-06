/**
 * @file    ArrowGlyphs.hpp
 * @brief   Turn arrows as stroked polylines in a 64 x 64 box (y down), one per
 *          maneuver type. Data only, so the GUI can stroke them with any line
 *          widget and the shapes can be checked on the PC.
 */
#pragma once

#include <cstddef>
#include <cstdint>

#include "Route.hpp"

namespace Nav {

constexpr int32_t kGlyphSize       = 64;
constexpr size_t  kGlyphMaxStrokes = 3;
constexpr size_t  kGlyphMaxPoints  = 18;

struct GlyphPoint {
    int16_t x;
    int16_t y;
};

struct GlyphStroke {
    uint8_t    count;
    GlyphPoint points[kGlyphMaxPoints];
};

struct Glyph {
    uint8_t     strokes;
    GlyphStroke stroke[kGlyphMaxStrokes];
};

namespace detail {

constexpr Glyph straight()
{
    return { 2, { { 2, { { 32, 60 }, { 32, 10 } } },
                  { 3, { { 16, 26 }, { 32, 10 }, { 48, 26 } } } } };
}

constexpr Glyph right()
{
    return { 2, { { 3, { { 22, 60 }, { 22, 30 }, { 54, 30 } } },
                  { 3, { { 40, 16 }, { 54, 30 }, { 40, 44 } } } } };
}

constexpr Glyph slightRight()
{
    return { 2, { { 3, { { 24, 60 }, { 24, 38 }, { 50, 12 } } },
                  { 3, { { 32, 12 }, { 50, 12 }, { 50, 30 } } } } };
}

constexpr Glyph sharpRight()
{
    return { 2, { { 3, { { 20, 60 }, { 20, 18 }, { 52, 50 } } },
                  { 3, { { 52, 32 }, { 52, 50 }, { 34, 50 } } } } };
}

constexpr Glyph keepRight()
{
    // Slight right, with the road continuing straight on beside it.
    return { 3, { { 3, { { 24, 60 }, { 24, 38 }, { 50, 12 } } },
                  { 3, { { 32, 12 }, { 50, 12 }, { 50, 30 } } },
                  { 2, { { 24, 38 }, { 24, 8 } } } } };
}

constexpr Glyph uTurn()
{
    // Up, round to the left, back down (driving on the right).
    return { 2, { { 7, { { 42, 60 }, { 42, 24 }, { 38, 14 }, { 30, 10 }, { 22, 14 }, { 18, 24 }, { 18, 50 } } },
                  { 3, { { 6, 38 }, { 18, 52 }, { 30, 38 } } } } };
}

constexpr Glyph roundabout()
{
    // A ring (16-gon, radius 13, centre 32,34), the road in, and the exit straight on.
    return { 3, { { 17, { { 45, 34 }, { 44, 39 }, { 41, 43 }, { 37, 46 }, { 32, 47 }, { 27, 46 }, { 23, 43 },
                          { 20, 39 }, { 19, 34 }, { 20, 29 }, { 23, 25 }, { 27, 22 }, { 32, 21 }, { 37, 22 },
                          { 41, 25 }, { 44, 29 }, { 45, 34 } } },
                  { 2, { { 32, 62 }, { 32, 47 } } },
                  { 5, { { 32, 21 }, { 32, 4 }, { 22, 14 }, { 32, 4 }, { 42, 14 } } } } };
}

constexpr Glyph arrive()
{
    // A map pin: a ring on a point.
    return { 2, { { 11, { { 32, 60 }, { 20, 36 }, { 18, 28 }, { 20, 18 }, { 26, 12 }, { 32, 10 }, { 38, 12 },
                          { 44, 18 }, { 46, 28 }, { 44, 36 }, { 32, 60 } } },
                  { 9, { { 38, 28 }, { 36, 33 }, { 32, 34 }, { 28, 33 }, { 26, 28 }, { 28, 23 }, { 32, 22 },
                         { 36, 23 }, { 38, 28 } } } } };
}

constexpr Glyph mirror(Glyph g)
{
    for (uint8_t s = 0; s < g.strokes; ++s) {
        for (uint8_t p = 0; p < g.stroke[s].count; ++p) {
            g.stroke[s].points[p].x = static_cast<int16_t>(kGlyphSize - g.stroke[s].points[p].x);
        }
    }
    return g;
}

} // namespace detail

/// The arrow for a maneuver type (straight on for unknown types).
constexpr Glyph glyphFor(uint8_t type)
{
    switch (type) {
        case RIGHT:            return detail::right();
        case LEFT:             return detail::mirror(detail::right());
        case SLIGHT_RIGHT:     return detail::slightRight();
        case SLIGHT_LEFT:      return detail::mirror(detail::slightRight());
        case SHARP_RIGHT:      return detail::sharpRight();
        case SHARP_LEFT:       return detail::mirror(detail::sharpRight());
        case KEEP_RIGHT:       return detail::keepRight();
        case KEEP_LEFT:        return detail::mirror(detail::keepRight());
        case U_TURN:           return detail::uTurn();
        case ENTER_ROUNDABOUT:
        case EXIT_ROUNDABOUT:  return detail::roundabout();
        case ARRIVE:           return detail::arrive();
        case STRAIGHT:
        case DEPART:
        default:               return detail::straight();
    }
}

} // namespace Nav
