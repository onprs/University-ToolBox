#!/usr/bin/env bash
# 交叉编译单一聚合 Go+JNI 原生内核 libbyebyeocs_core.so（arm64-v8a / armeabi-v7a / x86_64），
# 启用外置字形参考库（secretfont_external）与 Android 15+ 16KB ELF LOAD 页对齐校验。
#
# 前置工具（仅重编原生内核时需要；公开常规构建直接使用预编译产物，无需 Go 或 NDK）：
#   - Go 1.26+
#   - Android NDK 27+（ANDROID_NDK_HOME / ANDROID_NDK_ROOT / local.properties sdk.dir 自动探测）
#
# 可选环境变量：
#   - ANDROID_API_LEVEL     默认 26（与项目 minSdk 对齐）
#   - LOCAL_CHAOXING_DIR    本地联调覆写 ByebyeOCS-Chaoxing 路径（临时 GOWORK，不改动 go.mod）
#   - LOCAL_TIKU_DIR        本地联调覆写 ByebyeOCS-Tiku 路径（临时 GOWORK，不改动 go.mod）
#   - LOCAL_POCKETUNI_DIR   本地联调覆写 PocketUni 路径（临时 GOWORK，不改动 go.mod）

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
OUT_JNILIBS="$REPO_ROOT/core/byebyeocs-native/src/main/jniLibs"
MANIFEST_OUT="$REPO_ROOT/core/byebyeocs-native/prebuilt-manifest.json"
ANDROID_API="${ANDROID_API_LEVEL:-26}"

