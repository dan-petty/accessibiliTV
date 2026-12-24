#!/usr/bin/env python3
"""Tries the app out on a virtual Android TV and measures what comes out of its mixer.

    virtual-tv/try.py APP.apk PLAYER.apk

Start a virtual TV first, with an "Android TV" image of the Android SDK. Those images keep a log of the sound that the
mixer hands on to the speakers, after all sound effects: one level for every 50 ms. This script plays the same sounds
with and without the protection and compares the two logs.

Dumps and pictures of the screen end up in build/virtual-tv.
"""

import datetime
import json
import math
import pathlib
import re
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "build" / "virtual-tv"
APP = "com.danielpetty.accessibilitv.debug"
PLAYER = "com.danielpetty.accessibilitv.player"

# Speech at the level at which streaming services mix it, and a sound that is twenty decibels louder.
SPEECH = -32
LOUD = -10
BANG = f"speech:8:{SPEECH},tone:2:{LOUD},speech:6:{SPEECH}"

STEP = 0.05
failures = []


def adb(*words, seconds=120):
    return subprocess.run(["adb", *words], capture_output=True, timeout=seconds, check=False).stdout


def tv(line, seconds=120):
    return adb("shell", line, seconds=seconds).decode(errors="replace").replace("\r", "")


def say(text):
    print(text, flush=True)


def check(works, what):
    say(f"  [{'ok' if works else 'FAILED'}] {what}")
    if not works:
        failures.append(what)


def wait_until(what, test, seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if test():
            return True
        time.sleep(0.5)
    say(f"  waited {seconds} seconds in vain until {what}")
    return False


def picture(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def mixer_log():
    """When and how loud: a list of (seconds, decibels) for the last ten seconds or so."""
    steps = []
    for block in tv("dumpsys media.audio_flinger").split("Signal power history (resolution: 50.0 ms):")[1:]:
        for line in block.splitlines()[1:]:
            match = re.match(r"\s*(\d\d-\d\d \d\d:\d\d:\d\d\.\d\d\d):[ \[]*([-\d. ]+)", line)
            if not match:
                break
            start = datetime.datetime.strptime("2000-" + match[1], "%Y-%m-%d %H:%M:%S.%f").timestamp()
            steps += [(start + i * STEP, float(level)) for i, level in enumerate(match[2].split())]
    return sorted(steps)


class Take:
    """What came out while something played."""

    def __init__(self, steps):
        self.steps = steps

    def _between(self, start, end):
        return [level for at, level in self.steps if start <= at - self.steps[0][0] < end]

    def level(self, start, end):
        """Average level from one second to another, in decibels relative to full scale."""
        levels = self._between(start, end)
        return 10 * math.log10(sum(10 ** (level / 10) for level in levels) / len(levels)) if levels else -math.inf

    def loudest(self, start, end):
        return max(self._between(start, end), default=-math.inf)

    def __str__(self):
        return " ".join(f"{level:.0f}" for _, level in self.steps)


def start_player(parts, *more):
    tv(f"am start -n {PLAYER}/.PlayerActivity --es play {parts} {' '.join(more)}")


def play(parts, *more):
    seconds = sum(float(part.split(":")[1]) for part in parts.split(","))
    began = mixer_log()
    last = began[-1][0] if began else -math.inf
    start_player(parts, *more)
    steps = []
    end = time.monotonic() + seconds + 3
    while time.monotonic() < end:
        time.sleep(2)
        # The log only goes back a few seconds. Times are not exact, so half a step decides what is new.
        for at, level in mixer_log():
            if at > (steps[-1][0] if steps else last) + STEP / 2:
                steps.append((at, level))
    return Take(steps)


def volume():
    match = re.search(r"STREAM_MUSIC:.*?streamVolume:(\d+)", tv("dumpsys audio"), re.S)
    return int(match[1]) if match else None


def set_volume(step):
    tv(f"cmd media_session volume --stream 3 --set {step} || media volume --stream 3 --set {step}")


def try_bang(name):
    take = play(BANG)
    speech, loud, after = take.level(4, 7.5), take.level(8.5, 9.8), take.level(12, 15)
    say(f"  {name}: speech {speech:.1f} dB, loud sound {loud:.1f} dB on average and {take.loudest(7.8, 10.2):.1f} dB at most, speech afterwards {after:.1f} dB")
    say(f"  {take}")
    return take


def main():
    app, player = sys.argv[1:]
    OUT.mkdir(parents=True, exist_ok=True)
    say(f"{tv('getprop ro.product.model').strip()}, Android {tv('getprop ro.build.version.release').strip()}, {tv('getprop ro.build.type').strip()}")

    say("Without protection")
    adb("install", "-r", player)
    set_volume(15)
    say(f"  volume {volume()}")
    plain = try_bang("as it is")
    check(plain.level(8.5, 9.8) - plain.level(4, 7.5) > 15, "the loud sound stands out")

    say("Setting the TV up")
    result = subprocess.run([ROOT / "scripts" / "setup-tv.sh", app], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False)
    say(result.stdout)
    check(result.returncode == 0, "the set-up script finds everything in order")
    time.sleep(5)
    picture("app")
    (OUT / "mixer.txt").write_text(tv("dumpsys media.audio_flinger"))

    say("With protection")
    held = try_bang("held down")
    (OUT / "mixer-playing.txt").write_text(tv("dumpsys media.audio_flinger"))
    check(abs(held.level(4, 7.5) - plain.level(4, 7.5)) < 3, "speech sounds as before")
    check(held.level(8.5, 9.8) - held.level(4, 7.5) < 9, "the loud sound no longer stands out")
    check(abs(held.level(12, 15) - plain.level(12, 15)) < 3, "speech is back afterwards")

    (OUT / "log.txt").write_bytes(adb("logcat", "-d"))
    for file in ("guard.json", "loud.json", "keeper.json", "owed.json"):
        say(f"  {file}: {tv(f'run-as {APP} cat files/{file}').strip()}")
    check("peakDb" in tv(f"run-as {APP} cat files/loud.json"), "the loud moment is in the list")

    if failures:
        say("\nWent wrong: " + "; ".join(failures))
        sys.exit(1)
    say("\nEverything went well.")


if __name__ == "__main__":
    main()
