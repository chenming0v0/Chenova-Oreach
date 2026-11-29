// SPDX-License-Identifier: AGPL-3.0-or-later

//! GameStream 响应是扁平 XML，这里用轻量字符串解析，避免重型依赖。

/// 解析 `<root status_code="200">` 的状态码。
pub fn status_code(xml: &str) -> Option<u16> {
    let start = xml.find("<root")?;
    let rest = &xml[start..];
    let attr = rest.find("status_code=\"")? + "status_code=\"".len();
    let tail = &rest[attr..];
    let end = tail.find('"')?;
    tail[..end].parse().ok()
}

/// 取第一个 `<tag>...</tag>` 的文本内容。
pub fn value(xml: &str, tag: &str) -> Option<String> {
    let open = format!("<{tag}>");
    let close = format!("</{tag}>");
    let start = xml.find(&open)? + open.len();
    let end = xml[start..].find(&close)? + start;
    Some(unescape(&xml[start..end]))
}

/// 取 `<tag>` 的十六进制内容并解码。
pub fn value_hex(xml: &str, tag: &str) -> Option<Vec<u8>> {
    value(xml, tag).and_then(|text| hex::decode(text.trim()).ok())
}

/// 取所有 `<tag>...</tag>` 的内容块。
pub fn blocks<'a>(xml: &'a str, tag: &str) -> Vec<&'a str> {
    let open = format!("<{tag}>");
    let close = format!("</{tag}>");
    let mut result = Vec::new();
    let mut cursor = 0usize;
    while let Some(found) = xml[cursor..].find(&open) {
        let start = cursor + found + open.len();
        if let Some(end_found) = xml[start..].find(&close) {
            let end = start + end_found;
            result.push(&xml[start..end]);
            cursor = end + close.len();
        } else {
            break;
        }
    }
    result
}

/// 解析 XML 文本实体。
pub fn unescape(text: &str) -> String {
    text.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_pair_response() {
        let xml = r#"<?xml version="1.0"?><root status_code="200"><paired>1</paired><plaincert>414243</plaincert></root>"#;
        assert_eq!(status_code(xml), Some(200));
        assert_eq!(value(xml, "paired").as_deref(), Some("1"));
        assert_eq!(value_hex(xml, "plaincert").unwrap(), b"ABC");
    }

    #[test]
    fn parse_app_list() {
        let xml = r#"<root status_code="200"><App><AppTitle>Desktop &amp; Apps</AppTitle><ID>2</ID></App></root>"#;
        let apps = blocks(xml, "App");
        assert_eq!(apps.len(), 1);
        assert_eq!(
            value(apps[0], "AppTitle").as_deref(),
            Some("Desktop & Apps")
        );
        assert_eq!(value(apps[0], "ID").as_deref(), Some("2"));
    }
}
