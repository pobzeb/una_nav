#pragma once

#include "SDK/Messages/MessageBase.hpp"
#include "SDK/Messages/MessageTypes.hpp"
#include "SDK/Messages/CommandMessages.hpp"

#include <cstdint>
#include <cstring>

#include "Route.hpp"

// Force 4-byte alignment for all message structures
#pragma pack(push, 4)

namespace CustomMessage {

    // GUI --> Service: send the current view (when the screen opens).
    constexpr SDK::MessageType::Type GET_NAV_VIEW = 0x00000001;
    // Service --> GUI: what the screen should show.
    constexpr SDK::MessageType::Type NAV_VIEW     = 0x00000002;

    struct GetNavView : public SDK::MessageBase {
        GetNavView() : SDK::MessageBase(GET_NAV_VIEW) {}
    };

    /// Mirrors Nav::NavState, as a fixed-width value for the message.
    enum NavViewState : uint8_t { VIEW_IDLE = 0, VIEW_NOFIX, VIEW_ON, VIEW_OFF, VIEW_ARRIVED };

    /// What the screens show: the payload of NAV_VIEW, copyable on its own.
    struct NavViewData {
        uint8_t  state      = VIEW_IDLE;   ///< NavViewState
        uint8_t  maneuver   = 0;           ///< Nav::ManeuverType of the next step
        uint8_t  units      = 0;           ///< Nav::Units
        uint8_t  hasFix     = 0;           ///< latE6/lonE6 are a current GPS fix
        uint8_t  continuing = 0;           ///< the next turn is still far: show "continue" straight ahead
        uint32_t routeId    = 0;           ///< route being followed, 0 if none
        int32_t  latE6      = 0;           ///< user position
        int32_t  lonE6      = 0;
        uint16_t step       = 0;           ///< next step index
        uint16_t stepCount  = 0;
        uint32_t toNextM    = 0;           ///< metres to the next maneuver
        uint32_t remainingM = 0;           ///< metres to the destination
        char     text[Nav::kMaxStepText + 1] = {};
    };

    struct NavView : public SDK::MessageBase {
        NavViewData data;

        NavView() : SDK::MessageBase(NAV_VIEW), data() {}
    };

    static_assert(sizeof(NavView) <= 256 - 40, "keep within the watch's 256-byte message limit");

} // namespace CustomMessage

#pragma pack(pop)
