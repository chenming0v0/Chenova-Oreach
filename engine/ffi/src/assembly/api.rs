// SPDX-License-Identifier: AGPL-3.0-only
use super::{error, PlatformMediaSecrets};
use crate::{Engine, EngineError};
use oreach_media_api::MediaErrorCode as Code;
use std::sync::Arc;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlatformMediaRole {
    Host,
    Client,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum MediaAuthorizationPhase {
    Connecting,
    Listening,
    Preparing,
    Ready,
    Stopping,
    Cancelled,
    Failed,
}
#[derive(Clone, Debug, uniffi::Record)]
pub struct MediaAuthorizationView {
    pub authorization_id: u64,
    pub role: PlatformMediaRole,
    pub phase: MediaAuthorizationPhase,
    pub invitation: Option<String>,
    pub session_id: Option<String>,
    pub peer_device_id: Option<String>,
    pub generation: u64,
    pub packet_size: u32,
    pub failure: Option<String>,
}
#[cfg(windows)]
impl Engine {
    pub(crate) fn windows_assembly(&self) -> Result<Arc<super::WindowsAssembly>, EngineError> {
        self.assembly
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| error(Code::Unsupported, "Windows媒体组件尚未配置"))
    }
}
#[uniffi::export]
impl Engine {
    /// 参数只来自本机可信安装配置；普通request无对应操作。
    pub fn configure_platform_windows(
        &self,
        install_root: String,
        private_data: String,
        engine_library: String,
        secrets: Box<dyn PlatformMediaSecrets>,
    ) -> Result<(), EngineError> {
        #[cfg(windows)]
        {
            let mut slot = self.assembly.lock().unwrap();
            if slot.is_some() {
                return Err(error(Code::Busy, "Windows媒体组件已经配置"));
            }
            *slot = Some(super::WindowsAssembly::new(
                self.media.clone(),
                self.platform.token(),
                install_root,
                private_data,
                engine_library,
                secrets,
            )?);
            Ok(())
        }
        #[cfg(not(windows))]
        {
            let _ = (install_root, private_data, engine_library, secrets);
            Err(error(Code::Unsupported, "当前平台不支持Windows媒体入口"))
        }
    }
    pub fn media_authorization_start(
        self: Arc<Self>,
        role: PlatformMediaRole,
        expected_peer_key: String,
        user_confirmed: bool,
        invitation: Option<String>,
        advertise_ip: Option<String>,
    ) -> Result<u64, EngineError> {
        #[cfg(windows)]
        {
            use super::authorization::peer;
            use oreach_core::media::MediaConnectCancel;
            use std::{
                net::{IpAddr, SocketAddr},
                time::Duration,
            };
            let expected = peer(&expected_peer_key, user_confirmed)?;
            let assembly = self.windows_assembly()?;
            match role {
                PlatformMediaRole::Host => {
                    if invitation.is_some() {
                        return Err(error(Code::InvalidInput, "被控端应创建新的邀请"));
                    }
                    let advertise = advertise_ip
                        .map(|v| {
                            v.parse::<IpAddr>()
                                .map_err(|_| error(Code::InvalidInput, "本机通告地址格式错误"))
                        })
                        .transpose()?;
                    let bind: SocketAddr = if advertise.is_some_and(|v| v.is_ipv6()) {
                        "[::]:0"
                    } else {
                        "0.0.0.0:0"
                    }
                    .parse()
                    .unwrap();
                    assembly.begin(role, move |job| {
                        let mut listener = self.create_media_invitation(
                            bind,
                            advertise,
                            expected,
                            user_confirmed,
                        )?;
                        job.add_cancel(listener.cancel_handle());
                        job.check()?;
                        let mut view = job.view.lock().unwrap();
                        view.invitation = Some(listener.invite()?);
                        view.phase = MediaAuthorizationPhase::Listening;
                        drop(view);
                        Ok(listener.accept(Duration::from_secs(60))?)
                    })
                }
                PlatformMediaRole::Client => {
                    if advertise_ip.is_some() {
                        return Err(error(Code::InvalidInput, "控制端无需本机通告地址"));
                    }
                    let invite = zeroize::Zeroizing::new(
                        invitation
                            .filter(|v| !v.is_empty() && v.len() <= 65536)
                            .ok_or_else(|| error(Code::InvalidInput, "请填写对方提供的媒体邀请"))?,
                    );
                    assembly.begin(role, move |job| {
                        let cancel = MediaConnectCancel::default();
                        job.add_cancel(cancel.clone());
                        job.check()?;
                        self.connect_media_invitation(
                            &invite,
                            expected,
                            user_confirmed,
                            cancel,
                            Duration::from_secs(60),
                        )
                    })
                }
            }
        }
        #[cfg(not(windows))]
        {
            let _ = (
                role,
                expected_peer_key,
                user_confirmed,
                invitation,
                advertise_ip,
            );
            Err(error(Code::Unsupported, "当前平台未装配此媒体入口"))
        }
    }
    pub fn media_authorization_status(
        &self,
        authorization_id: u64,
    ) -> Result<MediaAuthorizationView, EngineError> {
        #[cfg(windows)]
        {
            Ok(self
                .windows_assembly()?
                .current(authorization_id)?
                .view
                .lock()
                .unwrap()
                .clone())
        }
        #[cfg(not(windows))]
        {
            let _ = authorization_id;
            Err(error(Code::Unsupported, "当前平台未装配此媒体入口"))
        }
    }
    pub fn media_authorization_cancel(&self, authorization_id: u64) -> Result<(), EngineError> {
        #[cfg(windows)]
        {
            self.windows_assembly()?.cancel(authorization_id)
        }
        #[cfg(not(windows))]
        {
            let _ = authorization_id;
            Err(error(Code::Unsupported, "当前平台未装配此媒体入口"))
        }
    }
    /// 等待授权线程、控制读者与路由join；busy保留同一编号供重试。
    pub fn media_authorization_release(&self, authorization_id: u64) -> Result<(), EngineError> {
        #[cfg(windows)]
        {
            self.windows_assembly()?.release(authorization_id)
        }
        #[cfg(not(windows))]
        {
            let _ = authorization_id;
            Err(error(Code::Unsupported, "当前平台未装配此媒体入口"))
        }
    }
    pub fn media_start_authorized(
        &self,
        authorization_id: u64,
        options: String,
        surface_id: Option<u64>,
    ) -> Result<String, EngineError> {
        #[cfg(windows)]
        {
            use oreach_media_api::*;
            let assembly = self.windows_assembly()?;
            let job = assembly.current(authorization_id)?;
            let mut started = job
                .start
                .try_lock()
                .map_err(|_| error(Code::Busy, "媒体开始请求仍在交接"))?;
            job.check()?;
            if started.is_some() {
                return Err(error(Code::Busy, "本次授权已经启动媒体"));
            }
            if let Some(control) = &job.control {
                control.validate(self)?;
            }
            let view = job.view.lock().unwrap().clone();
            if view.phase != MediaAuthorizationPhase::Ready {
                return Err(error(Code::InvalidState, "媒体授权尚未就绪"));
            }
            if options.len() > 65536 {
                return Err(error(Code::InvalidInput, "媒体选项过长"));
            }
            let session_id = view
                .session_id
                .ok_or_else(|| error(Code::Unauthorized, "媒体授权缺少会话关联"))?;
            let generation = Generation(
                std::num::NonZeroU64::new(view.generation)
                    .ok_or_else(|| error(Code::Unauthorized, "媒体世代无效"))?,
            );
            let (operation, payload) = match view.role {
                PlatformMediaRole::Host => {
                    if surface_id.is_some() {
                        return Err(error(Code::InvalidInput, "被控端无需画面窗口"));
                    }
                    let options: HostOptions = serde_json::from_str(&options)
                        .map_err(|_| error(Code::InvalidInput, "被控选项格式错误"))?;
                    assembly.validate_host_display(authorization_id, &options.display_id)?;
                    (
                        "media.host.prepare",
                        serde_json::to_string(&HostPrepareRequest {
                            schema_version: SchemaVersion,
                            session_id,
                            generation,
                            options,
                        }),
                    )
                }
                PlatformMediaRole::Client => {
                    let mut options: StreamOptions = serde_json::from_str(&options)
                        .map_err(|_| error(Code::InvalidInput, "画面选项格式错误"))?;
                    options.packet_size = view.packet_size;
                    let surface_id = SurfaceId(
                        surface_id
                            .and_then(std::num::NonZeroU64::new)
                            .ok_or_else(|| error(Code::InvalidInput, "画面窗口尚未登记"))?,
                    );
                    (
                        "media.client.start",
                        serde_json::to_string(&ClientStartRequest {
                            schema_version: SchemaVersion,
                            session_id,
                            generation,
                            offer: self.media.received_offer()?,
                            surface_id,
                            options,
                        }),
                    )
                }
            };
            let accepted = self.media.request(
                operation,
                &payload.map_err(|_| error(Code::Internal, "媒体请求编码失败"))?,
            )?;
            // 原样返回真实OperationAccepted，并保留ID，取消或壳丢失返回值仍能回收。
            *started = Some(
                serde_json::from_str(&accepted)
                    .map_err(|_| error(Code::Internal, "媒体操作响应无效"))?,
            );
            if job.check().is_err() {
                assembly.cancel(authorization_id)?;
            }
            Ok(accepted)
        }
        #[cfg(not(windows))]
        {
            let _ = (authorization_id, options, surface_id);
            Err(error(Code::Unsupported, "当前平台未装配此媒体入口"))
        }
    }
    pub fn media_set_volume(
        &self,
        authorization_id: u64,
        media_id: u64,
        generation: u64,
        percent: i32,
    ) -> Result<(), EngineError> {
        #[cfg(windows)]
        {
            self.windows_assembly()?.set_client_volume(
                authorization_id,
                media_id,
                generation,
                percent,
            )
        }
        #[cfg(not(windows))]
        {
            let _ = (authorization_id, media_id, generation, percent);
            Err(error(Code::Unsupported, "当前平台未装配 Windows 音量控制"))
        }
    }
    pub fn media_virtual_display_start(
        &self,
        authorization_id: u64,
        width: u32,
        height: u32,
        hz: u32,
    ) -> Result<String, EngineError> {
        #[cfg(windows)]
        {
            self.windows_assembly()?
                .start_virtual_display(authorization_id, width, height, hz)
        }
        #[cfg(not(windows))]
        {
            let _ = (authorization_id, width, height, hz);
            Err(error(Code::Unsupported, "当前平台未装配 Windows 副屏"))
        }
    }
    pub fn media_virtual_display_driver_install(
        &self,
        user_confirmed: bool,
    ) -> Result<(), EngineError> {
        #[cfg(windows)]
        {
            self.windows_assembly()?
                .install_virtual_display_driver(user_confirmed)
        }
        #[cfg(not(windows))]
        {
            let _ = user_confirmed;
            Err(error(
                Code::Unsupported,
                "当前平台未装配 Windows 副屏驱动管理",
            ))
        }
    }
    pub fn media_super_screen_available(&self) -> bool {
        #[cfg(windows)]
        {
            self.windows_assembly()
                .is_ok_and(|assembly| assembly.super_screen_available())
        }
        #[cfg(not(windows))]
        {
            false
        }
    }
    pub fn media_virtual_display_assets_available(&self) -> bool {
        #[cfg(windows)]
        {
            self.windows_assembly()
                .is_ok_and(|assembly| assembly.virtual_display_assets_available())
        }
        #[cfg(not(windows))]
        {
            false
        }
    }
    pub fn media_super_screen_start_headless(
        &self,
        authorization_id: u64,
    ) -> Result<String, EngineError> {
        #[cfg(windows)]
        {
            self.windows_assembly()?
                .start_headless_super_screen(authorization_id)
        }
        #[cfg(not(windows))]
        {
            let _ = authorization_id;
            Err(error(Code::Unsupported, "当前平台未装配 Windows 超级屏"))
        }
    }
    pub fn media_virtual_display_driver_uninstall(
        &self,
        user_confirmed: bool,
    ) -> Result<(), EngineError> {
        #[cfg(windows)]
        {
            self.windows_assembly()?
                .uninstall_virtual_display_driver(user_confirmed)
        }
        #[cfg(not(windows))]
        {
            let _ = user_confirmed;
            Err(error(
                Code::Unsupported,
                "当前平台未装配 Windows 副屏驱动管理",
            ))
        }
    }
}
