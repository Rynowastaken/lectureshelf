#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SCRIPT_UNDER_TEST="$REPO_ROOT/scripts/build-rust-android.sh"

TMP_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/test-build-rust-android.XXXXXX")"
trap 'rm -rf "$TMP_ROOT"' EXIT

PASS_COUNT=0
FAIL_COUNT=0

pass() {
    PASS_COUNT=$((PASS_COUNT + 1))
    echo "[PASS] $1"
}

fail() {
    FAIL_COUNT=$((FAIL_COUNT + 1))
    echo "[FAIL] $1" >&2
}

assert_eq() {
    local actual="$1"
    local expected="$2"
    local msg="$3"
    if [[ "$actual" == "$expected" ]]; then
        pass "$msg"
    else
        fail "$msg (expected '$expected', got '$actual')"
    fi
}

assert_contains() {
    local haystack="$1"
    local needle="$2"
    local msg="$3"
    if [[ "$haystack" == *"$needle"* ]]; then
        pass "$msg"
    else
        fail "$msg (expected output to contain '$needle')"
        echo "  Output was:" >&2
        printf '    %s\n' "$haystack" >&2
    fi
}

setup_mock_repo() {
    local repo_dir="$1"
    rm -rf "$repo_dir"
    mkdir -p "$repo_dir/scripts" "$repo_dir/rust-core" "$repo_dir/android-app/app/src/main"
    cp "$SCRIPT_UNDER_TEST" "$repo_dir/scripts/build-rust-android.sh"
    chmod +x "$repo_dir/scripts/build-rust-android.sh"
    printf '[package]\nname = "class_recorder_core"\nversion = "0.2.0"\n' > "$repo_dir/rust-core/Cargo.toml"
}

create_mock_bin() {
    local bin_dir="$1"
    local cargo_mode="${2:-ok}" # ok | empty_so | fail_if_called
    local rustup_targets="${3:-aarch64-linux-android x86_64-linux-android}"
    mkdir -p "$bin_dir"

    cat > "$bin_dir/rustup" <<EOF
#!/usr/bin/env bash
if [[ "\$1" == "target" && "\$2" == "list" && "\$3" == "--installed" ]]; then
    for t in $rustup_targets; do
        echo "\$t"
    done
    exit 0
fi
exit 0
EOF
    chmod +x "$bin_dir/rustup"

    cat > "$bin_dir/cargo" <<EOF
#!/usr/bin/env bash
set -euo pipefail
if [[ "$cargo_mode" == "fail_if_called" ]]; then
    echo "MOCK_CARGO_SHOULD_NOT_HAVE_BEEN_CALLED" >&2
    exit 99
fi

manifest=""
target=""
while [[ \$# -gt 0 ]]; do
    case "\$1" in
        --manifest-path) manifest="\$2"; shift 2 ;;
        --target) target="\$2"; shift 2 ;;
        *) shift ;;
    esac
done

rust_dir="\$(dirname "\$manifest")"
out_dir="\$rust_dir/target/\$target/release"
mkdir -p "\$out_dir"

env_prefix="\$(echo "\$target" | tr '[:lower:]-' '[:upper:]_')"
linker_var="CARGO_TARGET_\${env_prefix}_LINKER"
rustflags_var="CARGO_TARGET_\${env_prefix}_RUSTFLAGS"
linker_val="\${!linker_var:-}"
rustflags_val="\${!rustflags_var:-}"

# Invoke the configured linker to verify direct/wrapper clang invocations work.
if [[ -n "\$linker_val" ]]; then
    "\$linker_val" --mock-probe > "\$out_dir/linker_probe.txt"
fi
echo "\$rustflags_val" > "\$out_dir/rustflags.txt"

if [[ "$cargo_mode" == "empty_so" ]]; then
    : > "\$out_dir/libclass_recorder_core.so"
else
    printf 'ELF_MOCK_SO_%s' "\$target" > "\$out_dir/libclass_recorder_core.so"
fi
EOF
    chmod +x "$bin_dir/cargo"
}

