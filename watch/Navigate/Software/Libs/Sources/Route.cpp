/**
 * @file    Route.cpp
 * @brief   Parsing route.txt and projecting the route into a local frame.
 */
#include "Route.hpp"

#include <cmath>
#include <cstring>

namespace Nav {

namespace {

constexpr float kMetresPerE6Lat = 0.111195f;   ///< 1 microdegree of latitude, in metres
constexpr float kDegToRad       = 3.14159265358979323846f / 180.0f;
constexpr size_t kReadChunk     = 256;

/// Cursor over one line: space-separated tokens, the last may hold spaces.
class Tokens {
public:
    explicit Tokens(const char* s) : mP(s) {}

    bool word(char* out, size_t cap)
    {
        skipSpaces();
        size_t n = 0;
        while (*mP && *mP != ' ') {
            if (n + 1 >= cap) return false;
            out[n++] = *mP++;
        }
        out[n] = '\0';
        return n > 0;
    }

    bool integer(int64_t& out)
    {
        skipSpaces();
        bool neg = false;
        if (*mP == '-') { neg = true; ++mP; }
        if (*mP < '0' || *mP > '9') return false;
        int64_t v = 0;
        while (*mP >= '0' && *mP <= '9') {
            v = v * 10 + (*mP++ - '0');
            if (v > 0xFFFFFFFFLL) return false;
        }
        if (*mP && *mP != ' ') return false;
        out = neg ? -v : v;
        return true;
    }

    template <typename T>
    bool number(T& out, int64_t lo, int64_t hi)
    {
        int64_t v;
        if (!integer(v) || v < lo || v > hi) return false;
        out = static_cast<T>(v);
        return true;
    }

    /// The rest of the line after one separating space (may be empty).
    const char* rest()
    {
        if (*mP == ' ') ++mP;
        return mP;
    }

