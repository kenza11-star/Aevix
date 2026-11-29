cmake_minimum_required(VERSION 3.22.1)
project(aevix LANGUAGES CXX)

add_library(aevix SHARED compositor.cpp)
target_compile_features(aevix PRIVATE cxx_std_20)
target_compile_options(aevix PRIVATE -Wall -Wextra -Wpedantic)
target_link_libraries(aevix PRIVATE EGL GLESv3 android jnigraphics)
