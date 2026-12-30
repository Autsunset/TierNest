#!/system/bin/sh

# Module disk usage changes slowly. Cache it for five minutes, invalidate on
# version change or clock rollback, and publish atomically for multiple WebViews.
module_size_kb_cached() (
    size_now=$1
    size_cache="$RUNDIR/module-size.cache"
    size_version=$(sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null || true)
    size_epoch=0; size_kb=0; size_cached_version=""
    if [ -r "$size_cache" ]; then
        IFS='|' read -r size_epoch size_cached_version size_kb < "$size_cache" || true
        case "$size_epoch:$size_kb" in *[!0-9:]*|:*|*:) size_epoch=0; size_kb=0;; esac
        if [ "$size_epoch" -gt 0 ] && [ "$size_now" -ge "$size_epoch" ] \
            && [ $((size_now - size_epoch)) -lt 300 ] && [ "$size_cached_version" = "$size_version" ]; then
            echo "$size_kb"
            exit 0
        fi
    fi
    size_kb=$(du -sk "$MODDIR" 2>/dev/null | awk '{print $1; exit}')
    case "$size_kb" in *[!0-9]*|'') echo 0; exit 0;; esac
    size_tmp=$(mktemp "$RUNDIR/.module-size.XXXXXX") || { echo "$size_kb"; exit 0; }
    printf '%s|%s|%s\n' "$size_now" "$size_version" "$size_kb" > "$size_tmp"
    mv "$size_tmp" "$size_cache" 2>/dev/null || rm "$size_tmp" 2>/dev/null
    echo "$size_kb"
)

print_metrics() {
    pid=$(overview_sample pid)
    dev=$(overview_sample tun)
    now_epoch=$(date +%s)
    case "$now_epoch" in *[!0-9]*|'') now_epoch=0;; esac

    cpu_percent=0.0
    rss_kb=0
    vm_kb=0
    threads=0
    fd_count=0
    runtime_seconds=0

    if [ -n "$pid" ] && [ -r "$PROC_ROOT/$pid/status" ] && [ -r "$PROC_ROOT/$pid/stat" ]; then
        # The same status file contains all three values. Use shell builtins so
        # a visible dashboard doesn't start three awk processes per sample.
        while read -r metric_name metric_value metric_unit; do
            case "$metric_value" in *[!0-9]*|'') continue;; esac
            case "$metric_name" in
                VmRSS:) rss_kb=$metric_value ;;
                VmSize:) vm_kb=$metric_value ;;
                Threads:) threads=$metric_value ;;
            esac
        done 2>/dev/null < "$PROC_ROOT/$pid/status" || :
        set -- "$PROC_ROOT/$pid/fd/"[0-9]*
        case "$1" in */[0-9]*) fd_count=$# ;; esac

        started_at=0
        if [ -r "$CORE_STARTED_AT_FILE" ]; then
            IFS= read -r started_at < "$CORE_STARTED_AT_FILE" || :
        fi
        case "$started_at" in *[!0-9]*|'') started_at=0;; esac
        if [ "$started_at" -gt 0 ] && [ "$now_epoch" -ge "$started_at" ]; then
            runtime_seconds=$((now_epoch - started_at))
        fi

        # Read process ticks, total ticks and the online CPU count in one pass.
        # The process name in /proc/PID/stat can itself contain spaces or ')'.
        # Decimal output avoids scientific notation on long-running devices.
        cpu_sample=$(awk -v pid="$pid" -v previous="$CPU_SAMPLE_FILE" '
            FILENAME == ARGV[1] {
                sub(/^.*\) /, "")
                proc = $12 + $13
                next
            }
            $1 == "cpu" { for (i = 2; i <= NF; i++) total += $i; next }
            /^cpu[0-9]+ / { cpus++; next }
            { exit }
            END {
                if ((getline < previous) > 0 && $1 == pid && $2 ~ /^[0-9]+$/ && $3 ~ /^[0-9]+$/ &&
                    proc >= $2 && total > $3) {
                    percent = (proc - $2) / (total - $3) * 100 * (cpus ? cpus : 1)
                }
                printf "%.0f %.0f %.1f\n", proc, total, percent
            }' "$PROC_ROOT/$pid/stat" "$PROC_ROOT/stat" 2>/dev/null) || cpu_sample=""
        if [ -n "$cpu_sample" ]; then
            read -r proc_ticks total_ticks cpu_percent <<EOF
