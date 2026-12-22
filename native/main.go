package main

/*
#cgo android LDFLAGS: -llog
#include <stdlib.h>
void KwProtectSocket(int fd);
*/
import "C"

import (
	"os"
	"strconv"
	"sync"
	"syscall"

	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/transport/internet"
)

var (
	mu            sync.Mutex
	instance      *core.Instance
	lastErr       string
	protectOnce   sync.Once
)

// KwStart starts Xray with the given JSON config. If tunFd >= 0 it is handed
// to the tun inbound via the xray.tun.fd environment variable (Android path).
// Returns 0 on success, -1 on failure, -2 if already running.
//
//export KwStart
func KwStart(configJSON *C.char, tunFd C.int) C.int {
	cfg := C.GoString(configJSON)
	mu.Lock()
	defer mu.Unlock()
	if instance != nil {
		lastErr = "already running"
		return -2
	}
	if tunFd >= 0 {
		// tun_android.go reads this env var when the tun inbound starts.
		if err := os.Setenv("xray.tun.fd", strconv.Itoa(int(tunFd))); err != nil {
			lastErr = "setenv tun fd: " + err.Error()
			return -1
		}
	}
	// Every socket the system dialer opens (the physical MASQUE connection to
	// 162.159.198.2) is passed to VpnService.protect(fd) through JNI so it
	// bypasses our own TUN — otherwise its packets would route back into the
	// tunnel and loop forever.
	protectOnce.Do(func() {
		_ = internet.RegisterDialerController(func(network, address string, c syscall.RawConn) error {
			return c.Control(func(fd uintptr) {
				C.KwProtectSocket(C.int(fd))
			})
		})
	})
	inst, err := core.StartInstance("json", []byte(cfg))
	if err != nil {
		lastErr = err.Error()
		return -1
	}
	instance = inst
	lastErr = ""
	return 0
}

// KwStop closes the running instance. Returns 0 if nothing was running.
//
//export KwStop
func KwStop() C.int {
	mu.Lock()
	defer mu.Unlock()
	if instance == nil {
		return 0
	}
	err := instance.Close()
	instance = nil
	if err != nil {
		lastErr = err.Error()
		return -1
	}
	lastErr = ""
	return 0
}

// KwIsRunning reports 1 when an instance is active.
//
//export KwIsRunning
func KwIsRunning() C.int {
	mu.Lock()
	defer mu.Unlock()
	if instance != nil {
		return 1
	}
	return 0
}

// KwLastError returns a malloc'd C string with the last error (caller frees).
//
//export KwLastError
func KwLastError() *C.char {
	mu.Lock()
	defer mu.Unlock()
	return C.CString(lastErr)
}

func main() {}
