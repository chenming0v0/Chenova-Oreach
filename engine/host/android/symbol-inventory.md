# Sunshine Android 源码与符号清单

基线：Sunshine `738edb646494753fed1a4e4155389ae8e6e11fba`。这是逐引用源码审计清单；真实 ELF 未解析符号记录由云端 `--no-undefined` 链接与 llvm-nm/readelf 生成，目前没有编译日志或声称零链接错误的产物。

## 编译单元

`native/source-manifest.cmake` 编入上游 `nvhttp.cpp httpcommon.cpp rtsp.cpp stream.cpp crypto.cpp input.cpp network.cpp config.cpp file_handler.cpp logging.cpp globals.cpp stat_trackers.cpp`，保留 GameStream HTTP配对/HTTPS认证、applist/launch/resume/cancel、RTSP、视频包化/FEC/加密、音频包化、控制输入解密。

同时编入固定 Sunshine common-c 的 `src/RtspParser.c`；nanors 的 `rs.c deps/obl/oblas_common.c deps/obl/oblas_lite.c`。`Input.h Rtsp.h Video.h Limelight.h` 来自 Sunshine 自己的 common-c `b4ee1cea3d19e13c0b37c26585e6b1ee174effcb`，不得换成 client 使用的版本。

Android新增编译单元：`sunshine_core_adapter.cpp abi_support.cpp pairing_android.cpp platform_android.cpp apps_android.cpp config_android.cpp video_mediacodec.cpp audio_android.cpp input_android.cpp`。`main.cpp video.cpp audio.cpp process.cpp display_device.cpp confighttp.cpp system_tray.cpp` 均不编入。

## 符号归属

| 被保留核心引用的符号 | Android实现与实际行为 |
| --- | --- |
| `platf::appdata/get_host_name/get_mac_address` | platform_android.cpp；默认配置路径在prepare覆盖为私有目录，真实gethostname，MAC在Android无权限故返回空值 |
| `platf::from_sockaddr/from_sockaddr_ex` | inet_ntop，端口保持上游所需网络字节序 |
| `platf::set_thread_name/adjust_thread_priority` | pthread_setname_np、setpriority；没有提升权限时记录debug，正常优先级继续 |
| `platf::create_high_precision_timer` | CLOCK_MONOTONIC + clock_nanosleep绝对期限 |
| `platf::send/send_batch` | sendmsg，按每包独立数据报发送，保持header/payload与FEC块布局 |
| `platf::enable_socket_qos` | IP_TOS/IPV6_TCLASS可选设置，失败返回无QoS guard，析构恢复原值 |
| `platf::streaming_will_start/streaming_will_stop` | HostActive事件、peer_closed统一停止 |
| `platf::input/freeInput/allocate_client_input_context` | input_android.cpp，虚拟光标状态与借用bridge；析构释放当前输入 |
| `platf::move_mouse`两重载、`abs_mouse/button_mouse/scroll/hscroll` | JNI语义事件，绝对坐标到真实捕获区域；仅左键触摸 |
| `platf::keyboard_update/unicode` | ESC/LWIN系统动作、受限UTF8文本替换，其余明确unsupported |
| `platf::touch_update/pen_update` | 单指实现内部存在但不发布共享pen/touch位；pen报告unsupported |
| `platf::alloc_gamepad/rebind_gamepad` | 返回-1，不创建虚拟手柄 |
| `platf::free_gamepad/gamepad_update/gamepad_touch/gamepad_motion/gamepad_battery` | 明确报告unsupported；config.controller=false且supported_gamepads为空 |
| `platf::get_capabilities/supported_gamepads` | 0扩展位/空手柄清单，与受限Android能力一致 |
| `video::capture/probe_encoders/reset_encoder_probe_results/probed_codec_modes` | video_mediacodec.cpp；真实已configure的Java编码器，owned packet_raw_generic接入mail::video_packets |
| `video::active_hevc_mode/active_av1_mode`、四个probe能力变量 | HEVC/AV1=disabled(1)，参考帧失效/444/HDR=false，仅h264=true |
| `audio::stream_configs/capture` | audio_android.cpp；上游Opus表保留类型约定，SDP只宣告stereo，真实PCM或明确muted零PCM接入mail::audio_packets |
| `proc::proc.* / proc::refresh` | Android条件宏指向AndroidApps；单一已授权Android Screen，不执行外部命令 |
| `display_device::configure_display/revert_configuration` | prepare_display检查授权和720p30/stereo模式；revert_display核验授权，不改变系统显示模式 |
| `virtualhid::get_input_context` | Android分支release_input；无virtualhid库或Linux输入设备依赖 |
| `system_tray::*` | SUNSHINE_TRAY=0；状态由回调和前台通知实现 |
| `lifetime::debug_trap` | Android report session_hang；仍等待join，不强退整个App |
| `logging::setup_av_logging/setup_libdisplaydevice_logging` | 原有`__ANDROID__`分支不调用；不需要FFmpeg日志/display库定义 |
| `rtsp_stream::android_reset_server` | 补丁定义；join全部HTTP/RTSP/session后重建Asio server |
| `stream::android_start_broadcast/android_stop_broadcast` | 补丁定义；持safe::shared_t::ptr_t引用使prepare真实绑定UDP；按其move赋值释放 |
| `ThreadPool::android_clear_joined` | 补丁定义；join后清空延迟任务，捕获对象在锁外析构 |