resolve_ndk() {
  if [[ -n "${ANDROID_NDK_HOME:-}" && -d "$ANDROID_NDK_HOME/toolchains" ]]; then
    echo "$ANDROID_NDK_HOME"
    return 0
  fi
  if [[ -n "${ANDROID_NDK_ROOT:-}" && -d "$ANDROID_NDK_ROOT/toolchains" ]]; then
    echo "$ANDROID_NDK_ROOT"
    return 0
  fi
  local sdk_dir="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [[ -z "$sdk_dir" && -f "$REPO_ROOT/local.properties" ]]; then
    sdk_dir="$(grep -E '^sdk\.dir=' "$REPO_ROOT/local.properties" | head -n 1 | cut -d'=' -f2- | sed 's/\\:/:/g; s/\\\\/\\/g' || true)"
  fi
  if [[ -n "$sdk_dir" && -d "$sdk_dir/ndk" ]]; then
    local candidate
    for candidate in "$sdk_dir"/ndk/*; do
      if [[ -d "$candidate/toolchains" ]]; then
        echo "$candidate"
        return 0
      fi
    done
  fi
  return 1
}

NDK_DIR="$(resolve_ndk || true)"
if [[ -z "$NDK_DIR" ]]; then
  echo "错误：未找到完整 Android NDK，请设置 ANDROID_NDK_HOME 或在 Android SDK 中安装 NDK 27+。" >&2
  exit 1
fi

HOST_TAG=""
case "$(uname -s)" in
  Linux)  HOST_TAG="linux-x86_64" ;;
  Darwin) HOST_TAG="darwin-x86_64" ;;
  *) echo "错误：当前主机系统 $(uname -s) 不支持此构建脚本。" >&2; exit 1 ;;
esac

TOOLCHAIN_BIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"
READELF_BIN="$TOOLCHAIN_BIN/llvm-readelf"
NM_BIN="$TOOLCHAIN_BIN/llvm-nm"
if [[ ! -d "$TOOLCHAIN_BIN" ]]; then
  echo "错误：未在 $TOOLCHAIN_BIN 找到 NDK LLVM 工具链。" >&2
  exit 1
fi

TEMP_GOWORK=""
cleanup() {
  if [[ -n "$TEMP_GOWORK" && -f "$TEMP_GOWORK" ]]; then
    rm -f "$TEMP_GOWORK"
  fi
}
trap cleanup EXIT

if [[ -n "${LOCAL_CHAOXING_DIR:-}" || -n "${LOCAL_TIKU_DIR:-}" || -n "${LOCAL_POCKETUNI_DIR:-}" ]]; then
  TEMP_GOWORK="$(mktemp "${TMPDIR:-/tmp}/byebyeocs.XXXXXX.work")"
  {
    echo "go 1.26.0"
    echo "use ("
    echo "  \"$SCRIPT_DIR\""
    [[ -n "${LOCAL_CHAOXING_DIR:-}" ]] && echo "  \"$LOCAL_CHAOXING_DIR\""
    [[ -n "${LOCAL_TIKU_DIR:-}" ]] && echo "  \"$LOCAL_TIKU_DIR\""
    [[ -n "${LOCAL_POCKETUNI_DIR:-}" ]] && echo "  \"$LOCAL_POCKETUNI_DIR\""
    echo ")"
  } > "$TEMP_GOWORK"
  export GOWORK="$TEMP_GOWORK"
fi

cd "$SCRIPT_DIR"

echo "正在运行宿主 Go 聚合单测..."
go test -v ./...

mkdir -p "$OUT_JNILIBS"

build_abi() {
  local abi="$1"
  local goarch="$2"
  local cc_name="$3"
  local out_dir="$OUT_JNILIBS/$abi"
  local out_so="$out_dir/libbyebyeocs_core.so"
  mkdir -p "$out_dir"

  echo "正在交叉编译 $abi (GOARCH=$goarch, API=$ANDROID_API)..."
  local env_extra=()
  if [[ "$abi" == "armeabi-v7a" ]]; then
    env_extra+=("GOARM=7")
  fi
  env "${env_extra[@]}" \
    CGO_ENABLED=1 \
    GOOS=android \
    GOARCH="$goarch" \
    CC="$TOOLCHAIN_BIN/$cc_name" \
    CGO_LDFLAGS="-Wl,-z,max-page-size=16384" \
    go build \
      -trimpath \
      -tags="secretfont_external" \
      -buildmode=c-shared \
      -ldflags="-s -w" \
      -o "$out_so" \
      .
  rm -f "$out_dir/libbyebyeocs_core.h"

  # 校验 JNI_OnLoad 与核心 JNI 导出符号存在（先缓存符号表，避免 pipefail 下 grep -q 触发 SIGPIPE）
  local dyn_symbols
  dyn_symbols="$("$NM_BIN" -D "$out_so")"
  if ! grep -q ' JNI_OnLoad$' <<< "$dyn_symbols"; then
    echo "错误：$out_so 缺失 JNI_OnLoad 导出符号！" >&2
    exit 1
  fi
  if ! grep -q ' Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativeCxInvoke$' <<< "$dyn_symbols"; then
    echo "错误：$out_so 缺失学习通 JNI 桥接导出符号！" >&2
    exit 1
  fi
  if ! grep -q ' Java_io_github_onprs_universitytoolbox_core_byebyeocsnative_ByebyeocsJniBridge_nativePuInvoke$' <<< "$dyn_symbols"; then
    echo "错误：$out_so 缺失第二课堂 JNI 桥接导出符号！" >&2
    exit 1
  fi

  # 校验 64 位 ABI 满足 Android 15+ 16KB 页对齐
  if [[ "$abi" == "arm64-v8a" || "$abi" == "x86_64" ]]; then
    if ! "$READELF_BIN" -lW "$out_so" | awk '
      function h2d(s, v, i, c, d) {
        s = tolower(s)
        if (substr(s,1,2) == "0x") {
          v = 0
          for (i = 3; i <= length(s); i++) {
            c = substr(s, i, 1)
            d = index("0123456789abcdef", c) - 1
            if (d < 0) return -1
            v = v * 16 + d
          }
          return v
        }
        return s + 0
      }
      $1 == "LOAD" {
        loads++
        off = h2d($2); vaddr = h2d($3); al = h2d($NF)
        if (al < 16384 || (al % 16384) != 0 || (off % 16384) != (vaddr % 16384)) bad = 1
      }
      END { if (loads == 0 || bad) exit 1 }
    '; then
      echo "错误：$out_so 未通过 16KB ELF 页对齐校验！" >&2
      exit 1
    fi
    echo "  16KB 页对齐与 JNI 符号校验通过：$out_so"
  else
    echo "  JNI 符号校验通过：$out_so"
  fi
}

build_abi "arm64-v8a" "arm64" "aarch64-linux-android${ANDROID_API}-clang"
build_abi "armeabi-v7a" "arm" "armv7a-linux-androideabi${ANDROID_API}-clang"
build_abi "x86_64" "amd64" "x86_64-linux-android${ANDROID_API}-clang"

CX_VER="$(go list -m -f '{{.Version}}' github.com/onprs/ByebyeOCS-Chaoxing)"
TIKU_VER="$(go list -m -f '{{.Version}}' github.com/onprs/ByebyeOCS-Tiku)"
PU_VER="$(go list -m -f '{{.Version}}' github.com/onprs/PocketUni)"
GO_VER="$(go env GOVERSION)"
SHA_ARM64="$(sha256sum "$OUT_JNILIBS/arm64-v8a/libbyebyeocs_core.so" | awk '{print $1}')"
SHA_ARMV7="$(sha256sum "$OUT_JNILIBS/armeabi-v7a/libbyebyeocs_core.so" | awk '{print $1}')"
SHA_X8664="$(sha256sum "$OUT_JNILIBS/x86_64/libbyebyeocs_core.so" | awk '{print $1}')"

cat > "$MANIFEST_OUT" <<EOF
{
  "abiVersion": 1,
  "goVersion": "${GO_VER}",
  "androidApi": ${ANDROID_API},
  "tags": ["secretfont_external"],
  "upstreams": {
    "chaoxing": "${CX_VER}",
    "tiku": "${TIKU_VER}",
    "pocketuni": "${PU_VER}"
  },
  "libraries": {
    "arm64-v8a": {
      "file": "src/main/jniLibs/arm64-v8a/libbyebyeocs_core.so",
      "sha256": "${SHA_ARM64}"
    },
    "armeabi-v7a": {
      "file": "src/main/jniLibs/armeabi-v7a/libbyebyeocs_core.so",
      "sha256": "${SHA_ARMV7}"
    },
    "x86_64": {
      "file": "src/main/jniLibs/x86_64/libbyebyeocs_core.so",
      "sha256": "${SHA_X8664}"
    }
  }
}
EOF

echo "全部 3 个 ABI 原生库构建与校验完成，清单已写入：$MANIFEST_OUT"
