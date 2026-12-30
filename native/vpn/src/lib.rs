// SPDX-License-Identifier: LGPL-3.0-only
// Narrow bridge around the pinned EasyTier mobile core. No TCP management
// server, configuration, credentials or raw logs are exposed to callers.
use easytier::{
    common::{
        config::{ConfigFileControl, TomlConfigLoader},
        global_ctx::{EventBusSubscriber, GlobalCtxEvent},
    },
    instance::factory::{
        NativeInstanceManager, native_instance_manager_with_runtime,
        subscribe_native_instance_event,
    },
};
use easytier_core::{instance::CoreInstanceState, peers::peer_manager::PeerSnapshot};
use easytier_proto::{common::Ipv4Inet, core_peer::peer::Route};
use jni::{
    JNIEnv,
    objects::{JClass, JString},
    sys::{jint, jstring},
};
use once_cell::sync::Lazy;
use serde::{Serialize, Serializer, ser::SerializeSeq};
use std::{collections::HashMap, ptr, sync::Mutex, time::Duration};

struct Engine {
    manager: NativeInstanceManager,
    runtime: tokio::runtime::Runtime,
    id: uuid::Uuid,
}
static ENGINE: Lazy<Mutex<Option<Engine>>> = Lazy::new(|| Mutex::new(None));

fn input(env: &mut JNIEnv, text: JString) -> Result<String, ()> {
    let value: String = env.get_string(&text).map_err(|_| ())?.into();
    if value.len() > 256 * 1024 {
        return Err(());
    }
    Ok(value)
}

fn fail(env: &mut JNIEnv, message: &str) -> jint {
    let _ = env.throw_new("java/lang/IllegalStateException", message);
    -1
}

// Serialize directly from the pinned core's route records. The JNI response
// never needs a second management protobuf or a JSON object tree per peer.
#[derive(Default, Serialize)]
struct Snapshot {
    alive: bool,
    failed: bool,
    cidr: String,
    rx: u64,
    tx: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pending: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    peers: Option<PeerRows>,
}

#[derive(Default)]
struct PeerRows {
    hostname: String,
    peer_id: u32,
    version: String,
    cidr: String,
    routes: Vec<Route>,
    latencies: HashMap<u32, Option<u64>>,
}

impl Snapshot {
    fn read_traffic(&mut self, peers: &[PeerSnapshot]) {
        if let Some(rows) = &mut self.peers {
            rows.latencies.reserve(peers.len());
        }
        for peer in peers {
            let mut latency = None;
            for stats in peer.conns.iter().filter_map(|conn| conn.stats.as_ref()) {
                self.rx = self.rx.saturating_add(stats.rx_bytes);
                self.tx = self.tx.saturating_add(stats.tx_bytes);
                if self.peers.is_some() {
                    latency = Some(
                        latency.map_or(stats.latency_us, |old: u64| old.min(stats.latency_us)),
                    );
                }
            }
            if let Some(rows) = &mut self.peers {
                rows.latencies.entry(peer.peer_id).or_insert(latency);
            }
        }
    }
}

// IDs are strings in the Android protocol. Stream their decimal form and
// the addresses into the JSON writer without creating per-hop Strings.
fn write_id<S: Serializer>(id: &u32, serializer: S) -> Result<S::Ok, S::Error> {
    serializer.collect_str(id)
}

fn write_address<S: Serializer>(addr: &Option<Ipv4Inet>, serializer: S) -> Result<S::Ok, S::Error> {
    match addr {
        Some(addr) => serializer.collect_str(addr),
        None => serializer.serialize_str(""),
    }
}

fn write_subnets<S: Serializer>(subnets: &[String], serializer: S) -> Result<S::Ok, S::Error> {
    match subnets {
        [] => serializer.serialize_str(""),
        [subnet] => serializer.serialize_str(subnet),
        _ => serializer.serialize_str(&subnets.join(",")),
    }
}

