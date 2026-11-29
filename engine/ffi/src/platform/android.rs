// SPDX-License-Identifier: AGPL-3.0-only
use super::*;
use jni::sys::{jobject, JNIEnv, JavaVM, JNI_EDETACHED, JNI_OK, JNI_VERSION_1_6};
#[link(name = "android")]
extern "C" {
    fn ANativeWindow_fromSurface(env: *mut JNIEnv, surface: jobject) -> *mut c_void;
    fn ANativeWindow_release(window: *mut c_void);
}
pub(super) unsafe fn register(r: &native::PlatformRegistration) -> Result<Object, MediaError> {
    if !matches!(
        r.kind,
        native::PLATFORM_ANDROID_SURFACE | native::PLATFORM_ANDROID_CAPTURE
    ) || r.jni_env.is_null()
        || r.java_object.is_null()
        || !r.native_object.is_null()
    {
        return Err(error(
            MediaErrorCode::InvalidInput,
            "Android登记需要当前线程JNIEnv及Java对象",
        ));
    }
    let env = r.jni_env as *mut JNIEnv;
    let table = &**env;
    let mut vm = std::ptr::null_mut();
    if table.GetJavaVM.unwrap()(env, &mut vm) != JNI_OK || vm.is_null() {
        return Err(error(MediaErrorCode::NativeFailure, "无法获取JavaVM"));
    }
    // 固定平台类型，capture只登记已经获得Projection授权的桥。
    let name = if r.kind == native::PLATFORM_ANDROID_SURFACE {
        c"android/view/Surface"
    } else {
        c"io/github/chenming0v0/oreach/android/media/host/HostCaptureBridge"
    };
    let class = table.FindClass.unwrap()(env, name.as_ptr());
    if class.is_null() {
        table.ExceptionClear.unwrap()(env);
        return Err(error(MediaErrorCode::InvalidInput, "无法加载平台注册类型"));
    }
    let valid = table.IsInstanceOf.unwrap()(env, r.java_object as jobject, class) != 0;
    if !valid {
        table.DeleteLocalRef.unwrap()(env, class);
        return Err(error(
            MediaErrorCode::InvalidInput,
            "Java对象与平台注册类型不符",
        ));
    }
    if r.kind == native::PLATFORM_ANDROID_CAPTURE {
        let method =
            table.GetMethodID.unwrap()(env, class, c"isAuthorized".as_ptr(), c"()Z".as_ptr());
        if method.is_null() {
            table.ExceptionClear.unwrap()(env);
            table.DeleteLocalRef.unwrap()(env, class);
            return Err(error(
                MediaErrorCode::PermissionRequired,
                "capture桥缺少授权状态",
            ));
        }
        let authorized = table.CallBooleanMethodA.unwrap()(
            env,
            r.java_object as jobject,
            method,
            std::ptr::null(),
        );
        let exception = table.ExceptionCheck.unwrap()(env) != 0;
        if exception {
            table.ExceptionClear.unwrap()(env);
        }
        if authorized == 0 || exception {
            table.DeleteLocalRef.unwrap()(env, class);
            return Err(error(
                MediaErrorCode::PermissionRequired,
                "录屏授权尚未完成或已撤销",
            ));
        }
    }
    table.DeleteLocalRef.unwrap()(env, class);
    let global = table.NewGlobalRef.unwrap()(env, r.java_object as jobject);
    if global.is_null() {
        if table.ExceptionCheck.unwrap()(env) != 0 {
            table.ExceptionClear.unwrap()(env);
        }
        return Err(error(MediaErrorCode::NativeFailure, "创建GlobalRef失败"));
    }
    let native = if r.kind == native::PLATFORM_ANDROID_SURFACE {
        ANativeWindow_fromSurface(env, global)
    } else {
        std::ptr::null_mut()
    };
    if r.kind == native::PLATFORM_ANDROID_SURFACE && native.is_null() {
        table.DeleteGlobalRef.unwrap()(env, global);
        if table.ExceptionCheck.unwrap()(env) != 0 {
            table.ExceptionClear.unwrap()(env);
        }
        return Err(error(MediaErrorCode::StaleHandle, "Surface已不可用"));
    }
    Ok(Object {
        kind: r.kind,
        native: native as usize,
        vm: vm as usize,
        global: global as usize,
        released: std::sync::Mutex::new(false),
    })
}
pub(super) unsafe fn release(object: &Object) -> Result<(), MediaError> {
    let vm = object.vm as *mut JavaVM;
    let mut env: *mut c_void = std::ptr::null_mut();
    let status = (**vm).GetEnv.unwrap()(vm, &mut env, JNI_VERSION_1_6);
    let attached = status == JNI_EDETACHED;
    if attached && (**vm).AttachCurrentThread.unwrap()(vm, &mut env, std::ptr::null_mut()) != JNI_OK
    {
        return Err(error(
            MediaErrorCode::Busy,
            "JavaVM attach失败，引用保留供重试",
        ));
    }
    if !attached && status != JNI_OK {
        return Err(error(
            MediaErrorCode::Busy,
            "JavaVM attach失败，引用保留供重试",
        ));
    }
    if object.native != 0 {
        ANativeWindow_release(object.native as *mut c_void);
    }
    let env = env as *mut JNIEnv;
    (**env).DeleteGlobalRef.unwrap()(env, object.global as jobject);
    if attached {
        (**vm).DetachCurrentThread.unwrap()(vm);
    }
    Ok(())
}

/// 借用已pin的真实Projection桥查询系统编码能力，不从通用JSON接受能力声明。
pub(super) unsafe fn capture_capabilities(
    binding: &native::PlatformBinding,
) -> Result<oreach_media_api::RoleCapabilities, MediaError> {
    use jni::objects::{JObject, JString};
    let vm = jni::JavaVM::from_raw(binding.java_vm as *mut JavaVM)
        .map_err(|_| error(MediaErrorCode::NativeFailure, "JavaVM无效"))?;
    let mut env = vm
        .attach_current_thread()
        .map_err(|_| error(MediaErrorCode::Busy, "无法attach采集能力查询线程"))?;
    let object = JObject::from_raw(binding.java_global_ref as jobject);
    let result = env
        .call_method(
            &object,
            "capabilitiesForPreparation",
            "()Ljava/lang/String;",
            &[],
        )
        .and_then(|v| v.l());
    let value = match result {
        Ok(value) if !value.is_null() => value,
        _ => {
            let _ = env.exception_clear();
            return Err(error(
                MediaErrorCode::CaptureUnavailable,
                "录屏授权或H264编码能力不可用",
            ));
        }
    };
    let value = JString::from(value);
    let text: String = env
        .get_string(&value)
        .map_err(|_| error(MediaErrorCode::NativeFailure, "采集能力不是字符串"))?
        .into();
    env.delete_local_ref(value)
        .map_err(|_| error(MediaErrorCode::NativeFailure, "采集能力引用释放失败"))?;
    serde_json::from_str(&text)
        .map_err(|_| error(MediaErrorCode::NativeFailure, "采集能力不符合媒体合同"))
}
