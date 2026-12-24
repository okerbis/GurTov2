#!/usr/bin/env bash
# Standalone offline build. Use JDK 17, Gradle 8.14.3 distribution and Android SDK 35.
set -eu
cd "$(dirname "$0")"
src=../app/src/main/java/com/jarvis/glasses
lib="${GRADLE_HOME:?}/lib"
bt="${ANDROID_HOME:?}/build-tools/35.0.0"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
stdlib=$(echo "$lib"/kotlin-stdlib-[0-9]*.jar)
java -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
    -classpath "$stdlib:$sdk" -d "$out/lab.jar" "$src"/glasses/*.kt "$src"/ui/{LensLabActivity,LensToolsActivity,LensGestureActivity,LensGestureHub,LensGestureService,LensVoiceCommandActivity}.kt "$src"/vision/{ColorNamer,PhotoSpot,PreviewCrop,PreviewAnalysis}.kt LensFrame*.kt
"$bt/d8" --min-api 29 --lib "$sdk" --output "$out" "$out/lab.jar" "$stdlib"
mkdir "$out/assets"
cp ../NOTICE "$out/assets/"
cp "$lib/../LICENSE" "$out/assets/LICENSE"
"$bt/aapt2" compile --dir res -o "$out/resources.zip"
"$bt/aapt2" link "$out/resources.zip" -I "$sdk" --manifest AndroidManifest.xml -A "$out/assets" -o "$out/lab.apk"
(cd "$out" && jar uf lab.apk classes*.dex)
"$bt/zipalign" -f 4 "$out/lab.apk" "$out/aligned.apk"
keytool -genkeypair -keystore "$out/test.p12" -storepass android -keypass android -alias lab -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=Lens Lab Test"
"$bt/apksigner" sign --ks "$out/test.p12" --ks-pass pass:android --out JARVIS-Lens-Lab-0.6.0.apk "$out/aligned.apk"
"$bt/apksigner" verify JARVIS-Lens-Lab-0.6.0.apk
"$bt/aapt" dump permissions JARVIS-Lens-Lab-0.6.0.apk
