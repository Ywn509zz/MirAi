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
target_compile_definitions(mirai_bt PRIVATE
        XZ_DEC_X86 XZ_DEC_ARM XZ_DEC_ARMTHUMB XZ_DEC_ARM64
        XZ_DEC_ANY_CHECK XZ_USE_CRC64 XZ_USE_SHA256 XZ_DEC_CONCATENATED)
target_compile_options(mirai_bt PRIVATE -O2)
target_link_libraries(mirai_bt android log)
