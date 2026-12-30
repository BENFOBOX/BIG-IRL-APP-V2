use std::collections::HashMap;
use std::ffi::{CStr, c_char, c_int};
use std::fs;
use std::io;
use std::net::{IpAddr, Ipv4Addr};
use std::path::{Path, PathBuf};
use std::ptr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::thread::{self, JoinHandle};

use srtla_core::priority::CriticalWindow;
use srtla_send::config::DynamicConfig;
use srtla_send::net::{CallbackBinder, UplinkBinder};
use srtla_send::stats::SharedStats;
use srtla_send::subscriptions::SubscriptionHub;
use srtla_send::sender::run_sender_with_config;
use tokio::sync::oneshot;

unsafe extern "C" {
    fn android_setsocknetwork(network: u64, socket: c_int) -> c_int;
    fn getpid() -> c_int;
    fn kill(pid: c_int, signal: c_int) -> c_int;
}

const SIGHUP: c_int = 1;

type Uplinks = HashMap<IpAddr, u64>;

fn parse_uplinks(entries: [(String, u64); 2]) -> Result<Uplinks, &'static str> {
    let mut uplinks = Uplinks::new();
    for (address, handle) in entries {
        if address.is_empty() && handle == 0 {
            continue;
        }
        let address = address
            .parse::<IpAddr>()
            .map_err(|_| "Invalid SRTLA uplink address or Android network handle")?;
        if uplinks.insert(address, handle).is_some() {
            return Err("SRTLA uplink addresses must be unique");
        }
    }
    if uplinks.is_empty() {
        return Err("SRTLA requires at least one Android network path");
    }
    Ok(uplinks)
}

fn write_uplinks(path: &Path, uplinks: &Uplinks) -> io::Result<()> {
    let text = uplinks
        .keys()
        .map(ToString::to_string)
        .collect::<Vec<_>>()
        .join("\n");
    fs::write(path, format!("{text}\n"))
}

struct SrtlaSession {
    stats: SharedStats,
    finished: Arc<AtomicBool>,
    error: Arc<Mutex<Option<String>>>,
    stop: Mutex<Option<oneshot::Sender<()>>>,
    thread: Mutex<Option<JoinHandle<()>>>,
    uplinks_file: PathBuf,
    uplinks: Arc<RwLock<Uplinks>>,
}

fn read_string(value: *const c_char) -> Result<String, String> {
    if value.is_null() {
        return Err("Missing required SRTLA configuration".to_string());
    }
    let value = unsafe { CStr::from_ptr(value) };
    value
        .to_str()
        .map(str::to_owned)
        .map_err(|error| format!("Invalid UTF-8 in SRTLA configuration: {error}"))
}

