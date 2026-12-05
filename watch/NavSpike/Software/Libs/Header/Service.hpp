#ifndef __SERVICE_HPP__
#define __SERVICE_HPP__

#include "Commands.hpp"
#include "SDK/Kernel/KernelProviderService.hpp"

/**
 * Data-path spike: the phone writes a small text file into this app's folder
 * over the BLE File Transfer Service. The service polls it, forwards each
 * change to the GUI and echoes it into an ack file the phone can read back
 * to measure the round trip.
 */
class Service
{
public:
    Service(SDK::Kernel& kernel);

    virtual ~Service() = default;

    void run();

private:
    static constexpr const char* kInboxFile   = "nav.txt";  ///< written by the phone
    static constexpr const char* kAckFile     = "ack.txt";  ///< read back by the phone
    static constexpr uint32_t    kPollPeriodMs = 250;

    SDK::Kernel& mKernel;
    bool         mGUIStarted;
    uint32_t     mUpdates;
    char         mText[CustomMessage::kMaxNavText + 1];

    void pollInbox();
    void writeAck();
    void sendText();
};

#endif
