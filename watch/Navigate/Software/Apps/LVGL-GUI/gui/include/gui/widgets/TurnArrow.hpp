/**
 * @file    TurnArrow.hpp
 * @brief   The arrow for the next maneuver, stroked from Nav::glyphFor().
 */
#pragma once

#include <cstdint>

#include "lvgl.h"

#include "ArrowGlyphs.hpp"

class TurnArrow
{
public:
    /// An arrow @p size pixels square with its top-left corner at (x, y).
    TurnArrow(lv_obj_t* parent, int32_t x, int32_t y, int32_t size, uint32_t color);

    /// Show the arrow for maneuver @p type.
    void set(uint8_t type);

    void setHidden(bool hidden);

private:
    static constexpr int32_t kStrokeWidth = 7;
    /// Room around the glyph box so the stroke's round ends are not clipped.
    static constexpr int32_t kMargin = kStrokeWidth / 2 + 1;

    lv_obj_t*          mBox;
    lv_obj_t*          mLines[Nav::kGlyphMaxStrokes];
    lv_point_precise_t mPoints[Nav::kGlyphMaxStrokes][Nav::kGlyphMaxPoints];
    int32_t            mSize;
    int                mType = -1;
};
