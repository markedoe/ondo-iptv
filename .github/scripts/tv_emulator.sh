#!/bin/sh
# Starts an Android TV emulator and waits until it has booted, trying again from a wiped device when a boot fails
# (the emulator went "offline" or lost emulator-5554 before booting, on GitHub's runners about one run in four). Only
# the boot is tried again: what runs on the emulator afterwards runs once, in the next step.
#
#   tv_emulator.sh boot API_LEVEL ARCH [HEAP]   install the system image, create the AVD, boot it (3 tries)
#   tv_emulator.sh start API_LEVEL ARCH [HEAP]  install and create at once (failing there), then boot in the
#                                               background (while the APK is built); then:
#   tv_emulator.sh wait                         wait for the background boot, fail as it failed or when it ended
#   tv_emulator.sh stop                         end the emulator
#
# The AVD is the one android-emulator-runner v2.38.0 made: target android-tv, profile tv_1080p, 2 cores, 2 GB of RAM, a
# 6 GB data partition, its emulator options, animations off. Its log is in out/emulator.log.
set -eu

serial=emulator-5554
avd=tv
sdk=${ANDROID_HOME:?ANDROID_HOME is not set}
tools=$(find "$sdk/cmdline-tools" -maxdepth 2 -type d -name bin 2> /dev/null | sort -r | head -1)
[ ! -d "$sdk/cmdline-tools/latest/bin" ] || tools="$sdk/cmdline-tools/latest/bin"
adb="$sdk/platform-tools/adb"
# Where the AVD is, as android-emulator-runner set it (ANDROID_AVD_HOME=$HOME/.android/avd) for avdmanager and the
# emulator alike. Left unset, avdmanager follows XDG_CONFIG_HOME, which GitHub's runners set (~/.config/.android/avd).
ANDROID_AVD_HOME="$HOME/.android/avd"
export ANDROID_AVD_HOME

running() { [ -s out/emulator.pid ] && kill -0 "$(cat out/emulator.pid)" 2> /dev/null; }

stop() {
  "$adb" -s "$serial" emu kill > /dev/null 2>&1 || true
  for _ in $(seq 1 20); do running || break; sleep 1; done
  if running; then kill -9 "$(cat out/emulator.pid)" 2> /dev/null || true; fi
  rm -f out/emulator.pid
}

