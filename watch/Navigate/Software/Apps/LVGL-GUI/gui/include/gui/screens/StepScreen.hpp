/**
 ******************************************************************************
 * @file    StepScreen.hpp
 * @brief   The turn screen: arrow and distance for the next maneuver and the
 *          instruction text, or the state when not navigating.
 *          R1 switches to the map, R2 exits.
 ******************************************************************************
 */

#ifndef STEP_SCREEN_HPP
#define STEP_SCREEN_HPP

#include <cstdint>
#include <memory>

#include "lvgl.h"

#include "SDK/GUI/LVGL/Buttons.hpp"

#include "Commands.hpp"
#include "gui/screens/ScreenHost.hpp"
#include "gui/widgets/TurnArrow.hpp"

class StepScreen
{
public:
    explicit StepScreen(ScreenHost& host);
    ~StepScreen();

    StepScreen(const StepScreen&)            = delete;
    StepScreen& operator=(const StepScreen&) = delete;

    /// The LVGL screen object, to pass to lv_screen_load().
    lv_obj_t* root() const { return mRoot; }

    void update(const CustomMessage::NavViewData& view);

private:
    /// Called with an SDK::GUI::Button code (click, press or release).
    void onKey(uint8_t code);
    static void keyEventCb(lv_event_t* e);

    /// Text-only layout (no arrow): heading, message and footer.
    void showMessage(const char* heading, uint32_t headingColor, const char* text, const char* footer);

    ScreenHost& mHost;
    lv_obj_t*   mRoot     = nullptr;
    lv_obj_t*   mHeading  = nullptr;   ///< maneuver or state, e.g. "RIGHT", "OFF ROUTE"
    lv_obj_t*   mDistance = nullptr;   ///< distance to the maneuver, beside the arrow
    lv_obj_t*   mText     = nullptr;   ///< instruction, wrapped
    lv_obj_t*   mFooter   = nullptr;   ///< distance left
    std::unique_ptr<TurnArrow> mArrow;

    std::unique_ptr<SDK::LVGL::Buttons> mButtons;
};

#endif // STEP_SCREEN_HPP
