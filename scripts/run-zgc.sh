#!/usr/bin/env bash
set -euo pipefail

HEAP_MB="${HEAP_MB:-512}"
LOG_GC="${LOG_GC:-0}"
CP_FILE="target/cp.txt"

if [[ -f "${CP_FILE}" ]]; then
    CP="target/classes:$(cat "${CP_FILE}")"
else
    M2="${HOME}/.m2/repository"
    JARS="${M2}/com/lmax/disruptor/4.0.0/disruptor-4.0.0.jar:${M2}/org/openjdk/jmh/jmh-core/1.37/jmh-core-1.37.jar:${M2}/net/sf/jopt-simple/jopt-simple/5.0.4/jopt-simple-5.0.4.jar:${M2}/org/apache/commons/commons-math3/3.6.1/commons-math3-3.6.1.jar"
    if [[ -f "${M2}/com/lmax/disruptor/4.0.0/disruptor-4.0.0.jar" ]]; then
        CP="target/classes:${JARS}"
    else
        mvn -q compile dependency:build-classpath -Dmdep.outputFile="${CP_FILE}"
        CP="target/classes:$(cat "${CP_FILE}")"
    fi
fi

JAVA_VER="$(java -version 2>&1 | head -n 1 | sed -E 's/.*version "([0-9]+).*/\1/')"
JVM_ARGS=(
    "-XX:+UseZGC"
    "-Xms${HEAP_MB}m"
    "-Xmx${HEAP_MB}m"
    "-XX:+AlwaysPreTouch"
    "--add-modules" "jdk.incubator.vector"
    "--enable-native-access=ALL-UNNAMED"
)

if [[ "${JAVA_VER}" -ge 21 && "${JAVA_VER}" -lt 24 ]]; then
    JVM_ARGS=("-XX:+ZGenerational" "${JVM_ARGS[@]}")
fi

if [[ "${LOG_GC}" == "1" ]]; then
    mkdir -p target/gc-logs
    JVM_ARGS+=("-Xlog:gc*,gc+phases=info:file=target/gc-logs/panama-zgc.log:time,uptime,level,tags")
fi

if [[ $# -eq 0 ]]; then
    set -- info
fi

exec java "${JVM_ARGS[@]}" -cp "${CP}" com.panamamatrix.Main "$@"