create_mock_ndk() {
    local ndk_dir="$1"
    local version="$2"
    local host_tag="$3"
    local layout_mode="$4" # wrappers | direct_clang
    local api_level="${5:-29}"

    local tc_root="$ndk_dir/toolchains/llvm/prebuilt/$host_tag"
    local tc_bin="$tc_root/bin"
    local sysroot="$tc_root/sysroot"
    mkdir -p "$tc_bin" "$sysroot/usr/include" \
        "$sysroot/usr/lib/aarch64-linux-android/$api_level" \
        "$sysroot/usr/lib/x86_64-linux-android/$api_level"

    cat > "$ndk_dir/source.properties" <<EOF
Pkg.Desc = Android NDK
Pkg.Revision = $version
EOF

    cat > "$tc_bin/llvm-ar" <<'EOF'
#!/usr/bin/env bash
exit 0
EOF
    cat > "$tc_bin/ld.lld" <<'EOF'
#!/usr/bin/env bash
exit 0
EOF
    cat > "$tc_bin/llvm-strip" <<'EOF'
#!/usr/bin/env bash
# Simulate stripping by keeping non-empty file intact
exit 0
EOF
    chmod +x "$tc_bin/llvm-ar" "$tc_bin/ld.lld" "$tc_bin/llvm-strip"

    if [[ "$layout_mode" == "wrappers" ]]; then
        for triple in aarch64-linux-android x86_64-linux-android; do
            for suffix in clang clang++; do
                cat > "$tc_bin/${triple}${api_level}-${suffix}" <<EOF
#!/usr/bin/env bash
echo "WRAPPER:${triple}${api_level}-${suffix} \$*"
EOF
                chmod +x "$tc_bin/${triple}${api_level}-${suffix}"
            done
        done
    else
        for tool in clang clang++; do
            cat > "$tc_bin/$tool" <<EOF
#!/usr/bin/env bash
echo "DIRECT:${tool} \$*"
EOF
            chmod +x "$tc_bin/$tool"
        done
    fi
}

echo "=== Running build-rust-android.sh verification suite ==="

# 1. Syntax check
if bash -n "$SCRIPT_UNDER_TEST"; then
    pass "bash -n syntax check"
else
    fail "bash -n syntax check"
fi

# 2. Legacy NDK r27/r28 layout (linux-x86_64 + target wrapper scripts)
REPO1="$TMP_ROOT/repo1"
MOCK_BIN1="$TMP_ROOT/bin1"
NDK28="$TMP_ROOT/ndk-28.2.13676358"
setup_mock_repo "$REPO1"
create_mock_bin "$MOCK_BIN1" "ok" "aarch64-linux-android"
create_mock_ndk "$NDK28" "28.2.13676358" "linux-x86_64" "wrappers" 29

OUT="$(env -i PATH="$MOCK_BIN1:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$NDK28" "$REPO1/scripts/build-rust-android.sh" --check 2>&1)"
assert_contains "$OUT" "NDK validation OK:" "r28 --check succeeds"
assert_contains "$OUT" "NDK ver:    28.2.13676358" "r28 reads Pkg.Revision from source.properties"
assert_contains "$OUT" "[target-wrapper]" "r28 uses target-wrapper mode"

OUT="$(env -i PATH="$MOCK_BIN1:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$NDK28" "$REPO1/scripts/build-rust-android.sh" 2>&1)"
assert_contains "$OUT" "Verified ->" "r28 full mock build verifies output .so"
if [[ -s "$REPO1/android-app/app/src/main/jniLibs/arm64-v8a/libclass_recorder_core.so" ]]; then
    pass "r28 produces non-empty arm64-v8a libclass_recorder_core.so"
else
    fail "r28 missing arm64-v8a libclass_recorder_core.so"
fi
RUSTFLAGS_RECORDED="$(cat "$REPO1/rust-core/target/aarch64-linux-android/release/rustflags.txt")"
assert_contains "$RUSTFLAGS_RECORDED" "max-page-size=16384" "r28 passes 16 KB page alignment linker flag"

# 3. NDK r29 layout (wrapperless direct clang/clang++ + auto-detected host tag linux-aarch64 + --with-x86_64)
REPO2="$TMP_ROOT/repo2"
MOCK_BIN2="$TMP_ROOT/bin2"
NDK29="$TMP_ROOT/ndk-29.0.14206865"
setup_mock_repo "$REPO2"
create_mock_bin "$MOCK_BIN2" "ok" "aarch64-linux-android x86_64-linux-android"
create_mock_ndk "$NDK29" "29.0.14206865" "linux-aarch64" "direct_clang" 29

