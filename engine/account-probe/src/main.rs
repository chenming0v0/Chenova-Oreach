// SPDX-License-Identifier: AGPL-3.0-or-later

//! 账号注册/登录/设备绑定冒烟工具（云端 CI 使用）。

use mofo_account::{bind_device, login, register};

struct Args {
    server: String,
    fingerprint: Option<String>,
    user: String,
    pass: String,
    device_id: String,
}

fn parse_args() -> Result<Args, String> {
    let mut args = Args {
        server: String::new(),
        fingerprint: None,
        user: String::new(),
        pass: String::new(),
        device_id: uuid::Uuid::new_v4().simple().to_string(),
    };
    let mut iter = std::env::args().skip(1);
    while let Some(flag) = iter.next() {
        match flag.as_str() {
            "--server" => args.server = iter.next().ok_or("--server 缺少参数")?,
            "--fingerprint" => {
                args.fingerprint = Some(iter.next().ok_or("--fingerprint 缺少参数")?)
            }
            "--user" => args.user = iter.next().ok_or("--user 缺少参数")?,
            "--pass" => args.pass = iter.next().ok_or("--pass 缺少参数")?,
            "--device-id" => args.device_id = iter.next().ok_or("--device-id 缺少参数")?,
            other => return Err(format!("未知参数: {other}")),
        }
    }
    if args.server.is_empty() || args.user.is_empty() || args.pass.is_empty() {
        return Err("--server/--user/--pass 必填".to_string());
    }
    Ok(args)
}

#[tokio::main]
async fn main() {
    if let Err(error) = run().await {
        eprintln!("[account-probe] 失败: {error}");
        std::process::exit(1);
    }
}

async fn run() -> Result<(), String> {
    let args = parse_args()?;
    let session = match register(
        &args.server,
        &args.user,
        &args.pass,
        "self",
        args.fingerprint.clone(),
    )
    .await
    {
        Ok(session) => {
            println!("[account-probe] 注册并登录成功");
            session
        }
        Err(error) => {
            eprintln!("[account-probe] 注册失败（尝试登录）: {error}");
            login(
                &args.server,
                &args.user,
                &args.pass,
                "self",
                args.fingerprint.clone(),
            )
            .await
            .map_err(|error| format!("登录失败: {error}"))?
        }
    };
    bind_device(
        &session.backend_url,
        &session.token,
        &args.device_id,
        args.fingerprint,
    )
    .await
    .map_err(|error| format!("绑定设备失败: {error}"))?;
    println!("ACCOUNT OK token_len={}", session.token.len());
    Ok(())
}
