//go:build android && cgo

package main

/*
#include <jni.h>
#include <stdlib.h>
#include <stdint.h>
#include "jni_android.h"
*/
import "C"

import (
	"errors"
	"unsafe"
)

func jbyteArrayToGoBytes(env *C.JNIEnv, arr C.jbyteArray) []byte {
	var n C.int
	ptr := C.byebyeocs_jbytes_copy(env, arr, &n)
	if ptr == nil || n <= 0 {
		if ptr != nil {
			C.free(unsafe.Pointer(ptr))
		}
		return nil
	}
	defer C.free(unsafe.Pointer(ptr))
	return C.GoBytes(unsafe.Pointer(ptr), n)
}

func goBytesToJByteArray(env *C.JNIEnv, data []byte) C.jbyteArray {
	if len(data) == 0 {
		return C.byebyeocs_jbytes_new(env, nil, 0)
	}
	cBuf := (*C.uchar)(C.CBytes(data))
	defer C.free(unsafe.Pointer(cBuf))
	return C.byebyeocs_jbytes_new(env, cBuf, C.int(len(data)))
}

func registerJNIHooks() {
	globalHooks.setTransport(
		func(channel, hopID string, reqJSON []byte) ([]byte, error) {
			cChan := C.CString(channel)
			defer C.free(unsafe.Pointer(cChan))
			cHop := C.CString(hopID)
			defer C.free(unsafe.Pointer(cHop))

			var cReq *C.uchar
			if len(reqJSON) > 0 {
				cReq = (*C.uchar)(C.CBytes(reqJSON))
				defer C.free(unsafe.Pointer(cReq))
			}

			var outResp *C.uchar
			var outLen C.int
			var outErr *C.char
			rc := C.byebyeocs_jni_host_http(cChan, cHop, cReq, C.int(len(reqJSON)), &outResp, &outLen, &outErr)
			if outErr != nil {
				defer C.free(unsafe.Pointer(outErr))
			}
			if outResp != nil {
				defer C.free(unsafe.Pointer(outResp))
			}
			if rc != 0 {
				if outErr != nil {
					return nil, errors.New(C.GoString(outErr))
				}
				return nil, errors.New("宿主 HTTP 传输回调失败")
			}
			if outResp == nil || outLen <= 0 {
				return nil, errors.New("宿主 HTTP 传输返回空响应")
			}
			return C.GoBytes(unsafe.Pointer(outResp), outLen), nil
		},
		func(hopID string) {
			cHop := C.CString(hopID)
			defer C.free(unsafe.Pointer(cHop))
			C.byebyeocs_jni_host_http_cancel(cHop)
		},
	)

	globalHooks.setCache(
		func(key string) ([]byte, error) {
			keyBytes := []byte(key)
			var cKey *C.uchar
			if len(keyBytes) > 0 {
				cKey = (*C.uchar)(C.CBytes(keyBytes))
				defer C.free(unsafe.Pointer(cKey))
			}
			var outEntry *C.uchar
			var outLen C.int
			rc := C.byebyeocs_jni_host_cache_load(cKey, C.int(len(keyBytes)), &outEntry, &outLen)
			if outEntry != nil {
				defer C.free(unsafe.Pointer(outEntry))
			}
			if rc != 0 || outEntry == nil || outLen <= 0 {
				return nil, nil
			}
			return C.GoBytes(unsafe.Pointer(outEntry), outLen), nil
		},
		func(key string, entryJSON []byte) error {
			keyBytes := []byte(key)
			var cKey *C.uchar
			if len(keyBytes) > 0 {
				cKey = (*C.uchar)(C.CBytes(keyBytes))
				defer C.free(unsafe.Pointer(cKey))
			}
			var cEntry *C.uchar
			if len(entryJSON) > 0 {
				cEntry = (*C.uchar)(C.CBytes(entryJSON))
				defer C.free(unsafe.Pointer(cEntry))
			}
			if rc := C.byebyeocs_jni_host_cache_store(cKey, C.int(len(keyBytes)), cEntry, C.int(len(entryJSON))); rc != 0 {
				return errors.New("宿主缓存写入失败")
			}
			return nil
		},
	)

	globalHooks.setEventSink(func(handle int64, eventJSON []byte) {
		if len(eventJSON) == 0 {
			return
		}
		cEv := (*C.uchar)(C.CBytes(eventJSON))
		defer C.free(unsafe.Pointer(cEv))
		C.byebyeocs_jni_host_event(C.int64_t(handle), cEv, C.int(len(eventJSON)))
	})

	setPocketUniEventSink(func(handle int64, eventJSON []byte) {
		if len(eventJSON) == 0 {
			return
		}
		cEv := (*C.uchar)(C.CBytes(eventJSON))
		defer C.free(unsafe.Pointer(cEv))
		C.byebyeocs_jni_pocketuni_event(C.int64_t(handle), cEv, C.int(len(eventJSON)))
	})
}

