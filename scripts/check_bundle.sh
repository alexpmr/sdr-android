#!/usr/bin/env bash
# Confere um AAB antes do envio ao Google Play: estrutura, identificador, versão, API e permissões.
set -euo pipefail
aab="$1"
tool="${RUNNER_TEMP:-/tmp}/bundletool-1.18.1.jar"
if [ ! -s "$tool" ]; then
  curl -fsSL -o "$tool" https://github.com/google/bundletool/releases/download/1.18.1/bundletool-all-1.18.1.jar
fi
echo "675786493983787ffa11550bdb7c0715679a44e1643f3ff980a529e9c822595c  $tool" | sha256sum -c - > /dev/null

java -jar "$tool" validate --bundle "$aab" > /dev/null
manifest() { java -jar "$tool" dump manifest --bundle "$aab" --xpath "$1"; }
expect() {
  if [ "$2" != "$3" ]; then echo "::error::$1: esperado '$3', encontrado '$2'"; exit 1; fi
  echo "OK | $1 | $2"
}
expect "applicationId" "$(manifest /manifest/@package)" com.pt2vhf.sdr
expect "targetSdkVersion" "$(manifest /manifest/uses-sdk/@android:targetSdkVersion)" 36
expect "minSdkVersion" "$(manifest /manifest/uses-sdk/@android:minSdkVersion)" 28
expect "versionName" "$(manifest /manifest/@android:versionName)" "$(sed -n "s/.*versionName '\(.*\)'/\1/p" app/build.gradle)"
expect "permissões" "$(manifest /manifest/uses-permission/@android:name | sort | xargs)" \
  "android.permission.INTERNET android.permission.RECORD_AUDIO"
if [ -n "$(manifest /manifest/application/@android:debuggable)" ]; then
  echo "::error::O AAB está marcado como depurável."; exit 1
fi
# Sem código nativo, a exigência de páginas de 16 KB não se aplica.
expect "bibliotecas nativas" "$(unzip -l "$aab" | grep -c '\.so$' || true)" 0
