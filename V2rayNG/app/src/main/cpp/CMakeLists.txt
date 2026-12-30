cmake_minimum_required(VERSION 3.22.1)
project("tim3hotspot")
set(CMAKE_CXX_STANDARD 17)
add_compile_options(-Werror=format -fdata-sections -ffunction-sections -fno-exceptions -fno-rtti -fno-threadsafe-statics)
if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    add_compile_options(-Os -fvisibility=hidden -fvisibility-inlines-hidden)
    add_link_options(-Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,--strip-all)
endif ()
# 16 KB page alignment (Android 15+ / 64-bit), as the APK verifier checks.
add_link_options(-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)

find_package(boringssl REQUIRED CONFIG)

# The starter: an executable the ADB shell runs; it app_process-launches BootstrapMain as the shell user.
# Packaged as a .so so Android extracts it to nativeLibraryDir with the execute bit (same trick as Shizuku).
add_executable(libtim3starter.so starter.cpp misc.cpp selinux.cpp cgroup.cpp android.cpp)
target_link_libraries(libtim3starter.so log)

# The ADB pairing SPAKE2/AEAD native, loaded in-app by com.v2ray.ang.hotspot.adb.PairingContext.
add_library(tim3adb SHARED adb_pairing.cpp misc.cpp)
target_link_libraries(tim3adb log boringssl::crypto_static)
