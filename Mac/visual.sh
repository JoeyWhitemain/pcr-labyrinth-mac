#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
python3 Mac/strategy.py
swiftc -O -module-cache-path .build/SwiftCache Mac/Guilds.swift Mac/Visual/*.swift -o .build/Visual
