# UNA Nav

Turn-by-turn navigation on a [UNA Watch](https://github.com/UNAWatch/una-sdk), driven by an Android phone.

You pick a destination on the phone. The phone plans the route and sends it to the watch over
Bluetooth, together with a small map of the area along the route. The watch then guides you with
its own GPS: it shows a turn arrow with the distance to the next turn, a map with the route line,
and an "off route" warning. When you leave the route, the phone plans a new one.

It has two parts:

| Part | Folder | What it is |
|---|---|---|
| **Watch Nav** | [`android/`](android/) | Android app. It plans routes with OpenRouteService, draws the route map from OpenStreetMap data and sends both to the watch. |
| **Navigate** | [`watch/Navigate/`](watch/Navigate/) | UNA Watch app. It follows the route with the watch's GPS and shows turns and the map. |

There are no prebuilt downloads yet, so you build both apps yourself. The steps are below.

## What you need

- **A UNA Watch** with firmware 1.4.0 or newer, and its USB cable.
- **An Android phone** with Android 12 or newer and Bluetooth LE.
- **A computer** (macOS, Linux or Windows) to build both apps.
- **A free OpenRouteService API key** for address search and route planning (below).
- **Mobile data on the phone** while navigating: the route map's data is a few MB per route (about
  5 MB for a busy downtown route). The route itself is tiny.

There is only an Android app; iPhone is not supported.

## 1. Get an OpenRouteService API key

