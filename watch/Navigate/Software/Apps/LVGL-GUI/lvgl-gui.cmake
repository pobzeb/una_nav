# Sources and include directories of the Navigate LVGL GUI process. The generated font C files
# under assets/ are committed, so no converter is needed to build.
file(GLOB_RECURSE GUI_APP_SOURCES CONFIGURE_DEPENDS
    ${CMAKE_CURRENT_LIST_DIR}/gui/src/*.cpp
    ${CMAKE_CURRENT_LIST_DIR}/assets/fonts/*.c
    ${CMAKE_CURRENT_LIST_DIR}/assets/images/*.c
)

set(GUI_APP_INCLUDE_DIRS
    ${CMAKE_CURRENT_LIST_DIR}/gui/include
)

# Software/Libs sources the GUI process uses too (the map reads route.txt).
# Only the .uapp's GUI build adds these: the simulator links Software/Libs once
# for both processes.
set(GUI_SHARED_LIBS_SOURCES
    ${CMAKE_CURRENT_LIST_DIR}/../../Libs/Sources/Route.cpp
    ${CMAKE_CURRENT_LIST_DIR}/../../Libs/Sources/MapProjection.cpp
    ${CMAKE_CURRENT_LIST_DIR}/../../Libs/Sources/MapTiles.cpp
)
