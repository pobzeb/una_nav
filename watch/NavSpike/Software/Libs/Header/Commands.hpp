#pragma once

#include "SDK/Messages/MessageBase.hpp"
#include "SDK/Messages/MessageTypes.hpp"
#include "SDK/Messages/CommandMessages.hpp"

#include <cstdint>
#include <cstring>

// Force 4-byte alignment for all message structures
#pragma pack(push, 4)

namespace CustomMessage {

    /// Longest text the phone may put in the inbox file. Keeps the message
    /// within the 216-byte payload budget (256 minus the simulator's header).
    constexpr size_t kMaxNavText = 192;

    // GUI --> Service: ask for the latest text (sent when the screen opens).
    constexpr SDK::MessageType::Type GET_NAV_TEXT = 0x00000001;
    // Service --> GUI: the inbox file changed.
    constexpr SDK::MessageType::Type NAV_TEXT     = 0x00000002;

    struct GetNavText : public SDK::MessageBase {
        GetNavText() : SDK::MessageBase(GET_NAV_TEXT) {}
    };

    struct NavText : public SDK::MessageBase {
        uint32_t updates;                ///< changes seen since the app started
        char     text[kMaxNavText + 1];  ///< NUL-terminated file contents

        NavText()
            : SDK::MessageBase(NAV_TEXT)
            , updates(0)
            , text()
        {}

        NavText(uint32_t updates, const char* src)
            : NavText()
        {
            this->updates = updates;
            std::strncpy(text, src, kMaxNavText);
            text[kMaxNavText] = '\0';
        }
    };

    static_assert(sizeof(NavText) <= 256, "the watch drops messages over 256 bytes");

} // namespace CustomMessage

#pragma pack(pop)
