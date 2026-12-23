cmake_minimum_required(VERSION 3.22.1)
project("beampro_stereo" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(OpenCV REQUIRED CONFIG)

add_library(beampro_stereo SHARED
    stereo_engine.cpp
)

target_link_libraries(beampro_stereo
    PRIVATE
    OpenCV::opencv_java4
    android
    log
)
