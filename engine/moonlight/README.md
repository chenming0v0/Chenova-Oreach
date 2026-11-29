# mofo-moonlight

Moonlight 串流客户端底层封装（M2），二改自 [moonlight-common-c](https://github.com/moonlight-stream/moonlight-common-c)（GPLv3）。

## 组成

- `third_party/moonlight-common-c`：上游协议库（含 enet/nanors），GPLv3，保留原 LICENSE。
- `third_party/mbedtls`：mbedTLS 3.6.2（Apache-2.0），供 common-c 加密使用；已裁剪测试/文档。
- `src/ffi.rs`：手写 FFI（连接/解码回调/输入），避免 bindgen 的 libclang 依赖。
- `src/lib.rs`：安全封装 `MoonlightSession`（后台连接线程、H.264 NAL 通道、事件通道、输入 API）。

## 构建

仅 Windows。需要 Visual Studio 2022（MSVC）与 Ninja；`build.rs` 通过 `vswhere` 定位 `vcvars64.bat`，用 Ninja 构建 mbedTLS + enet + moonlight-common-c 静态库。

```powershell
cargo test -p mofo-moonlight
```

## 许可

本 crate 为 GPL-3.0-or-later（衍生自 moonlight-common-c）。产品整体 AGPL-3.0，二改部分保持 GPLv3。
