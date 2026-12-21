#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

PROFILE="${PROFILE:-iris-fabric-loader-0.20.1-26.1.2}"
if [ "$(uname -s)" = "Darwin" ]; then
  DEFAULT_GAME_DIR="$HOME/Library/Application Support/minecraft"
else
  DEFAULT_GAME_DIR="$HOME/.minecraft"
fi
GAME_DIR="${GAME_DIR:-$DEFAULT_GAME_DIR}"
JDK="${JDK:-${JAVA_HOME:-}}"

usage() {
  cat <<'EOF'
Usage: ./build.sh [--profile NAME] [--game-dir PATH] [--jdk PATH]

Environment overrides:
  PROFILE   Fabric version profile name (default: iris-fabric-loader-0.20.1-26.1.2)
  GAME_DIR  Minecraft directory (macOS default: ~/Library/Application Support/minecraft,
            Linux default: ~/.minecraft)
  JDK       Path to JDK 25+ home (defaults to $JAVA_HOME, java_home on macOS, or PATH)
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    -p|--profile)
      PROFILE="$2"
      shift 2
      ;;
    -g|--game-dir)
      GAME_DIR="$2"
      shift 2
      ;;
    -j|--jdk)
      JDK="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

if [ -z "$JDK" ] && [ "$(uname -s)" = "Darwin" ] && [ -x /usr/libexec/java_home ]; then
  JDK="$(/usr/libexec/java_home -v 25+ 2>/dev/null || /usr/libexec/java_home -v 25 2>/dev/null || /usr/libexec/java_home 2>/dev/null || true)"
fi

if [ -n "$JDK" ]; then
  JAVAC="$JDK/bin/javac"
  JAVA="$JDK/bin/java"
  JAR="$JDK/bin/jar"
else
  JAVAC="$(command -v javac || true)"
  JAVA="$(command -v java || true)"
  JAR="$(command -v jar || true)"
fi

for tool in "$JAVAC" "$JAVA" "$JAR"; do
  if [ -z "$tool" ] || [ ! -x "$tool" ]; then
    echo "JDK 25+ tools (javac, java, jar) not found. Set --jdk or JAVA_HOME." >&2
    exit 1
  fi
done

if ! command -v python3 >/dev/null 2>&1; then
  echo "python3 is required to read the Fabric version JSON libraries list." >&2
  exit 1
fi

BASE="$GAME_DIR/versions/$PROFILE/$PROFILE"
if [ ! -f "$BASE.json" ] || [ ! -f "$BASE.jar" ]; then
  echo "Missing profile files: $BASE.json / $BASE.jar" >&2
  exit 1
fi

CP="$(python3 - "$BASE.json" "$GAME_DIR" "$BASE.jar" <<'PY'
import json, os, sys

json_path, game_dir, base_jar = sys.argv[1], sys.argv[2], sys.argv[3]
with open(json_path, "r", encoding="utf-8") as fh:
    data = json.load(fh)

paths = [base_jar]
for lib in data.get("libraries", []):
    parts = lib["name"].split(":")
    if len(parts) > 3:
        continue
    group, name, version = parts
    jar_path = os.path.join(game_dir, "libraries", *group.split("."), name, version, f"{name}-{version}.jar")
    if os.path.isfile(jar_path):
        paths.append(jar_path)

print(":".join(paths))
PY
)"

mkdir -p build
OUT="$(mktemp -d build/build.XXXXXX)"
mkdir -p "$OUT/classes" "$OUT/tests"

SRC_FILES=()
while IFS= read -r file; do
  SRC_FILES+=("$file")
done < <(find src -maxdepth 1 -name '*.java' | sort)

"$JAVAC" --release 25 -encoding UTF-8 -proc:none -cp "$CP" -d "$OUT/classes" "${SRC_FILES[@]}"
"$JAVAC" --release 25 -proc:none -cp "$OUT/classes:$CP" -d "$OUT/tests" tests/Checks.java tests/MindChecks.java
"$JAVA" -ea -cp "$OUT/tests:$OUT/classes:resources:$CP" companion.Checks
"$JAR" cf build/companion-nim.jar -C "$OUT/classes" . -C resources .

echo "Built build/companion-nim.jar"
