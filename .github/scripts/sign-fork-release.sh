#!/usr/bin/env bash
set -euo pipefail
umask 077

recovery_certificate=${1:?Provide the public recovery certificate}
release_version=2.3.9.foss
build_tools="${ANDROID_HOME:?}/build-tools/37.0.0"
signing_dir=$(mktemp -d "${RUNNER_TEMP:?}/bvd-signing.XXXXXX")
trap 'rm -rf -- "$signing_dir"' EXIT
keystore="$signing_dir/release.p12"
password="$signing_dir/password"
backup_dir="$RUNNER_TEMP/fork-signing-backup"

# 仅在编译和测试成功后生成密钥，密码通过受限文件传递。
mkdir -m 700 "$backup_dir"
mkdir release-artifacts
openssl rand -hex 32 > "$password"
keytool -genkeypair -alias bilidownload-release -keyalg RSA -keysize 3072 \
    -sigalg SHA256withRSA -validity 10000 -storetype PKCS12 \
    -dname 'CN=BiliDownload Fork Release, O=isarmg' \
    -keystore "$keystore" -storepass:file "$password" 2>/dev/null
expected_cert=$(keytool -exportcert -alias bilidownload-release \
    -keystore "$keystore" -storepass:file "$password" | sha256sum | awk '{print $1}')

# 签名文件留在 runner，仅导出指定本地恢复证书能解密的备份。
python3 - "$keystore" "$password" <<'PY' | \
    openssl cms -encrypt -binary -aes-256-gcm -outform DER \
        -recip "$recovery_certificate" -keyopt rsa_padding_mode:oaep \
        -keyopt rsa_oaep_md:sha256 -out "$backup_dir/signing-key.cms"
import base64
import json
import sys
from pathlib import Path

keystore, password = map(Path, sys.argv[1:])
json.dump({"pkcs12": base64.b64encode(keystore.read_bytes()).decode("ascii"),
           "password": password.read_text().rstrip("\r\n")}, sys.stdout)
PY

# 同一签名证书用于四个 ABI，发布前验证版本、架构和签名指纹。
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    unsigned="app/build/outputs/apk/release/app-$abi-release-unsigned.apk"
    aligned="$signing_dir/$abi-aligned.apk"
    signed="release-artifacts/BiliDownload-$release_version-$abi.apk"
    test -s "$unsigned"
    "$build_tools/zipalign" -f -P 16 4 "$unsigned" "$aligned"
    "$build_tools/apksigner" sign --ks "$keystore" --ks-key-alias bilidownload-release \
        --ks-pass "file:$password" --v4-signing-enabled false --out "$signed" "$aligned"
    "$build_tools/zipalign" -c -P 16 4 "$signed"
    cert_report=$("$build_tools/apksigner" verify --print-certs "$signed")
    actual_cert=$(awk '/certificate SHA-256 digest:/{print $NF}' <<< "$cert_report" | sort -u)
    test "$actual_cert" = "$expected_cert"
    badging=$("$build_tools/aapt" dump badging "$signed")
    grep -Fq "package: name='cc.kafuu.bilidownload' versionCode='20309' versionName='$release_version'" <<< "$badging"
    grep -Fxq "native-code: '$abi'" <<< "$badging"
    rm -f -- "$aligned"
    printf 'Verified APK for %s.\n' "$abi"
done
printf 'Release signing certificate SHA-256 %s\n' "$expected_cert"
