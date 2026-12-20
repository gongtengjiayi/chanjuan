#!/usr/bin/env bash
# Linux / macOS 服务器启动脚本
set -e
cd "$(dirname "$0")"

# 优先使用 JAVA_HOME 指定的 Java，并确认是 Java 17+
JAVA_BIN=java
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then JAVA_BIN="$JAVA_HOME/bin/java"; fi
JAVA_MAJOR=$("$JAVA_BIN" -version 2>&1 | head -1 | sed -E 's/.*version "([0-9]+).*/\1/')
if ! [[ "$JAVA_MAJOR" =~ ^[0-9]+$ ]] || [ "$JAVA_MAJOR" -lt 17 ]; then
  echo "错误：Spring Boot 3 需要 Java 17 或更高版本，当前 $("$JAVA_BIN" -version 2>&1 | head -1)。"
  echo "请安装 JDK 17，或把 JAVA_HOME 指向 JDK 17 目录后重试。"
  exit 1
fi

if [ ! -f target/chanyuan.jar ]; then
  echo "Building for the first time..."
  mvn -q -DskipTests package
fi

# 命令行 --server.port=8090 优先级最高，其次环境变量 CHANYUAN_PORT
PORT="${CHANYUAN_PORT:-8080}"
for arg in "$@"; do
  case "$arg" in --server.port=*) PORT="${arg#*=}" ;; esac
done
echo "Chanyuan starting on port $PORT"
echo "Open http://<server-ip>:$PORT  |  secret room code: 0924"
exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -jar target/chanyuan.jar "$@"