# Whether the emulator booted within $1 seconds: sys.boot_completed, then the package manager answering.
booted() {
  deadline=$(( $(date +%s) + $1 ))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    running || { echo "the emulator ended"; return 1; }
    if [ "$("$adb" -s "$serial" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = "1" ] &&
      "$adb" -s "$serial" shell pm path android > /dev/null 2>&1; then
      return 0
    fi
    sleep 5
  done
  echo "not booted after $1 s"
  return 1
}

# What android-emulator-runner did after the boot (disable-animations: true): the lock screen gone, animations off. A
# device that refuses these is a failed boot too.
prepared() {
  "$adb" -s "$serial" shell input keyevent 82 &&
    "$adb" -s "$serial" shell settings put global window_animation_scale 0.0 &&
    "$adb" -s "$serial" shell settings put global transition_animation_scale 0.0 &&
    "$adb" -s "$serial" shell settings put global animator_duration_scale 0.0
}

# The system image installed and the AVD made, or a clear failure at once.
setup() {
  api=$1
  arch=$2
  heap=${3:-}
  image="system-images;android-$api;android-tv;$arch"
  mkdir -p out "$ANDROID_AVD_HOME"
  # The download of the system image is tried again too (a dependency).
  for try in 1 2 3; do
    yes 2> /dev/null | "$tools/sdkmanager" --licenses > /dev/null 2>&1 || true
    "$tools/sdkmanager" --install "$image" emulator platform-tools > out/sdkmanager.log 2>&1 && break
    tail -5 out/sdkmanager.log
    [ "$try" -lt 3 ] || { echo "::error::$image could not be installed"; exit 1; }
    sleep 15
  done
  # avdmanager can print an error and still end with 0 (a system image it does not see): the AVD is checked after.
  echo no | "$tools/avdmanager" create avd --force -n "$avd" --package "$image" --device tv_1080p > out/avdmanager.log 2>&1 ||
    true
  config="$ANDROID_AVD_HOME/$avd.avd/config.ini"
  if [ ! -f "$config" ]; then
    tail -20 out/avdmanager.log
    echo "::error::The AVD was not created in $ANDROID_AVD_HOME (out/avdmanager.log)"
    exit 1
  fi
  # The keys android-emulator-runner v2.38.0 wrote (src/emulator-manager.ts), with the values the workflows gave it:
  # cores 2 (its default), ram-size 2048M, disk-size 6000M, heap-size as hw.heapSize.
  printf 'hw.cpu.ncore=2\nhw.ramSize=2048M\ndisk.dataPartition.size=6000M\n' >> "$config"
  [ -z "$heap" ] || printf 'hw.heapSize=%s\n' "$heap" >> "$config"
}

# Boots the AVD setup made, from a wiped device each try.
launch() {
  mkdir -p out
  [ -f "$ANDROID_AVD_HOME/$avd.avd/config.ini" ] || { echo "::error::No AVD in $ANDROID_AVD_HOME: run setup first"; exit 1; }
  for try in 1 2 3; do
    echo "Boot $try of 3"
    "$adb" start-server > /dev/null 2>&1 || true
    # -wipe-data: each try from a clean device, never from what a failed boot left.
    nohup "$sdk/emulator/emulator" -port 5554 -avd "$avd" -no-window -gpu swiftshader_indirect -no-snapshot -noaudio \
      -no-boot-anim -wipe-data >> out/emulator.log 2>&1 &
    echo $! > out/emulator.pid
    if booted 600 && prepared; then
      echo "Booted ($serial, try $try)"
      [ "$try" -eq 1 ] || echo "::warning::The Android TV emulator booted at try $try"
      return 0
    fi
    echo "Boot $try failed:"
    tail -5 out/emulator.log
    stop
    "$adb" kill-server > /dev/null 2>&1 || true
    sleep 5
  done
  echo "::error::The Android TV emulator did not boot in 3 tries (out/emulator.log)"
  exit 1
}

# adb for the next steps, as android-emulator-runner gave it.
path_for_next_steps() { [ -z "${GITHUB_PATH:-}" ] || echo "$sdk/platform-tools" >> "$GITHUB_PATH"; }

# The background boot's log so far, the end of the emulator's too: what a failure shows.
logs() {
  cat out/boot.log 2> /dev/null || true
  [ ! -s out/emulator.log ] || { echo "--- out/emulator.log (end)"; tail -20 out/emulator.log; }
}

# Waits for the background boot (it ends within 3 tries of 600 s), failing as soon as it ended without a status.
wait_for_boot() {
  [ -s out/launch.pid ] || { echo "::error::No background boot (tv_emulator.sh start did not run)"; exit 1; }
  for _ in $(seq 1 2400); do
    [ -s out/boot.status ] && break
    kill -0 "$(cat out/launch.pid)" 2> /dev/null || { sleep 2; [ -s out/boot.status ] && break; logs
      echo "::error::The Android TV emulator's boot ended without a result"; exit 1; }
    sleep 1
  done
  [ -s out/boot.status ] || { logs; echo "::error::The Android TV emulator's boot did not end in 40 min"; exit 1; }
  if [ "$(cat out/boot.status)" != "0" ]; then logs; exit 1; fi
  cat out/boot.log
  path_for_next_steps
}

case "${1:-}" in
  boot) shift; setup "$@"; launch; path_for_next_steps ;;
  launch) launch ;;
  start)
    shift
    setup "$@"
    rm -f out/boot.status out/boot.log
    # Its own session (setsid), so the end of this step leaves it running; it writes its status itself.
    setsid sh -c 'sh "$0" launch > out/boot.log 2>&1; echo $? > out/boot.status' "$0" < /dev/null > /dev/null 2>&1 &
    echo $! > out/launch.pid
    echo "Booting in the background (out/boot.log)"
    ;;
  wait) wait_for_boot ;;
  stop)
    # The background boot first, so it starts no other try.
    if [ -s out/launch.pid ]; then kill "$(cat out/launch.pid)" 2> /dev/null || true; fi
    stop
    ;;
  *) echo "usage: $0 boot|start API_LEVEL ARCH [HEAP] | wait | stop" >&2; exit 2 ;;
esac
