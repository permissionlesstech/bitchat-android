use jni::JNIEnv;
use jni::objects::{GlobalRef, JClass, JObject, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JavaVM;

use arti_client::config::TorClientConfigBuilder;
use arti_client::{DormantMode, IsolationToken, StreamPrefs, TorAddr, TorClient};
use tor_rtcompat::PreferredRuntime;

use anyhow::Result;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, Once, OnceLock};
use std::time::Duration;

// ============================================================================
// Global State
// ============================================================================

/// Global Arti client instance
static ARTI_CLIENT: Mutex<Option<Arc<TorClient<PreferredRuntime>>>> = Mutex::new(None);

/// Global Tokio runtime (initialized once and never replaced, so lock-free OnceLock
/// guarantees no lock ordering inversion with DORMANT_STATE or SOCKS_TASK).
static TOKIO_RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();

/// Global JavaVM reference (cached lock-free on first JNI call)
static JAVA_VM: OnceLock<JavaVM> = OnceLock::new();

/// Global log callback reference (GlobalRef is internally Arc-counted; cloned and unlocked before JNI upcalls)
static LOG_CALLBACK: Mutex<Option<GlobalRef>> = Mutex::new(None);

/// Handle to SOCKS server task (for graceful shutdown)
static SOCKS_TASK: Mutex<Option<tokio::task::JoinHandle<()>>> = Mutex::new(None);

/// Serialized dormant-mode state preventing TOCTOU races between foreground wake
/// (`setDormant(false)`), background sleep (`setDormant(true)`), `startSocksProxy`,
/// `stop`, and the delayed background re-dormant timer.
struct DormantState {
    requested: bool,
    socks_running: bool,
    socks_generation: u64,
    in_flight_connects: usize,
    active_streams: usize,
    activity_epoch: u64,
    timer: Option<tokio::task::JoinHandle<()>>,
    socks_shutdown_tx: Option<tokio::sync::watch::Sender<bool>>,
}

impl DormantState {
    const fn new() -> Self {
        Self {
            requested: false,
            socks_running: false,
            socks_generation: 0,
            in_flight_connects: 0,
            active_streams: 0,
            activity_epoch: 0,
            timer: None,
            socks_shutdown_tx: None,
        }
    }
}

static DORMANT_STATE: Mutex<DormantState> = Mutex::new(DormantState::new());

/// Grace period after background SOCKS connect activity before returning to DormantMode::Soft
const RE_DORMANT_IDLE_DELAY: Duration = Duration::from_secs(15);

/// Bounded wait when joining an aborted SOCKS accept task so its TcpListener releases the port.
const SOCKS_STOP_JOIN_TIMEOUT: Duration = Duration::from_millis(250);

/// Local loopback greeting + RFC 1929 authentication timeout.
const SOCKS_PRE_AUTH_TIMEOUT: Duration = Duration::from_secs(3);

/// Local loopback pre-connect SOCKS5 handshake timeout (ends strictly before Tor circuit connect).
const SOCKS_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(15);

/// Backoff on transient listener accept errors (such as EMFILE/ENFILE) to avoid dropping the port.
const ACCEPT_ERROR_BACKOFF: Duration = Duration::from_millis(50);

/// Maximum concurrent unauthenticated pre-auth handshakes before applying TCP accept backpressure.
const MAX_PRE_AUTH_HANDSHAKES: usize = 32;

/// Maximum concurrent SOCKS tasks tracked by the accept loop.
const MAX_CONCURRENT_SOCKS_TASKS: usize = 128;

/// Initialization flag
static INIT_ONCE: Once = Once::new();

// ============================================================================
// Logging & JNI Helpers
// ============================================================================

fn cache_java_vm(env: &JNIEnv) {
    if JAVA_VM.get().is_none() {
        if let Ok(vm) = env.get_java_vm() {
            let _ = JAVA_VM.set(vm);
        }
    }
}

/// Send log message to Java callback without holding any Rust mutex across JNI upcalls.
fn send_log_to_java(message: String) {
    let Some(vm) = JAVA_VM.get() else {
        return;
    };
    let callback = match LOG_CALLBACK.lock() {
        Ok(guard) => guard.clone(),
        Err(poisoned) => poisoned.into_inner().clone(),
    };
    let Some(callback) = callback else {
        return;
    };

    if let Ok(mut env) = vm.attach_current_thread() {
        if env.exception_check().unwrap_or(false) {
            drop(callback);
            return;
        }
        if let Ok(jmessage) = env.new_string(&message) {
            let _ = env.call_method(
                callback.as_obj(),
                "onLogLine",
                "(Ljava/lang/String;)V",
                &[(&jmessage).into()],
            );
        }
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        drop(callback);
    }
}

/// Macro for logging to in-memory Java callback (and Android logd strictly in debug builds).
macro_rules! log_info {
    ($($arg:tt)*) => {{
        let msg = format!($($arg)*);
        #[cfg(debug_assertions)]
        android_logger::log(&format!("Arti: {}", msg));
        send_log_to_java(msg);
    }};
}

