/**
 ******************************************************************************
 * @file    MainScreen.hpp
 * @brief   NavSpike's one screen: the phone's latest text, wrapped, with an
 *          update counter. R2 exits.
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
    void onNavText(uint32_t updates, const char* text) override;

private:
    /// Called with an SDK::GUI::Button code (click, press or release).
    void onKey(uint8_t code);
    static void keyEventCb(lv_event_t* e);

    Model&    mModel;
    lv_obj_t* mRoot    = nullptr;
    lv_obj_t* mText    = nullptr;   ///< the phone's text, wrapped
    lv_obj_t* mCounter = nullptr;   ///< "updates: N"

    std::unique_ptr<SDK::LVGL::Buttons> mButtons;
};

#endif // MAIN_SCREEN_HPP
