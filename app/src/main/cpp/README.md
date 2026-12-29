RTL-SDR and libusb sources from https://github.com/signalwareltd/rtl_tcp_andro- (commit 7b9bf69). GPL-2.0-or-later and LGPL-2.1-or-later.
Changes (December 2026), in `rtlsdr/src/librtlsdr.c`: stopping or unplugging while another thread tunes no longer frees USB transfers that are still in use; stopping lets the last transfers finish instead of cancelling them, and each buffer is followed by a guard page, because some phone kernels write past the buffer of a cancelled transfer.

## decoder

Satellite decoding uses the engine of [SatDump](https://github.com/SatDump/SatDump) 1.2.2 (GPL-3.0, see `satdump/LICENSE`):

- `../jniLibs/arm64-v8a/libsatdump_core.so`, `lib*_support.so`, `libsimd_neon.so` and `../assets/satdump` come unmodified from
  [SatDump_Android_1.2.2.apk](https://github.com/SatDump/SatDump/releases/download/1.2.2/SatDump_Android_1.2.2.apk)
  (sha256 `780cc5d629ba0d06f249a4da18500032035f3990a86360770bcb57cb52702b50`). Plugins for SDR hardware, audio and the desktop interface are left out.
- `satdump/` holds the headers `decoder/` needs from the 1.2.2 source; `decoder/include` holds VOLK, FFTW and zstd headers, whose code is inside the core library.
- `decoder/funcube.*` and `decoder/meteor` come from [Passband](https://github.com/pahasara2003/passband).

`libsattrack_core.so` is built from [`core`](../../../../core) by Gradle; `app.sattrack` is its Kotlin side.

An app that includes all this has to be shared under the GPL-3.0.
