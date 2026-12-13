#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 2 ]]; then
    echo "Usage: $0 <verified-brazil.osm.pbf> <new-graph-directory>" >&2
    exit 2
fi

source_pbf=$(realpath -e -- "$1")
output=$(realpath -m -- "$2")
if [[ ! -f "$source_pbf" || -e "$output" ]]; then
    echo "Provide an existing PBF file and a new graph directory." >&2
    exit 2
fi

threads=${OSRM_THREADS:-4}
if [[ ! "$threads" =~ ^[1-9][0-9]*$ ]]; then
    echo "OSRM_THREADS must be a positive integer." >&2
    exit 2
fi

image=ghcr.io/project-osrm/osrm-backend:v5.27.1@sha256:855614a38f464b0558a2ad6eaa7cb8c139f39887da9b38b485ce453c6e6e6124
stage=$(mktemp -d "${output}.partial.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT
# OSRM derives its output prefix from the input filename and writes next to it.
touch "$stage/brazil.osm.pbf"
docker run --rm --network none --user "$(id -u):$(id -g)" --workdir /data \
    --mount "type=bind,source=$stage,target=/data" \
    --mount "type=bind,source=$source_pbf,target=/data/brazil.osm.pbf,readonly" \
    "$image" sh -euc '
        osrm-extract --threads "$1" -p /opt/car.lua brazil.osm.pbf
        osrm-partition --threads "$1" brazil.osrm
        osrm-customize --threads "$1" brazil.osrm
        osrm-routed --algorithm mld --mmap --threads 1 --trial=1 brazil.osrm
    ' sh "$threads"
rm -- "$stage/brazil.osm.pbf"
(
    cd "$stage"
    sha256sum -- brazil.osrm.* > SHA256SUMS
)
chmod 755 "$stage"
mv -T -- "$stage" "$output"
trap - EXIT