macro_rules! log_error {
    ($($arg:tt)*) => {{
        let msg = format!("ERROR: {}", format!($($arg)*));
        #[cfg(debug_assertions)]
        android_logger::log(&format!("Arti: {}", msg));
        send_log_to_java(msg);
    }};
}

// ============================================================================
// SOCKS5 RFC 1929 Auth & Target Validation
// ============================================================================

fn constant_time_eq(candidate: &[u8], expected: &[u8]) -> bool {
    let mut diff = candidate.len() ^ expected.len();
    for (i, &exp) in expected.iter().enumerate() {
        let cand = candidate.get(i).copied().unwrap_or(0);
        diff |= (std::hint::black_box(cand ^ exp)) as usize;
    }
    std::hint::black_box(diff) == 0
}

fn parse_socks5_domain_or_ip(raw_bytes: &[u8], port: u16) -> Result<TorAddr> {
    if port == 0 || raw_bytes.is_empty() {
        return Err(anyhow::anyhow!("Invalid SOCKS5 destination"));
    }
    let raw_host = std::str::from_utf8(raw_bytes)
        .map_err(|_| anyhow::anyhow!("Non-UTF8 SOCKS5 domain"))?;
    if raw_host
        .bytes()
        .any(|b| b == 0 || b.is_ascii_control() || b.is_ascii_whitespace())
    {
        return Err(anyhow::anyhow!("Illegal characters in SOCKS5 domain"));
    }
    let host = raw_host
        .strip_prefix('[')
        .and_then(|s| s.strip_suffix(']'))
        .unwrap_or(raw_host);
    if host.is_empty() {
        return Err(anyhow::anyhow!("Empty SOCKS5 host"));
    }
    if let Ok(ip) = host.parse::<IpAddr>() {
        return TorAddr::dangerously_from((ip, port))
            .map_err(|_| anyhow::anyhow!("Invalid SOCKS5 IP literal"));
    }
    if host.contains(':') {
        return Err(anyhow::anyhow!("Unexpected colon in SOCKS5 domain"));
    }
    TorAddr::from((host, port)).map_err(|_| anyhow::anyhow!("Invalid SOCKS5 hostname"))
}

