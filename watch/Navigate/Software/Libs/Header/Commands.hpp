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

    struct NavView : public SDK::MessageBase {
        uint8_t  state;          ///< NavViewState
        uint8_t  maneuver;       ///< Nav::ManeuverType of the next step
        uint8_t  units;          ///< Nav::Units
        uint8_t  reserved;
        uint16_t step;           ///< next step index
        uint16_t stepCount;
        uint32_t toNextM;        ///< metres to the next maneuver
        uint32_t remainingM;     ///< metres to the destination
        char     text[Nav::kMaxStepText + 1];

        NavView()
            : SDK::MessageBase(NAV_VIEW)
            , state(VIEW_IDLE), maneuver(0), units(0), reserved(0)
            , step(0), stepCount(0), toNextM(0), remainingM(0), text()
        {}
    };

    static_assert(sizeof(NavView) <= 256 - 40, "keep within the watch's 256-byte message limit");

} // namespace CustomMessage

#pragma pack(pop)