## 补丁文件

`third_party/media/patches/sunshine-android/series` 仅包含 `0001-android-platform-lifecycle.patch`。7个目标：

- nvhttp.cpp：Android apps/display hooks，pair.prepare身份gate，支持在途取消，绑定就绪回调，重启清理pairing缓存，未配对首次启动也保存UUID，拒绝appid=0绕过。
- httpcommon.cpp：Android不包含桌面process头。
- rtsp.cpp：停止后重建server，真实listener_ready，拒绝额外session/非H264 SDR720p30/stereo参数，SDP限制双声道。
- stream.cpp：Android平台hooks，prepare持有真实UDP广播引用，Android控制线程等待显式shutdown，session hang向管理器报告。
- input.cpp：Android释放输入hook、移除桌面鼠标抖动workaround、停止后清空跨会话按键状态。
- thread_pool.h：Android原子continue状态与join后清理入口。
- logging.cpp：Android logcat遵守severity过滤、移除本会话sink，避免重启重复sink和debug输入/PIN泄露。

协议算法未重写；非Android分支保留原桌面实现。`stage_upstream.py` 对被补丁覆盖文件核验归一化LF SHA256、复制到构建目录并精确应用补丁，不调用Git，不改原始checkout。整个源码归档SHA验证由07的依赖锁负责。

## 依赖与ELF审计

固定依赖：ENet `98dbb897ac4a7208038e0782cddedf89dcf0723a`；nanors `a9b1636f9c98dbfdd0daeaf6982ccd24d1c30f29`；Simple-Web-Server `546895a93a29062bb178367b46c7afb72da9881e`（已读取固定server_http.hpp确认start(callback)签名）；OpenSSL `c1eeb9406b6142148f267594197d853403d10208`；Opus `22244de5a79bd1d6d623c32e72bf1954b56235be`；curl `11b991232fbcaa88e2b1faecac224416b0001e35`；nlohmann-json `9cca280a4d0ccf0c08f47a99aa71d1b0e52f8d03`；FFmpeg头 `946fcce07b6dcd0331c8cc609192aeff5e1924f8`。

Boost要求1.92（log/log_setup/filesystem/thread/chrono/atomic/date_time及头），其Android静态PIC打包和下载锁由07提供。FFmpeg需要匹配版本的已配置公共头（avcodec/avutil/swscale，含生成的avconfig.h）；本目标未引用桌面FFmpeg编码函数。无需链接桌面采集、VAAPI、X11、libdisplaydevice、virtualhid。

预期DT_NEEDED只有Android系统库与统一libc++_shared.so。云端保存`llvm-nm -D --defined-only`和`llvm-readelf -d/-l`；只允许10个公共host入口及版本节点，不能导出enet_*/OPENSSL_*/EVP_*/SSL_*。系统未定义动态符号是正常导入；链接期`--no-undefined`负责发现漏掉的平台定义。CMake明确要求ENet/Opus静态归档，OpenSSL/Boost使用static选项，curl及全部传递依赖也须static PIC，并由ELF审计拒绝意外共享库。
