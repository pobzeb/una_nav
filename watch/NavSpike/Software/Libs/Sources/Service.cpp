#include "SDK/Messages/MessageGuard.hpp"

#include <cstring>

#include "Service.hpp"

#define LOG_MODULE_PRX      "Service"
#define LOG_MODULE_LEVEL    LOG_LEVEL_DEBUG
#include "SDK/UnaLogger/Logger.h"

Service::Service(SDK::Kernel& kernel)
    : mKernel(SDK::KernelProviderService::GetInstance().getKernel())
    , mGUIStarted(false)
    , mUpdates(0)
    , mText()
{}

void Service::run()
{
    LOG_INFO("thread started\n");

    uint32_t lastPollMs = 0;

    while (true) {
        SDK::MessageBase *msg;
        if (mKernel.comm.getMessage(msg, kPollPeriodMs)) {
            switch (msg->getType()) {
                case SDK::MessageType::COMMAND_APP_STOP:
                    LOG_INFO("Force exit from the application\n");
                    // We must release message because this is the last event.
                    mKernel.comm.releaseMessage(msg);
                    return;

                case SDK::MessageType::COMMAND_APP_NOTIF_GUI_RUN:
                    LOG_INFO("GUI is now running\n");
                    mGUIStarted = true;
                    break;

                case SDK::MessageType::COMMAND_APP_NOTIF_GUI_STOP:
                    LOG_INFO("GUI has stopped, exiting\n");
                    mGUIStarted = false;
                    mKernel.comm.releaseMessage(msg);
                    return;

                case CustomMessage::GET_NAV_TEXT:
                    // The GUI asked, so it is up even if GUI_RUN is still queued.
                    mGUIStarted = true;
                    sendText();
                    break;

                default:
                    break;
            }
            mKernel.comm.releaseMessage(msg);
        }

        const uint32_t now = mKernel.sys.getTimeMs();
        if (now - lastPollMs >= kPollPeriodMs) {
            lastPollMs = now;
            pollInbox();
        }
    }
}

void Service::pollInbox()
{
    auto file = mKernel.fs.file(kInboxFile);
    if (!file || !file->open()) {
        return;   // nothing written yet
    }

    char buffer[CustomMessage::kMaxNavText + 1];
    size_t bytesRead = 0;
    const bool ok = file->read(buffer, CustomMessage::kMaxNavText, bytesRead);
    file->close();
    if (!ok) {
        LOG_WARNING("read failed\n");
        return;
    }
    buffer[bytesRead] = '\0';

    if (std::strcmp(buffer, mText) == 0) {
        return;
    }

    std::memcpy(mText, buffer, bytesRead + 1);
    ++mUpdates;
    LOG_DEBUG("update %lu: %s\n", static_cast<unsigned long>(mUpdates), mText);
    writeAck();
    sendText();
}

void Service::writeAck()
{
    auto file = mKernel.fs.file(kAckFile);
    if (!file || !file->open(true, true)) {
        LOG_ERROR("cannot open ack file\n");
        return;
    }
    size_t written = 0;
    file->write(mText, std::strlen(mText), written);
    file->close();
}

void Service::sendText()
{
    if (mGUIStarted) {
        SDK::send_msg<CustomMessage::NavText>(mKernel, mUpdates, mText);
    }
}
