# oreach_engine 平台对象注册

实现位于 `engine/ffi/src/platform/`，七个符号由同一个 `oreach_engine` cdylib 导出；这里不再建立第二份 native registry 或静态库。ABI沿用 `engine/native/include/oreach_media_v1.h`，无字段改动。

1. 壳创建 UniFFI `Engine`，取得本地 `platform_token()`。
2. Windows用本进程HWND调用 `oreach_media_register_surface_v1`；Android用当前线程JNIEnv和Surface调用该函数，capture用已授权HostCaptureBridge调用 `oreach_media_register_capture_v1`。
3. 54/55/56适配器调用 acquire，持有pin到自身stop、cleanup及回调join完成。binding内的HWND/JavaVM/GlobalRef/ANativeWindow均为借用。
4. 壳销毁Surface或撤销Projection前调用unregister；返回busy表示ID已失效且已通知管理器停止，壳须等待并重试。Windows必须保持HWND直到unregister成功。
5. 壳使用 `shutdown_media()`，处理返回的结构化busy/timeout；成功后才关闭UniFFI对象。旧void shutdown会尝试相同关闭，但无法向壳报告失败，不适合作为新媒体UI的验收入口。

原生注册检查ABI精确大小、reserved=0和平台类型。Windows验证IsWindow及当前PID。Android确认Java类型，capture再调用isAuthorized；NewGlobalRef和ANativeWindow_fromSurface在注册调用内完成，跨线程只保存JavaVM。注销从JavaVM取得当前线程JNIEnv，必要时attach并在结束后detach；attach失败保留条目，允许重试。

输出句柄失败归零；acquire失败清空binding对象字段；错误详情使用调用方Buffer。不释放壳HWND，不通过JSON接收地址，不让其他Engine token释放本Engine pin。registry在有活动pin时拒绝完成关闭；停止失败时资源仍由registry/manager持有。

构建owner应用 `tests/media/manager/integration.patch`，在Android增加jni 0.21.1依赖；NDK链接android库。Windows直接链接系统user32/kernel32，不新增第三方原生依赖。Gradle、JNI调用类、壳生命周期和库打包由平台入口owner装配。
