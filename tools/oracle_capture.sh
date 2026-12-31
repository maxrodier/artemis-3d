#!/usr/bin/env bash
# Capture an Adanos g3-camera-route-v1 file with matching frozen-time defaults.
# Usage: tools/oracle_capture.sh <route-file> <output-dir> <width> <height> [extra -D properties]
set -euo pipefail

if [[ $# -lt 4 ]]; then
    echo "usage: $0 <route-file> <output-dir> <width> <height> [extra -D properties]" >&2
    exit 2
fi

route=$1
out=$2
width=$3
height=$4
shift 4

cd "$(dirname "$0")/.."
jar=game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar
if [[ ! -f "$jar" ]]; then
    echo "missing $jar; run: mvn package" >&2
    exit 1
fi
if [[ ! -f "$route" ]]; then
    echo "missing route file: $route" >&2
    exit 1
fi
mkdir -p "$out"

java \
    -Dartemis.exactTrees=1 \
    -Dartemis.time="${ARTEMIS_ORACLE_TIME:-12}" \
    -Dartemis.dayMinutes=0 \
    -Dartemis.animTime="${ARTEMIS_ORACLE_ANIM_TIME:-0}" \
    -Dartemis.screenshotOverlay=false \
    -Dartemis.originX="${ARTEMIS_ORACLE_ORIGIN_X:-91000}" \
    -Dartemis.originY="${ARTEMIS_ORACLE_ORIGIN_Y:-5300}" \
    -Dartemis.originZ="${ARTEMIS_ORACLE_ORIGIN_Z:--11500}" \
    -Dartemis.originalCenterX="${ARTEMIS_ORACLE_CENTER_X:-61480}" \
    -Dartemis.originalCenterY="${ARTEMIS_ORACLE_CENTER_Y:-4800}" \
    -Dartemis.originalCenterZ="${ARTEMIS_ORACLE_CENTER_Z:-44290}" \
    -Dartemis.originalRadiusSectors="${ARTEMIS_ORACLE_RADIUS_SECTORS:-2}" \
    "$@" \
    -jar "$jar" \
    --capture \
    --route "$route" \
    --output "$out" \
    --width "$width" \
    --height "$height" \
    --frames "${ARTEMIS_ORACLE_FRAMES:-70}"
