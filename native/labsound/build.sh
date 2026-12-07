#!/usr/bin/env bash
set -euxo pipefail
APP="$1"
ROOT="$(cd "$(dirname "$0")" && pwd)"
VENDOR="$(mktemp -d)"
trap 'rm -rf "$VENDOR"' EXIT
PIN=b5de2522b64a382f9e4e14520ecd395d068d1cda
git -C "$VENDOR" init -q
git -C "$VENDOR" fetch --depth 1 https://github.com/LabSound/LabSound.git "$PIN"
git -C "$VENDOR" checkout --detach FETCH_HEAD
test "$(git -C "$VENDOR" rev-parse HEAD)" = "$PIN"
mkdir -p "$VENDOR/shim/LabSound/core" "$VENDOR/shim/LabSound/extended" "$VENDOR/shim/internal"
cat > "$VENDOR/shim/LabSound/core/AudioNode.h" <<'EOF'
#pragma once
#include <cstddef>
namespace lab { struct AudioNode { static constexpr int ProcessingSizeInFrames=128; }; }
EOF
cat > "$VENDOR/shim/LabSound/extended/AudioContextLock.h" <<'EOF'
#pragma once
namespace lab {
class AudioContext { float rate_; public: explicit AudioContext(float r):rate_(r){} float sampleRate() const {return rate_;} };
class ContextRenderLock { AudioContext* c_; public: explicit ContextRenderLock(AudioContext* c):c_(c){} AudioContext* context(){return c_;} };
}
EOF
cat > "$VENDOR/shim/internal/DelayProcessor.h" <<'EOF'
#pragma once
#include <memory>
namespace lab {
class AudioDSPKernelProcessor { public: virtual ~AudioDSPKernelProcessor()=default; };
class AudioSetting { public: float valueFloat() const {return 0.f;} };
class DelayProcessor: public AudioDSPKernelProcessor {
public: double maxDelayTime() const {return 0.0;} std::shared_ptr<AudioSetting> delayTime(){return {};}
};
}
EOF
cat > "$VENDOR/shim/internal/Assertions.h" <<'EOF'
#pragma once
#include <cassert>
#define ASSERT(x) assert(x)
EOF
python3 - "$VENDOR" <<'PY'
from pathlib import Path
import sys
p=Path(sys.argv[1])/"src/internal/DelayDSPKernel.h"
s=p.read_text()
needle="    void setDelayFrames(double numberOfFrames) { m_desiredDelayFrames = numberOfFrames; }"
assert s.count(needle)==1
p.write_text(s.replace(needle,needle+"\n    // External production clock already smooths/crossfades coordinates.\n    void setExternalDelayFrames(double frames) { setDelayFrames(frames); m_firstTime = true; }"))
PY
INCLUDES=(-I"$VENDOR/shim" -I"$VENDOR/include" -I"$VENDOR/src")
SOURCES=("$VENDOR/src/internal/src/DelayDSPKernel.cpp" "$VENDOR/src/internal/src/Biquad.cpp" "$VENDOR/src/internal/src/AudioUtilities.cpp")
g++ -std=c++17 -O2 -DLABSOUND_HOST_TEST "${INCLUDES[@]}" "${SOURCES[@]}" "$ROOT/bridge.cpp" -o /tmp/labsound-test
/tmp/labsound-test
# Exercise the exact Kotlin -> JNI -> LabSound -> PCM production path.
mkdir -p /tmp/labsound-jni
g++ -std=c++17 -O2 -fPIC -shared -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" "${INCLUDES[@]}" "${SOURCES[@]}" "$ROOT/bridge.cpp" -o /tmp/labsound-jni/libfrequalizer_labsound.so
SRC="$APP/java/com/example/rotaryisolator"
kotlinc "$SRC/SchroederReverb.kt" "$SRC/StereoFxProcessor.kt" "$ROOT/../../tests/LabSoundIntegrationTest.kt" -include-runtime -d /tmp/labsound-integration.jar
java -Xmx1500m -Djava.library.path=/tmp/labsound-jni -jar /tmp/labsound-integration.jar
TOOLCHAIN="${ANDROID_HOME:-/usr/local/lib/android/sdk}/ndk/27.2.12479018/toolchains/llvm/prebuilt/linux-x86_64/bin"
for entry in "arm64-v8a:aarch64-linux-android28" "armeabi-v7a:armv7a-linux-androideabi28" "x86_64:x86_64-linux-android28"; do
  ABI="${entry%%:*}"
  TARGET="${entry#*:}"
  mkdir -p "$APP/jniLibs/$ABI"
  "$TOOLCHAIN/$TARGET-clang++" -std=c++17 -O2 -fPIC -shared -static-libstdc++ -Wl,--no-undefined -Wl,-z,max-page-size=16384 "${INCLUDES[@]}" "${SOURCES[@]}" "$ROOT/bridge.cpp" -o "$APP/jniLibs/$ABI/libfrequalizer_labsound.so"
done
mkdir -p "$APP/assets/labsound"
cp "$VENDOR/LICENSE" "$VENDOR/COPYING" "$ROOT/README.md" "$APP/assets/labsound/"
