//! The address the window shows, for typing in on a phone that does not find
//! this computer by itself.

use std::net::IpAddr;

pub fn local() -> Option<IpAddr> {
    #[cfg(windows)]
    if let Some(ip) = behind_a_router() {
        return Some(ip);
    }
    local_ip_address::local_ip().ok()
}

/// The address on the network that has a router, which is where the phones are.
/// Windows lists a VPN's tunnel and the switches of virtual machines beside it,
/// often first, and no phone gets in there. None of those has a router.
#[cfg(windows)]
fn behind_a_router() -> Option<IpAddr> {
    use std::net::Ipv4Addr;

    use windows::Win32::Foundation::{ERROR_BUFFER_OVERFLOW, ERROR_SUCCESS};
    use windows::Win32::NetworkManagement::IpHelper::{
        GAA_FLAG_INCLUDE_GATEWAYS, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER, GAA_FLAG_SKIP_MULTICAST,
        GetAdaptersAddresses, IP_ADAPTER_ADDRESSES_LH,
    };
    use windows::Win32::NetworkManagement::Ndis::IfOperStatusUp;
    use windows::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};

    let flags = GAA_FLAG_INCLUDE_GATEWAYS | GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
    // u64, so that the records in it are aligned.
    let mut list: Vec<u64> = vec![0; 2048];
    loop {
        let mut bytes = (list.len() * 8) as u32;
        let first = list.as_mut_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
        match unsafe { GetAdaptersAddresses(AF_INET.0 as u32, flags, None, Some(first), &mut bytes) } {
            code if code == ERROR_SUCCESS.0 => break,
            code if code == ERROR_BUFFER_OVERFLOW.0 => list.resize(bytes as usize / 8 + 1, 0),
            _ => return None,
        }
    }

    let mut best: Option<(u32, Ipv4Addr)> = None;
    let mut next = list.as_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
    // Everything the records point at lies in `list` too.
    while let Some(adapter) = unsafe { next.as_ref() } {
        next = adapter.Next;
        if adapter.OperStatus != IfOperStatusUp || adapter.FirstGatewayAddress.is_null() {
            continue;
        }
        let Some(address) = (unsafe { adapter.FirstUnicastAddress.as_ref() }) else { continue };
        let Some(socket) = (unsafe { address.Address.lpSockaddr.cast::<SOCKADDR_IN>().as_ref() }) else { continue };
        let ip = Ipv4Addr::from(unsafe { socket.sin_addr.S_un.S_addr }.to_ne_bytes());
        if best.is_none_or(|(metric, _)| adapter.Ipv4Metric < metric) {
            best = Some((adapter.Ipv4Metric, ip));
        }
    }
    best.map(|(_, ip)| ip.into())
}