OUT="$(env -i PATH="$MOCK_BIN2:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$NDK29" "$REPO2/scripts/build-rust-android.sh" --with-x86_64 --check 2>&1)"
assert_contains "$OUT" "NDK ver:    29.0.14206865" "r29 reads Pkg.Revision 29.0.14206865"
assert_contains "$OUT" "Host tag:   linux-aarch64" "r29 auto-detects sole prebuilt host tag (linux-aarch64)"
assert_contains "$OUT" "[direct-clang-wrapper]" "r29 falls back cleanly to direct clang wrapper"

OUT="$(env -i PATH="$MOCK_BIN2:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$NDK29" "$REPO2/scripts/build-rust-android.sh" --with-x86_64 2>&1)"
if [[ -s "$REPO2/android-app/app/src/main/jniLibs/arm64-v8a/libclass_recorder_core.so" && -s "$REPO2/android-app/app/src/main/jniLibs/x86_64/libclass_recorder_core.so" ]]; then
    pass "r29 --with-x86_64 produces both arm64-v8a and x86_64 .so files"
else
    fail "r29 --with-x86_64 missing expected .so files"
fi
PROBE_ARM64="$(cat "$REPO2/rust-core/target/aarch64-linux-android/release/linker_probe.txt")"
assert_contains "$PROBE_ARM64" "--target=aarch64-linux-android29" "r29 generated wrapper passes --target=aarch64-linux-android29"
assert_contains "$PROBE_ARM64" "--sysroot=$NDK29/toolchains/llvm/prebuilt/linux-aarch64/sysroot" "r29 generated wrapper passes --sysroot"

# 4. ANDROID_HOME/ndk/<ver> picks latest NDK (r29 over r27)
SDK_ROOT="$TMP_ROOT/android-sdk"
create_mock_ndk "$SDK_ROOT/ndk/27.3.13750724" "27.3.13750724" "linux-x86_64" "wrappers" 29
create_mock_ndk "$SDK_ROOT/ndk/29.0.14206865" "29.0.14206865" "linux-x86_64" "direct_clang" 29
OUT="$(env -i PATH="$MOCK_BIN2:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_HOME="$SDK_ROOT" "$REPO2/scripts/build-rust-android.sh" --check 2>&1)"
assert_contains "$OUT" "NDK ver:    29.0.14206865" "ANDROID_HOME/ndk selects latest NDK 29.0.14206865 over 27.3.13750724"

# 5. Broken / incomplete NDK cases must fail early BEFORE cargo runs
MOCK_BIN_NO_CARGO="$TMP_ROOT/bin-nocargo"
create_mock_bin "$MOCK_BIN_NO_CARGO" "fail_if_called" "aarch64-linux-android x86_64-linux-android"

run_expect_fail() {
    local desc="$1"
    local expected_substr="$2"
    shift 2
    local out rc=0
    out="$("$@" 2>&1)" || rc=$?
    if [[ "$rc" -ne 0 ]]; then
        assert_contains "$out" "$expected_substr" "$desc"
    else
        fail "$desc (expected non-zero exit, got 0)"
    fi
}

# 5a. Non-existent ANDROID_NDK_HOME
run_expect_fail "Non-existent ANDROID_NDK_HOME fails loudly" "ANDROID_NDK_HOME is set but does not exist" \
    env -i PATH="$MOCK_BIN_NO_CARGO:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$TMP_ROOT/does-not-exist" "$REPO2/scripts/build-rust-android.sh"

# 5b. Missing prebuilt dir
BROKEN_NO_PREBUILT="$TMP_ROOT/broken-no-prebuilt"
mkdir -p "$BROKEN_NO_PREBUILT"
run_expect_fail "Missing toolchains/llvm/prebuilt fails loudly" "Incomplete or unsupported Android NDK" \
    env -i PATH="$MOCK_BIN_NO_CARGO:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$BROKEN_NO_PREBUILT" "$REPO2/scripts/build-rust-android.sh"

# 5c. Missing llvm-strip
BROKEN_NO_STRIP="$TMP_ROOT/broken-no-strip"
create_mock_ndk "$BROKEN_NO_STRIP" "29.0.14206865" "linux-x86_64" "direct_clang" 29
rm -f "$BROKEN_NO_STRIP/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
run_expect_fail "Missing llvm-strip fails before cargo" "llvm-strip" \
    env -i PATH="$MOCK_BIN_NO_CARGO:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$BROKEN_NO_STRIP" "$REPO2/scripts/build-rust-android.sh"

