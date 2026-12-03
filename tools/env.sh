# Source before invoking Gradle directly: . tools/env.sh
# Uses installed shared tools; it does not install or update toolchain versions.
export DEV_TOOLS_HOME="${DEV_TOOLS_HOME:-$HOME/dev-tools}"
export ANDROID_DEV_JDK=21
. "$DEV_TOOLS_HOME/env.sh"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export PATH="$ANDROID_HOME/cmake/3.22.1/bin:$PATH"
# Keep this project's existing debug signing/preferences location.
export ANDROID_USER_HOME="$HOME/.android"

# Project-only private inputs; the shared tool environment never loads secrets.
export READER_SECRETS_DIR="${READER_SECRETS_DIR:-${DEV_SECRETS_HOME:-$HOME/dev-secrets}/404reader}"
export READER_SIGNING_STOREFILE="${READER_SIGNING_STOREFILE:-$READER_SECRETS_DIR/404reader.p12}"
export READER_SIGNING_PROPERTIES="${READER_SIGNING_PROPERTIES:-$READER_SECRETS_DIR/signing.properties}"
export GH_CONFIG_DIR="${GH_CONFIG_DIR:-$READER_SECRETS_DIR/github-cli}"
