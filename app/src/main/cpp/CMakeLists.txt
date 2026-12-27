cmake_minimum_required(VERSION 3.22.1)
project(mplus CXX)

add_library(mplus SHARED receipt_hook.cpp)
target_compile_features(mplus PRIVATE cxx_std_17)
target_compile_options(mplus PRIVATE -Wall -Wextra -fvisibility=hidden -fno-exceptions -fno-rtti)
target_link_options(mplus PRIVATE -Wl,-z,max-page-size=16384)
