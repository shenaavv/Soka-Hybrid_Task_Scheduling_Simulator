#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

mvn -q package
exec mvn -q org.codehaus.mojo:exec-maven-plugin:3.3.0:java \
  -Dexec.mainClass=id.ac.soka.simulator.Simulator
