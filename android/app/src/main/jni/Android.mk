# Native part of zaprett for Android: hev-socks5-tunnel (tun -> SOCKS5) as libhev-socks5-tunnel.so.
# The JNI class is set with PKGNAME/CLSNAME in Application.mk.
ZAPRETT_JNI_PATH := $(call my-dir)
include $(ZAPRETT_JNI_PATH)/../../../../third_party/hev-socks5-tunnel/Android.mk
