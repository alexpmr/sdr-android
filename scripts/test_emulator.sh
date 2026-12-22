#!/usr/bin/env bash
# Instala o app e o APK de teste no emulador conectado e executa os cenários instrumentados.
set -euo pipefail
app=com.pt2vhf.sdr
out=emulator-output
mkdir -p "$out"
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# Só o root do emulador pode desativar o driver de teste, para simular um celular sem SDR.
adb root
adb wait-for-device
driver="$app.test/io.github.alexpmr.sdrandroid.FakeDriverActivity"

failed=0
for scenario in receiver usb mic; do
  if [ "$scenario" = mic ]; then adb shell pm disable "$driver"; else adb shell pm enable "$driver"; fi
  adb shell pm clear "$app" > /dev/null
  adb logcat -c || true
  adb shell am instrument -w -r -e scenario "$scenario" \
    "$app.test/io.github.alexpmr.sdrandroid.ReceiverGestureVerification" | tee "$out/$scenario.txt"
  # am instrument termina com 0 mesmo quando o teste falha, e só o modo -r mostra o código.
  if ! grep -q 'INSTRUMENTATION_CODE: -1' "$out/$scenario.txt"; then
    echo "::error::Cenário $scenario falhou"
    adb exec-out screencap -p > "$out/$scenario-falha.png" || true
    failed=1
  fi
  adb logcat -d > "$out/$scenario-logcat.txt" || true
  adb pull "/sdcard/Android/data/$app/files/." "$out/" || true
done
exit "$failed"
