/**
 ******************************************************************************
 * @file    MainScreen.cpp
 * @brief   Navigate's one screen.
 ******************************************************************************
 */

#include "gui/screens/MainScreen.hpp"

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
constexpr int32_t kHeadingY = 34;
constexpr int32_t kDistanceY = 64;
constexpr int32_t kTextX = 28;
constexpr int32_t kTextY = 116;
constexpr int32_t kTextW = 184;
constexpr int32_t kTextH = 66;    // two lines of the 18 px font
constexpr int32_t kFooterY = 186;
} // namespace

MainScreen::MainScreen(Model& model)
    : mModel(model)
{
    mRoot = lv_obj_create(nullptr);
    Draw::applyScreen(mRoot);
    lv_obj_add_event_cb(mRoot, &MainScreen::keyEventCb, LV_EVENT_KEY, this);

    mHeading = Draw::label(mRoot, &poppins_semibold_25, "", 20, kHeadingY, 200);
    mDistance = Draw::label(mRoot, &poppins_semibold_40, "", 20, kDistanceY, 200);
    mText = Draw::label(mRoot, &poppins_regular_18, "", kTextX, kTextY, kTextW);
    lv_label_set_long_mode(mText, LV_LABEL_LONG_DOT);   // wrap, "..." past two lines
    lv_obj_set_height(mText, kTextH);
    mFooter = Draw::label(mRoot, &poppins_regular_18, "", 50, kFooterY, 140, LV_TEXT_ALIGN_CENTER, Color::GRAY);

    mButtons = std::make_unique<SDK::LVGL::Buttons>(mRoot);
    mButtons->set(SDK::LVGL::Buttons::NONE, SDK::LVGL::Buttons::NONE,
                  SDK::LVGL::Buttons::NONE, SDK::LVGL::Buttons::WHITE);

    bind(&mModel);
    mModel.bind(this);

    show("NAVIGATE", Color::YELLOW, "", "Start a route in the phone app", "");
    mModel.requestNavView();
}

MainScreen::~MainScreen()
{
    mModel.bind(nullptr);
    lv_obj_delete(mRoot);
}

void MainScreen::keyEventCb(lv_event_t* e)
{
    auto* self = static_cast<MainScreen*>(lv_event_get_user_data(e));
    self->onKey(static_cast<uint8_t>(lv_event_get_key(e)));
}

void MainScreen::show(const char* heading, uint32_t headingColor, const char* big, const char* text,
                      const char* footer)
{
    lv_label_set_text(mHeading, heading);
    lv_obj_set_style_text_color(mHeading, Draw::rgb(headingColor), LV_PART_MAIN);
    lv_label_set_text(mDistance, big);
    lv_label_set_text(mText, text);
    lv_label_set_text(mFooter, footer);
}

void MainScreen::onNavView(const CustomMessage::NavView& view)
{
    const auto units = static_cast<Nav::Units>(view.units);
    char distance[16];
    char footer[24];
    char left[16];
    Nav::formatDistance(static_cast<float>(view.toNextM), units, distance, sizeof(distance));
    Nav::formatDistance(static_cast<float>(view.remainingM), units, left, sizeof(left));
    snprintf(footer, sizeof(footer), "%s left", left);

    switch (view.state) {
        case CustomMessage::VIEW_NOFIX:
            show("WAITING FOR GPS", Color::YELLOW, "", view.text, footer);
            break;
        case CustomMessage::VIEW_ON:
            show(Nav::maneuverLabel(view.maneuver), Color::YELLOW, distance, view.text, footer);
            break;
        case CustomMessage::VIEW_OFF:
            show("OFF ROUTE", Color::RED, "", "Rerouting...", footer);
            break;
        case CustomMessage::VIEW_ARRIVED:
            show("ARRIVED", Color::GREEN, "", view.text, "");
            break;
        case CustomMessage::VIEW_IDLE:
        default:
            show("NAVIGATE", Color::YELLOW, "", "Start a route in the phone app", "");
            break;
    }
}

void MainScreen::onKey(uint8_t code)
{
    if (code == SDK::GUI::Button::R2) {
        mModel.exitApp();
    }
}
