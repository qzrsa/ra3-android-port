cmake_minimum_required(VERSION 3.16)
project(ra3_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(ra3native STATIC
  src/big_archive.cpp
  src/refpack.cpp
  src/tga.cpp
  src/dds.cpp
  src/map_file.cpp
  src/csf.cpp
  src/skudef.cpp
  src/big_set.cpp
  src/w3dmesh.cpp
  src/w3dhierarchy.cpp
  src/w3danim.cpp
  src/w3dskin.cpp
)
target_include_directories(ra3native PUBLIC include)

add_executable(native_probe tools/native_probe.cpp)
target_link_libraries(native_probe PRIVATE ra3native)
