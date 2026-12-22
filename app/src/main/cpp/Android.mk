LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := dongle
LOCAL_SRC_FILES := dongle.c \
	$(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(LOCAL_PATH)/rtlsdr/src/*.c)) \
	$(addprefix libusb/libusb/,core.c descriptor.c hotplug.c io.c sync.c strerror.c \
	os/linux_usbfs.c os/events_posix.c os/threads_posix.c os/linux_netlink.c)
LOCAL_C_INCLUDES := $(LOCAL_PATH)/rtlsdr/include $(LOCAL_PATH)/libusb/android $(LOCAL_PATH)/libusb/libusb $(LOCAL_PATH)/libusb/libusb/os
LOCAL_CFLAGS := -fvisibility=hidden -pthread
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := decoder
LOCAL_SRC_FILES := decoder/decoder.cpp decoder/funcube.cpp decoder/jni.cpp
LOCAL_C_INCLUDES := $(LOCAL_PATH)/decoder $(LOCAL_PATH)/decoder/include \
	$(addprefix $(LOCAL_PATH)/satdump/,src-core src-core/libs volk_includes)
# The defines SatDump's own Android build uses; they change the layout of its classes.
LOCAL_CPPFLAGS := -std=c++17 -fexceptions -frtti -w -DBUILD_ZIQ=1 -DUSE_OPENCL=1 -DSOURCE_PATH_SIZE=0
LOCAL_LDFLAGS := -L$(LOCAL_PATH)/../jniLibs/arm64-v8a -lsatdump_core -lmeteor_support
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)