$cpu_sample
EOF
            printf '%s %s %s\n' "$pid" "$proc_ticks" "$total_ticks" > "$CPU_SAMPLE_FILE"
        fi
    elif [ -f "$CPU_SAMPLE_FILE" ]; then
        rm -f "$CPU_SAMPLE_FILE" 2>/dev/null
    fi

    rx_bytes=0
    tx_bytes=0
    if [ -n "$dev" ] && [ -r "/sys/class/net/$dev/statistics/rx_bytes" ]; then
        read -r rx_bytes 2>/dev/null < "/sys/class/net/$dev/statistics/rx_bytes" || rx_bytes=0
        read -r tx_bytes 2>/dev/null < "/sys/class/net/$dev/statistics/tx_bytes" || tx_bytes=0
    fi
    case "$rx_bytes" in *[!0-9]*|'') rx_bytes=0;; esac
    case "$tx_bytes" in *[!0-9]*|'') tx_bytes=0;; esac

    module_log_bytes=0
    core_log_bytes=0
    network_log_bytes=0
    transport_log_bytes=0
    hotspot_log_bytes=0
    # One wc invocation, even with every optional log present. Match paths
    # rather than positions: a log may rotate between the check and wc.
    set --
    for metric_log in "$MODULE_LOG" "$CORE_LOG" "$NETWORK_LOG" "$TRANSPORT_LOG" "$HOTSPOT_LOG"; do
        if [ -f "$metric_log" ]; then set -- "$@" "$metric_log"; fi
    done
    if [ "$#" -gt 0 ]; then
        while read -r log_bytes log_path; do
            case "$log_bytes" in *[!0-9]*|'') continue;; esac
            case "$log_path" in
                "$MODULE_LOG") module_log_bytes=$log_bytes ;;
                "$CORE_LOG") core_log_bytes=$log_bytes ;;
                "$NETWORK_LOG") network_log_bytes=$log_bytes ;;
                "$TRANSPORT_LOG") transport_log_bytes=$log_bytes ;;
                "$HOTSPOT_LOG") hotspot_log_bytes=$log_bytes ;;
            esac
        done <<EOF
