FREECONNECT_JNI := $(call my-dir)

include $(FREECONNECT_JNI)/hev-socks5-tunnel/Android.mk

LOCAL_PATH := $(FREECONNECT_JNI)
include $(CLEAR_VARS)
LOCAL_MODULE := freeconnect
LOCAL_SRC_FILES := engine.c $(patsubst $(LOCAL_PATH)/%,%,$(filter-out %/win_service.c,$(wildcard $(LOCAL_PATH)/byedpi/*.c)))
LOCAL_C_INCLUDES := \
    $(LOCAL_PATH)/byedpi \
    $(LOCAL_PATH)/hev-socks5-tunnel/src \
    $(LOCAL_PATH)/hev-socks5-tunnel/src/misc \
    $(LOCAL_PATH)/hev-socks5-tunnel/src/core/include \
    $(LOCAL_PATH)/hev-socks5-tunnel/third-part/lwip/src/include \
    $(LOCAL_PATH)/hev-socks5-tunnel/third-part/lwip/src/ports/include \
    $(LOCAL_PATH)/hev-socks5-tunnel/third-part/hev-task-system/include
LOCAL_CFLAGS := -std=gnu99 -DFD_SET_DEFINED -DSOCKLEN_T_DEFINED
LOCAL_SHARED_LIBRARIES := hev-socks5-tunnel
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)
