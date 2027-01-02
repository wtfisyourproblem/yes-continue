#!/usr/bin/env sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(dirname "$SCRIPT_DIR")

CACHE="$ROOT/.build-cache"
GRADLE_HOME="$CACHE/gradle"
ANDROID_HOME_DIR="$CACHE/android"
KONAN_DIR="$CACHE/konan"
TMP="$ROOT/.build-tmp"

mkdir -p "$GRADLE_HOME" "$ANDROID_HOME_DIR" "$KONAN_DIR" "$TMP"

export GRADLE_USER_HOME="$GRADLE_HOME"
export ANDROID_USER_HOME="$ANDROID_HOME_DIR"
export KONAN_DATA_DIR="$KONAN_DIR"
export TMPDIR="$TMP"
export TMP="$TMP"
export TEMP="$TMP"

# 为临时目录加引号，确保 JVM 将含空格的路径作为一个参数读取。
JAVA_TMP_OPTION="-Djava.io.tmpdir=\"$TMP\""
if [ -n "${JAVA_TOOL_OPTIONS:-}" ]; then
    export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS $JAVA_TMP_OPTION"
else
    export JAVA_TOOL_OPTIONS="$JAVA_TMP_OPTION"
fi

# 仅脚本构建启用严格路径校验。
export AO3READER_STRICT_WORKSPACE=1

echo "GRADLE_USER_HOME=$GRADLE_USER_HOME"
echo "ANDROID_USER_HOME=$ANDROID_USER_HOME"
echo "TMPDIR=$TMPDIR"
echo "JAVA_TOOL_OPTIONS=$JAVA_TOOL_OPTIONS"

exec sh "$ROOT/gradlew" "$@"
