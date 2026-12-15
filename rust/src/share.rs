//! Link formats accepted by mobile profile imports. Desktop tunnels keep their declared types.
use crate::hysteria;
use percent_encoding::percent_decode_str;
use serde_json::{json, Value};
use url::{Host, Url};

pub fn config(input: &str) -> Result<Value, &'static str> {
    let input = input.trim();
    if input.len() > 65536 || input.chars().any(char::is_control) {
        return Err("Invalid VPN link");
    }
    let uri = Url::parse(input).map_err(|_| "Invalid VPN link")?;
    let scheme = uri.scheme();
    if !matches!(scheme, "vless" | "trojan") {
        return hysteria::config(input);
    }
    if !matches!(uri.path(), "" | "/") || uri.password().is_some() {
        return Err("Unexpected path or user info");
    }
    let host =
        match Host::parse(uri.host_str().ok_or("Missing server")?).map_err(|_| "Invalid server")? {
            Host::Domain(domain) => domain,
            Host::Ipv4(address) => address.to_string(),
            Host::Ipv6(address) => address.to_string(),
        };
    let port = uri.port().unwrap_or(443);
    let auth = percent_decode_str(uri.username())
        .decode_utf8()
        .map_err(|_| "Invalid credential encoding")?;
    if port == 0 || auth.is_empty() || auth.chars().any(char::is_control) {
        return Err("Invalid endpoint or missing credential");
    }
    let mut node = json!({"type":scheme, "tag":"VPN", "server":host, "server_port":port});
    if scheme == "vless" {
        if auth.len() != 36
            || !auth.bytes().enumerate().all(|(i, b)| match i {
                8 | 13 | 18 | 23 => b == b'-',
                _ => b.is_ascii_hexdigit(),
            })
        {
            return Err("Invalid VLESS UUID");
        }
        node["uuid"] = json!(auth);
    } else {
        node["password"] = json!(auth);
    }

    let mut tls = json!({"enabled":true});
    let mut secured = scheme == "trojan";
    for (key, value) in uri.query_pairs() {
        match (key.as_ref(), value.as_ref()) {
            ("security", "tls") => secured = true,
            ("type", "tcp" | "raw") | ("headerType", "none") => {}
            ("encryption", "none") if scheme == "vless" => {}
            ("sni" | "fp" | "alpn" | "flow" | "headerType", "") => {}
            ("sni", name) => tls["server_name"] = json!(name),
            ("fp", "none") => {}
            ("fp", fp) => tls["utls"] = json!({"enabled":true, "fingerprint":fp}),
            ("alpn", alpn) => {
                let protocols: Vec<_> = alpn.split(',').map(str::trim).collect();
                if protocols.iter().any(|p| p.is_empty() || p.len() > 255) {
                    return Err("Invalid ALPN list");
                }
                tls["alpn"] = json!(protocols);
            }
            ("allowInsecure" | "insecure", "0" | "false") => {}
            ("flow", "xtls-rprx-vision") if scheme == "vless" => node["flow"] = json!(value),
            _ => return Err("Unsupported parameter. Use TCP with TLS and a trusted certificate"),
        }
    }
    if !secured {
        return Err("VLESS requires TLS");
    }
    node["tls"] = tls;
    Ok(hysteria::with_tun(node))
}

#[cfg(test)]
mod tests {
    use super::*;
    const VLESS: &str = "vless://c5f020e7-821d-4c93-b4b2-909cbd70a913@vpn.example.org:8443";
    #[test]
    fn imports_panel_tls_links() {
        let c = config(&format!("{VLESS}?security=tls&encryption=none&fp=chrome&sni=vpn.example.org&type=tcp&alpn=http%2F1.1#Name")).unwrap();
        let node = &c["outbounds"][0];
        assert_eq!(node["type"], "vless");
        assert_eq!(node["server_port"], 8443);
        assert!(node["uuid"].is_string());
        assert_eq!(node["tls"]["utls"]["fingerprint"], "chrome");
        assert_eq!(node["tls"]["alpn"][0], "http/1.1");
        assert_eq!(c["route"]["final"], "VPN");
        assert_eq!(c["dns"]["servers"][1]["detour"], "VPN");
        let tr = config("trojan://a%40b@vpn.example.org:443?security=tls&type=tcp").unwrap();
        assert_eq!(tr["outbounds"][0]["password"], "a@b");
        assert!(config("hy2://pass@vpn.example.org").is_ok());
    }
    #[test]
    fn never_downgrade_transport_or_tls() {
        for args in [
            "",
            "security=none",
            "security=reality",
            "security=tls&allowInsecure=1",
            "security=tls&type=ws",
            "security=tls&encryption=unsupported",
        ] {
            assert!(config(&format!("{VLESS}?{args}")).is_err());
        }
        assert!(config("vless://bad@vpn.example.org?security=tls").is_err());
        assert!(config("trojan://pass@vpn.example.org?security=none").is_err());
        assert!(hysteria::config(&format!("{VLESS}?security=tls")).is_err());
    }
}