#[derive(Serialize)]
struct LocalRow<'a> {
    hostname: &'a str,
    ipv4: &'a str,
    path_len: i32,
    #[serde(serialize_with = "write_id")]
    peer_id: u32,
    version: &'a str,
    proxy_cidrs: &'static str,
    next_hop_hostname: &'static str,
}

#[derive(Serialize)]
struct RouteRow<'a> {
    hostname: &'a str,
    #[serde(serialize_with = "write_address")]
    ipv4: Option<Ipv4Inet>,
    path_len: i32,
    #[serde(serialize_with = "write_id")]
    peer_id: u32,
    #[serde(serialize_with = "write_id")]
    next_hop_peer_id: u32,
    version: &'a str,
    #[serde(serialize_with = "write_address")]
    next_hop_ipv4: Option<Ipv4Inet>,
    #[serde(serialize_with = "write_subnets")]
    proxy_cidrs: &'a [String],
    next_hop_hostname: &'a str,
    next_hop_lat: Option<f64>,
}

impl Serialize for PeerRows {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        let mut rows = serializer.serialize_seq(Some(self.routes.len() + 1))?;
        rows.serialize_element(&LocalRow {
            hostname: &self.hostname,
            ipv4: &self.cidr,
            path_len: 0,
            proxy_cidrs: "",
            next_hop_hostname: "Local",
            peer_id: self.peer_id,
            version: &self.version,
        })?;
        let mut routes = HashMap::with_capacity(self.routes.len());
        for route in &self.routes {
            routes.entry(route.peer_id).or_insert(route);
        }
        for route in &self.routes {
            let next = routes.get(&route.next_hop_peer_id).copied();
            let latency = self
                .latencies
                .get(&route.next_hop_peer_id)
                .copied()
                .flatten();
            rows.serialize_element(&RouteRow {
                hostname: &route.hostname,
                ipv4: route.ipv4_addr,
                path_len: route.cost,
                peer_id: route.peer_id,
                next_hop_peer_id: route.next_hop_peer_id,
                version: &route.version,
                next_hop_ipv4: next.and_then(|r| r.ipv4_addr),
                proxy_cidrs: &route.proxy_cidrs,
                next_hop_hostname: if route.cost == 1 {
                    "DIRECT"
                } else {
                    next.map_or("", |r| r.hostname.as_str())
                },
                next_hop_lat: latency.map(|us| us as f64 / 1000.0),
            })?;
        }
        rows.end()
    }
}

async fn network_snapshot(
    manager: &NativeInstanceManager,
    id: uuid::Uuid,
    cached_cidr: &str,
) -> Option<Snapshot> {
    let instance = manager.instance(id)?;
    let state = instance.state();
    let mut sample = Snapshot {
        alive: state != CoreInstanceState::Stopped,
        failed: instance.latest_error().is_some(),
        // A registered instance can be waiting for its async start task.
        pending: (state == CoreInstanceState::Created).then_some(true),
        ..Default::default()
    };
    if state != CoreInstanceState::Running {
        return Some(sample);
    }

    let node = instance.node_snapshot().await;
    sample.cidr = node
        .ipv4_addr
        .map(|addr| addr.to_string())
        .unwrap_or_default();
    if cached_cidr.is_empty() || sample.cidr != cached_cidr {
        sample.peers = Some(PeerRows {
            hostname: node.hostname,
            peer_id: node.peer_id,
            version: node.version,
            cidr: sample.cidr.clone(),
            ..Default::default()
        });
    }
    // Drop connection details before reading routes. A cached overview tick
    // needs only the counters and never constructs the route or latency index.
    sample.read_traffic(&instance.peer_snapshots().await);
    if let Some(rows) = &mut sample.peers {
        rows.routes = instance.route_snapshots().await;
    }
    Some(sample)
}