    bool atEnd()
    {
        skipSpaces();
        return *mP == '\0';
    }

private:
    void skipSpaces() { while (*mP == ' ') ++mP; }
    const char* mP;
};

bool parseProfile(const char* s, Profile& p)
{
    if (std::strcmp(s, "walk") == 0)  { p = Profile::Walk;  return true; }
    if (std::strcmp(s, "cycle") == 0) { p = Profile::Cycle; return true; }
    if (std::strcmp(s, "drive") == 0) { p = Profile::Drive; return true; }
    if (std::strcmp(s, "none") == 0)  { p = Profile::None;  return true; }
    return false;
}

bool parseUnits(const char* s, Units& u)
{
    if (std::strcmp(s, "metric") == 0)   { u = Units::Metric;   return true; }
    if (std::strcmp(s, "imperial") == 0) { u = Units::Imperial; return true; }
    return false;
}

} // namespace

// --- Route ---------------------------------------------------------------

void Route::clear()
{
    id = 0;
    profile = Profile::None;
    units = Units::Metric;
    totalM = 0;
    pointCount = 0;
    stepCount = 0;
}

void Route::toLocal(int32_t lat, int32_t lon, float& outX, float& outY) const
{
    // Integer differences first, so no precision is lost to large float values.
    outX = static_cast<float>(lon - lonE6[0]) * mMetresPerE6Lon;
    outY = static_cast<float>(lat - latE6[0]) * kMetresPerE6Lat;
}

void Route::prepare()
{
    if (pointCount == 0) return;
    const float lat0 = static_cast<float>(latE6[0]) * 1e-6f;
    mMetresPerE6Lon = kMetresPerE6Lat * std::cos(lat0 * kDegToRad);

    along[0] = 0;
    for (uint16_t i = 0; i < pointCount; ++i) {
        toLocal(latE6[i], lonE6[i], x[i], y[i]);
        if (i > 0) {
            const float dx = x[i] - x[i - 1];
            const float dy = y[i] - y[i - 1];
            along[i] = along[i - 1] + std::sqrt(dx * dx + dy * dy);
        }
    }
}

// --- RouteParser -----------------------------------------------------------

void RouteParser::begin()
{
    mOut.clear();
    mHeader = mEnded = mBad = false;
    mExpectPoints = mExpectSteps = 0;
}

void RouteParser::feedLine(const char* line)
{
    if (mBad || mEnded) {
        if (mEnded && *line) mBad = true;   // nothing may follow END
        return;
    }
    if (*line == '\0') return;              // tolerate blank lines

    Tokens t(line);
    char tag[12];
    if (!t.word(tag, sizeof(tag))) { mBad = true; return; }

    if (!mHeader) {
        uint32_t version;
        char profile[8], units[10];
        if (std::strcmp(tag, "NAVROUTE") != 0 ||
            !t.number(version, 0, 0xFFFF) || version != kFormatVersion ||
            !t.number(mOut.id, 1, 0xFFFFFFFFLL) ||
            !t.word(profile, sizeof(profile)) || !parseProfile(profile, mOut.profile) ||
            !t.word(units, sizeof(units)) || !parseUnits(units, mOut.units) ||
            !t.number(mOut.totalM, 0, 0xFFFFFFFFLL) ||
            !t.number(mExpectPoints, 0, kMaxPoints) ||
            !t.number(mExpectSteps, 0, kMaxSteps) ||
            !t.atEnd()) {
            mBad = true;
            return;
        }
        mHeader = true;
        return;
    }

    if (std::strcmp(tag, "P") == 0) {
        if (mOut.pointCount >= mExpectPoints || mOut.stepCount > 0) { mBad = true; return; }
        const uint16_t i = mOut.pointCount;
        if (!t.number(mOut.latE6[i], -90000000, 90000000) ||
            !t.number(mOut.lonE6[i], -180000000, 180000000) ||
            !t.atEnd()) {
            mBad = true;
            return;
        }
        ++mOut.pointCount;
    } else if (std::strcmp(tag, "S") == 0) {
        if (mOut.pointCount != mExpectPoints || mOut.stepCount >= mExpectSteps) { mBad = true; return; }
        Step& s = mOut.steps[mOut.stepCount];
        if (!t.number(s.type, 0, MANEUVER_COUNT - 1) ||
            !t.number(s.pointIndex, 0, mExpectPoints ? mExpectPoints - 1 : 0)) {
            mBad = true;
            return;
        }
        if (mOut.stepCount > 0 && s.pointIndex < mOut.steps[mOut.stepCount - 1].pointIndex) {
            mBad = true;
            return;
        }
        const char* text = t.rest();
        size_t n = 0;
        for (; text[n] && n < kMaxStepText; ++n) {
            const char c = text[n];
            s.text[n] = (c >= 0x20 && c <= 0x7E) ? c : '?';   // the fonts are ASCII only
        }
        s.text[n] = '\0';
        ++mOut.stepCount;
    } else if (std::strcmp(tag, "END") == 0) {
        uint32_t id;
        if (!t.number(id, 0, 0xFFFFFFFFLL) || id != mOut.id ||
            mOut.pointCount != mExpectPoints || mOut.stepCount != mExpectSteps) {
            mBad = true;
            return;
        }
        mEnded = true;
    } else {
        mBad = true;
    }
}

LoadResult RouteParser::finish()
{
    if (mBad) return LoadResult::Invalid;
    if (!mEnded) return LoadResult::Incomplete;
    if (mOut.profile != Profile::None && (mOut.pointCount < 2 || mOut.stepCount == 0)) {
        return LoadResult::Invalid;
    }
    mOut.prepare();
    return LoadResult::Ok;
}

// --- File access -----------------------------------------------------------

LoadResult loadRoute(SDK::Interface::IFileSystem& fs, const char* path, Route& out)
{
    auto file = fs.file(path);
    if (!file || !file->open()) return LoadResult::NoFile;

    RouteParser parser(out);
    parser.begin();

    char chunk[kReadChunk];
    char line[kMaxLine + 1];
    size_t lineLen = 0;
    bool overlong = false;
    bool readError = false;

    while (true) {
        size_t got = 0;
        if (!file->read(chunk, sizeof(chunk), got)) { readError = true; break; }
        if (got == 0) break;
        for (size_t i = 0; i < got; ++i) {
            const char c = chunk[i];
            if (c == '\n') {
                line[lineLen] = '\0';
                if (overlong) parser.feedLine("\x01");   // forces Invalid
                else parser.feedLine(line);
                lineLen = 0;
                overlong = false;
            } else if (c != '\r') {
                if (lineLen < kMaxLine) line[lineLen++] = c;
                else overlong = true;
            }
        }
    }
    file->close();

    if (readError) return LoadResult::Incomplete;
    if (lineLen > 0) {             // last line without a newline
        line[lineLen] = '\0';
        parser.feedLine(overlong ? "\x01" : line);
    }
    return parser.finish();
}

uint32_t peekRouteId(SDK::Interface::IFileSystem& fs, const char* path)
{
    auto file = fs.file(path);
    if (!file || !file->open()) return 0;
    char head[64];
    size_t got = 0;
    const bool ok = file->read(head, sizeof(head) - 1, got);
    file->close();
    if (!ok) return 0;
    head[got] = '\0';
    char* nl = std::strchr(head, '\n');
    if (nl) *nl = '\0';

    Tokens t(head);
    char tag[12];
    uint32_t version, id;
    if (!t.word(tag, sizeof(tag)) || std::strcmp(tag, "NAVROUTE") != 0 ||
        !t.number(version, 0, 0xFFFF) || !t.number(id, 0, 0xFFFFFFFFLL)) {
        return 0;
    }
    return id;
}

} // namespace Nav
