/**
 ******************************************************************************
 * @file    MainScreen.hpp
 * @brief   Navigate's one screen: the next maneuver, its distance and the
 *          instruction text, or the state when not navigating. R2 exits.
 ******************************************************************************
 */

#ifndef MAIN_SCREEN_HPP
#define MAIN_SCREEN_HPP

#include <cstdint>
#include <memory>

#include "lvgl.h"

#include "SDK/GUI/LVGL/Buttons.hpp"

#include "gui/model/Model.hpp"
#include "gui/model/ModelListener.hpp"

class MainScreen : public ModelListener
{
public:
    explicit MainScreen(Model& model);
    ~MainScreen();

    MainScreen(const MainScreen&)            = delete;
    MainScreen& operator=(const MainScreen&) = delete;

    /// The LVGL screen object, to pass to lv_screen_load().
    lv_obj_t* root() const { return mRoot; }

    // ModelListener
    void onNavView(const CustomMessage::NavView& view) override;

private:
    /// Called with an SDK::GUI::Button code (click, press or release).
    void onKey(uint8_t code);
    static void keyEventCb(lv_event_t* e);

    void show(const char* heading, uint32_t headingColor, const char* big, const char* text, const char* footer);

    Model&    mModel;
    lv_obj_t* mRoot     = nullptr;
    lv_obj_t* mHeading  = nullptr;   ///< maneuver or state, e.g. "RIGHT", "OFF ROUTE"
    lv_obj_t* mDistance = nullptr;   ///< distance to the maneuver
    lv_obj_t* mText     = nullptr;   ///< instruction, wrapped
    lv_obj_t* mFooter   = nullptr;   ///< distance left

    std::unique_ptr<SDK::LVGL::Buttons> mButtons;
};

#endif // MAIN_SCREEN_HPP
