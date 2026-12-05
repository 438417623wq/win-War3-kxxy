cmake_minimum_required(VERSION 3.22.1)

# 宿主包名：由 app/build.gradle 的 -DAPP_PKG 传入，改包名只需改 gradle 一处。
# 三处硬编码路径(X11 socket / vortek socket / cache)据此拼接。
if(DEFINED APP_PKG)
    add_compile_definitions(WINLATOR_PKG="${APP_PKG}")
endif()

add_subdirectory(winlator)
add_subdirectory(vortekrenderer)
add_subdirectory(virglrenderer)
add_subdirectory(midihandler)
add_subdirectory(libadrenotools)
add_subdirectory(gladiorenderer)