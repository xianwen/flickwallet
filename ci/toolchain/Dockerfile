# Flick Wallet Android toolchain image (linux/amd64).
# Holds only the build toolchains; no project files, Gradle cache, or Cargo dependencies.
# Every download is pinned to an exact version and verified against a checksum,
# except the apt packages from Ubuntu's signed archive.
FROM --platform=linux/amd64 eclipse-temurin:17-jdk-noble@sha256:1f007816337aa8825999d48a14f2891baee0a52fafe572c17d0b88ddb4163158

ARG CMDLINE_TOOLS_BUILD=17093898
ARG CMDLINE_TOOLS_SHA1=004febf4fc1c08a429c3a8bb9811ce5b48c69652
ARG ANDROID_PLATFORM=platforms;android-37.2
ARG ANDROID_BUILD_TOOLS=36.0.0
ARG ANDROID_NDK=27.3.13750724
ARG ANDROID_PLATFORM_TOOLS=37.0.3
ARG RUSTUP_VERSION=1.29.3
ARG RUSTUP_SHA256=b1c8cb14e30889e7e2999e6b69e62d9e9b9ffc0f4df8180564d306d9680e6c55
# Keep in step with rust-toolchain.toml at the repo root.
ARG RUST_VERSION=1.100.1
ARG CARGO_NDK_VERSION=4.1.2
# Matches the uniffi version and crate SHA-256 in rust/core/Cargo.lock.
ARG UNIFFI_VERSION=0.33.0
ARG UNIFFI_CRATE_SHA256=555ca4a960ec148b0448352af0e06b41c11c553c544cf729d6309ce5fc31841b

ENV DEBIAN_FRONTEND=noninteractive \
    ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    ANDROID_NDK_HOME=/opt/android-sdk/ndk/${ANDROID_NDK} \
    RUSTUP_HOME=/opt/rustup \
    CARGO_HOME=/opt/cargo \
    PATH=/opt/cargo/bin:/opt/android-sdk/cmdline-tools/latest/bin:/opt/android-sdk/build-tools/${ANDROID_BUILD_TOOLS}:${PATH}

# build-essential: host linker for cargo build scripts and tests.
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl git jq unzip xz-utils build-essential \
 && rm -rf /var/lib/apt/lists/*

# Android SDK. sdkmanager verifies each package against Google's repository index.
RUN curl -fsSLo /tmp/cmdline-tools.zip "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_BUILD}_latest.zip" \
 && echo "${CMDLINE_TOOLS_SHA1}  /tmp/cmdline-tools.zip" | sha1sum -c - \
 && mkdir -p "${ANDROID_HOME}/cmdline-tools" \
 && unzip -q /tmp/cmdline-tools.zip -d /tmp/ct \
 && mv /tmp/ct/cmdline-tools "${ANDROID_HOME}/cmdline-tools/latest" \
 && rm -rf /tmp/cmdline-tools.zip /tmp/ct \
 && yes | sdkmanager --licenses > /dev/null \
 && sdkmanager --install "${ANDROID_PLATFORM}" "build-tools;${ANDROID_BUILD_TOOLS}" "ndk;${ANDROID_NDK}" platform-tools > /dev/null \
 && rm -rf /root/.android/cache "${ANDROID_HOME}/.temp" \
 && grep -qx "Pkg.Revision=${ANDROID_PLATFORM_TOOLS}" "${ANDROID_HOME}/platform-tools/source.properties" \
 && sdkmanager --list_installed

# Rust: rustup-init verified by SHA-256, pinned toolchain with Android targets and clippy.
RUN curl -fsSLo /tmp/rustup-init "https://static.rust-lang.org/rustup/archive/${RUSTUP_VERSION}/x86_64-unknown-linux-gnu/rustup-init" \
 && echo "${RUSTUP_SHA256}  /tmp/rustup-init" | sha256sum -c - \
 && chmod +x /tmp/rustup-init \
 && /tmp/rustup-init -y --no-modify-path --profile minimal --default-toolchain "${RUST_VERSION}" \
      --component clippy --target aarch64-linux-android --target x86_64-linux-android \
 && rm /tmp/rustup-init \
 && cargo install --locked "cargo-ndk@${CARGO_NDK_VERSION}" \
 && rm -rf "${CARGO_HOME}/registry" "${CARGO_HOME}/git" \
 && rustc --version && cargo ndk --version && cargo clippy --version

# uniffi-bindgen at the crate's pinned uniffi version (verified against Cargo.lock checksum).
RUN curl -fsSLo /tmp/uniffi.crate "https://static.crates.io/crates/uniffi/uniffi-${UNIFFI_VERSION}.crate" \
 && echo "${UNIFFI_CRATE_SHA256}  /tmp/uniffi.crate" | sha256sum -c - \
 && mkdir /tmp/uniffi && tar -xzf /tmp/uniffi.crate -C /tmp/uniffi --strip-components=1 \
 && cargo install --locked --path /tmp/uniffi --features cli --bin uniffi-bindgen \
 && rm -rf /tmp/uniffi /tmp/uniffi.crate "${CARGO_HOME}/registry" "${CARGO_HOME}/git" \
 && test "$(uniffi-bindgen --version)" = "uniffi-bindgen ${UNIFFI_VERSION}"

LABEL org.opencontainers.image.title="flick-android-toolchain" \
      org.opencontainers.image.description="JDK 17, Android SDK 37.2, build-tools 36.0.0, NDK r27d, Rust 1.100.1 + clippy, cargo-ndk 4.1.2, uniffi-bindgen 0.33.0, platform-tools 37.0.3"