fn error_text(session: &SrtlaSession) -> Option<String> {
    session.error.lock().ok().and_then(|error| error.clone())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn bigirl_srtla_start(
    receiver_host: *const c_char,
    receiver_port: u16,
    local_srt_port: u16,
    wifi_ip: *const c_char,
    wifi_network_handle: u64,
    cellular_ip: *const c_char,
    cellular_network_handle: u64,
    cache_directory: *const c_char,
) -> *mut SrtlaSession {
    let (receiver_host, wifi_ip, cellular_ip, cache_directory) = match (
        read_string(receiver_host),
        read_string(wifi_ip),
        read_string(cellular_ip),
        read_string(cache_directory),
    ) {
        (Ok(host), Ok(wifi), Ok(cellular), Ok(cache)) => (host, wifi, cellular, cache),
        (Err(error), _, _, _)
        | (_, Err(error), _, _)
        | (_, _, Err(error), _)
        | (_, _, _, Err(error)) => {
            eprintln!("SRTLA configuration error: {error}");
            return ptr::null_mut();
        }
    };

    if receiver_port == 0 || local_srt_port == 0 {
        eprintln!("SRTLA receiver and local ports must be non-zero");
        return ptr::null_mut();
    }

    let uplinks = match parse_uplinks([
        (wifi_ip, wifi_network_handle),
        (cellular_ip, cellular_network_handle),
    ]) {
        Ok(uplinks) => uplinks,
        Err(error) => {
            eprintln!("{error}");
            return ptr::null_mut();
        }
    };
    let default_route_uplinks = uplinks.values().filter(|handle| **handle == 0).count();
    if default_route_uplinks > 0 && (default_route_uplinks != 1 || uplinks.len() != 1) {
        eprintln!("SRTLA default-route fallback requires exactly one uplink");
        return ptr::null_mut();
    }

    let cache_directory = PathBuf::from(cache_directory);
    let uplinks_file = cache_directory.join(format!(
        "srtla-uplinks-{}-{local_srt_port}.txt",
        std::process::id()
    ));
    if let Err(error) = write_uplinks(&uplinks_file, &uplinks) {
        eprintln!("Could not write SRTLA uplink configuration: {error}");
        return ptr::null_mut();
    }

    let uplinks = Arc::new(RwLock::new(uplinks));
    let binder_uplinks = uplinks.clone();
    let binder = Arc::new(CallbackBinder(move |socket, address| {
        let network = binder_uplinks
            .read()
            .ok()
            .and_then(|uplinks| uplinks.get(&address).copied())
            .ok_or_else(|| {
                io::Error::new(io::ErrorKind::NotFound, "No Android network for SRTLA uplink")
            })?;
        if network == 0 {
            return Ok(());
        }
        let result = unsafe { android_setsocknetwork(network, socket) };
        if result == 0 {
            Ok(())
        } else {
            Err(io::Error::last_os_error())
        }
    }));
    let binder: Arc<dyn UplinkBinder> = binder;
    let stats = SharedStats::new();
    let task_stats = stats.clone();
    let finished = Arc::new(AtomicBool::new(false));
    let task_finished = finished.clone();
    let error = Arc::new(Mutex::new(None));
    let task_error = error.clone();
    let (stop_tx, stop_rx) = oneshot::channel();
    let host = receiver_host.clone();
    let uplinks_path = uplinks_file.to_string_lossy().into_owned();

    let thread = thread::Builder::new()
        .name("bigirl-srtla".to_string())
        .spawn(move || {
            let runtime = match tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .build()
            {
                Ok(runtime) => runtime,
                Err(error) => {
                    if let Ok(mut stored_error) = task_error.lock() {
                        *stored_error = Some(format!("Could not create SRTLA runtime: {error}"));
                    }
                    task_finished.store(true, Ordering::Release);
                    return;
                }
            };

            let result = runtime.block_on(async move {
                tokio::select! {
                    result = run_sender_with_config(
                        local_srt_port,
                        IpAddr::V4(Ipv4Addr::LOCALHOST),
                        &host,
                        receiver_port,
                        &uplinks_path,
                        DynamicConfig::new(),
                        task_stats,
                        CriticalWindow::new(),
                        SubscriptionHub::new(),
                        binder,
                    ) => result,
                    _ = stop_rx => Ok(()),
                }
            });
            if let Err(error) = result {
                if let Ok(mut stored_error) = task_error.lock() {
                    *stored_error = Some(error.to_string());
                }
            }
            task_finished.store(true, Ordering::Release);
        });

    let thread = match thread {
        Ok(thread) => thread,
        Err(error) => {
            let _ = fs::remove_file(&uplinks_file);
            eprintln!("Could not start SRTLA runtime thread: {error}");
            return ptr::null_mut();
        }
    };

    Box::into_raw(Box::new(SrtlaSession {
        stats,
        finished,
        error,
        stop: Mutex::new(Some(stop_tx)),
        thread: Mutex::new(Some(thread)),
        uplinks_file,
        uplinks,
    }))
}

/// Replaces the uplinks of a running sender without restarting it. The sender
/// installs its SIGHUP reload handler before any link becomes active.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn bigirl_srtla_update_uplinks(
    session: *const SrtlaSession,
    wifi_ip: *const c_char,
    wifi_network_handle: u64,
    cellular_ip: *const c_char,
    cellular_network_handle: u64,
) -> c_int {
    let Some(session) = (unsafe { session.as_ref() }) else {
        return -1;
    };
    if session.finished.load(Ordering::Acquire) || session.stats.get().active_links == 0 {
        return -1;
    }
    let (Ok(wifi), Ok(cellular)) = (read_string(wifi_ip), read_string(cellular_ip)) else {
        return -1;
    };
    let Ok(next) = parse_uplinks([
        (wifi, wifi_network_handle),
        (cellular, cellular_network_handle),
    ]) else {
        return -1;
    };
    if next.values().any(|handle| *handle == 0) {
        return -1;
    }
    let Ok(mut uplinks) = session.uplinks.write() else {
        return -1;
    };
    if *uplinks == next {
        return 0;
    }
    if write_uplinks(&session.uplinks_file, &next).is_err() {
        return -1;
    }
    *uplinks = next;
    drop(uplinks);
    if unsafe { kill(getpid(), SIGHUP) } == 0 { 0 } else { -1 }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn bigirl_srtla_active_links(session: *const SrtlaSession) -> c_int {
    let Some(session) = (unsafe { session.as_ref() }) else {
        return -1;
    };
    let active_links = session.stats.get().active_links as c_int;
    if active_links == 0 && session.finished.load(Ordering::Acquire) {
        -1
    } else {
        active_links
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn bigirl_srtla_link_bytes_per_second(
    session: *const SrtlaSession,
    uplink_address: *const c_char,
) -> i64 {
    let Some(session) = (unsafe { session.as_ref() }) else {
        return -1;
    };
    let Ok(address) = read_string(uplink_address) else {
        return -1;
    };
    let Ok(address) = address.parse::<IpAddr>() else {
        return -1;
    };
    session
        .stats
        .get()
        .links
        .into_iter()
        .find(|link| link.ip == address && link.connected && !link.timed_out)
        .map(|link| i64::from(link.bitrate_bytes_per_sec))
        .unwrap_or(-1)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn bigirl_srtla_link_feedback(
    session: *const SrtlaSession,
    uplink_address: *const c_char,
    output: *mut i64,
) -> c_int {
    let Some(session) = (unsafe { session.as_ref() }) else {
        return -1;
    };
    if output.is_null() {
        return -1;
    }
    let Ok(address) = read_string(uplink_address) else {
        return -1;
    };
    let Ok(address) = address.parse::<IpAddr>() else {
        return -1;
    };
    let snapshot = session.stats.get();
    let Some(link) = snapshot.links.iter().find(|link| {
        link.ip == address && link.connected && !link.timed_out
    }) else {
        return -1;
    };
    let values = [
        i64::from(link.rtt_ms),
        i64::from(link.bitrate_bytes_per_sec),
        i64::from(link.cc_loss_permille),
        link.last_srtla_ack_age_ms.map(|age| age.min(i64::MAX as u64) as i64).unwrap_or(-1),
        link.data_packets_queued_total.min(i64::MAX as u64) as i64,
        link.srtla_ack_entries_total.min(i64::MAX as u64) as i64,
        link.srtla_ack_epoch.min(i64::MAX as u64) as i64,
        i64::from(link.stall_gated || link.sole_carrier_excluded),
    ];
    unsafe { ptr::copy_nonoverlapping(values.as_ptr(), output, values.len()) };
    0
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn bigirl_srtla_error(
    session: *const SrtlaSession,
    output: *mut c_char,
    capacity: usize,
) -> usize {
    let Some(session) = (unsafe { session.as_ref() }) else {
        return 0;
    };
    let Some(error) = error_text(session) else {
        return 0;
    };
    let bytes = error.as_bytes();
    if output.is_null() || capacity == 0 {
        return bytes.len();
    }
    let copied = bytes.len().min(capacity - 1);
    unsafe {
        ptr::copy_nonoverlapping(bytes.as_ptr(), output.cast::<u8>(), copied);
        *output.add(copied) = 0;
    }
    bytes.len()
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn bigirl_srtla_stop(session: *mut SrtlaSession) {
    if session.is_null() {
        return;
    }
    let session = unsafe { Box::from_raw(session) };
    if let Ok(mut stop) = session.stop.lock()
        && let Some(stop) = stop.take()
    {
        let _ = stop.send(());
    }
    if let Ok(mut thread) = session.thread.lock()
        && let Some(thread) = thread.take()
    {
        let _ = thread.join();
    }
    let _ = fs::remove_file(&session.uplinks_file);
}
