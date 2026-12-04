// SPDX-License-Identifier: AGPL-3.0-only
use crate::ffi::failure;
use oreach_media_api::*;
use rand_core::{OsRng, RngCore};
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;
static IDENTITY_LOCK: Mutex<()> = Mutex::new(());
fn random_hex(bytes: usize) -> MediaResult<String> {
    let mut data = Zeroizing::new(vec![0; bytes]);
    OsRng
        .try_fill_bytes(&mut data)
        .map_err(|_| failure(MediaErrorCode::Io, MediaStage::Pairing, "系统随机源不可用"))?;
    Ok(data.iter().map(|b| format!("{b:02x}")).collect())
}
pub(crate) fn unique_id(store: &dyn PairingSecretStore) -> MediaResult<String> {
    let _lock = IDENTITY_LOCK.lock().map_err(|_| {
        failure(
            MediaErrorCode::Internal,
            MediaStage::Pairing,
            "身份存储锁失效",
        )
    })?;
    let key = "gamestream/v1/local/client_unique_id";
    if let Some(value) = store.read(key)? {
        let id = std::str::from_utf8(&value).map_err(|_| {
            failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "已存唯一标识编码错误",
            )
        })?;
        if id.len() != 16 || !id.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "已存唯一标识格式错误",
            ));
        }
        return Ok(id.into());
    }
    let id = random_hex(8)?;
    store.write(key, id.as_bytes())?;
    Ok(id)
}
pub(crate) fn request(context: &MediaContext, unique_id: String) -> MediaResult<NativePairRequest> {
    let mut random = [0; 4];
    OsRng
        .try_fill_bytes(&mut random)
        .map_err(|_| failure(MediaErrorCode::Io, MediaStage::Pairing, "系统随机源不可用"))?;
    // 拒绝采样避免四位 PIN 的模偏差。
    let mut value = u32::from_le_bytes(random);
    while value >= u32::MAX - u32::MAX % 10000 {
        OsRng
            .try_fill_bytes(&mut random)
            .map_err(|_| failure(MediaErrorCode::Io, MediaStage::Pairing, "系统随机源不可用"))?;
        value = u32::from_le_bytes(random);
    }
    Ok(NativePairRequest {
        schema_version: SchemaVersion,
        attempt: AttemptKey {
            media_id: context.media_id,
            generation: context.generation,
            attempt_id: random_hex(16)?,
        },
        client_unique_id: unique_id,
        client_name: "Oreach".into(),
        pin: SecretPin::new(format!("{:04}", value % 10000))?,
    })
}
pub(crate) fn message(
    context: &MediaContext,
    attempt: &AttemptKey,
    payload: PairingPayload,
) -> PairingMessage {
    PairingMessage {
        schema_version: SchemaVersion,
        session_id: context.session_id.clone(),
        media_id: context.wire_media_id,
        generation: context.generation,
        attempt_id: attempt.attempt_id.clone(),
        payload,
    }
}
pub(crate) async fn arm(
    control: &dyn PairingControl,
    lease: Arc<SessionLease>,
    context: &MediaContext,
    request: &NativePairRequest,
    cancellation: Arc<dyn Cancellation>,
) -> MediaResult<()> {
    lease.validate()?;
    request.attempt.validate()?;
    let prepare = PairPrepare {
        client_unique_id: request.client_unique_id.clone(),
        client_name: request.client_name.clone(),
        pin: request.pin.clone(),
    };
    prepare.validate()?;
    control
        .send(
            lease.clone(),
            message(
                context,
                &request.attempt,
                PairingPayload::Prepare { request: prepare },
            ),
        )
        .await?;
    let response = control
        .recv(
            lease.clone(),
            context.clone(),
            request.attempt.attempt_id.clone(),
            cancellation,
        )
        .await?;
    response.validate_for(&lease, context, &request.attempt.attempt_id)?;
    match response.payload {
        PairingPayload::Armed {} => Ok(()),
        PairingPayload::Cancel { .. } => Err(failure(
            MediaErrorCode::PairingCancelled,
            MediaStage::Pairing,
            "host取消了本次配对",
        )),
        _ => Err(failure(
            MediaErrorCode::InvalidState,
            MediaStage::Pairing,
            "配对必须先收到armed",
        )),
    }
}
pub(crate) fn select(offer: &AppSelection, apps: ListAppsResponse) -> MediaResult<Application> {
    let mut matches = apps.apps.into_iter().filter(|app| {
        app.app_name == offer.app_name && offer.app_id.is_none_or(|id| app.app_id == id)
    });
    let app = matches.next().ok_or_else(|| {
        failure(
            MediaErrorCode::AppNotFound,
            MediaStage::AppList,
            "真实应用列表中没有offer指定应用",
        )
    })?;
    if app.app_id == 0 || matches.next().is_some() {
        return Err(failure(
            MediaErrorCode::AppNotFound,
            MediaStage::AppList,
            "offer应用匹配不唯一或ID无效",
        ));
    }
    Ok(app)
}
