/**
 ******************************************************************************
 * @file    MapScreen.cpp
 * @brief   The route map.
 ******************************************************************************
 */

#include "gui/screens/MapScreen.hpp"

#include <cstdio>
#include <initializer_list>

#include "SDK/GUI/Button.hpp"
#include "SDK/GUI/Color.hpp"
#include "SDK/GUI/LVGL/Draw.hpp"

#include "NavFormat.hpp"
#include "gui/Assets.hpp"

namespace Draw = SDK::LVGL::Draw;
namespace Color = SDK::GUI::Color;

namespace
{
constexpr uint32_t kRouteColor   = 0x00C0C0;   // cyan: stands out on black at 2 bits per channel
constexpr int32_t  kRouteWidth   = 5;
constexpr int32_t  kUserSize     = 16;
constexpr int32_t  kNextSize     = 20;
constexpr int32_t  kEndSize      = 12;
constexpr int32_t  kTopY         = 14;
constexpr int32_t  kScaleY       = 200;
constexpr int32_t  kScaleTextY   = 176;

// Projected route, shared by every map screen (there is one).
lv_point_precise_t sLinePoints[Nav::kMaxPoints];
Nav::ScreenPoint   sProjected[Nav::kMaxPoints];

/// Labels drawn over the route get a black backing so the line doesn't cut through the text.
void backLabel(lv_obj_t* label)
{
    lv_obj_set_style_bg_color(label, Draw::rgb(Color::BLACK), LV_PART_MAIN);
    lv_obj_set_style_bg_opa(label, LV_OPA_COVER, LV_PART_MAIN);
    lv_obj_set_width(label, LV_SIZE_CONTENT);
    lv_obj_set_style_pad_hor(label, 4, LV_PART_MAIN);
    lv_obj_set_align(label, LV_ALIGN_TOP_MID);
    lv_obj_set_x(label, 0);
}

lv_obj_t* dot(lv_obj_t* parent, int32_t size, uint32_t fill, uint32_t border, int32_t borderWidth)
{
    lv_obj_t* o = lv_obj_create(parent);
    lv_obj_remove_style_all(o);
    lv_obj_set_size(o, size, size);
    lv_obj_set_style_radius(o, LV_RADIUS_CIRCLE, LV_PART_MAIN);
    lv_obj_set_style_bg_color(o, Draw::rgb(fill), LV_PART_MAIN);
    lv_obj_set_style_bg_opa(o, fill == Color::BLACK ? LV_OPA_TRANSP : LV_OPA_COVER, LV_PART_MAIN);
    lv_obj_set_style_border_color(o, Draw::rgb(border), LV_PART_MAIN);
    lv_obj_set_style_border_width(o, borderWidth, LV_PART_MAIN);
    lv_obj_remove_flag(o, LV_OBJ_FLAG_SCROLLABLE);
    return o;
}
} // namespace

MapScreen::MapScreen(ScreenHost& host, SDK::Interface::IFileSystem& fs)
    : mHost(host)
{
    mRoot = lv_obj_create(nullptr);
    Draw::applyScreen(mRoot);
    lv_obj_add_event_cb(mRoot, &MapScreen::keyEventCb, LV_EVENT_KEY, this);

    mTiles = std::make_unique<MapTileLayer>(mRoot, fs);

    mLine = lv_line_create(mRoot);
    lv_obj_set_pos(mLine, 0, 0);
    lv_obj_set_style_line_width(mLine, kRouteWidth, LV_PART_MAIN);
    lv_obj_set_style_line_color(mLine, Draw::rgb(kRouteColor), LV_PART_MAIN);
    lv_obj_set_style_line_rounded(mLine, true, LV_PART_MAIN);

    mEnd = Draw::box(mRoot, 0, 0, kEndSize, kEndSize, Color::RED);
    mNext = dot(mRoot, kNextSize, Color::BLACK, Color::YELLOW, 3);
    mUser = dot(mRoot, kUserSize, Color::WHITE, Color::BLACK, 3);

    mScaleLine = lv_line_create(mRoot);
    lv_obj_set_style_line_width(mScaleLine, 3, LV_PART_MAIN);
    lv_obj_set_style_line_color(mScaleLine, Draw::rgb(Color::WHITE), LV_PART_MAIN);
    mScaleText = Draw::label(mRoot, &poppins_regular_18, "", 70, kScaleTextY, 100, LV_TEXT_ALIGN_CENTER);
    backLabel(mScaleText);

    mTop = Draw::label(mRoot, &poppins_regular_18, "", 50, kTopY, 140, LV_TEXT_ALIGN_CENTER, Color::YELLOW);
    backLabel(mTop);
    mMessage = Draw::label(mRoot, &poppins_semibold_25, "No route", 20, 104, 200);

    mButtons = std::make_unique<SDK::LVGL::Buttons>(mRoot);
    mButtons->set(SDK::LVGL::Buttons::WHITE, SDK::LVGL::Buttons::WHITE,
                  SDK::LVGL::Buttons::AMBER, SDK::LVGL::Buttons::WHITE);

    redraw();
}

MapScreen::~MapScreen()
{
    lv_obj_delete(mRoot);
}

