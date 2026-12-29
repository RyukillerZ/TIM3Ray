//go:build android

// Command jni is libtim3tether.so: the datapath behind com.v2ray.ang.hotspot.TetherEngine. A library
// of its own, loaded only by the shell helper, so the Xray core stays as it is and the helper does
// not carry it.
package main

/*
#cgo LDFLAGS: -landroid -llog
#include <jni.h>
#include <stdlib.h>

static inline jstring tim3NewString(JNIEnv *env, const char *text) {
	return (*env)->NewStringUTF(env, text);
}
*/
import "C"

import (
	"sync"
	"unsafe"

	"tim3/tether/datapath"
)

var (
	mu        sync.Mutex
	session   *datapath.Session
	lastError string
)

//export Java_com_v2ray_ang_hotspot_TetherEngine_nativeStart
func Java_com_v2ray_ang_hotspot_TetherEngine_nativeStart(env *C.JNIEnv, class C.jclass, fd C.jint, mtu C.jint) C.jboolean {
	mu.Lock()
	defer mu.Unlock()
	if session != nil {
		lastError = "already running"
		return C.JNI_FALSE
	}
	started, err := datapath.Start(int(fd), int(mtu))
	if err != nil {
		lastError = err.Error()
		return C.JNI_FALSE
	}
	session = started
	return C.JNI_TRUE
}

//export Java_com_v2ray_ang_hotspot_TetherEngine_nativeLastError
func Java_com_v2ray_ang_hotspot_TetherEngine_nativeLastError(env *C.JNIEnv, class C.jclass) C.jstring {
	mu.Lock()
	defer mu.Unlock()
	text := C.CString(lastError)
	defer C.free(unsafe.Pointer(text))
	return C.tim3NewString(env, text)
}

//export Java_com_v2ray_ang_hotspot_TetherEngine_nativeSetNetwork
func Java_com_v2ray_ang_hotspot_TetherEngine_nativeSetNetwork(env *C.JNIEnv, class C.jclass, handle C.jlong) {
	with(func(s *datapath.Session) { s.SetNetwork(int64(handle)) })
}

//export Java_com_v2ray_ang_hotspot_TetherEngine_nativeBlock
func Java_com_v2ray_ang_hotspot_TetherEngine_nativeBlock(env *C.JNIEnv, class C.jclass) {
	with(func(s *datapath.Session) { s.Block() })
}

//export Java_com_v2ray_ang_hotspot_TetherEngine_nativeBytesUp
func Java_com_v2ray_ang_hotspot_TetherEngine_nativeBytesUp(env *C.JNIEnv, class C.jclass) C.jlong {
	var bytes int64
	with(func(s *datapath.Session) { bytes = s.Stats().Up() })
	return C.jlong(bytes)
}

//export Java_com_v2ray_ang_hotspot_TetherEngine_nativeBytesDown
func Java_com_v2ray_ang_hotspot_TetherEngine_nativeBytesDown(env *C.JNIEnv, class C.jclass) C.jlong {
	var bytes int64
	with(func(s *datapath.Session) { bytes = s.Stats().Down() })
	return C.jlong(bytes)
}

//export Java_com_v2ray_ang_hotspot_TetherEngine_nativeStop
func Java_com_v2ray_ang_hotspot_TetherEngine_nativeStop(env *C.JNIEnv, class C.jclass) {
	mu.Lock()
	defer mu.Unlock()
	if session != nil {
		session.Stop()
		session = nil
	}
}

func with(use func(*datapath.Session)) {
	mu.Lock()
	defer mu.Unlock()
	if session != nil {
		use(session)
	}
}

func main() {}
