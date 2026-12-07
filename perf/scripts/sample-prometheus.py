import sys
import time
import urllib.request

# 사용법: python3 perf/scripts/sample-prometheus.py <출력 파일> [간격(초)]
output = sys.argv[1]
interval = float(sys.argv[2]) if len(sys.argv) > 2 else 0.25
url = "http://localhost:8080/actuator/prometheus"
prefixes = (
    "hikaricp_connections_active{",
    "hikaricp_connections_pending{",
    "hikaricp_connections_timeout_total{",
    "hikaricp_connections_acquire_seconds_count{",
    "hikaricp_connections_acquire_seconds_sum{",
    "hikaricp_connections_acquire_seconds_max{",
    "tomcat_threads_busy_threads{",
    "process_cpu_usage ",
    "deokhugam_lock_",
    "deokhugam_outbox_",
    "deokhugam_kafka_",
    "deokhugam_search_",
    "resilience4j_circuitbreaker_",
)

with open(output, "w", buffering=1) as out:
    while True:
        start = time.monotonic()
        try:
            with urllib.request.urlopen(url, timeout=interval * 4) as response:
                now = time.time()
                for line in response.read().decode().splitlines():
                    if line.startswith(prefixes):
                        print(f"{now:.3f} {line}", file=out)
        except OSError as error:
            print(f"{time.time():.3f} # {error}", file=out)
        time.sleep(max(0.0, interval - (time.monotonic() - start)))