# 5d. Missing ld.lld
BROKEN_NO_LLD="$TMP_ROOT/broken-no-lld"
create_mock_ndk "$BROKEN_NO_LLD" "29.0.14206865" "linux-x86_64" "direct_clang" 29
rm -f "$BROKEN_NO_LLD/toolchains/llvm/prebuilt/linux-x86_64/bin/ld.lld"
run_expect_fail "Missing ld.lld fails before cargo" "ld.lld" \
    env -i PATH="$MOCK_BIN_NO_CARGO:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$BROKEN_NO_LLD" "$REPO2/scripts/build-rust-android.sh"

# 5e. Missing sysroot
BROKEN_NO_SYSROOT="$TMP_ROOT/broken-no-sysroot"
create_mock_ndk "$BROKEN_NO_SYSROOT" "29.0.14206865" "linux-x86_64" "direct_clang" 29
rm -rf "$BROKEN_NO_SYSROOT/toolchains/llvm/prebuilt/linux-x86_64/sysroot"
run_expect_fail "Missing sysroot fails before cargo" "sysroot (usr/include and usr/lib) not found" \
    env -i PATH="$MOCK_BIN_NO_CARGO:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$BROKEN_NO_SYSROOT" "$REPO2/scripts/build-rust-android.sh"

# 5f. Missing API level in sysroot
BROKEN_NO_API="$TMP_ROOT/broken-no-api"
create_mock_ndk "$BROKEN_NO_API" "29.0.14206865" "linux-x86_64" "direct_clang" 30
run_expect_fail "Missing API 29 in sysroot fails before cargo" "does not contain API level 29" \
    env -i PATH="$MOCK_BIN_NO_CARGO:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$BROKEN_NO_API" "$REPO2/scripts/build-rust-android.sh"

# 5g. Missing clang/clang++
BROKEN_NO_CLANG="$TMP_ROOT/broken-no-clang"
create_mock_ndk "$BROKEN_NO_CLANG" "29.0.14206865" "linux-x86_64" "direct_clang" 29
rm -f "$BROKEN_NO_CLANG/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
run_expect_fail "Missing clang fails before cargo" "Missing NDK clang/clang++" \
    env -i PATH="$MOCK_BIN_NO_CARGO:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$BROKEN_NO_CLANG" "$REPO2/scripts/build-rust-android.sh"

# 5h. Missing rustup target fails early before cargo
MOCK_BIN_MISSING_TARGET="$TMP_ROOT/bin-missing-target"
create_mock_bin "$MOCK_BIN_MISSING_TARGET" "fail_if_called" "aarch64-linux-android"
run_expect_fail "Missing x86_64 rustup target fails before cargo" "rustup target add x86_64-linux-android" \
    env -i PATH="$MOCK_BIN_MISSING_TARGET:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$NDK29" "$REPO2/scripts/build-rust-android.sh" --with-x86_64

# 6. Empty 0-byte .so from cargo must fail and leave no .so behind
REPO3="$TMP_ROOT/repo3"
MOCK_BIN_EMPTY="$TMP_ROOT/bin-empty"
setup_mock_repo "$REPO3"
create_mock_bin "$MOCK_BIN_EMPTY" "empty_so" "aarch64-linux-android"
run_expect_fail "Empty 0-byte .so fails loudly" "Expected non-empty Rust library not found" \
    env -i PATH="$MOCK_BIN_EMPTY:/usr/bin:/bin" HOME="$TMP_ROOT" ANDROID_NDK_HOME="$NDK28" "$REPO3/scripts/build-rust-android.sh"
if [[ ! -e "$REPO3/android-app/app/src/main/jniLibs/arm64-v8a/libclass_recorder_core.so" ]]; then
    pass "No partial/empty .so left in jniLibs on build failure"
else
    fail "Left behind .so in jniLibs after empty build failure"
fi

echo "=== Summary: $PASS_COUNT passed, $FAIL_COUNT failed ==="
if [[ "$FAIL_COUNT" -ne 0 ]]; then
    exit 1
fi
