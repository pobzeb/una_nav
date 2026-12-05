/**
 ******************************************************************************
 * @file    MainScreen.cpp
 * @brief   NavSpike's one screen: the phone's latest text and an update count.
 ******************************************************************************
 */

#include "gui/screens/MainScreen.hpp"

#include <cstdio>

#include "SDK/GUI/Button.hpp"
#include "SDK/GUI/Color.hpp"
#include "SDK/GUI/LVGL/Draw.hpp"

#include "gui/Assets.hpp"

namespace Draw = SDK::LVGL::Draw;
namespace Color = SDK::GUI::Color;

namespace
{
// The panel is round: keep the text block inside the middle of the circle.
constexpr int32_t kTextX = 30;
constexpr int32_t kTextY = 50;
constexpr int32_t kTextW = 180;
constexpr int32_t kTextH = 130;
constexpr int32_t kCounterY = 185;
} // namespace

MainScreen::MainScreen(Model& model)
    : mModel(model)
{
    mRoot = lv_obj_create(nullptr);
    Draw::applyScreen(mRoot);
    lv_obj_add_event_cb(mRoot, &MainScreen::keyEventCb, LV_EVENT_KEY, this);

    mText = Draw::label(mRoot, &poppins_medium_25, "Waiting for phone...", kTextX, kTextY, kTextW);
    lv_label_set_long_mode(mText, LV_LABEL_LONG_WRAP);
    lv_obj_set_height(mText, kTextH);

    mCounter = Draw::label(mRoot, &poppins_medium_25, "updates: 0", kTextX, kCounterY, kTextW,
                           LV_TEXT_ALIGN_CENTER, Color::YELLOW);

    mButtons = std::make_unique<SDK::LVGL::Buttons>(mRoot);
    mButtons->set(SDK::LVGL::Buttons::NONE, SDK::LVGL::Buttons::NONE,
                  SDK::LVGL::Buttons::NONE, SDK::LVGL::Buttons::WHITE);

    bind(&mModel);
    mModel.bind(this);
    mModel.requestNavText();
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

void MainScreen::onNavText(uint32_t updates, const char* text)
{
    if (updates == 0) {
        return;   // nothing from the phone yet: keep the placeholder
    }
    lv_label_set_text(mText, text);

    char counter[24];
    snprintf(counter, sizeof(counter), "updates: %lu", static_cast<unsigned long>(updates));
    lv_label_set_text(mCounter, counter);
}

void MainScreen::onKey(uint8_t code)
{
    if (code == SDK::GUI::Button::R2) {
        mModel.exitApp();
    }
}
