cmake_minimum_required(VERSION 3.22.1)
project(neokit CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(neokit SHARED
    src/jni.cpp
    src/link.cpp
    src/video.cpp
    src/audio.cpp
)

target_include_directories(neokit PRIVATE src)
target_compile_options(neokit PRIVATE -Wall -Wextra -Wno-unused-parameter -O2 -fno-exceptions -fno-rtti)
# AAudio is linked directly (API 26+); API 28+ builder setters are resolved with dlsym (see audio.cpp).
target_link_libraries(neokit android log mediandk aaudio dl)
