#!/bin/bash
# Helper: run the `cvd` CLI with the supplementary groups Cuttlefish requires
# (kvm, cvdnetwork, render) without needing a re-login.
# Usage: ./cvd.sh <cvd args...>   e.g. ./cvd.sh status | ./cvd.sh stop | ./cvd.sh start
exec env HOME=/home/spark PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
  sudo -S -u spark -g cvdnetwork cvd "$@" \
  < "${FM1_CVD_SUDO_PASS_FILE:-/home/spark/SUDO_PASS.txt}"
