# Kuncung Warp native-lite — engine MASQUE Connect-IP (H2)
# target "host"   : uji Linux (host_test)
# target "android": libkuncungwarp.so arm64 (drop-in untuk APK)
WM   := ../../warpmux
CC   ?= cc
BSSL := $(WM)/third_party/boringssl/build

NGHTTP2_SRC := $(wildcard $(WM)/third_party/nghttp2/lib/*.c)
CORE_SRC := masque_core.c \
	$(WM)/src/tunnel/masque_h2.c \
	$(WM)/src/crypto/tls.c \
	$(WM)/src/crypto/keys.c \
	$(WM)/src/core/base.c \
	$(WM)/src/core/config.c \
	$(WM)/src/net/socket.c \
	$(WM)/third_party/cjson/cJSON.c \
	$(NGHTTP2_SRC)

INCS := -I$(WM)/include -I$(WM)/third_party \
	-I$(WM)/third_party/boringssl/include \
	-I$(WM)/third_party/nghttp2/lib/includes \
	-I$(WM)/third_party/nghttp2/build/lib/includes
DEFS := -DNGHTTP2_STATICLIB -DWARPMUX_HAS_NGHTTP2 -D_POSIX_C_SOURCE=200809L \
	-D_DEFAULT_SOURCE -DHAVE_ARPA_INET_H -DHAVE_NETINET_IN_H

CFLAGS ?= -O2 -ffunction-sections -fdata-sections -pthread
LDFLAGS ?= -Wl,--gc-sections -pthread -lstdc++ -lm

.PHONY: all host android clean
all: host

host: host_test

host_test: host_test.c masque_core.c masque_core.h $(CORE_SRC)
	$(CC) $(CFLAGS) $(DEFS) $(INCS) -o $@ host_test.c $(CORE_SRC) \
		-L$(BSSL) -lssl -lcrypto $(LDFLAGS)

# ---- Android arm64 ----
# Prasyarat: boringssl & nghttp2 cross-build untuk android (lihat build-lite.sh)
NDK    ?= $(HOME)/android-toolchain/sdk/ndk/27.2.12479018
NDKCC  := $(NDK)/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android21-clang
NDKCXX := $(NDK)/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android21-clang++
BSSLA  := $(WM)/third_party/boringssl/build-android
# nghttp2 ikut dikompilasi langsung dari sumber (ada di CORE_SRC)
ANDROID_LIBS := $(BSSLA)/libssl.a $(BSSLA)/libcrypto.a

android: libkuncungwarp.so

libkuncungwarp.so: engine_jni.c masque_core.c masque_core.h $(CORE_SRC) $(ANDROID_LIBS)
	rm -rf _o_android && mkdir -p _o_android
	set -e; for f in engine_jni.c masque_core.c $(CORE_SRC); do \
		$(NDKCC) -Os -ffunction-sections -fdata-sections -fPIC -pthread \
			$(DEFS) $(INCS) -c $$f -o _o_android/$$(basename $$f .c).o; \
	done
	$(NDKCXX) -shared -o $@ _o_android/*.o $(ANDROID_LIBS) -static-libstdc++ \
		-Wl,--gc-sections -pthread -lm
	$(NDK)/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded $@
	@ls -la $@

clean:
	rm -f host_test libkuncungwarp.so
	rm -rf _o_android
