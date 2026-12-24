# Third-party software

| Component | License | Source |
| --- | --- | --- |
| EdgeTX simulator, `app/src/main/assets/edgetx/edgetx-tx16s-simulator.wasm` | GPL-2.0 | https://github.com/EdgeTX/edgetx with `scripts/edgetx-patches/`, built by `scripts/build-edgetx-wasm.sh` |
| EdgeTX SD card content and sounds, `edgetx-sd-seed.zip` (added at build time) and `samples/tx16s/` | see the source repositories | https://github.com/EdgeTX/edgetx-sdcard, https://github.com/EdgeTX/edgetx-sdcard-sounds |
| WebAssembly Micro Runtime 2.4.4 | Apache-2.0 WITH LLVM-exception | https://github.com/bytecodealliance/wasm-micro-runtime |

The EdgeTX commit of the simulator committed on 2026-11-13 was not recorded. `scripts/edgetx.commit`
is EdgeTX `main` just before the patches were made; they apply to it. The next build records its
commit, patches and SHA-256 in `edgetx-tx16s-simulator.txt` beside the wasm.
