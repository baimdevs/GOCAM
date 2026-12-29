cmake_minimum_required(VERSION 3.22.1)
project("gocam_engine")

add_library(gocam_engine SHARED
    gocam_engine.cpp
    native_jni.cpp
)

target_include_directories(gocam_engine PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

target_compile_options(gocam_engine PRIVATE
    -O3
    -ffast-math
    -fvisibility=hidden
)

find_library(log-lib log)
find_library(jnigraphics-lib jnigraphics)

target_link_libraries(gocam_engine
    ${log-lib}
    ${jnigraphics-lib}
)
