#!/usr/bin/env bash
# Build TX16S EdgeTX wasm (requires wasi-sdk; see EdgeTX tools/build-wasm-modules.sh).
set -euo pipefail
PATCH_DIR="$(cd "$(dirname "$0")" && pwd)/edgetx-patches"
EDGETX_SRC="${EDGETX_SRC:-/home/ubuntu/development/_deps/edgetx-src}"
OUT_DIR="${OUT_DIR:-$(cd "$(dirname "$0")/.." && pwd)/app/src/main/assets/edgetx}"
VENV="${EDGETX_VENV:-/home/ubuntu/development/_deps/edgetx-venv}"
if [[ ! -x "${VENV}/bin/python" ]]; then
  python3 -m venv "${VENV}"
  "${VENV}/bin/pip" install -q pydantic jinja2 asciitree pillow lz4 pyelftools typing_extensions
fi
export PATH="${VENV}/bin:${PATH}"
# Low parallelism: ~7.5 GiB RAM, no swap on this worker.
export MAX_JOBS="${MAX_JOBS:-1}"
export CMAKE_BUILD_PARALLEL_LEVEL="${CMAKE_BUILD_PARALLEL_LEVEL:-1}"
mkdir -p "$OUT_DIR"
# The EdgeTX commit the patches are for. EDGETX_ANY_COMMIT=1 builds another one.
EDGETX_COMMIT="$(tr -d '[:space:]' < "$PATCH_DIR/../edgetx.commit")"
if [[ ! -d "$EDGETX_SRC/.git" ]]; then
  git clone --filter=blob:none https://github.com/EdgeTX/edgetx "$EDGETX_SRC"
  git -C "$EDGETX_SRC" checkout --detach "$EDGETX_COMMIT"
  git -C "$EDGETX_SRC" submodule update --init --recursive
fi
cd "$EDGETX_SRC"
if [[ "${EDGETX_ANY_COMMIT:-0}" != 1 && "$(git rev-parse HEAD)" != "$EDGETX_COMMIT" ]]; then
  echo "$EDGETX_SRC is at $(git rev-parse HEAD), expected $EDGETX_COMMIT" >&2
  echo "Check that commit out, or set EDGETX_ANY_COMMIT=1." >&2
  exit 1
fi
# gnd patches on the EdgeTX simulator (external module S.Port bridge, ...).
for p in "$PATCH_DIR"/*.patch; do
  [[ -e "$p" ]] || continue
  if git apply --reverse --check "$p" 2>/dev/null; then
    echo "already applied: $(basename "$p")"
  else
    git apply "$p"
    echo "applied: $(basename "$p")"
  fi
done
export FLAVOR="${FLAVOR:-tx16s}"
tools/build-wasm-modules.sh "$EDGETX_SRC" "${EDGETX_SRC}/output"
cp -v "${EDGETX_SRC}/output/edgetx-${FLAVOR}-simulator.wasm" \
  "${OUT_DIR}/edgetx-tx16s-simulator.wasm"
{
  echo "EdgeTX https://github.com/EdgeTX/edgetx $(git rev-parse HEAD)"
  for p in "$PATCH_DIR"/*.patch; do echo "patch $(basename "$p") sha256 $(sha256sum < "$p" | cut -d' ' -f1)"; done
  echo "wasm sha256 $(sha256sum < "${OUT_DIR}/edgetx-tx16s-simulator.wasm" | cut -d' ' -f1)"
} > "${OUT_DIR}/edgetx-tx16s-simulator.txt"
echo "Installed wasm to ${OUT_DIR}/edgetx-tx16s-simulator.wasm"
