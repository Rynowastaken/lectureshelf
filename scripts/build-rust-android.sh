#!/usr/bin/env bash
set -euo pipefail

WITH_X86_64=0
CHECK_ONLY=0

usage() {
    cat <<EOF
Usage: $0 [--with-x86_64] [--check]

Options:
  --with-x86_64   Also build x86_64-linux-android (x86_64) in addition to arm64-v8a.
  --check         Validate NDK, LLVM toolchain, sysroot, and Rust targets without building.
  -h, --help      Show this help message.

Environment variables:
  ANDROID_NDK_HOME / ANDROID_NDK_ROOT   Explicit Android NDK directory.
  ANDROID_HOME / ANDROID_SDK_ROOT       Android SDK root (picks latest under ndk/).
  ANDROID_API_LEVEL                     Android API level (default: 29).
  ANDROID_NDK_HOST_TAG                  Optional override for toolchains/llvm/prebuilt/<tag>.
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --with-x86_64)
            WITH_X86_64=1
            shift
            ;;
        --check)
            CHECK_ONLY=1
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Error: Unknown argument: $1" >&2
            usage >&2
            exit 1
            ;;
    esac
done

if [[ -d "${CARGO_HOME:-$HOME/.cargo}/bin" ]]; then
    export PATH="${CARGO_HOME:-$HOME/.cargo}/bin:$PATH"
fi

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$REPO_ROOT/rust-core"
JNILIBS_DIR="$REPO_ROOT/android-app/app/src/main/jniLibs"
API_LEVEL="${ANDROID_API_LEVEL:-29}"

if [[ ! "$API_LEVEL" =~ ^[0-9]+$ ]]; then
    echo "Error: ANDROID_API_LEVEL must be a numeric API level (got '$API_LEVEL')." >&2
    exit 1
fi

WRAPPER_DIR=""
TMP_SO_FILES=()
cleanup() {
    local f
    for f in "${TMP_SO_FILES[@]:-}"; do
        if [[ -n "$f" && -e "$f" ]]; then
            rm -f "$f"
        fi
    done
    if [[ -n "$WRAPPER_DIR" && -d "$WRAPPER_DIR" ]]; then
        rm -rf "$WRAPPER_DIR"
    fi
}
trap cleanup EXIT