//export JNI_OnLoad
func JNI_OnLoad(vm *C.JavaVM, reserved unsafe.Pointer) C.jint {
	_ = reserved
	ver := C.byebyeocs_jni_init(vm)
	if ver == C.JNI_ERR {
		return C.JNI_ERR
	}
	registerJNIHooks()
	return ver
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeAbiVersion
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeAbiVersion(
	env *C.JNIEnv, cls C.jclass,
) C.jint {
	_ = env
	_ = cls
	return C.jint(coreABIVersion)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxCreateEngine
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxCreateEngine(
	env *C.JNIEnv, cls C.jclass, configJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreCxCreateEngine(jbyteArrayToGoBytes(env, configJSON)))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxInvoke
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxInvoke(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, callID C.jbyteArray, method C.jbyteArray, paramsJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	res := coreCxInvoke(
		int64(handle),
		string(jbyteArrayToGoBytes(env, callID)),
		string(jbyteArrayToGoBytes(env, method)),
		jbyteArrayToGoBytes(env, paramsJSON),
	)
	return goBytesToJByteArray(env, res)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxCancel
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxCancel(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, id C.jbyteArray,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreCxCancel(int64(handle), string(jbyteArrayToGoBytes(env, id))))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxStartJob
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxStartJob(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, method C.jbyteArray, paramsJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	res := coreCxStartJob(
		int64(handle),
		string(jbyteArrayToGoBytes(env, method)),
		jbyteArrayToGoBytes(env, paramsJSON),
	)
	return goBytesToJByteArray(env, res)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxPollEvents
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxPollEvents(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, jobID C.jbyteArray, afterSeq C.jlong, waitMs C.jlong,
) C.jbyteArray {
	_ = cls
	res := coreCxPollEvents(
		int64(handle),
		string(jbyteArrayToGoBytes(env, jobID)),
		int64(afterSeq),
		int64(waitMs),
	)
	return goBytesToJByteArray(env, res)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxCloseEngine
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxCloseEngine(
	env *C.JNIEnv, cls C.jclass, handle C.jlong,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreCxCloseEngine(int64(handle)))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeSecretFontStatus
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeSecretFontStatus(
	env *C.JNIEnv, cls C.jclass,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreSecretFontStatus())
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeSecretFontLoadFile
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeSecretFontLoadFile(
	env *C.JNIEnv, cls C.jclass, path C.jbyteArray,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreSecretFontLoadFile(string(jbyteArrayToGoBytes(env, path))))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeSecretFontRelease
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeSecretFontRelease(
	env *C.JNIEnv, cls C.jclass,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreSecretFontRelease())
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuCreateRuntime
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuCreateRuntime(
	env *C.JNIEnv, cls C.jclass, configJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreTikuCreateRuntime(jbyteArrayToGoBytes(env, configJSON)))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuInvoke
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuInvoke(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, reqJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, coreTikuInvoke(int64(handle), jbyteArrayToGoBytes(env, reqJSON)))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuCancel
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuCancel(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, callID C.jbyteArray,
) C.jboolean {
	_ = cls
	if coreTikuCancel(int64(handle), string(jbyteArrayToGoBytes(env, callID))) {
		return C.JNI_TRUE
	}
	return C.JNI_FALSE
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuCloseRuntime
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeTikuCloseRuntime(
	env *C.JNIEnv, cls C.jclass, handle C.jlong,
) {
	_ = env
	_ = cls
	coreTikuCloseRuntime(int64(handle))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuCreateEngine
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuCreateEngine(
	env *C.JNIEnv, cls C.jclass, configJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, corePuCreateEngine(jbyteArrayToGoBytes(env, configJSON)))
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuInvoke
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuInvoke(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, callID C.jbyteArray, method C.jbyteArray, payloadJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	res := corePuInvoke(
		int64(handle),
		string(jbyteArrayToGoBytes(env, callID)),
		string(jbyteArrayToGoBytes(env, method)),
		jbyteArrayToGoBytes(env, payloadJSON),
	)
	return goBytesToJByteArray(env, res)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuCancel
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuCancel(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, callID C.jbyteArray,
) C.jboolean {
	_ = cls
	if corePuCancel(int64(handle), string(jbyteArrayToGoBytes(env, callID))) {
		return C.JNI_TRUE
	}
	return C.JNI_FALSE
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuStartJob
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuStartJob(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, method C.jbyteArray, paramsJSON C.jbyteArray,
) C.jbyteArray {
	_ = cls
	res := corePuStartJob(
		int64(handle),
		string(jbyteArrayToGoBytes(env, method)),
		jbyteArrayToGoBytes(env, paramsJSON),
	)
	return goBytesToJByteArray(env, res)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuPollEvents
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuPollEvents(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, jobID C.jbyteArray, afterSeq C.jlong, waitMs C.jlong,
) C.jbyteArray {
	_ = cls
	res := corePuPollEvents(
		int64(handle),
		string(jbyteArrayToGoBytes(env, jobID)),
		int64(afterSeq),
		int64(waitMs),
	)
	return goBytesToJByteArray(env, res)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuStopJob
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuStopJob(
	env *C.JNIEnv, cls C.jclass, handle C.jlong, jobID C.jbyteArray,
) C.jbyteArray {
	_ = cls
	res := corePuStopJob(
		int64(handle),
		string(jbyteArrayToGoBytes(env, jobID)),
	)
	return goBytesToJByteArray(env, res)
}

//export Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuCloseEngine
func Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuCloseEngine(
	env *C.JNIEnv, cls C.jclass, handle C.jlong,
) C.jbyteArray {
	_ = cls
	return goBytesToJByteArray(env, corePuCloseEngine(int64(handle)))
}
