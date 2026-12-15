#!/usr/bin/env bash
set -euo pipefail
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
base=app/src/main/java/io/farliner/slipgate
javac -d "$out" "$base/Wire.java" "$base/Policy.java" "$base/Tls.java" "$base/Socks.java" "$base/TunnelPump.java" tests/CoreTest.java tests/TransportTest.java
java -cp "$out" io.farliner.slipgate.CoreTest

java -cp "$out" io.farliner.slipgate.TransportTest
