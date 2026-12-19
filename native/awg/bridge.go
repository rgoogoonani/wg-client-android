// Command awgbridge is built with -buildmode=c-shared into libawg.so and
// loaded by the Android app. It exposes a tiny C API (see jni.c for the JNI
// glue) on top of amneziawg-go.
package main

/*
#include <stdlib.h>
extern int awg_protect_fd(int fd);
*/
import "C"

import (
	"strconv"
	"sync"
	"unsafe"

	"golang.org/x/sys/unix"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"

	"wgclient/awgbridge/awgcore"
)

var (
	lastErrMu sync.Mutex
	lastErr   string
)

func init() {
	// Every engine socket is excluded from the VPN before first use.
	awgcore.Protect = func(fd int) bool { return C.awg_protect_fd(C.int(fd)) != 0 }
}

func setLastErr(s string) {
	lastErrMu.Lock()
	lastErr = s
	lastErrMu.Unlock()
}

// cbytes copies a Go string into C memory; the caller (jni.c) frees it.
func cbytes(s string, outLen *C.int) *C.char {
	*outLen = C.int(len(s))
	if len(s) == 0 {
		return nil
	}
	return (*C.char)(C.CBytes([]byte(s)))
}

//export awgTurnOn
func awgTurnOn(ifname *C.char, tunFd C.int, settings *C.char) C.int {
	name := C.GoString(ifname)
	tunDev, _, err := tun.CreateUnmonitoredTUNFromFD(int(tunFd))
	if err != nil {
		unix.Close(int(tunFd))
		setLastErr("tun: " + err.Error())
		awgcore.Logf("E", name, "CreateUnmonitoredTUNFromFD: %v", err)
		return -1
	}
	handle, err := awgcore.TurnOn(name, tunDev, awgcore.NewBind(), C.GoString(settings))
	if err != nil {
		setLastErr(err.Error())
		awgcore.Logf("E", name, "%v", err)
		return -1
	}
	return C.int(handle)
}

//export awgTurnOff
func awgTurnOff(handle C.int) { awgcore.TurnOff(int32(handle)) }

//export awgTurnOffAll
func awgTurnOffAll() { awgcore.TurnOffAll() }

//export awgGetSocketV4
func awgGetSocketV4(handle C.int) C.int {
	v4, _, err := awgcore.SocketFds(int32(handle))
	if err != nil {
		return -1
	}
	return C.int(v4)
}

//export awgGetSocketV6
func awgGetSocketV6(handle C.int) C.int {
	_, v6, err := awgcore.SocketFds(int32(handle))
	if err != nil {
		return -1
	}
	return C.int(v6)
}

//export awgBindUpdate
func awgBindUpdate(handle C.int) C.int {
	if err := awgcore.BindUpdate(int32(handle)); err != nil {
		setLastErr(err.Error())
		return -1
	}
	return 0
}

//export awgGetConfig
func awgGetConfig(handle C.int, outLen *C.int) *C.char {
	s, err := awgcore.GetConfig(int32(handle))
	if err != nil {
		*outLen = -1
		return nil
	}
	return cbytes(s, outLen)
}

//export awgSetConfig
func awgSetConfig(handle C.int, settings *C.char) C.int {
	if err := awgcore.SetConfig(int32(handle), C.GoString(settings)); err != nil {
		setLastErr(err.Error())
		return -1
	}
	return 0
}

//export awgVersion
func awgVersion(outLen *C.int) *C.char {
	return cbytes(awgcore.BridgeVersion+" ("+awgcore.EngineVersion+")", outLen)
}

//export awgLastError
func awgLastError(outLen *C.int) *C.char {
	lastErrMu.Lock()
	defer lastErrMu.Unlock()
	return cbytes(lastErr, outLen)
}

// awgDrainLog returns "<lastSeq>\n<lines...>".
//
//export awgDrainLog
func awgDrainLog(afterSeq C.longlong, outLen *C.int) *C.char {
	lines, last := awgcore.DrainLog(uint64(afterSeq))
	return cbytes(strconv.FormatUint(last, 10)+"\n"+lines, outLen)
}

//export awgSetVerbose
func awgSetVerbose(v C.int) { awgcore.SetVerbose(v != 0) }

//export awgProbe
func awgProbe(request *C.char, outLen *C.int) *C.char {
	return cbytes(awgcore.ProbeJSON(C.GoString(request)), outLen)
}

// awgProbeFd measures through another engine's tun (socketpair fd, owned by Go).
//
//export awgProbeFd
func awgProbeFd(fd C.int, request *C.char, outLen *C.int) *C.char {
	return cbytes(awgcore.ProbeFdJSON(int(fd), C.GoString(request)), outLen)
}

// awgMeasure measures targets with normal sockets (active VPN or direct).
//
//export awgMeasure
func awgMeasure(request *C.char, outLen *C.int) *C.char {
	return cbytes(awgcore.MeasureJSON(C.GoString(request)), outLen)
}

// awgSample takes one live-monitor sample (JSON SampleRequest).
//
//export awgSample
func awgSample(request *C.char, outLen *C.int) *C.char {
	return cbytes(awgcore.SampleJSON(C.GoString(request)), outLen)
}

//export awgFree
func awgFree(p unsafe.Pointer) { C.free(p) }

func main() {}
