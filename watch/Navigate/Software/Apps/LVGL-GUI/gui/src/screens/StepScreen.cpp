/**
 ******************************************************************************
 * @file    StepScreen.cpp
 * @brief   The turn screen.
 ******************************************************************************
 */

#include "gui/screens/StepScreen.hpp"

#include <cstdio>

#include "SDK/GUI/Button.hpp"
#include "SDK/GUI/Color.hpp"
#include "SDK/GUI/LVGL/Draw.hpp"

#include "NavFormat.hpp"
#include "gui/Assets.hpp"

namespace Draw = SDK::LVGL::Draw;
namespace Color = SDK::GUI::Color;

namespace
{
// The panel is round (240 x 240): keep each row inside the circle at its height.
constexpr int32_t kHeadingY  = 30;
constexpr int32_t kArrowX    = 36;
constexpr int32_t kArrowY    = 62;
constexpr int32_t kArrowSize = 56;
constexpr int32_t kDistanceX = 102;   // right of the arrow
constexpr int32_t kDistanceY = 68;
constexpr int32_t kDistanceW = 120;
constexpr int32_t kMessageY  = 76;    // where the distance row is, when there is no arrow
constexpr int32_t kTextX     = 28;
constexpr int32_t kTextY     = 126;
constexpr int32_t kTextW     = 184;
constexpr int32_t kTextH     = 54;    // two lines of the 18 px font
constexpr int32_t kFooterY   = 186;
} // namespace

StepScreen::StepScreen(ScreenHost& host)
    : mHost(host)
{
    mRoot = lv_obj_create(nullptr);
    Draw::applyScreen(mRoot);
    lv_obj_add_event_cb(mRoot, &StepScreen::keyEventCb, LV_EVENT_KEY, this);

    mHeading = Draw::label(mRoot, &poppins_semibold_25, "", 20, kHeadingY, 200);
    mArrow = std::make_unique<TurnArrow>(mRoot, kArrowX, kArrowY, kArrowSize, Color::WHITE);
    mDistance = Draw::label(mRoot, &poppins_semibold_40, "", kDistanceX, kDistanceY, kDistanceW, LV_TEXT_ALIGN_LEFT);
    mText = Draw::label(mRoot, &poppins_regular_18, "", kTextX, kTextY, kTextW);
    lv_label_set_long_mode(mText, LV_LABEL_LONG_DOT);   // wrap, "..." past two lines
    lv_obj_set_height(mText, kTextH);
    mFooter = Draw::label(mRoot, &poppins_regular_18, "", 50, kFooterY, 140, LV_TEXT_ALIGN_CENTER, Color::GRAY);

    mButtons = std::make_unique<SDK::LVGL::Buttons>(mRoot);
    mButtons->set(SDK::LVGL::Buttons::NONE, SDK::LVGL::Buttons::NONE,
                  SDK::LVGL::Buttons::AMBER, SDK::LVGL::Buttons::WHITE);

    showMessage("NAVIGATE", Color::YELLOW, "Start a route in the phone app", "");
}

StepScreen::~StepScreen()
{
    lv_obj_delete(mRoot);
}

void StepScreen::keyEventCb(lv_event_t* e)
{
    auto* self = static_cast<StepScreen*>(lv_event_get_user_data(e));
    self->onKey(static_cast<uint8_t>(lv_event_get_key(e)));
}

void StepScreen::showMessage(const char* heading, uint32_t headingColor, const char* text, const char* footer)
{
    lv_label_set_text(mHeading, heading);
    lv_obj_set_style_text_color(mHeading, Draw::rgb(headingColor), LV_PART_MAIN);
    mArrow->setHidden(true);
    lv_label_set_text(mDistance, "");
    lv_obj_set_y(mText, kMessageY);
    lv_label_set_text(mText, text);
    lv_label_set_text(mFooter, footer);
}

void StepScreen::update(const CustomMessage::NavViewData& view)
{
    const auto units = static_cast<Nav::Units>(view.units);
    char distance[16];
    char left[16];
    char footer[24];
    Nav::formatDistance(static_cast<float>(view.toNextM), units, distance, sizeof(distance));
    Nav::formatDistance(static_cast<float>(view.remainingM), units, left, sizeof(left));
    snprintf(footer, sizeof(footer), "%s left", left);

    switch (view.state) {
        case CustomMessage::VIEW_ON:
            lv_label_set_text(mHeading, view.continuing ? "CONTINUE" : Nav::maneuverLabel(view.maneuver));
            lv_obj_set_style_text_color(mHeading, Draw::rgb(Color::YELLOW), LV_PART_MAIN);
            mArrow->set(view.maneuver);
            mArrow->setHidden(false);
            lv_label_set_text(mDistance, distance);
            lv_obj_set_y(mText, kTextY);
            lv_label_set_text(mText, view.text);
            lv_label_set_text(mFooter, footer);
            break;
        case CustomMessage::VIEW_NOFIX:
            showMessage("WAITING FOR GPS", Color::YELLOW, view.text, footer);
            break;
        case CustomMessage::VIEW_OFF:
            showMessage("OFF ROUTE", Color::RED, "Rerouting...", footer);
            break;
        case CustomMessage::VIEW_ARRIVED:
            showMessage("ARRIVED", Color::GREEN, view.text, "");
            break;
        case CustomMessage::VIEW_IDLE:
        default:
            showMessage("NAVIGATE", Color::YELLOW, "Start a route in the phone app", "");
            break;
    }
}

void StepScreen::onKey(uint8_t code)
{
    namespace Btn = SDK::GUI::Button;
    if (code == Btn::R1) {
        mHost.switchScreen();
    } else if (code == Btn::R2) {
        mHost.exitApp();
    }
}