resolve_ndk_dir() {
    if [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
        if [[ -d "$ANDROID_NDK_HOME" ]]; then
            echo "$ANDROID_NDK_HOME"
            return
        fi
        echo "Error: ANDROID_NDK_HOME is set but does not exist: $ANDROID_NDK_HOME" >&2
        exit 1
    fi
    if [[ -n "${ANDROID_NDK_ROOT:-}" ]]; then
        if [[ -d "$ANDROID_NDK_ROOT" ]]; then
            echo "$ANDROID_NDK_ROOT"
            return
        fi
        echo "Error: ANDROID_NDK_ROOT is set but does not exist: $ANDROID_NDK_ROOT" >&2
        exit 1
    fi

    local sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -n "$sdk_root" && -d "$sdk_root/ndk" ]]; then
        local candidate
        local -a ndk_dirs=()
        for candidate in "$sdk_root"/ndk/[0-9]*; do
            if [[ -d "$candidate" ]]; then
                ndk_dirs+=("$(basename "$candidate")")
            fi
        done
        if [[ ${#ndk_dirs[@]} -gt 0 ]]; then
            local latest
            latest="$(printf '%s\n' "${ndk_dirs[@]}" | sort -V | tail -n 1)"
            if [[ -n "$latest" && -d "$sdk_root/ndk/$latest" ]]; then
                echo "$sdk_root/ndk/$latest"
                return
            fi
        fi
    fi

    if [[ -n "$sdk_root" && -d "$sdk_root/ndk-bundle" ]]; then
        echo "$sdk_root/ndk-bundle"
        return
    fi

    echo "Error: Could not locate Android NDK. Set ANDROID_NDK_HOME, ANDROID_NDK_ROOT, or ANDROID_HOME." >&2
    exit 1
}

detect_ndk_version() {
    local ndk_dir="$1"
    local props="$ndk_dir/source.properties"
    if [[ -f "$props" ]]; then
        local rev
        rev="$(awk -F '=' '/^[[:space:]]*Pkg\.Revision[[:space:]]*=/ { gsub(/^[[:space:]]+|[[:space:]]+|\r$/, "", $2); print $2; exit }' "$props")"
        if [[ -n "$rev" ]]; then
            echo "$rev"
            return
        fi
    fi
    basename "$ndk_dir"
}

resolve_toolchain_root() {
    local ndk_dir="$1"
    local prebuilt_base="$ndk_dir/toolchains/llvm/prebuilt"

    if [[ ! -d "$prebuilt_base" ]]; then
        echo "Error: Incomplete or unsupported Android NDK at $ndk_dir (missing $prebuilt_base)." >&2
        exit 1
    fi

    if [[ -n "${ANDROID_NDK_HOST_TAG:-}" ]]; then
        local explicit_root="$prebuilt_base/$ANDROID_NDK_HOST_TAG"
        if [[ -d "$explicit_root/bin" ]]; then
            echo "$explicit_root"
            return
        fi
        echo "Error: ANDROID_NDK_HOST_TAG='$ANDROID_NDK_HOST_TAG' not found at $explicit_root/bin." >&2
        exit 1
    fi

    local os arch
    os="$(uname -s)"
    arch="$(uname -m)"

    local -a preferred_tags=()
    case "$os-$arch" in
        Linux-x86_64)
            preferred_tags=("linux-x86_64")
            ;;
        Linux-aarch64|Linux-arm64)
            preferred_tags=("linux-aarch64" "linux-arm64" "aarch64" "linux-x86_64")
            ;;
        Darwin-arm64|Darwin-aarch64)
            preferred_tags=("darwin-aarch64" "darwin-arm64" "darwin-x86_64")
            ;;
        Darwin-x86_64)
            preferred_tags=("darwin-x86_64" "darwin-aarch64" "darwin-arm64")
            ;;
        MINGW*-x86_64|MSYS*-x86_64|CYGWIN*-x86_64)
            preferred_tags=("windows-x86_64")
            ;;
        *)
            preferred_tags=()
            ;;
    esac

    local tag
    for tag in "${preferred_tags[@]}"; do
        if [[ -d "$prebuilt_base/$tag/bin" ]]; then
            echo "$prebuilt_base/$tag"
            return
        fi
    done

    # Auto-detect under toolchains/llvm/prebuilt/* when host tag naming differs (e.g. NDK r29+/custom host tags).
    local candidate
    local -a found_roots=()
    for candidate in "$prebuilt_base"/*; do
        if [[ -d "$candidate/bin" ]]; then
            found_roots+=("$candidate")
        fi
    done

    if [[ ${#found_roots[@]} -eq 1 ]]; then
        echo "${found_roots[0]}"
        return
    elif [[ ${#found_roots[@]} -gt 1 ]]; then
        echo "Error: Multiple LLVM prebuilt directories found under $prebuilt_base, none matching host $os-$arch:" >&2
        printf '  - %s\n' "${found_roots[@]}" >&2
        echo "Set ANDROID_NDK_HOST_TAG to select one explicitly." >&2
        exit 1
    fi

    echo "Error: No valid NDK LLVM toolchain (prebuilt/*/bin) found under $prebuilt_base." >&2
    exit 1
}

resolve_sysroot_dir() {
    local ndk_dir="$1"
    local toolchain_root="$2"

    if [[ -d "$toolchain_root/sysroot/usr/include" && -d "$toolchain_root/sysroot/usr/lib" ]]; then
        echo "$toolchain_root/sysroot"
        return
    fi
    if [[ -d "$ndk_dir/sysroot/usr/include" && -d "$ndk_dir/sysroot/usr/lib" ]]; then
        echo "$ndk_dir/sysroot"
        return
    fi

    echo "Error: Incomplete NDK at $ndk_dir: sysroot (usr/include and usr/lib) not found under $toolchain_root/sysroot." >&2
    exit 1
}