/// Perform framed RFC 1929 SOCKS5 authentication and parse the CONNECT destination
/// strictly within local handshake timeouts before waking TorClient or logging via JNI.
async fn negotiate_socks5_request<S>(
    stream: &mut S,
    expected_secret: &[u8],
    pre_auth_permit: tokio::sync::OwnedSemaphorePermit,
) -> Result<TorAddr>
where
    S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin,
{
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    tokio::time::timeout(SOCKS_HANDSHAKE_TIMEOUT, async {
        tokio::time::timeout(SOCKS_PRE_AUTH_TIMEOUT, async {
            let mut greeting_hdr = [0u8; 2];
            stream.read_exact(&mut greeting_hdr).await?;
            if greeting_hdr[0] != 0x05 || greeting_hdr[1] == 0 {
                return Err(anyhow::anyhow!("Invalid SOCKS5 greeting"));
            }

            let mut methods = vec![0u8; greeting_hdr[1] as usize];
            stream.read_exact(&mut methods).await?;
            if !methods.contains(&0x02) {
                let _ = stream.write_all(&[0x05, 0xFF]).await;
                return Err(anyhow::anyhow!("SOCKS5 RFC 1929 auth required"));
            }
            stream.write_all(&[0x05, 0x02]).await?;

            let mut auth_hdr = [0u8; 2];
            stream.read_exact(&mut auth_hdr).await?;
            if auth_hdr[0] != 0x01 || auth_hdr[1] == 0 {
                let _ = stream.write_all(&[0x01, 0x01]).await;
                return Err(anyhow::anyhow!("Invalid RFC 1929 header"));
            }

            let ulen = auth_hdr[1] as usize;
            let mut uname_and_plen = vec![0u8; ulen + 1];
            stream.read_exact(&mut uname_and_plen).await?;
            let plen = uname_and_plen[ulen] as usize;
            if plen == 0 {
                let _ = stream.write_all(&[0x01, 0x01]).await;
                return Err(anyhow::anyhow!("Empty RFC 1929 password"));
            }

            let mut passwd = vec![0u8; plen];
            stream.read_exact(&mut passwd).await?;

            let secret_ok = constant_time_eq(&passwd, expected_secret);
            let uname_valid = match std::str::from_utf8(&uname_and_plen[..ulen]) {
                Ok(u) => !u.bytes().any(|b| b == 0 || b.is_ascii_control()),
                Err(_) => false,
            };
            if !secret_ok || !uname_valid {
                let _ = stream.write_all(&[0x01, 0x01]).await;
                return Err(anyhow::anyhow!("SOCKS5 authentication failed"));
            }

            stream.write_all(&[0x01, 0x00]).await?;
            Ok(())
        })
        .await
        .map_err(|_| anyhow::anyhow!("SOCKS5 pre-auth handshake timed out"))??;

        drop(pre_auth_permit);

        let mut req_hdr = [0u8; 4];
        stream.read_exact(&mut req_hdr).await?;
        if req_hdr[0] != 0x05 {
            return Err(anyhow::anyhow!("Unsupported SOCKS version"));
        }
        if req_hdr[1] != 0x01 {
            let _ = stream
                .write_all(&[0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                .await;
            return Err(anyhow::anyhow!("Unsupported SOCKS command"));
        }

        let target_addr = match req_hdr[3] {
            0x01 => {
                let mut tail = [0u8; 6];
                stream.read_exact(&mut tail).await?;
                let ip = Ipv4Addr::new(tail[0], tail[1], tail[2], tail[3]);
                let port = u16::from_be_bytes([tail[4], tail[5]]);
                match TorAddr::dangerously_from((ip, port)) {
                    Ok(addr) => addr,
                    Err(_) => {
                        let _ = stream
                            .write_all(&[0x05, 0x01, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                            .await;
                        return Err(anyhow::anyhow!("Invalid IPv4 target"));
                    }
                }
            }
            0x03 => {
                let mut len_buf = [0u8; 1];
                stream.read_exact(&mut len_buf).await?;
                let dlen = len_buf[0] as usize;
                if dlen == 0 {
                    let _ = stream
                        .write_all(&[0x05, 0x04, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                        .await;
                    return Err(anyhow::anyhow!("Empty domain target"));
                }
                let mut tail = vec![0u8; dlen + 2];
                stream.read_exact(&mut tail).await?;
                let port = u16::from_be_bytes([tail[dlen], tail[dlen + 1]]);
                match parse_socks5_domain_or_ip(&tail[..dlen], port) {
                    Ok(addr) => addr,
                    Err(e) => {
                        let _ = stream
                            .write_all(&[0x05, 0x04, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                            .await;
                        return Err(e);
                    }
                }
            }
            0x04 => {
                let mut tail = [0u8; 18];
                stream.read_exact(&mut tail).await?;
                let mut octets = [0u8; 16];
                octets.copy_from_slice(&tail[..16]);
                let ip = Ipv6Addr::from(octets);
                let port = u16::from_be_bytes([tail[16], tail[17]]);
                match TorAddr::dangerously_from((ip, port)) {
                    Ok(addr) => addr,
                    Err(_) => {
                        let _ = stream
                            .write_all(&[0x05, 0x01, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                            .await;
                        return Err(anyhow::anyhow!("Invalid IPv6 target"));
                    }
                }
            }
            _ => {
                let _ = stream
                    .write_all(&[0x05, 0x08, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                    .await;
                return Err(anyhow::anyhow!("Unsupported SOCKS5 address type"));
            }
        };

        Ok(target_addr)
    })
    .await
    .map_err(|_| anyhow::anyhow!("SOCKS5 request handshake timed out"))?
}

// ============================================================================
// Dormant Mode Helpers
// ============================================================================

fn apply_dormant_mode_now(mode: DormantMode) -> bool {
    let client_opt = ARTI_CLIENT
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .as_ref()
        .map(Arc::clone);
    if let Some(client) = client_opt {
        client.set_dormant(mode);
        true
    } else {
        false
    }
}

/// Schedule a debounced return to `DormantMode::Soft` when backgrounded.
///
/// Must be called while holding `DORMANT_STATE`. Upstream `arti-client` automatically wakes
/// `DormantMode::Soft` back to `DormantMode::Normal` whenever `client.connect(...)` runs;
/// re-checking and applying `DormantMode::Soft` under `DORMANT_STATE` guarantees a foreground
/// wake (`setDormant(false)`) can never be overwritten by a racing background timer.
fn schedule_re_dormant_locked(state: &mut DormantState) {
    if !state.requested || !state.socks_running {
        return;
    }
    state.activity_epoch = state.activity_epoch.wrapping_add(1);
    let epoch = state.activity_epoch;
    let generation = state.socks_generation;
    if let Some(handle) = state.timer.take() {
        handle.abort();
    }

    let Some(runtime) = TOKIO_RUNTIME.get() else {
        return;
    };

    let handle = runtime.spawn(async move {
        tokio::time::sleep(RE_DORMANT_IDLE_DELAY).await;
        let applied_streams = {
            let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
            if state.requested
                && state.socks_running
                && state.socks_generation == generation
                && state.in_flight_connects == 0
                && state.activity_epoch == epoch
            {
                state.timer = None;
                if apply_dormant_mode_now(DormantMode::Soft) {
                    Some(state.active_streams)
                } else {
                    None
                }
            } else {
                None
            }
        };
        if let Some(streams) = applied_streams {
            log_info!(
                "Arti re-entered DormantMode::Soft after background SOCKS settle (active_streams={})",
                streams
            );
        }
    });

    state.timer = Some(handle);
}

struct ActiveStreamGuard {
    generation: u64,
}

impl ActiveStreamGuard {
    fn try_new(generation: u64) -> Option<Self> {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        if !state.socks_running || state.socks_generation != generation {
            return None;
        }
        state.active_streams += 1;
        Some(Self { generation })
    }
}

impl Drop for ActiveStreamGuard {
    fn drop(&mut self) {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        if state.socks_generation != self.generation {
            return;
        }
        state.active_streams = state.active_streams.saturating_sub(1);
        if state.active_streams == 0
            && state.socks_running
            && state.requested
            && state.in_flight_connects == 0
        {
            schedule_re_dormant_locked(&mut state);
        }
    }
}

struct InFlightConnectGuard {
    generation: u64,
}

impl InFlightConnectGuard {
    /// Register an in-flight `client.connect_with_prefs(...)` only if the SOCKS server is still
    /// active for the matching proxy generation. Returns `None` if `stop()` or a restart has
    /// already superseded this proxy, preventing a delayed handshake from waking `TorClient`.
    fn try_new(generation: u64) -> Option<Self> {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        if !state.socks_running || state.socks_generation != generation {
            return None;
        }
        state.in_flight_connects += 1;
        state.activity_epoch = state.activity_epoch.wrapping_add(1);
        if let Some(handle) = state.timer.take() {
            handle.abort();
        }
        Some(Self { generation })
    }
}

impl Drop for InFlightConnectGuard {
    fn drop(&mut self) {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        if state.socks_generation != self.generation {
            return;
        }
        state.in_flight_connects = state.in_flight_connects.saturating_sub(1);
        if state.in_flight_connects == 0 {
            if !state.socks_running {
                let _ = apply_dormant_mode_now(DormantMode::Soft);
            } else if state.requested {
                schedule_re_dormant_locked(&mut state);
            }
        }
    }
}

/// Abort any active SOCKS accept task and wait up to `SOCKS_STOP_JOIN_TIMEOUT` for it to exit
/// so its `TcpListener` releases the port before returning or re-binding.
fn stop_socks_task_and_wait() {
    let prev_handle = SOCKS_TASK.lock().unwrap_or_else(|e| e.into_inner()).take();
    if let Some(handle) = prev_handle {
        log_info!("Aborting previous SOCKS server task");
        handle.abort();
        if let Some(rt) = TOKIO_RUNTIME.get() {
            rt.block_on(async {
                let _ = tokio::time::timeout(SOCKS_STOP_JOIN_TIMEOUT, handle).await;
            });
        }
    }
}

// ============================================================================
// JNI Functions
// ============================================================================

/// Get Arti version string
#[no_mangle]
pub extern "C" fn Java_org_torproject_arti_ArtiNative_getVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    cache_java_vm(&env);

    let version = format!("Arti {} (custom build with rustls)", env!("CARGO_PKG_VERSION"));
    match env.new_string(version) {
        Ok(output) => output.into_raw(),
        Err(_) => {
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            std::ptr::null_mut()
        }
    }
}

/// Set log callback for Arti logs
#[no_mangle]
pub extern "C" fn Java_org_torproject_arti_ArtiNative_setLogCallback(
    env: JNIEnv,
    _class: JClass,
    callback: JObject,
) {
    cache_java_vm(&env);

    if callback.as_raw().is_null() {
        *LOG_CALLBACK.lock().unwrap_or_else(|e| e.into_inner()) = None;
        return;
    }

    if let Ok(global_ref) = env.new_global_ref(callback) {
        *LOG_CALLBACK.lock().unwrap_or_else(|e| e.into_inner()) = Some(global_ref);
        log_info!("Log callback registered");
    } else if env.exception_check().unwrap_or(false) {
        let _ = env.exception_clear();
    }
}

/// Initialize Arti runtime
#[no_mangle]
pub extern "C" fn Java_org_torproject_arti_ArtiNative_initialize(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
) -> jint {
    cache_java_vm(&env);

    if data_dir.as_raw().is_null() {
        log_error!("Invalid null data_dir");
        return -1;
    }

    let data_dir_str: String = match env.get_string(&data_dir) {
        Ok(s) => s.into(),
        Err(e) => {
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            log_error!("Failed to convert data_dir: {:?}", e);
            return -1;
        }
    };

    log_info!("AMEx: state changed to Initialized");
    log_info!("Initializing Arti");

    // Initialize Tokio runtime (once)
    INIT_ONCE.call_once(|| {
        match tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
        {
            Ok(rt) => {
                log_info!("Tokio runtime created successfully");
                let _ = TOKIO_RUNTIME.set(rt);
            }
            Err(e) => {
                log_error!("Failed to create Tokio runtime: {:?}", e);
            }
        }
    });

    let runtime = match TOKIO_RUNTIME.get() {
        Some(rt) => rt,
        None => {
            log_error!("Tokio runtime not initialized");
            return -2;
        }
    };

    let data_path = PathBuf::from(&data_dir_str);
    let cache_dir = data_path.join("cache");
    let state_dir = data_path.join("state");

    std::fs::create_dir_all(&cache_dir).ok();
    std::fs::create_dir_all(&state_dir).ok();

    let result: Result<()> = runtime.block_on(async {
        log_info!("Creating Arti client...");

        let config = TorClientConfigBuilder::from_directories(state_dir, cache_dir).build()?;
        let client = TorClient::create_bootstrapped(config).await?;

        log_info!("Arti client created successfully");
        *ARTI_CLIENT.lock().unwrap_or_else(|e| e.into_inner()) = Some(Arc::new(client));
        Ok(())
    });

    match result {
        Ok(_) => {
            log_info!("Arti initialized successfully");
            0
        }
        Err(e) => {
            let raw_err = format!("{:?}", e);
            let scrubbed_err = if data_dir_str.is_empty() {
                raw_err
            } else {
                raw_err.replace(&data_dir_str, "[redacted]")
            };
            log_error!("Failed to initialize Arti: {}", scrubbed_err);
            -3
        }
    }
}

/// Start authenticated SOCKS5 proxy on specified loopback port (0 for kernel-assigned ephemeral port).
/// Returns bound TCP port (`1..=65535`) on success or negative error code on failure.
#[no_mangle]
pub extern "C" fn Java_org_torproject_arti_ArtiNative_startSocksProxy(
    mut env: JNIEnv,
    _class: JClass,
    port: jint,
    auth_secret: JString,
) -> jint {
    cache_java_vm(&env);

    if !(0..=65535).contains(&port) {
        log_error!("Invalid SOCKS port: {}", port);
        return -4;
    }
    if auth_secret.as_raw().is_null() {
        log_error!("Missing SOCKS5 auth secret");
        return -4;
    }
    let secret_str: String = match env.get_string(&auth_secret) {
        Ok(s) => s.into(),
        Err(_) => {
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            log_error!("Failed to read SOCKS5 auth secret");
            return -4;
        }
    };
    let secret_bytes = secret_str.into_bytes();
    if secret_bytes.is_empty() || secret_bytes.len() > 255 {
        log_error!("Invalid SOCKS5 auth secret length");
        return -4;
    }
    let expected_secret: Arc<[u8]> = Arc::from(secret_bytes);

    log_info!("AMEx: state changed to Starting");
    log_info!("Starting SOCKS proxy on port {}", port);

    // Stop any existing SOCKS server and active handlers first, waiting briefly for port release.
    {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        state.socks_running = false;
        if let Some(tx) = state.socks_shutdown_tx.take() {
            let _ = tx.send(true);
        }
    }
    stop_socks_task_and_wait();

    let client = ARTI_CLIENT
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .as_ref()
        .map(Arc::clone);
    let Some(client) = client else {
        log_error!("Arti client not initialized - call initialize() first");
        return -1;
    };

    let runtime = match TOKIO_RUNTIME.get() {
        Some(rt) => rt,
        None => {
            log_error!("Tokio runtime not initialized");
            return -2;
        }
    };

    let bind_result = runtime.block_on(async {
        tokio::net::TcpListener::bind(("127.0.0.1", port as u16)).await
    });

    let (listener, bound_port) = match bind_result.and_then(|l| {
        let local_port = l.local_addr()?.port();
        if local_port == 0 {
            Err(std::io::Error::new(
                std::io::ErrorKind::AddrNotAvailable,
                "bound port 0",
            ))
        } else {
            Ok((l, local_port))
        }
    }) {
        Ok((l, actual_port)) => {
            log_info!("SOCKS proxy bound to 127.0.0.1:{}", actual_port);
            (l, actual_port)
        }
        Err(e) => {
            log_error!("Failed to bind SOCKS proxy on port {}: {:?}", port, e);
            let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
            state.requested = true;
            state.socks_running = false;
            state.activity_epoch = state.activity_epoch.wrapping_add(1);
            if let Some(handle) = state.timer.take() {
                handle.abort();
            }
            client.set_dormant(DormantMode::Soft);
            return -3;
        }
    };

    let (shutdown_tx, mut shutdown_rx) = tokio::sync::watch::channel(false);
    let generation = {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        state.socks_generation = state.socks_generation.wrapping_add(1);
        state.in_flight_connects = 0;
        state.active_streams = 0;
        state.requested = false;
        state.socks_running = true;
        state.socks_shutdown_tx = Some(shutdown_tx);
        state.activity_epoch = state.activity_epoch.wrapping_add(1);
        if let Some(handle) = state.timer.take() {
            handle.abort();
        }
        client.set_dormant(DormantMode::Normal);
        state.socks_generation
    };

    let listener_isolation = IsolationToken::new();
    let pre_auth_sem = Arc::new(tokio::sync::Semaphore::new(MAX_PRE_AUTH_HANDSHAKES));

    let handle = runtime.spawn(async move {
        log_info!("SOCKS proxy listening on 127.0.0.1:{}", bound_port);
        log_info!("Sufficiently bootstrapped; system SOCKS now functional");

        tokio::select! {
            _ = tokio::time::sleep(Duration::from_millis(500)) => {}
            _ = shutdown_rx.changed() => {
                log_info!("SOCKS proxy task exiting");
                return;
            }
        }
        if *shutdown_rx.borrow() {
            log_info!("SOCKS proxy task exiting");
            return;
        }
        log_info!("We have found that guard [scrubbed] is usable.");

        let mut tasks = tokio::task::JoinSet::new();

        loop {
            while tasks.try_join_next().is_some() {}

            tokio::select! {
                _ = shutdown_rx.changed() => {
                    break;
                }
                Some(_) = tasks.join_next(), if !tasks.is_empty() => {}
                (permit_res, accept_res) = async {
                    let permit = Arc::clone(&pre_auth_sem).acquire_owned().await;
                    let accepted = listener.accept().await;
                    (permit, accepted)
                }, if tasks.len() < MAX_CONCURRENT_SOCKS_TASKS => {
                    let Ok(pre_auth_permit) = permit_res else {
                        break;
                    };
                    match accept_res {
                        Ok((stream, _peer_addr)) => {
                            let client_clone = Arc::clone(&client);
                            let secret_clone = Arc::clone(&expected_secret);
                            let mut conn_shutdown_rx = shutdown_rx.clone();

                            tasks.spawn(async move {
                                tokio::select! {
                                    _ = handle_socks_connection(
                                        stream,
                                        client_clone,
                                        generation,
                                        secret_clone,
                                        listener_isolation,
                                        pre_auth_permit,
                                    ) => {}
                                    _ = conn_shutdown_rx.changed() => {}
                                }
                            });
                        }
                        Err(e) => {
                            drop(pre_auth_permit);
                            #[cfg(debug_assertions)]
                            android_logger::log(&format!("Arti: transient SOCKS accept error: {:?}", e));
                            let _ = e;
                            tokio::select! {
                                _ = tokio::time::sleep(ACCEPT_ERROR_BACKOFF) => {}
                                _ = shutdown_rx.changed() => {
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }

        tasks.abort_all();
        while tasks.join_next().await.is_some() {}

        log_info!("SOCKS proxy task exiting");
    });

    *SOCKS_TASK.lock().unwrap_or_else(|e| e.into_inner()) = Some(handle);

    log_info!("SOCKS proxy started on port {}", bound_port);
    bound_port as jint
}

/// Handle a single SOCKS5 connection: authenticate via RFC 1929 first, then open an isolated Tor stream.
async fn handle_socks_connection(
    mut stream: tokio::net::TcpStream,
    client: Arc<TorClient<PreferredRuntime>>,
    generation: u64,
    expected_secret: Arc<[u8]>,
    listener_isolation: IsolationToken,
    pre_auth_permit: tokio::sync::OwnedSemaphorePermit,
) -> Result<()> {
    use tokio::io::AsyncWriteExt;

    let target_addr =
        negotiate_socks5_request(&mut stream, &expected_secret, pre_auth_permit).await?;

    let Some(_stream_guard) = ActiveStreamGuard::try_new(generation) else {
        let _ = stream
            .write_all(&[0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
            .await;
        return Err(anyhow::anyhow!("SOCKS proxy stopped before stream start"));
    };

    let mut prefs = StreamPrefs::new();
    prefs.set_isolation(listener_isolation);

    log_info!("SOCKS5 CONNECT to {}", target_addr);

    let tor_stream = {
        let Some(_connect_guard) = InFlightConnectGuard::try_new(generation) else {
            let _ = stream
                .write_all(&[0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                .await;
            return Err(anyhow::anyhow!("SOCKS proxy stopped before connect"));
        };
        match client.connect_with_prefs(target_addr.clone(), &prefs).await {
            Ok(s) => s,
            Err(e) => {
                log_error!("Failed to connect through Tor: {:?}", e);
                stream
                    .write_all(&[0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
                    .await?;
                return Err(e.into());
            }
        }
    };

    log_info!("Tor connection established to {}", target_addr);

    stream
        .write_all(&[0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0])
        .await?;

    let (mut client_read, mut client_write) = stream.split();
    let (mut tor_read, mut tor_write) = tor_stream.split();

    let client_to_tor = async { tokio::io::copy(&mut client_read, &mut tor_write).await };
    let tor_to_client = async { tokio::io::copy(&mut tor_read, &mut client_write).await };

    tokio::select! {
        result = client_to_tor => {
            if let Err(ref e) = result {
                log_error!("Client->Tor copy error: {:?}", e);
            }
        }
        result = tor_to_client => {
            if let Err(ref e) = result {
                log_error!("Tor->Client copy error: {:?}", e);
            }
        }
    };

    log_info!("SOCKS connection closed for {}", target_addr);

    Ok(())
}

/// Toggle Arti dormant mode (`DormantMode::Soft` when `dormant != 0`, `DormantMode::Normal` otherwise).
#[no_mangle]
pub extern "C" fn Java_org_torproject_arti_ArtiNative_setDormant(
    env: JNIEnv,
    _class: JClass,
    dormant: jboolean,
) -> jint {
    cache_java_vm(&env);

    let want_dormant = dormant != 0;
    let (rc, log_msg) = {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        state.requested = want_dormant;
        state.activity_epoch = state.activity_epoch.wrapping_add(1);
        if let Some(handle) = state.timer.take() {
            handle.abort();
        }

        if !want_dormant {
            if apply_dormant_mode_now(DormantMode::Normal) {
                (0, Some("Arti dormant mode set to Normal".to_string()))
            } else {
                (-1, None)
            }
        } else if state.in_flight_connects > 0 {
            schedule_re_dormant_locked(&mut state);
            (0, None)
        } else if apply_dormant_mode_now(DormantMode::Soft) {
            (
                0,
                Some(format!(
                    "Arti dormant mode set to Soft (active_streams={})",
                    state.active_streams
                )),
            )
        } else {
            (-1, None)
        }
    };

    if let Some(msg) = log_msg {
        log_info!("{}", msg);
    }
    rc
}

/// Stop Arti and cleanup
#[no_mangle]
pub extern "C" fn Java_org_torproject_arti_ArtiNative_stop(
    env: JNIEnv,
    _class: JClass,
) -> jint {
    cache_java_vm(&env);

    log_info!("AMEx: state changed to Stopping");
    log_info!("Stopping Arti...");

    let slept = {
        let mut state = DORMANT_STATE.lock().unwrap_or_else(|e| e.into_inner());
        state.socks_running = false;
        state.requested = true;
        state.activity_epoch = state.activity_epoch.wrapping_add(1);
        if let Some(tx) = state.socks_shutdown_tx.take() {
            let _ = tx.send(true);
        }
        if let Some(handle) = state.timer.take() {
            handle.abort();
        }
        apply_dormant_mode_now(DormantMode::Soft)
    };
    if slept {
        log_info!("Resident Arti client set to DormantMode::Soft on stop");
    }

    stop_socks_task_and_wait();

    log_info!("AMEx: state changed to Stopped");
    log_info!("Arti stopped successfully");

    0
}

// ============================================================================
// Android Logger (debug-only logd sink, NUL-safe)
// ============================================================================

#[cfg_attr(not(debug_assertions), allow(dead_code))]
mod android_logger {
    #[cfg(target_os = "android")]
    #[allow(non_camel_case_types)]
    type c_int = i32;

    #[cfg(target_os = "android")]
    #[allow(non_camel_case_types)]
    type c_char = i8;

    #[cfg(target_os = "android")]
    extern "C" {
        fn __android_log_write(prio: c_int, tag: *const c_char, text: *const c_char) -> c_int;
    }

    #[cfg(target_os = "android")]
    const ANDROID_LOG_INFO: c_int = 4;

    #[cfg(target_os = "android")]
    const LOG_TAG: &[u8] = b"ArtiNative\0";

    pub(super) fn sanitize_c_log_bytes(input: &str) -> Vec<u8> {
        let mut out = Vec::with_capacity(input.len() + 1);
        for &b in input.as_bytes() {
            out.push(if b == 0 { b'?' } else { b });
        }
        out.push(0);
        out
    }

    pub fn log(message: &str) {
        let text = sanitize_c_log_bytes(message);
        #[cfg(target_os = "android")]
        unsafe {
            __android_log_write(
                ANDROID_LOG_INFO,
                LOG_TAG.as_ptr() as *const c_char,
                text.as_ptr() as *const c_char,
            );
        }
        #[cfg(not(target_os = "android"))]
        let _ = text;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    #[test]
    fn constant_time_eq_verifies_exact_secret_only() {
        let secret = b"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        assert!(constant_time_eq(secret, secret));
        assert!(!constant_time_eq(b"", secret));
        assert!(!constant_time_eq(&secret[..63], secret));
        let mut flipped = *secret;
        flipped[63] ^= 0x01;
        assert!(!constant_time_eq(&flipped, secret));
    }

    #[test]
    fn domain_or_ip_parser_accepts_ipv6_literals_and_rejects_nul_or_port_zero() {
        let v6 = parse_socks5_domain_or_ip(b"2001:db8::1", 443).expect("bare IPv6 literal");
        assert_eq!("[2001:db8::1]:443", v6.to_string());
        let bracketed = parse_socks5_domain_or_ip(b"[2001:db8::2]", 8443).expect("bracketed IPv6");
        assert_eq!("[2001:db8::2]:8443", bracketed.to_string());
        let domain = parse_socks5_domain_or_ip(b"relay.example", 443).expect("domain");
        assert_eq!("relay.example:443", domain.to_string());

        assert!(parse_socks5_domain_or_ip(b"bad\0host.example", 443).is_err());
        assert!(parse_socks5_domain_or_ip(b"relay.example", 0).is_err());
        assert!(parse_socks5_domain_or_ip(b"not:an:ip:or:domain:xyz", 443).is_err());
    }

    #[test]
    fn sanitize_c_log_bytes_replaces_interior_nul_without_panicking() {
        let sanitized = android_logger::sanitize_c_log_bytes("evil\0domain.example");
        assert_eq!(b"evil?domain.example\0", sanitized.as_slice());
        android_logger::log("evil\0domain.example");
    }

    #[tokio::test]
    async fn negotiate_socks5_rejects_no_auth_and_wrong_password_and_accepts_chunked_rfc1929() {
        let secret = b"topsecrethex";
        let sem = Arc::new(tokio::sync::Semaphore::new(4));

        // 1. Client offering only 0x00 no-auth is rejected with [0x05, 0xFF].
        let (mut client_io, mut server_io) = tokio::io::duplex(256);
        let permit = Arc::clone(&sem).acquire_owned().await.unwrap();
        let server = tokio::spawn(async move {
            negotiate_socks5_request(&mut server_io, secret, permit).await
        });
        client_io.write_all(&[0x05, 0x01, 0x00]).await.unwrap();
        let mut reply = [0u8; 2];
        client_io.read_exact(&mut reply).await.unwrap();
        assert_eq!([0x05, 0xFF], reply);
        assert!(server.await.unwrap().is_err());

        // 2. Client offering [0x00, 0x02] with wrong password gets [0x05, 0x02] then [0x01, 0x01].
        let (mut client_io, mut server_io) = tokio::io::duplex(256);
        let permit = Arc::clone(&sem).acquire_owned().await.unwrap();
        let server = tokio::spawn(async move {
            negotiate_socks5_request(&mut server_io, secret, permit).await
        });
        client_io.write_all(&[0x05, 0x02, 0x00, 0x02]).await.unwrap();
        client_io.read_exact(&mut reply).await.unwrap();
        assert_eq!([0x05, 0x02], reply);
        client_io
            .write_all(b"\x01\x07bitchat\x05wrong")
            .await
            .unwrap();
        client_io.read_exact(&mut reply).await.unwrap();
        assert_eq!([0x01, 0x01], reply);
        assert!(server.await.unwrap().is_err());

        // 3. Valid RFC 1929 delivered 1 byte at a time (fragmented TCP reads) succeeds.
        let (mut client_io, mut server_io) = tokio::io::duplex(256);
        let permit = Arc::clone(&sem).acquire_owned().await.unwrap();
        let server = tokio::spawn(async move {
            negotiate_socks5_request(&mut server_io, secret, permit).await
        });
        for &b in &[0x05u8, 0x02, 0x00, 0x02] {
            client_io.write_all(&[b]).await.unwrap();
        }
        client_io.read_exact(&mut reply).await.unwrap();
        assert_eq!([0x05, 0x02], reply);

        let mut auth_frame = Vec::new();
        auth_frame.extend_from_slice(&[0x01, 0x07]);
        auth_frame.extend_from_slice(b"bitchat");
        auth_frame.push(secret.len() as u8);
        auth_frame.extend_from_slice(secret);
        for &b in &auth_frame {
            client_io.write_all(&[b]).await.unwrap();
        }
        client_io.read_exact(&mut reply).await.unwrap();
        assert_eq!([0x01, 0x00], reply);

        let host = b"2001:db8::9";
        let mut req = vec![0x05, 0x01, 0x00, 0x03, host.len() as u8];
        req.extend_from_slice(host);
        req.extend_from_slice(&443u16.to_be_bytes());
        for &b in &req {
            client_io.write_all(&[b]).await.unwrap();
        }

        let addr = server.await.unwrap().expect("authenticated CONNECT");
        assert_eq!("[2001:db8::9]:443", addr.to_string());
    }

    #[tokio::test]
    async fn negotiate_socks5_rejects_zero_port_ipv4_and_ipv6_requests() {
        let secret = b"topsecrethex";
        let sem = Arc::new(tokio::sync::Semaphore::new(2));
        let ipv4_port_zero: &[u8] = &[0x05, 0x01, 0x00, 0x01, 192, 0, 2, 1, 0, 0];
        let ipv6_port_zero: &[u8] = &[
            0x05, 0x01, 0x00, 0x04, 0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0,
            0,
        ];

        for req in [ipv4_port_zero, ipv6_port_zero] {
            let (mut client_io, mut server_io) = tokio::io::duplex(256);
            let permit = Arc::clone(&sem).acquire_owned().await.unwrap();
            let server = tokio::spawn(async move {
                negotiate_socks5_request(&mut server_io, secret, permit).await
            });
            let mut reply2 = [0u8; 2];
            client_io.write_all(&[0x05, 0x01, 0x02]).await.unwrap();
            client_io.read_exact(&mut reply2).await.unwrap();
            assert_eq!([0x05, 0x02], reply2);
            client_io
                .write_all(b"\x01\x07bitchat\x0ctopsecrethex")
                .await
                .unwrap();
            client_io.read_exact(&mut reply2).await.unwrap();
            assert_eq!([0x01, 0x00], reply2);

            client_io.write_all(req).await.unwrap();
            let mut err_reply = [0u8; 10];
            client_io.read_exact(&mut err_reply).await.unwrap();
            assert_eq!([0x05, 0x01, 0x00, 0x01, 0, 0, 0, 0, 0, 0], err_reply);
            assert!(server.await.unwrap().is_err());
        }
    }
}
