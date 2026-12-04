// SPDX-License-Identifier: AGPL-3.0-only
//go:build ts_omit_logtail

package main

/*
#include <stdint.h>
#include <stdlib.h>
*/
import "C"

import (
	"unsafe"

	"github.com/chenming0v0/Chenova-Oreach/engine/native/tsnet/internal/bridge"
)

var runtimeBridge = bridge.NewRuntime()

//export oreach_tsnet_abi_version
func oreach_tsnet_abi_version() C.uint32_t { return 1 }

//export oreach_tsnet_call
func oreach_tsnet_call(input *C.char, length C.size_t) *C.char {
	if input == nil || length == 0 || length > bridge.MaxJSON {
		return C.CString(`{"ok":false,"error":{"code":"invalid_request","message":"请求参数无效"}}`)
	}
	// C 入参只在调用期间有效；Go 不保留调用者内存。
	bytes := C.GoBytes(unsafe.Pointer(input), C.int(length))
	defer clear(bytes)
	return C.CString(string(runtimeBridge.JSON(bytes)))
}

//export oreach_tsnet_free
func oreach_tsnet_free(value *C.char) { C.free(unsafe.Pointer(value)) }

//export oreach_tsnet_close
func oreach_tsnet_close(handle C.uint64_t) { runtimeBridge.Close(uint64(handle)) }

func ioResponse(count int, from string, err error) *C.char {
	// 复用统一的脱敏错误转换，保留 TCP 已消费字节数。
	b := bridge.IOResponse(count, from, err)
	return C.CString(string(b))
}

//export oreach_tsnet_read
func oreach_tsnet_read(handle C.uint64_t, buffer *C.uchar, capacity C.size_t, timeoutMS C.uint32_t, cancelID C.uint64_t) *C.char {
	if buffer == nil || capacity < 1 || capacity > bridge.MaxIO {
		return ioResponse(0, "", bridge.InvalidRequest())
	}
	dest := unsafe.Slice((*byte)(unsafe.Pointer(buffer)), int(capacity))
	n, from, err := runtimeBridge.Read(uint64(handle), dest, int(timeoutMS), uint64(cancelID))
	return ioResponse(n, from, err)
}

//export oreach_tsnet_write
func oreach_tsnet_write(handle C.uint64_t, data *C.uchar, length C.size_t, to *C.char, toLength C.size_t, timeoutMS C.uint32_t, cancelID C.uint64_t) *C.char {
	if length > bridge.MaxIO || (length > 0 && data == nil) || toLength > 128 || (toLength > 0 && to == nil) {
		return ioResponse(0, "", bridge.InvalidRequest())
	}
	bytes := C.GoBytes(unsafe.Pointer(data), C.int(length))
	defer clear(bytes)
	address := ""
	if toLength > 0 {
		address = C.GoStringN(to, C.int(toLength))
	}
	n, err := runtimeBridge.Write(uint64(handle), bytes, address, int(timeoutMS), uint64(cancelID))
	return ioResponse(n, "", err)
}

//export oreach_tsnet_shutdown_write
func oreach_tsnet_shutdown_write(handle C.uint64_t, timeoutMS C.uint32_t, cancelID C.uint64_t) *C.char {
	return ioResponse(0, "", runtimeBridge.ShutdownWrite(uint64(handle), int(timeoutMS), uint64(cancelID)))
}

func main() {}
