cmake_minimum_required(VERSION 3.22.1)
project("mirai_bt")
set(CMAKE_CXX_STANDARD 23)

# Correctif Bluetooth AirPods (repris de LibrePods, GPL-3.0), chargé dans com.android.bluetooth par Vector
add_library(mirai_bt SHARED
        mirai_bt.cpp
        xz/xz_crc32.c
        xz/xz_crc64.c
        xz/xz_sha256.c
        xz/xz_dec_stream.c
        xz/xz_dec_lzma2.c
        xz/xz_dec_bcj.c
)
target_include_directories(mirai_bt PRIVATE xz)
# XZ_DEC_DYNALLOC seul : mirai_bt.cpp n'utilise que xz_dec_init(XZ_DYNALLOC, …) et xz_dec_run
# (ni xz_dec_catrun, ni mode « single-call » ou « prealloc »)
target_compile_definitions(mirai_bt PRIVATE
        XZ_DEC_DYNALLOC
        XZ_DEC_X86 XZ_DEC_ARM XZ_DEC_ARMTHUMB XZ_DEC_ARM64
        XZ_USE_CRC64 XZ_USE_SHA256)
# Seul native_init est exporté (attribut explicite) ; libc++ statique et xz restent internes,
# et le code inutilisé est retiré même dans les builds Debug.
target_compile_options(mirai_bt PRIVATE -O2 -fvisibility=hidden)
target_link_options(mirai_bt PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
target_link_libraries(mirai_bt log)
