/**
 ******************************************************************************
 * @file    Model.hpp
 * @brief   GUI-side state of Navigate and its link to the service.
 *
 * The service follows the route and sends what to show (NAV_VIEW) after every
 * GPS fix. The model asks for the current view when the screen opens
 * (GET_NAV_VIEW) and hands updates to the screen through ModelListener.
 ******************************************************************************
 */

#ifndef MODEL_HPP
#define MODEL_HPP

#include "SDK/Interfaces/ICustomMessageHandler.hpp"
#include "SDK/Interfaces/IGuiLifeCycleCallback.hpp"
#include "SDK/Kernel/Kernel.hpp"

#include "Commands.hpp"

class ModelListener;

class Model : public SDK::Interface::IGuiLifeCycleCallback,
              public SDK::Interface::ICustomMessageHandler
{
public:
    Model();

    /// The screen that receives model events. Exactly one is bound at a time.
    void bind(ModelListener* listener) { modelListener = listener; }

    /// Exit the application: the kernel stops both processes.
    void exitApp();

    /// Ask the service for the current view; the answer arrives on the listener.
    void requestNavView();

    /// This app's folder on the watch (route.txt is read from here too).
    SDK::Interface::IFileSystem& fileSystem() const { return mKernel.fs; }

protected:
    ModelListener*     modelListener;   ///< The screen on display
    const SDK::Kernel& mKernel;         ///< The GUI process's kernel interface

    // IGuiLifeCycleCallback
    void onStart() override;
    void onResume() override;
    void onSuspend() override;
    void onStop() override;

    // ICustomMessageHandler: messages from the service
    bool customMessageHandler(SDK::MessageBase* msg) override;
};

#endif // MODEL_HPP
