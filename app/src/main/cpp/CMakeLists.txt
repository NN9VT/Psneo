cmake_minimum_required(VERSION 3.18)
project(bridge CXX)
add_library(bridge SHARED bridge.cpp)
target_link_libraries(bridge jnigraphics log dl)
