/**
 * @file    TurnArrow.cpp
 * @brief   The arrow for the next maneuver.
 */
#include "gui/widgets/TurnArrow.hpp"

#include "SDK/GUI/LVGL/Draw.hpp"

namespace Draw = SDK::LVGL::Draw;

TurnArrow::TurnArrow(lv_obj_t* parent, int32_t x, int32_t y, int32_t size, uint32_t color)
    : mSize(size)
{
    mBox = Draw::container(parent, x - kMargin, y - kMargin, size + 2 * kMargin, size + 2 * kMargin);
    for (auto& line : mLines) {
        line = lv_line_create(mBox);
        lv_obj_set_pos(line, 0, 0);
        lv_obj_set_style_line_width(line, kStrokeWidth, LV_PART_MAIN);
        lv_obj_set_style_line_color(line, Draw::rgb(color), LV_PART_MAIN);
        lv_obj_set_style_line_rounded(line, true, LV_PART_MAIN);
        lv_obj_add_flag(line, LV_OBJ_FLAG_HIDDEN);
    }
}

void TurnArrow::set(uint8_t type)
{
    if (mType == type) return;
    mType = type;

    const Nav::Glyph g = Nav::glyphFor(type);
    for (size_t s = 0; s < Nav::kGlyphMaxStrokes; ++s) {
        if (s >= g.strokes) {
            lv_obj_add_flag(mLines[s], LV_OBJ_FLAG_HIDDEN);
            continue;
        }
        const Nav::GlyphStroke& st = g.stroke[s];
        for (uint8_t p = 0; p < st.count; ++p) {
            mPoints[s][p].x = kMargin + st.points[p].x * mSize / Nav::kGlyphSize;
            mPoints[s][p].y = kMargin + st.points[p].y * mSize / Nav::kGlyphSize;
        }
        lv_line_set_points(mLines[s], mPoints[s], st.count);
        lv_obj_remove_flag(mLines[s], LV_OBJ_FLAG_HIDDEN);
    }
}

void TurnArrow::setHidden(bool hidden)
{
    Draw::setHidden(mBox, hidden);
}
