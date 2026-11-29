//! Announces the PC on the local network so the phone finds it without an
//! address being typed (PROTOCOL.md section 1).

use std::collections::HashMap;

use mdns_sd::{IfKind, ServiceDaemon, ServiceInfo};

use crate::protocol::{PROTOCOL_VERSION, SERVICE_TYPE};

/// Keeps the announcement alive for as long as it exists.
pub struct Advert {
    daemon: ServiceDaemon,
    fullname: String,
}

impl Advert {
    pub fn start(server_id: &str, server_name: &str, port: u16) -> anyhow::Result<Self> {
        let daemon = ServiceDaemon::new()?;
        // The server listens on IPv4 only, so announce IPv4 addresses only.
        // An IPv6 address in the announcement sends phones to a closed door.
        daemon.disable_interface(IfKind::IPv6)?;

        let mut txt = HashMap::new();
        txt.insert("v".to_string(), PROTOCOL_VERSION.to_string());
        txt.insert("id".to_string(), server_id.to_string());
        txt.insert("name".to_string(), server_name.to_string());

        // The instance name is what a browser lists. Two PCs with the same
        // computer name stay apart thanks to the id.
        let instance = format!("{server_name} ({server_id})");
        let host = format!("{}.local.", dns_label(server_name, server_id));

        // No fixed address: the daemon announces every address the machine
        // has and follows changes (Wi-Fi reconnects, DHCP renewals).
        let info = ServiceInfo::new(SERVICE_TYPE, &instance, &host, "", port, txt)?.enable_addr_auto();
        let fullname = info.get_fullname().to_string();
        daemon.register(info)?;

        Ok(Advert { daemon, fullname })
    }
}

impl Drop for Advert {
    fn drop(&mut self) {
        // Tell the network we are gone so phones drop the entry at once.
        let _ = self.daemon.unregister(&self.fullname);
        let _ = self.daemon.shutdown();
    }
}

/// A host name made only of letters, digits and hyphens.
fn dns_label(name: &str, id: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c.to_ascii_lowercase() } else { '-' })
        .collect();
    let cleaned = cleaned.trim_matches('-');
    if cleaned.is_empty() {
        format!("fling-{id}")
    } else {
        format!("{cleaned}-{id}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn host_names_are_plain_dns_labels() {
        assert_eq!(dns_label("ALEN-PC", "9f2c41aa"), "alen-pc-9f2c41aa");
        assert_eq!(dns_label("Alen's PC!", "ab"), "alen-s-pc-ab");
        assert_eq!(dns_label("   ", "ab"), "fling-ab");
    }
}
