# Sourced by build.sh and test.sh: finds the Android SDK for $MIN_SDK and a JDK.
# Sets SDK, JAR (android.jar), BT (newest build-tools), KEYSTORE, KEYPASS and exports JAVA_HOME;
# exits if the SDK or JDK is missing.
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z $SDK ]]; then
  for d in /opt/homebrew/share/android-commandlinetools /usr/local/share/android-commandlinetools \
           "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "$HOME/android-sdk"; do
    if [[ -f $d/platforms/android-$MIN_SDK/android.jar ]]; then SDK=$d; break; fi
  done
fi
JAR=$SDK/platforms/android-$MIN_SDK/android.jar
BT=$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1 || true)
[[ -n $SDK ]] || { echo "error: Android SDK not found — set ANDROID_HOME (README step 2)" >&2; exit 1; }
[[ -f $JAR ]] || { echo "error: $JAR missing — sdkmanager 'platforms;android-$MIN_SDK'" >&2; exit 1; }
[[ -x $BT/aapt2 ]] || { echo "error: no build-tools in $SDK — sdkmanager 'build-tools;34.0.0'" >&2; exit 1; }

if [[ -z ${JAVA_HOME:-} || ! -x ${JAVA_HOME:-}/bin/javac ]]; then
  # Homebrew (Apple silicon, then Intel), macOS's own lookup, then the javac on PATH (Linux)
  javac_on_path=$(command -v javac 2>/dev/null || true)
  [[ -n $javac_on_path ]] && javac_on_path=$(dirname "$(dirname "$(readlink -f "$javac_on_path" 2>/dev/null || echo "$javac_on_path")")")
  JAVA_HOME=
  for j in /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
           /opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home \
           /usr/local/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
           "$(/usr/libexec/java_home -v 17+ 2>/dev/null || true)" \
           "$javac_on_path"; do
    if [[ -n $j && -x $j/bin/javac ]]; then JAVA_HOME=$j; break; fi
  done
fi
if [[ ! -x ${JAVA_HOME:-}/bin/javac ]]; then
  echo "error: no JDK 17 found — Mac: brew install openjdk@17 · Linux/WSL: sudo apt install openjdk-17-jdk" >&2
  exit 1
fi
export JAVA_HOME

# the signing key every APK from this folder shares (updates must keep the same key)
KEYSTORE=${DUMBTV_KEYSTORE:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/release.keystore}
# Its password: DUMBTV_KEYPASS, else release.keystore.pass (made with a new key, random), else the
# old fixed default for keys made before that file existed.
if [[ -n ${DUMBTV_KEYPASS:-} ]]; then KEYPASS=$DUMBTV_KEYPASS
elif [[ -f $KEYSTORE.pass ]]; then KEYPASS=$(cat "$KEYSTORE.pass")
else KEYPASS=dumbtvhome; fi