$(wc -c "$@" 2>/dev/null || :)
EOF
    fi
    log_total_bytes=$((module_log_bytes + core_log_bytes + network_log_bytes + transport_log_bytes + hotspot_log_bytes))

    module_kb=$(module_size_kb_cached "$now_epoch")
    case "$module_kb" in *[!0-9]*|'') module_kb=0;; esac

    route_count=$(ip -4 route show table "$ROUTE_TABLE" 2>/dev/null | grep -c . || true)
    case "$route_count" in *[!0-9]*|'') route_count=0;; esac

    last_vpn_change_epoch=0
    last_vpn_before=none
    last_vpn_after=none
    if [ -r "$LAST_VPN_CHANGE_FILE" ]; then
        IFS='|' read last_vpn_change_epoch last_vpn_before last_vpn_after < "$LAST_VPN_CHANGE_FILE"
    fi
    case "$last_vpn_change_epoch" in *[!0-9]*|'') last_vpn_change_epoch=0;; esac

    echo "cpu_percent=$cpu_percent"
    echo "rss_kb=$rss_kb"
    echo "vm_kb=$vm_kb"
    echo "threads=$threads"
    echo "fd_count=$fd_count"
    echo "runtime_seconds=$runtime_seconds"
    echo "tun_rx_bytes=$rx_bytes"
    echo "tun_tx_bytes=$tx_bytes"
    echo "module_log_bytes=$module_log_bytes"
    echo "core_log_bytes=$core_log_bytes"
    echo "network_log_bytes=$network_log_bytes"
    echo "transport_log_bytes=$transport_log_bytes"
    echo "hotspot_log_bytes=$hotspot_log_bytes"
    echo "log_total_bytes=$log_total_bytes"
    echo "module_size_bytes=$((module_kb * 1024))"
    read_counter "$VPN_RESTART_COUNT_FILE" vpn_restart_count=
    read_counter "$UNDERLAY_RESTART_COUNT_FILE" underlay_restart_count=
    read_counter "$RPC_RESTART_COUNT_FILE" rpc_restart_count=
    read_counter "$HEALTH_RESTART_COUNT_FILE" health_restart_count=
    read_counter "$ROUTE_SYNC_COUNT_FILE" route_sync_count=
    echo "route_count=$route_count"
    echo "route_strategy=$(route_strategy_effective)"
    echo "route_mode_active=$(route_mode_active)"
    if android_network_table_mirroring_enabled; then echo "android_table_mirroring=1"; else echo "android_table_mirroring=0"; fi
    hotspot_access_enabled=$HOTSPOT_CLIENT_ACCESS_ENABLED
    if [ -r "$HOTSPOT_ACCESS_OVERRIDE_FILE" ]; then
        case "$(cat "$HOTSPOT_ACCESS_OVERRIDE_FILE" 2>/dev/null)" in on) hotspot_access_enabled=1;; off) hotspot_access_enabled=0;; esac
    fi
    hotspot_access_target_count=$(grep -c . "$HOTSPOT_ACCESS_TARGETS_FILE" 2>/dev/null || true)
    case "$hotspot_access_target_count" in *[!0-9]*|'') hotspot_access_target_count=0;; esac
    if [ -r "$HOTSPOT_ACCESS_STATE_FILE" ]; then hotspot_access_active=1; else hotspot_access_active=0; fi
    echo "hotspot_access_enabled=$hotspot_access_enabled"
    echo "hotspot_access_active=$hotspot_access_active"
    echo "hotspot_access_target_count=$hotspot_access_target_count"
    read_counter "$HOTSPOT_ACCESS_REAPPLY_COUNT_FILE" hotspot_access_reapply_count=
    print_route_counts
    echo "last_vpn_change_epoch=$last_vpn_change_epoch"
    echo "last_vpn_before=$last_vpn_before"
    echo "last_vpn_after=$last_vpn_after"
    last_recovery_epoch=0
    last_recovery_reason=none
    last_recovery_status=none
    last_recovery_duration=0
    if [ -r "$LAST_RECOVERY_EVENT_FILE" ]; then
        IFS='|' read last_recovery_epoch last_recovery_reason last_recovery_status last_recovery_duration < "$LAST_RECOVERY_EVENT_FILE"
    fi
    case "$last_recovery_epoch" in *[!0-9]*|'') last_recovery_epoch=0;; esac
    case "$last_recovery_duration" in *[!0-9]*|'') last_recovery_duration=0;; esac
    echo "last_recovery_epoch=$last_recovery_epoch"
    echo "last_recovery_reason=${last_recovery_reason:-none}"
    echo "last_recovery_status=${last_recovery_status:-none}"
    echo "last_recovery_duration=$last_recovery_duration"
    echo "live_transport_endpoint_count=$(overview_sample endpoints)"
    echo "underlay=$(overview_sample underlay)"
    echo "rpc_state=$(overview_sample rpc)"
    echo "last_underlay_change=$(cat "$LAST_UNDERLAY_CHANGE_FILE" 2>/dev/null || echo none)"
    echo "easytier_app_vpn=$(overview_sample app)"
    last_health_event_epoch=0
    last_health_event_state=none
    last_health_event_failures=0
    if [ -r "$LAST_HEALTH_EVENT_FILE" ]; then
        IFS='|' read last_health_event_epoch last_health_event_state last_health_event_failures < "$LAST_HEALTH_EVENT_FILE"
    fi
    echo "last_health_event_epoch=${last_health_event_epoch:-0}"
    echo "last_health_event_state=${last_health_event_state:-none}"
    echo "last_health_event_failures=${last_health_event_failures:-0}"
}
