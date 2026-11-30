#!/bin/sh
# 측정 환경을 출력한다.
set -e
. "$(dirname "$0")/common.sh"
echo "host: $(sysctl -n hw.model 2>/dev/null), $(sysctl -n machdep.cpu.brand_string 2>/dev/null), RAM $(( $(sysctl -n hw.memsize 2>/dev/null || echo 0) / 1073741824 ))GB, macOS $(sw_vers -productVersion 2>/dev/null)"
echo "docker: $(docker info --format 'engine {{.ServerVersion}}, {{.OperatingSystem}}, CPUs {{.NCPU}}, memory {{.MemTotal}}')"
echo "clickhouse: $(ch -q 'SELECT version()')"
ch -q "SELECT name, value FROM system.settings WHERE name IN ('max_threads','use_uncompressed_cache','use_query_cache','max_insert_block_size','log_query_views','optimize_move_to_prewhere_if_final') ORDER BY name FORMAT TSV"
ch -q "SELECT name, formatReadableSize(toUInt64OrZero(value)) FROM system.server_settings WHERE name IN ('mark_cache_size','uncompressed_cache_size','max_server_memory_usage') FORMAT TSV"