void MapScreen::keyEventCb(lv_event_t* e)
{
    auto* self = static_cast<MapScreen*>(lv_event_get_user_data(e));
    self->onKey(static_cast<uint8_t>(lv_event_get_key(e)));
}

void MapScreen::onKey(uint8_t code)
{
    namespace Btn = SDK::GUI::Button;
    switch (code) {
        case Btn::L1:
            if (mZoom > 0) { --mZoom; redraw(); }
            break;
        case Btn::L2:
            if (mZoom < Nav::kZoomWholeRoute) { ++mZoom; redraw(); }
            break;
        case Btn::R1:
            mHost.switchScreen();
            break;
        case Btn::R2:
            mHost.exitApp();
            break;
        default:
            break;
    }
}

void MapScreen::setRoute(const Nav::Route* route)
{
    mRoute = (route && !route->isEmpty()) ? route : nullptr;
    mTiles->setRoute(mRoute);
    redraw();
}

void MapScreen::setVisible(bool visible)
{
    mVisible = visible;
    redraw();
}

void MapScreen::update(const CustomMessage::NavViewData& view)
{
    mView = view;
    mHasView = true;
    redraw();
}

void MapScreen::place(lv_obj_t* marker, int32_t size, const Nav::ScreenPoint& p)
{
    lv_obj_set_pos(marker, p.x - size / 2, p.y - size / 2);
    Draw::setHidden(marker, false);
}

void MapScreen::redraw()
{
    const bool showRoute = mRoute && mHasView && mView.routeId == mRoute->id &&
                           mView.state != CustomMessage::VIEW_IDLE;
    for (lv_obj_t* o : { mLine, mNext, mEnd, mUser, mScaleLine, mScaleText, mTop }) {
        Draw::setHidden(o, !showRoute);
    }
    Draw::setHidden(mMessage, showRoute);
    if (!showRoute) {
        mTiles->hide();
        return;
    }

    const Nav::Route& r = *mRoute;
    float ux = 0, uy = 0;
    if (mView.hasFix) {
        r.toLocal(mView.latE6, mView.lonE6, ux, uy);
    }
    // The whole-route view takes the framing of the map's overview when it has one, so the
    // line and the picture agree. A short route's whole view can be closer than the close-up:
    // then both zoom steps show the whole route.
    Nav::MapView whole;
    if (!mTiles->overviewView(whole)) {
        whole = Nav::makeView(r, Nav::kZoomWholeRoute, mView.hasFix, ux, uy);
    }
    const bool wholeRoute = Nav::showWholeRoute(mZoom, whole.metresPerPixel);
    const Nav::MapView view = wholeRoute ? whole : Nav::makeView(r, mZoom, mView.hasFix, ux, uy);
    if (mVisible) {
        mTiles->show(view, wholeRoute);
    }

    const size_t n = Nav::projectRoute(r, view, sProjected, Nav::kMaxPoints);
    for (size_t i = 0; i < n; ++i) {
        sLinePoints[i].x = sProjected[i].x;
        sLinePoints[i].y = sProjected[i].y;
    }
    lv_line_set_points(mLine, sLinePoints, static_cast<uint32_t>(n));

    const uint16_t last = static_cast<uint16_t>(r.pointCount - 1);
    place(mEnd, kEndSize, view.toScreen(r.x[last], r.y[last]));

    const uint16_t nextPoint = r.steps[mView.step < r.stepCount ? mView.step : r.stepCount - 1].pointIndex;
    if (mView.state == CustomMessage::VIEW_ON && nextPoint != last) {
        place(mNext, kNextSize, view.toScreen(r.x[nextPoint], r.y[nextPoint]));
    } else {
        Draw::setHidden(mNext, true);
    }

    if (mView.hasFix) {
        lv_obj_set_style_bg_color(mUser, Draw::rgb(mView.state == CustomMessage::VIEW_OFF ? Color::RED : Color::WHITE),
                                  LV_PART_MAIN);
        place(mUser, kUserSize, view.toScreen(ux, uy));
    } else {
        Draw::setHidden(mUser, true);
    }

    const auto units = static_cast<Nav::Units>(mView.units);
    const Nav::ScaleBar bar = Nav::scaleBar(view.metresPerPixel, units);
    mScalePoints[0] = { Nav::kScreenCentre - bar.pixels / 2, kScaleY };
    mScalePoints[1] = { Nav::kScreenCentre + bar.pixels / 2, kScaleY };
    lv_line_set_points(mScaleLine, mScalePoints, 2);
    lv_label_set_text(mScaleText, bar.label);

    char top[32];
    switch (mView.state) {
        case CustomMessage::VIEW_ON: {
            char distance[16];
            Nav::formatDistance(static_cast<float>(mView.toNextM), units, distance, sizeof(distance));
            snprintf(top, sizeof(top), "%s %s", mView.continuing ? "CONTINUE" : Nav::maneuverLabel(mView.maneuver), distance);
            break;
        }
        case CustomMessage::VIEW_OFF:     snprintf(top, sizeof(top), "OFF ROUTE"); break;
        case CustomMessage::VIEW_ARRIVED: snprintf(top, sizeof(top), "ARRIVED"); break;
        case CustomMessage::VIEW_NOFIX:
        default:                          snprintf(top, sizeof(top), "WAITING FOR GPS"); break;
    }
    lv_label_set_text(mTop, top);
}
