// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::{Error, Result};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::client::WebPkiServerVerifier;
use rustls::pki_types::{pem::PemObject, CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, DigitallySignedStruct, RootCertStore, SignatureScheme};
use sha2::{Digest, Sha256};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc,
};

fn fingerprint(text: &str) -> Result<[u8; 32]> {
    let compact = text.replace(':', "");
    if compact.len() != 64 || !compact.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(Error::invalid("证书指纹必须是 SHA-256 十六进制"));
    }
    let mut output = [0u8; 32];
    for (index, byte) in output.iter_mut().enumerate() {
        *byte = u8::from_str_radix(&compact[index * 2..index * 2 + 2], 16)
            .map_err(|_| Error::invalid("证书指纹无效"))?;
    }
    Ok(output)
}

fn public_roots() -> RootCertStore {
    RootCertStore {
        roots: webpki_roots::TLS_SERVER_ROOTS.to_vec(),
    }
}

#[derive(Debug)]
struct PinnedVerifier {
    pin: [u8; 32],
    rejected: Arc<AtomicBool>,
    standard: Arc<WebPkiServerVerifier>,
}

impl ServerCertVerifier for PinnedVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        intermediates: &[CertificateDer<'_>],
        server_name: &ServerName<'_>,
        ocsp_response: &[u8],
        now: UnixTime,
    ) -> std::result::Result<ServerCertVerified, rustls::Error> {
        let hash: [u8; 32] = Sha256::digest(end_entity.as_ref()).into();
        let outcome = (|| {
            if hash != self.pin {
                return Err(rustls::Error::General("certificate pin mismatch".into()));
            }
            // 精确 pin 是前置条件，CA 验证成功不能绕过 pin。自签名叶证书只在本次验证内受信任。
            let mut roots = public_roots();
            roots
                .add(end_entity.clone())
                .map_err(|_| rustls::Error::General("invalid pinned certificate".into()))?;
            let verifier = WebPkiServerVerifier::builder_with_provider(
                Arc::new(roots),
                Arc::new(rustls::crypto::ring::default_provider()),
            )
            .build()
            .map_err(|_| rustls::Error::General("invalid trust configuration".into()))?;
            verifier.verify_server_cert(end_entity, intermediates, server_name, ocsp_response, now)
        })();
        if outcome.is_err() {
            self.rejected.store(true, Ordering::Release);
        }
        outcome
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        self.standard.verify_tls12_signature(message, cert, dss)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        self.standard.verify_tls13_signature(message, cert, dss)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.standard.supported_verify_schemes()
    }
}

pub fn configure(
    certificate_pem: Option<&str>,
    pin: Option<&str>,
) -> Result<(ClientConfig, Arc<AtomicBool>)> {
    let rejected = Arc::new(AtomicBool::new(false));
    if certificate_pem.is_some() && pin.is_none() {
        return Err(Error::invalid("导入证书须同时提供已确认的指纹"));
    }
    let pin = pin.map(fingerprint).transpose()?;
    if let Some(pem) = certificate_pem {
        if pem.len() > 16384 {
            return Err(Error::invalid("证书 PEM 过大"));
        }
        let cert = CertificateDer::from_pem_slice(pem.as_bytes())
            .map_err(|_| Error::invalid("证书 PEM 无效"))?;
        let hash: [u8; 32] = Sha256::digest(cert.as_ref()).into();
        if Some(hash) != pin {
            return Err(Error::new("identity_changed", "导入证书与确认的指纹不一致"));
        }
    }
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let builder = ClientConfig::builder_with_provider(provider.clone())
        .with_safe_default_protocol_versions()
        .map_err(|_| Error::io())?;
    let config = if let Some(pin) = pin {
        let standard =
            WebPkiServerVerifier::builder_with_provider(Arc::new(public_roots()), provider)
                .build()
                .map_err(|_| Error::io())?;
        builder
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(PinnedVerifier {
                pin,
                rejected: rejected.clone(),
                standard,
            }))
            .with_no_client_auth()
    } else {
        builder
            .with_root_certificates(public_roots())
            .with_no_client_auth()
    };
    Ok((config, rejected))
}
