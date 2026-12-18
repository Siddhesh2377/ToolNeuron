cmake_minimum_required(VERSION 3.22)
   project(atomic_shim)

   add_library(atomic_shim SHARED
       atomic_shim.cpp
   )

   target_link_libraries(atomic_shim
       android
       log
       dl
   )

   set_target_properties(atomic_shim PROPERTIES
       CXX_STANDARD 17
       CXX_VISIBILITY_PRESET hidden
       VISIBILITY_INLINES_HIDDEN ON
   )

   target_compile_options(atomic_shim PRIVATE
       -O2
       -ffast-math
       -fno-exceptions
       -fno-rtti
   )