validate_core_toolchain() {
    local -a missing_tools=()

    if [[ ! -x "$TOOLCHAIN_BIN/llvm-ar" ]]; then
        missing_tools+=("$TOOLCHAIN_BIN/llvm-ar")
    fi
    if [[ ! -x "$TOOLCHAIN_BIN/llvm-strip" ]]; then
        missing_tools+=("$TOOLCHAIN_BIN/llvm-strip")
    fi
    if [[ ! -x "$TOOLCHAIN_BIN/ld.lld" && ! -x "$TOOLCHAIN_BIN/lld" ]]; then
        missing_tools+=("$TOOLCHAIN_BIN/ld.lld (or lld)")
    fi

    if [[ ${#missing_tools[@]} -gt 0 ]]; then
        echo "Error: Incomplete NDK LLVM toolchain at $TOOLCHAIN_BIN. Missing required executable(s):" >&2
        printf '  - %s\n' "${missing_tools[@]}" >&2
        exit 1
    fi
}

create_clang_wrapper() {
    local base_tool="$1"
    local wrapper_name="$2"
    local target_triple_api="$3"

    if [[ -z "$WRAPPER_DIR" ]]; then
        WRAPPER_DIR="$(mktemp -d "${TMPDIR:-/tmp}/lectureshelf-ndk-wrappers.XXXXXX")"
    fi

    local wrapper_path="$WRAPPER_DIR/$wrapper_name"
    cat > "$wrapper_path" <<EOF
#!/usr/bin/env bash
exec "$base_tool" --target="$target_triple_api" --sysroot="$SYSROOT_DIR" "\$@"
EOF
    chmod +x "$wrapper_path"
    echo "$wrapper_path"
}

resolve_abi_compilers() {
    local clang_triple="$1"
    local target_triple_api="${clang_triple}${API_LEVEL}"
    local wrapper_cc="$TOOLCHAIN_BIN/${target_triple_api}-clang"
    local wrapper_cxx="$TOOLCHAIN_BIN/${target_triple_api}-clang++"
    local base_cc="$TOOLCHAIN_BIN/clang"
    local base_cxx="$TOOLCHAIN_BIN/clang++"

    # Validate sysroot libraries for the requested triple and API level.
    if [[ ! -d "$SYSROOT_DIR/usr/lib/$clang_triple" ]]; then
        echo "Error: NDK sysroot is missing libraries for $clang_triple ($SYSROOT_DIR/usr/lib/$clang_triple)." >&2
        exit 1
    fi
    if [[ ! -d "$SYSROOT_DIR/usr/lib/$clang_triple/$API_LEVEL" ]]; then
        echo "Error: NDK sysroot does not contain API level $API_LEVEL libraries for $clang_triple ($SYSROOT_DIR/usr/lib/$clang_triple/$API_LEVEL)." >&2
        echo "Check ANDROID_API_LEVEL or verify your NDK installation is complete." >&2
        exit 1
    fi

    if [[ -x "$wrapper_cc" && -x "$wrapper_cxx" ]]; then
        RESOLVED_CC="$wrapper_cc"
        RESOLVED_CXX="$wrapper_cxx"
        RESOLVED_MODE="target-wrapper"
        return
    fi

    # Fallback for NDK 29+ / wrapperless LLVM layouts using direct clang/clang++ with --target and --sysroot.
    if [[ -x "$base_cc" && -x "$base_cxx" ]]; then
        RESOLVED_CC="$(create_clang_wrapper "$base_cc" "${target_triple_api}-clang" "$target_triple_api")"
        RESOLVED_CXX="$(create_clang_wrapper "$base_cxx" "${target_triple_api}-clang++" "$target_triple_api")"
        RESOLVED_MODE="direct-clang-wrapper"
        return
    fi

    echo "Error: Missing NDK clang/clang++ compiler(s) for $target_triple_api under $TOOLCHAIN_BIN." >&2
    echo "Expected either:" >&2
    echo "  - $wrapper_cc and $wrapper_cxx" >&2
    echo "  - $base_cc and $base_cxx (direct clang fallback)" >&2
    exit 1
}

validate_rust_toolchain() {
    if ! command -v cargo >/dev/null 2>&1; then
        echo "Error: 'cargo' not found in PATH. Install Rust (https://rustup.rs) before building." >&2
        exit 1
    fi

    if command -v rustup >/dev/null 2>&1; then
        local installed_targets
        installed_targets="$(rustup target list --installed 2>/dev/null || true)"
        if [[ -n "$installed_targets" ]]; then
            local target
            local -a missing_targets=()
            for target in "$@"; do
                if ! printf '%s\n' "$installed_targets" | grep -qx "$target"; then
                    missing_targets+=("$target")
                fi
            done
            if [[ ${#missing_targets[@]} -gt 0 ]]; then
                echo "Error: Missing required Rust Android target(s): ${missing_targets[*]}" >&2
                echo "Install them with:" >&2
                echo "  rustup target add ${missing_targets[*]}" >&2
                exit 1
            fi
        fi
    fi
}

NDK_DIR="$(resolve_ndk_dir)"
NDK_VERSION="$(detect_ndk_version "$NDK_DIR")"
TOOLCHAIN_ROOT="$(resolve_toolchain_root "$NDK_DIR")"
TOOLCHAIN_BIN="$TOOLCHAIN_ROOT/bin"
HOST_TAG="$(basename "$TOOLCHAIN_ROOT")"
SYSROOT_DIR="$(resolve_sysroot_dir "$NDK_DIR" "$TOOLCHAIN_ROOT")"

validate_core_toolchain

declare -a TARGET_SPECS=("aarch64-linux-android:arm64-v8a:aarch64-linux-android")
declare -a RUST_TARGETS=("aarch64-linux-android")
if [[ "$WITH_X86_64" -eq 1 ]]; then
    TARGET_SPECS+=("x86_64-linux-android:x86_64:x86_64-linux-android")
    RUST_TARGETS+=("x86_64-linux-android")
fi

# Validate Rust toolchain and every requested ABI compiler/sysroot BEFORE invoking cargo build.
validate_rust_toolchain "${RUST_TARGETS[@]}"

declare -A ABI_CC=()
declare -A ABI_CXX=()
declare -A ABI_MODE=()

for spec in "${TARGET_SPECS[@]}"; do
    IFS=':' read -r rust_target android_abi clang_triple <<< "$spec"
    resolve_abi_compilers "$clang_triple"
    ABI_CC["$rust_target"]="$RESOLVED_CC"
    ABI_CXX["$rust_target"]="$RESOLVED_CXX"
    ABI_MODE["$rust_target"]="$RESOLVED_MODE"
done

if [[ "$CHECK_ONLY" -eq 1 ]]; then
    echo "NDK validation OK:"
    echo "  NDK dir:    $NDK_DIR"
    echo "  NDK ver:    $NDK_VERSION"
    echo "  Host tag:   $HOST_TAG"
    echo "  Toolchain:  $TOOLCHAIN_BIN"
    echo "  Sysroot:    $SYSROOT_DIR"
    echo "  API level:  $API_LEVEL"
    for spec in "${TARGET_SPECS[@]}"; do
        IFS=':' read -r rust_target android_abi clang_triple <<< "$spec"
        echo "  Target:     $rust_target ($android_abi) -> ${ABI_CC[$rust_target]} [${ABI_MODE[$rust_target]}]"
    done
    exit 0
fi

build_abi() {
    local rust_target="$1"
    local android_abi="$2"
    local clang_bin="${ABI_CC[$rust_target]}"
    local clangxx_bin="${ABI_CXX[$rust_target]}"
    local env_prefix env_lower existing_rustflags target_rustflags
    local built_so out_dir final_so tmp_so

    env_prefix="$(echo "$rust_target" | tr '[:lower:]-' '[:upper:]_')"
    env_lower="$(echo "$rust_target" | tr '-' '_')"

    # Preserve any caller-provided RUSTFLAGS while ensuring 16 KB ELF page alignment (Android 15+ / Google Play).
    local rustflags_var="CARGO_TARGET_${env_prefix}_RUSTFLAGS"
    existing_rustflags="${!rustflags_var:-${RUSTFLAGS:-}}"
    target_rustflags="-C link-arg=-Wl,-z,max-page-size=16384"
    if [[ -n "$existing_rustflags" ]]; then
        target_rustflags="$existing_rustflags $target_rustflags"
    fi

    echo "==> Building $rust_target ($android_abi) with NDK $NDK_VERSION ($HOST_TAG, ${ABI_MODE[$rust_target]})"
    env \
        "CC_${env_lower}=$clang_bin" \
        "CXX_${env_lower}=$clangxx_bin" \
        "AR_${env_lower}=$TOOLCHAIN_BIN/llvm-ar" \
        "CARGO_TARGET_${env_prefix}_LINKER=$clang_bin" \
        "CARGO_TARGET_${env_prefix}_AR=$TOOLCHAIN_BIN/llvm-ar" \
        "${rustflags_var}=$target_rustflags" \
        cargo build --locked --manifest-path "$RUST_DIR/Cargo.toml" --target "$rust_target" --release

    built_so="$RUST_DIR/target/$rust_target/release/libclass_recorder_core.so"
    if [[ ! -s "$built_so" ]]; then
        echo "Error: Expected non-empty Rust library not found after cargo build: $built_so" >&2
        exit 1
    fi

    out_dir="$JNILIBS_DIR/$android_abi"
    final_so="$out_dir/libclass_recorder_core.so"
    tmp_so="$out_dir/.libclass_recorder_core.so.tmp.$$"
    mkdir -p "$out_dir"
    TMP_SO_FILES+=("$tmp_so")

    cp "$built_so" "$tmp_so"
    "$TOOLCHAIN_BIN/llvm-strip" --strip-unneeded "$tmp_so"

    if [[ ! -s "$tmp_so" ]]; then
        echo "Error: Stripped native library is missing or empty: $tmp_so" >&2
        exit 1
    fi

    mv -f "$tmp_so" "$final_so"

    if [[ ! -s "$final_so" ]]; then
        echo "Error: Final native library is missing or empty: $final_so" >&2
        exit 1
    fi

    echo "    Verified -> $final_so ($(wc -c < "$final_so" | tr -d '[:space:]') bytes)"
}

for spec in "${TARGET_SPECS[@]}"; do
    IFS=':' read -r rust_target android_abi clang_triple <<< "$spec"
    build_abi "$rust_target" "$android_abi"
done
