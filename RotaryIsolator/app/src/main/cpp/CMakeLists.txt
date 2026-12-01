cmake_minimum_required(VERSION 3.22.1)
project(frequalizer_link_clock LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(ABLETON_LINK_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/ableton-link")

add_library(frequalizer_link SHARED
    link_clock.cpp
)

target_include_directories(frequalizer_link PRIVATE
    "${ABLETON_LINK_ROOT}/include"
    "${ABLETON_LINK_ROOT}/modules/asio-standalone/asio/include"
)

target_compile_definitions(frequalizer_link PRIVATE
    LINK_PLATFORM_LINUX=1
    ASIO_STANDALONE=1
    ASIO_NO_TYPEID=1
    ASIO_VERSION_NAMESPACE=frequalizer_link_Asio
)

target_compile_options(frequalizer_link PRIVATE
    -fexceptions
    -frtti
)

find_library(android-log-lib log)
target_link_libraries(frequalizer_link PRIVATE ${android-log-lib})
