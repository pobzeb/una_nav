/**
 * @file    ScreenHost.hpp
 * @brief   What a screen can ask of the object that owns the screens.
 */
#pragma once

class ScreenHost
{
public:
    /// Flip between the turn screen and the map.
    virtual void switchScreen() = 0;
    /// Leave the app.
    virtual void exitApp() = 0;

protected:
    ~ScreenHost() = default;
};
