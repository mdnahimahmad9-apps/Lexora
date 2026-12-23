if(NOT TARGET OpenCV::opencv_java4)
add_library(OpenCV::opencv_java4 SHARED IMPORTED)
set_target_properties(OpenCV::opencv_java4 PROPERTIES
    IMPORTED_LOCATION "/workspace/homes/04bb6eb3932204269c7cec0a/.gradle/caches/9.6.0/transforms/e0355f767f3db78408d25dfe33b925f4/transformed/opencv-4.14.0/prefab/modules/opencv_java4/libs/android.arm64-v8a/libopencv_java4.so"
    INTERFACE_INCLUDE_DIRECTORIES "/workspace/homes/04bb6eb3932204269c7cec0a/.gradle/caches/9.6.0/transforms/e0355f767f3db78408d25dfe33b925f4/transformed/opencv-4.14.0/prefab/modules/opencv_java4/include"
    INTERFACE_LINK_LIBRARIES ""
)
endif()