Watch Nav uses [OpenRouteService](https://openrouteservice.org/), run by
[HeiGIT](https://heigit.org/), to search for places and plan routes. Each user needs their own
key.

1. Create a free account at **https://account.heigit.org/signup** (the "Public API" plan).
2. Sign in to your HeiGIT account dashboard and create an API key (token) for the openrouteservice
   API, then copy it.
3. You paste it into Watch Nav later (step 4). The app keeps it on the phone and sends it only to
   OpenRouteService.

The free plan has daily and per-minute request limits; see the plans page in your HeiGIT account
for the current numbers. One navigation uses only a few requests: a search, a route, and one more
route for each reroute.

OpenRouteService moved from `api.openrouteservice.org` to `api.heigit.org` in November 2026. Watch
Nav already uses the new address.

## 2. Build and install the watch app (Navigate)

### Set up the UNA SDK

Follow the SDK's own setup guide:
[una-sdk / Docs / sdk-setup.md](https://github.com/UNAWatch/una-sdk/blob/main/Docs/sdk-setup.md).
In short:

1. Install Git, Python 3, CMake 3.21 or newer, and Ninja or make.
2. Install an `arm-none-eabi` toolchain: the
   [Arm GNU Toolchain](https://developer.arm.com/downloads/-/arm-gnu-toolchain-downloads)
   14.3.Rel1 or newer, or ST's STM32CubeCLT. Put its `bin` folder on your `PATH`. Your Linux
   distribution's `gcc-arm-none-eabi` package does not work.
3. Clone the SDK, point `UNA_SDK` at it and install its Python requirements:

```bash
git clone https://github.com/UNAWatch/una-sdk.git
```

```bash
export UNA_SDK="$PWD/una-sdk"
```

```bash
python3 -m pip install -r "$UNA_SDK/Utilities/Scripts/app_packer/requirements.txt"
```

### Build

From this repository:

```bash
cd watch/Navigate
cmake -S Software/Apps/Navigate-CMake -B build -G Ninja
cmake --build build
```

This makes `watch/Navigate/Output/Navigate_<version>.uapp`. Leave out `-G Ninja` to use make.

### Install on the watch

The watch shows up as a USB drive named **UNA WATCH**.

1. Connect the watch by USB and wait for the drive to appear.
2. On the drive, create the folder `Apps/Navigate/` if it does not exist yet.
3. Copy **only** the `.uapp` file into `Apps/Navigate/`.
4. On macOS, delete the hidden `._Navigate_<version>.uapp` file that the Finder adds next to it
   (`rm "/Volumes/UNA WATCH/Apps/Navigate/._"*`). The watch does not need it.
5. Eject the drive safely, unplug the watch, then restart the watch. Navigate starts in the
   background at boot, so the restart matters.
6. Open the app list (top-right button) and check that **Navigate** is there.

Be careful with the watch's drive. Copy only the files you mean to, and always eject before
unplugging. Copying thousands of small files to it from a Mac has damaged its file system before.
On macOS you can check the drive while it is unmounted with `diskutil verifyVolume <disk>`.

If your watch has **Developer** mode (Settings > Device), the SDK's
[`una_watch.py install`](https://github.com/UNAWatch/una-sdk/blob/main/Docs/watch-automation.md)
can do the copy for you.

## 3. Build and install the phone app (Watch Nav)

You need JDK 17 and the Android SDK. Installing
[Android Studio](https://developer.android.com/studio) gives you both.

1. Make sure Gradle can find the Android SDK. Either set `ANDROID_HOME`, or create
   `android/local.properties` with a line such as `sdk.dir=/path/to/Android/sdk` (Android Studio
   writes this file when you open the `android/` folder).
2. Build:

```bash
cd android
./gradlew assembleDebug
```

3. Install it on the phone. You can open the `android/` folder in Android Studio and press Run.
   Or, with USB debugging turned on in the phone's Developer options:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 4. Pair and set up

1. **Pair the watch with the phone.** The watch only accepts a paired (bonded) Bluetooth
   connection. Pair it the way your watch normally pairs with a phone, so that it is listed under
   paired devices in Android's Bluetooth settings.
2. Open **Watch Nav** and allow the permissions it asks for:
   - **Nearby devices** (Bluetooth), to talk to the watch;
   - **Location**, to plan from where you are and to search near you;
   - **Notifications**, for the navigation notification while the phone is in your pocket.
3. Tap the **gear icon** for Settings:
   - **Paired watch**: pick your watch. Its name usually starts with "UNA".
   - **OpenRouteService API key**: paste your key. It stays hidden until you tap Show.
   - **Distances**: miles or kilometres.
   - **Send map to watch**: the map under the route on the watch. It uses mobile data.
   - **Start Google Maps navigation too**: also opens Google Maps' turn-by-turn on the phone.

   Both switches are on by default. Until a watch and a key are set, the main screen shows a
   "Finish setting up" card.

Watch Nav remembers these settings.

## Navigating

1. Navigate opens on the watch by itself when a route arrives, so there's nothing to do on the
   watch. It waits in the background with the GPS off, checks for a new route every 5 seconds,
   and buzzes twice when it opens. You can also open it by hand from the app list.
2. On the phone, give Watch Nav a destination. Either:
   - type a place or address in **Where to?** and press search on the keyboard, then pick a
     result (nearest first, with distances); or
   - in **Google Maps**, open a place and tap **Share → Watch Nav**. If the shared link gives the
     exact location, navigation starts right away. If only a name comes through, Watch Nav lists
     the matches near you to pick from.
3. Choose **Walk**, **Cycle** or **Drive** and tap **Start navigation**. The route reaches the watch within a few seconds. The map follows
   when it's ready, typically in under a minute; this depends on how busy the public map servers
   are.

While navigating, the main screen shows the state, the destination and where the map is
("Preparing the map", "Map on the watch"), with **Stop navigation**. **Show details** opens a
log for troubleshooting. Keep the phone within Bluetooth range: in a pocket or bag is fine.
Watch Nav runs as a foreground service with a notification.

### On the watch

| Button | Turn screen | Map screen |
|---|---|---|
| **R1** (top right) | switch to the map | switch to the turn screen |
| **L1** (top left) | | close-up around you (2 m per pixel) |
| **L2** (bottom left) | | the whole route |
| **R2** (bottom right) | leave the app | leave the app |

Leaving the app turns the watch's GPS off. Navigate stays closed for that route and opens again
for the next one, for example a reroute or a new trip.

The map shows the route in cyan, you as a white dot (red when off route), the next turn as a yellow
ring and the destination as a red square. Away from the route, or before the map has arrived, the
background is black.

## Privacy and data use

- **OpenRouteService** receives your searches, your start point and your destination, to plan the
  route.
- **Overpass API** (public OpenStreetMap servers) receives the area along your route, to fetch the
  map data. Watch Nav uses `overpass-api.de` and falls back to `maps.mail.ru` when that is busy.
- **Google** receives the short link when you share a place from Google Maps, because Watch Nav
  expands the link to find the location. Typed searches also go to Android's built-in place
  lookup, which on most phones is Google's.
- Your API key and settings stay on the phone. Nothing else is collected or sent anywhere.

## How it works

The phone and the watch talk only through files in the watch app's folder, written over the
watch's Bluetooth File Transfer Service:

| File | Direction | Contents |
|---|---|---|
| `route.txt` | phone → watch | the route line and its turn instructions |
| `status.txt` | watch → phone | where the watch is and whether it is on route |
| `routemap.bin` | phone → watch | the map along the route, plus a picture of the whole route |

The formats are in [`docs/watch-files.md`](docs/watch-files.md).

## For developers

- **Watch unit tests** run on your computer:
  `cmake -S watch/Navigate/Tests -B watch/Navigate/build-tests && cmake --build watch/Navigate/build-tests && ctest --test-dir watch/Navigate/build-tests`
- **Phone unit tests:** `cd android && ./gradlew testDebugUnitTest`
- **Watch simulator** (SDL2):
  [`watch/Navigate/Software/Apps/LVGL-GUI/simulator/`](watch/Navigate/Software/Apps/LVGL-GUI/simulator/).
  Put a `route.txt`, and optionally a `routemap.bin`, in the folder you pass with `--fs-root`.
- **Route map reference tool:** [`tools/maptiles/`](tools/maptiles/) builds a `routemap.bin`
  from an OpenStreetMap extract. It is useful with the simulator and for checking the phone's
  output; `python -m unittest discover tools/maptiles` runs its tests.

## Credits

- Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, available
  under the Open Database License.
- Routing and search by [openrouteservice](https://openrouteservice.org/) / HeiGIT.
- Built on the [UNA Watch SDK](https://github.com/UNAWatch/una-sdk).

## License

MIT: see [LICENSE](LICENSE). The UNA Watch SDK it builds on is also MIT-licensed. Map data you
download with it stays under the OpenStreetMap ODbL, and the openrouteservice API has its own terms.
