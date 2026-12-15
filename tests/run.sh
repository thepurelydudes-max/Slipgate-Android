#!/usr/bin/env bash
set -euo pipefail
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
base=app/src/main/java/io/farliner/slipgate
javac -d "$out" "$base/Wire.java" "$base/Policy.java" "$base/Tls.java" tests/CoreTest.java
java -cp "$out" io.farliner.slipgate.CoreTest