async fn tun_ready(events: &mut EventBusSubscriber, fd: jint) -> bool {
    let expected = format!("tunfd_{fd}");
    loop {
        match events.recv().await {
            Ok(GlobalCtxEvent::TunDeviceReady(name)) if name == expected => return true,
            Ok(GlobalCtxEvent::TunDeviceError(_)) | Err(_) => return false,
            _ => {}
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tiernest_app_engine_NativeVpn_validate(
    mut env: JNIEnv,
    _: JClass,
    text: JString,
) -> jint {
    let Ok(text) = input(&mut env, text) else {
        return fail(&mut env, "Invalid configuration text");
    };
    match TomlConfigLoader::new_from_str(&text) {
        Ok(_) => 0,
        Err(_) => fail(&mut env, "EasyTier rejected the configuration"),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tiernest_app_engine_NativeVpn_start(
    mut env: JNIEnv,
    _: JClass,
    text: JString,
) -> jint {
    let Ok(text) = input(&mut env, text) else {
        return fail(&mut env, "Invalid configuration text");
    };
    let Ok(config) = TomlConfigLoader::new_from_str(&text) else {
        return fail(&mut env, "EasyTier rejected the configuration");
    };
    let Ok(mut slot) = ENGINE.lock() else {
        return fail(&mut env, "Native engine lock failed");
    };
    if slot.is_some() {
        return fail(&mut env, "VPN engine is already running");
    }
    let Ok(runtime) = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(1)
        .enable_all()
        .build()
    else {
        return fail(&mut env, "Cannot create VPN runtime");
    };
    let manager = native_instance_manager_with_runtime(runtime.handle().clone());
    let id = {
        let _guard = runtime.enter();
        match manager.run_network_instance(config, ConfigFileControl::STATIC_CONFIG) {
            Ok(id) => id,
            Err(_) => return fail(&mut env, "Cannot start EasyTier VPN instance"),
        }
    };
    *slot = Some(Engine {
        manager,
        runtime,
        id,
    });
    0
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tiernest_app_engine_NativeVpn_snapshot(
    mut env: JNIEnv,
    _: JClass,
    cached_cidr: JString,
) -> jstring {
    let Ok(cached_cidr) = input(&mut env, cached_cidr) else {
        fail(&mut env, "Invalid cached VPN address");
        return ptr::null_mut();
    };
    let Ok(slot) = ENGINE.lock() else {
        fail(&mut env, "Native engine lock failed");
        return ptr::null_mut();
    };
    let value = match slot.as_ref() {
        None => Snapshot::default(),
        Some(engine) => {
            match engine.runtime.block_on(async {
                tokio::time::timeout(
                    Duration::from_secs(5),
                    network_snapshot(&engine.manager, engine.id, &cached_cidr),
                )
                .await
            }) {
                Ok(Some(info)) => info,
                Ok(None) => Snapshot {
                    failed: true,
                    ..Default::default()
                },
                Err(_) => {
                    fail(&mut env, "VPN status timed out");
                    return ptr::null_mut();
                }
            }
        }
    };
    drop(slot);
    let Ok(text) = serde_json::to_string(&value) else {
        fail(&mut env, "Cannot encode VPN status");
        return ptr::null_mut();
    };
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tiernest_app_engine_NativeVpn_setTunFd(
    mut env: JNIEnv,
    _: JClass,
    fd: jint,
) -> jint {
    let Ok(slot) = ENGINE.lock() else {
        return fail(&mut env, "Native engine lock failed");
    };
    let Some(engine) = slot.as_ref() else {
        return fail(&mut env, "VPN engine is not running");
    };
    let Some(mut events) = engine
        .manager
        .instance(engine.id)
        .and_then(|instance| subscribe_native_instance_event(&instance))
    else {
        return fail(&mut env, "VPN instance event source is unavailable");
    };
    // Android's EasyTier device sets close_fd_on_drop(false). Java owns the PFD.
    if fd <= 0 || engine.manager.attach_tun_fd(engine.id, fd).is_err() {
        return fail(&mut env, "Cannot attach the Android VPN interface");
    }
    // Wait for the mobile NIC's acknowledgement, so Java can close the old PFD
    // without racing an asynchronous descriptor handoff. Subscribe before attach
    // instead of collecting all peers and routes every 20 ms to inspect events.
    let ready = engine.runtime.block_on(async {
        tokio::time::timeout(Duration::from_secs(5), tun_ready(&mut events, fd)).await
    });
    if matches!(ready, Ok(true)) {
        0
    } else {
        fail(&mut env, "VPN interface was not accepted by the core")
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_tiernest_app_engine_NativeVpn_stop(
    mut env: JNIEnv,
    _: JClass,
) -> jint {
    let Ok(mut slot) = ENGINE.lock() else {
        return fail(&mut env, "Native engine lock failed");
    };
    if let Some(engine) = slot.take() {
        let result = engine
            .runtime
            .block_on(engine.manager.retain_network_instances(&[]));
        drop(engine.manager);
        engine.runtime.shutdown_timeout(Duration::from_secs(2));
        if result.is_err() {
            return fail(&mut env, "VPN core cleanup failed");
        }
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;
    use easytier_proto::core_peer::peer::{PeerConnInfo, PeerConnStats};
    use serde_json::Value;

    fn peer(peer_id: u32, conns: Vec<PeerConnInfo>) -> PeerSnapshot {
        PeerSnapshot {
            peer_id,
            conns,
            default_conn_id: None,
            directly_connected_conns: vec![],
        }
    }

    fn encoded(sample: &Snapshot) -> Value {
        serde_json::from_str(&serde_json::to_string(sample).unwrap()).unwrap()
    }

    fn runtime() -> tokio::runtime::Runtime {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
    }

    fn connection(rx: u64, tx: u64, latency: u64) -> PeerConnInfo {
        PeerConnInfo {
            stats: Some(PeerConnStats {
                rx_bytes: rx,
                tx_bytes: tx,
                latency_us: latency,
                ..Default::default()
            }),
            ..Default::default()
        }
    }

    #[test]
    fn snapshot_indexes_next_hops_and_keeps_unknown_latency_null() {
        let rows = PeerRows {
            hostname: "fixture-local".into(),
            peer_id: 1,
            version: "2.7.2".into(),
            routes: vec![
                Route {
                    peer_id: 3,
                    next_hop_peer_id: 2,
                    cost: 2,
                    hostname: "fixture-leaf".into(),
                    proxy_cidrs: vec!["198.51.100.0/24".into()],
                    ..Default::default()
                },
                Route {
                    peer_id: 2,
                    next_hop_peer_id: 2,
                    cost: 1,
                    hostname: "fixture-relay".into(),
                    ..Default::default()
                },
                Route {
                    peer_id: 4,
                    next_hop_peer_id: 99,
                    cost: 3,
                    ..Default::default()
                },
            ],
            ..Default::default()
        };
        let peers = [peer(
            2,
            vec![connection(90, 30, 4_000), connection(10, 20, 1_500)],
        )];
        let mut full = Snapshot {
            alive: true,
            peers: Some(rows),
            ..Default::default()
        };
        full.read_traffic(&peers);
        let mut light = Snapshot {
            alive: true,
            ..Default::default()
        };
        light.read_traffic(&peers);
        let value = encoded(&full);
        let counters = encoded(&light);
        for key in ["rx", "tx", "cidr", "alive", "failed"] {
            assert_eq!(counters[key], value[key]);
        }
        assert!(counters.get("peers").is_none());
        assert_eq!(value["alive"], true);
        assert_eq!(value["failed"], false);
        assert_eq!(value["rx"], 100);
        assert_eq!(value["tx"], 50);
        assert_eq!(value["peers"][0]["hostname"], "fixture-local");
        assert_eq!(value["peers"][0]["path_len"], 0);
        assert_eq!(value["peers"][0]["peer_id"], "1");
        assert_eq!(value["peers"][1]["peer_id"], "3");
        assert_eq!(value["peers"][1]["next_hop_peer_id"], "2");
        assert_eq!(value["peers"][1]["next_hop_hostname"], "fixture-relay");
        assert_eq!(value["peers"][1]["next_hop_lat"], 1.5);
        assert_eq!(value["peers"][1]["proxy_cidrs"], "198.51.100.0/24");
        assert_eq!(value["peers"][2]["next_hop_hostname"], "DIRECT");
        assert!(value["peers"][3]["next_hop_lat"].is_null());
        assert_eq!(value["peers"][3]["next_hop_hostname"], "");
    }

    #[test]
    fn snapshot_saturates_totals_and_reports_core_failure() {
        let mut sample = Snapshot {
            failed: true,
            ..Default::default()
        };
        sample.read_traffic(&[peer(
            2,
            vec![connection(u64::MAX, u64::MAX, 0), connection(1, 1, 0)],
        )]);
        let value = encoded(&sample);
        assert_eq!(value["rx"].as_u64(), Some(u64::MAX));
        assert_eq!(value["tx"].as_u64(), Some(u64::MAX));
        assert_eq!(value["alive"], false);
        assert_eq!(value["failed"], true);
        assert_eq!(value.as_object().unwrap().len(), 5);
    }

    #[test]
    fn streamed_routes_preserve_addresses_escaping_and_multiple_subnets() {
        let sample = Snapshot {
            alive: true,
            peers: Some(PeerRows {
                routes: vec![
                    Route {
                        peer_id: u32::MAX,
                        next_hop_peer_id: u32::MAX,
                        cost: 1,
                        hostname: "fixture \"中继\"".into(),
                        ipv4_addr: Some("10.77.0.3/24".parse().unwrap()),
                        ..Default::default()
                    },
                    Route {
                        peer_id: 2,
                        next_hop_peer_id: u32::MAX,
                        cost: 2,
                        proxy_cidrs: vec!["192.0.2.0/24".into(), "198.51.100.0/24".into()],
                        ..Default::default()
                    },
                ],
                ..Default::default()
            }),
            ..Default::default()
        };
        let value = encoded(&sample);
        let rows = &value["peers"];
        assert_eq!(rows[1]["ipv4"], "10.77.0.3/24");
        assert_eq!(rows[1]["proxy_cidrs"], "");
        assert_eq!(rows[2]["ipv4"], "");
        assert_eq!(rows[2]["next_hop_ipv4"], rows[1]["ipv4"]);
        assert_eq!(rows[2]["next_hop_hostname"], "fixture \"中继\"");
        assert_eq!(rows[2]["next_hop_peer_id"], "4294967295");
        assert_eq!(rows[2]["proxy_cidrs"], "192.0.2.0/24,198.51.100.0/24");
    }

    #[test]
    fn snapshot_duplicate_ids_preserve_the_first_record_even_without_stats() {
        let rows = PeerRows {
            routes: vec![
                Route {
                    peer_id: 2,
                    hostname: "fixture-first".into(),
                    ..Default::default()
                },
                Route {
                    peer_id: 2,
                    hostname: "fixture-second".into(),
                    ..Default::default()
                },
                Route {
                    peer_id: 3,
                    next_hop_peer_id: 2,
                    cost: 2,
                    ..Default::default()
                },
            ],
            ..Default::default()
        };
        let mut sample = Snapshot {
            peers: Some(rows),
            ..Default::default()
        };
        sample.read_traffic(&[peer(2, vec![]), peer(2, vec![connection(10, 20, 1_000)])]);
        let value = encoded(&sample);
        assert_eq!(value["peers"][3]["next_hop_hostname"], "fixture-first");
        assert!(value["peers"][3]["next_hop_lat"].is_null());
        assert_eq!(value["rx"], 10);
        assert_eq!(value["tx"], 20);
    }

    #[test]
    fn newly_registered_instance_is_pending_before_async_start() {
        let runtime = runtime();
        let manager = native_instance_manager_with_runtime(runtime.handle().clone());
        let config = TomlConfigLoader::new_from_str(
            "hostname = 'fixture-pending'\nlisteners = []\n[flags]\nno_tun = true\n",
        )
        .unwrap();
        let instance = manager.create(config, ()).unwrap();
        let value = runtime
            .block_on(network_snapshot(&manager, instance.instance_id(), ""))
            .unwrap();
        let value = encoded(&value);
        assert_eq!(value["alive"], true);
        assert_eq!(value["pending"], true);
        assert!(
            runtime
                .block_on(network_snapshot(&manager, uuid::Uuid::nil(), ""))
                .is_none()
        );
    }

    #[test]
    fn native_instance_starts_samples_and_awaits_complete_shutdown() {
        let runtime = runtime();
        let manager = native_instance_manager_with_runtime(runtime.handle().clone());
        let config = TomlConfigLoader::new_from_str(
            "hostname = 'fixture-lifecycle'\nipv4 = '10.77.0.1/24'\nlisteners = []\n\
             stun_servers = []\nstun_servers_v6 = []\ntcp_stun_servers = []\n\
             [flags]\nno_tun = true\nenable_ipv6 = false\ndisable_upnp = true\n\
             disable_tcp_hole_punching = true\ndisable_udp_hole_punching = true\n",
        )
        .unwrap();
        runtime.block_on(async {
            let id = manager
                .run_network_instance(config, ConfigFileControl::STATIC_CONFIG)
                .unwrap();
            let value = tokio::time::timeout(Duration::from_secs(5), async {
                loop {
                    let value = encoded(&network_snapshot(&manager, id, "").await.unwrap());
                    assert_ne!(value["failed"], true);
                    if value["cidr"] == "10.77.0.1/24" {
                        break value;
                    }
                    tokio::time::sleep(Duration::from_millis(5)).await;
                }
            })
            .await
            .unwrap();
            assert_eq!(value["alive"], true);
            assert_eq!(value["peers"][0]["hostname"], "fixture-lifecycle");
            let cached = network_snapshot(&manager, id, "10.77.0.1/24")
                .await
                .unwrap();
            let cached = encoded(&cached);
            assert!(cached.get("peers").is_none());
            assert_eq!(cached["cidr"], value["cidr"]);
            let changed = network_snapshot(&manager, id, "10.77.0.2/24")
                .await
                .unwrap();
            let changed = encoded(&changed);
            assert_eq!(changed["peers"], value["peers"]);
            assert!(
                value["peers"][0]["version"]
                    .as_str()
                    .unwrap()
                    .starts_with("2.7.2")
            );
            tokio::time::timeout(
                Duration::from_secs(5),
                manager.retain_network_instances(&[]),
            )
            .await
            .unwrap()
            .unwrap();
            assert!(manager.instance_ids().is_empty());
            assert!(network_snapshot(&manager, id, "").await.is_none());
        });
    }

    #[test]
    fn tun_handoff_accepts_buffered_ack_for_only_the_requested_descriptor() {
        let (events, mut receiver) = tokio::sync::broadcast::channel(4);
        events.send(GlobalCtxEvent::PeerAdded(2)).unwrap();
        events
            .send(GlobalCtxEvent::TunDeviceReady("tunfd_8".into()))
            .unwrap();
        events
            .send(GlobalCtxEvent::TunDeviceReady("tunfd_9".into()))
            .unwrap();
        assert!(runtime().block_on(tun_ready(&mut receiver, 9)));
    }

    #[test]
    fn tun_handoff_rejects_error_or_closed_event_source() {
        let (events, mut receiver) = tokio::sync::broadcast::channel(1);
        events
            .send(GlobalCtxEvent::TunDeviceError("fixture failure".into()))
            .unwrap();
        assert!(!runtime().block_on(tun_ready(&mut receiver, 9)));
        drop(events);
        assert!(!runtime().block_on(tun_ready(&mut receiver, 9)));
    }

    #[test]
    fn tun_handoff_does_not_acknowledge_a_dropped_event() {
        let (events, mut receiver) = tokio::sync::broadcast::channel(1);
        events
            .send(GlobalCtxEvent::TunDeviceReady("tunfd_9".into()))
            .unwrap();
        events.send(GlobalCtxEvent::PeerAdded(2)).unwrap();
        assert!(!runtime().block_on(tun_ready(&mut receiver, 9)));
    }
}
