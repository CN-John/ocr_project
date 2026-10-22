#!/usr/bin/env bash
# =============================================================================
# Spring Boot 服务 —— 打包脚本（只产出 jar，不部署、不启动）
#
#   ./build.sh                清理并打包，跳过测试（默认）
#   ./build.sh --tests        连单元测试一起跑
#   ./build.sh --offline      离线打包（依赖已在本地仓库时更快）
#   ./build.sh -Pprod         额外参数原样透传给 mvn
#
# 产物：target/ocr-project-0.0.1-SNAPSHOT.jar
#
# 可用环境变量：
#   JAVA_HOME   指定 JDK；不设则用 PATH 里的 java
#   MVN         mvn 可执行文件路径（默认自动查找 mvn / mvn.cmd）
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

WITH_TESTS=0
OFFLINE=0

usage() {
  awk 'NR<=2 {next} /^# =+$/ {exit} {sub(/^# ?/, ""); print}' "${BASH_SOURCE[0]}"
}

while [ $# -gt 0 ]; do
  case "$1" in
    --tests)   WITH_TESTS=1; shift ;;
    --offline|-o) OFFLINE=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) break ;;   # 其余参数透传给 mvn
  esac
done

die() { printf '\033[31m[错误]\033[0m %s\n' "$*" >&2; exit 1; }
info() { printf '\033[32m[build]\033[0m %s\n' "$*"; }

# ------------------------------------------------------------------ 环境检查
[ -f "$ROOT/pom.xml" ] || die "当前目录没有 pom.xml：$ROOT"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
else
  JAVA_BIN="java"
fi
command -v "$JAVA_BIN" >/dev/null 2>&1 || die "未找到 java，请安装 JDK 17+ 或设置 JAVA_HOME"

JAVA_MAJOR="$("$JAVA_BIN" -version 2>&1 | awk -F'"' '/version/ {split($2, a, "."); print a[1]; exit}')"
[ -n "$JAVA_MAJOR" ] || die "无法识别 Java 版本"
if [ "$JAVA_MAJOR" -lt 17 ] 2>/dev/null; then
  die "当前 Java 版本为 $JAVA_MAJOR，Spring Boot 3.2 需要 17+"
fi

if [ -n "${MVN:-}" ]; then
  MVN_BIN="$MVN"
elif command -v mvn >/dev/null 2>&1; then
  MVN_BIN="mvn"
elif command -v mvn.cmd >/dev/null 2>&1; then
  MVN_BIN="mvn.cmd"        # Git Bash / Windows
elif [ -x "$ROOT/mvnw" ]; then
  MVN_BIN="$ROOT/mvnw"
else
  die "未找到 mvn，请安装 Maven 3.8+ 或设置 MVN=/path/to/mvn"
fi

info "java  $JAVA_MAJOR ($JAVA_BIN)"
info "mvn   $("$MVN_BIN" -v 2>/dev/null | head -1)"

# ---------------------------------------------------------------------- 打包
MVN_ARGS=(clean package -B)
[ "$WITH_TESTS" = "1" ] || MVN_ARGS+=(-DskipTests)
[ "$OFFLINE" = "1" ] && MVN_ARGS+=(-o)

info "执行：$MVN_BIN ${MVN_ARGS[*]} $*"
"$MVN_BIN" "${MVN_ARGS[@]}" "$@"

# ------------------------------------------------------------------ 产物检查
JAR="$(ls -1t "$ROOT"/target/*.jar 2>/dev/null | grep -v -e '-sources\.jar$' -e '-javadoc\.jar$' | head -1 || true)"
[ -n "$JAR" ] || die "打包结束但 target/ 下没有找到 jar"

SIZE="$(du -h "$JAR" | cut -f1)"
info "产物 $JAR（$SIZE）"

# 必须是可执行 jar（含 BOOT-INF 与 Main-Class），否则 java -jar 会报「没有主清单属性」
JAR_TOOL="${JAVA_BIN%java}jar"
jar_entries() {
  if command -v unzip >/dev/null 2>&1; then
    unzip -Z1 "$1" 2>/dev/null
  elif command -v "$JAR_TOOL" >/dev/null 2>&1; then
    "$JAR_TOOL" tf "$1" 2>/dev/null
  fi
}
ENTRIES="$(jar_entries "$JAR" || true)"
case "$ENTRIES" in
  "") info "跳过产物结构检查（未找到 unzip / jar 命令）" ;;
  *"BOOT-INF/"*)
    case "$ENTRIES" in
      *"META-INF/MANIFEST.MF"*) info "产物结构正常：可执行 jar（BOOT-INF + MANIFEST）" ;;
      *) die "产出的 jar 缺少 MANIFEST.MF" ;;
    esac
    ;;
  *) die "产出的 jar 不是可执行 jar（缺少 BOOT-INF）。检查 pom.xml 里 spring-boot-maven-plugin 是否绑定了 repackage" ;;
esac

info "启动：./start.sh          后台：./start.sh start"
info "上传：scp \"$JAR\" user@server:/tmp/"
