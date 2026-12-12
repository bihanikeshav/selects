#!/usr/bin/env sh
# Times MobileCLIP-S0 image embeddings on a connected phone, using its real camera photos.
# Run from mobile/ after: ./gradlew assembleDebug assembleDebugAndroidTest
# Models: https://huggingface.co/Xenova/mobileclip_s0 (onnx/vision_model*.onnx) in $MODELS.
# Uses `am instrument` directly: Gradle's connected tests uninstall the app and erase its data.
set -eu
ADB="${ADB:-adb}"
MODELS="${MODELS:?set MODELS to a folder with vision_model*.onnx}"
export MSYS_NO_PATHCONV=1
"$ADB" install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
"$ADB" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
"$ADB" shell run-as app.selects.mobile mkdir -p files/bench
for model in "$MODELS"/vision_model*.onnx; do
  "$ADB" push "$model" /data/local/tmp/ >/dev/null
  name=$(basename "$model")
  "$ADB" shell "run-as app.selects.mobile cp /data/local/tmp/$name files/bench/$name && rm /data/local/tmp/$name"
done
# Optional filters: BENCH_MODELS=fp16 BENCH_PROVIDERS=CPU,NNAPI_FP16
# The benchmark cancels the app's background work so it does not compete; open the app to resume.
"$ADB" shell am instrument -w -e class app.selects.mobile.EmbeddingBenchmark \
  ${BENCH_MODELS:+-e models $BENCH_MODELS} ${BENCH_PROVIDERS:+-e providers $BENCH_PROVIDERS} \
  app.selects.mobile.test/androidx.test.runner.AndroidJUnitRunner | tail -3
"$ADB" shell run-as app.selects.mobile cat files/bench/results.txt
