# Optional offline TinyASR
Linux x86_64 / WSL: install Android NDK r28c, Rust 1.101.0 with rustup,
Git, and standard build tools. Install the pinned toolchain with `rustup toolchain install 1.101.0 --profile minimal`. Set ANDROID_NDK_HOME, then run
`bash tools/voice/build-tinyasr.sh` before Gradle. The script pulls the exact
upstream git revision, verifies both compressed model hashes, builds native
libraries for arm64-v8a, armeabi-v7a, x86 and x86_64, and copies original licenses.
These generated artifacts are not tracked in the repository. No Android
runtime model download or cloud request is needed. The remainder of the
application can still build without native artifacts, but voice recognition
then reports unavailable; release distributions must include them.
