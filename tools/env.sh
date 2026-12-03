# Source before invoking Gradle directly: . tools/env.sh
# Uses installed shared tools; it does not install or update toolchain versions.
export DEV_TOOLS_HOME="${DEV_TOOLS_HOME:-$HOME/dev-tools}"
export ANDROID_DEV_JDK=21
. "$DEV_TOOLS_HOME/env.sh"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export PATH="$ANDROID_HOME/cmake/3.22.1/bin:$PATH"
# Keep this project's existing debug signing/preferences location.
export ANDROID_USER_HOME="$HOME/.android"
