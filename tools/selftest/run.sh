#!/bin/sh
# Compiles and runs the Minecraft-free checks. Needs a JDK 17+ (or a JRE that ships the jdk.compiler module).
set -e
cd "$(dirname "$0")/../.."
OUT=$(mktemp -d)
P=src/main/java/phlynh/autobuilder
FILES="$P/planner/PackedArray.java $P/planner/SortKey.java $P/planner/Nbt.java $P/placement/Aim.java tools/selftest/SelfTest.java"
if command -v javac >/dev/null 2>&1; then
  javac -d "$OUT" $FILES
else
  java -m jdk.compiler/com.sun.tools.javac.Main -d "$OUT" $FILES
fi
java -cp "$OUT" SelfTest
