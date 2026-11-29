// SPDX-License-Identifier: AGPL-3.0-or-later

//! 调试用配对 CLI：`cargo run -p mofo-pairing --example pair_cli -- <host> <pin>`

use mofo_pairing::{pair, ClientIdentity, PairOptions};

fn main() {
    let mut args = std::env::args().skip(1);
    let host = args.next().unwrap_or_else(|| "127.0.0.1".to_string());
    let pin = args.next().unwrap_or_else(|| "1234".to_string());

    let identity = ClientIdentity::generate().expect("生成客户端身份失败");
    println!("客户端证书指纹: {}", identity.fingerprint_hex());

    let options = PairOptions::new(host, pin);
    match pair(&identity, &options) {
        Ok(paired) => {
            println!("PAIRED https_port={}", paired.https_port);
            println!("server_version={}", paired.server_version);
        }
        Err(error) => {
            eprintln!("PAIR_FAILED: {error}");
            std::process::exit(1);
        }
    }
}
