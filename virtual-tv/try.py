#!/usr/bin/env python3
"""Tries the app out on a virtual Android TV and measures what comes out of its mixer.

    virtual-tv/try.py APP.apk PLAYER.apk

Start a virtual TV first, with an "Android TV" image of the Android SDK. Android keeps a log of the sound that the mixer
hands on to the speakers, after all sound effects: one level for every 50 ms. This script plays the same sounds with and
without the protection and compares the two logs.

Dumps, levels and pictures of the screen end up in build/virtual-tv.
"""

import datetime
import json
import math
import pathlib
import re
import subprocess
import sys
import time
import traceback

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "build" / "virtual-tv"
APP = "com.danielpetty.accessibilitv.debug"
MAIN = f"{APP}/com.danielpetty.accessibilitv.ui.MainActivity"
PLAYER = "com.danielpetty.accessibilitv.player"

# Speech at the level at which streaming services mix it, and sounds that are about twenty decibels louder.
SPEECH = -32
LOUD = -10

STEP = 0.05
failures = []
takes = {}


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
    began = time.monotonic()
    while time.monotonic() < began + seconds:
        if test():
            return time.monotonic() - began
        time.sleep(0.2)
    check(False, f"{what} within {seconds} seconds")
    return None


def press(*keys):
    for key in keys:
        tv(f"input keyevent KEYCODE_{key}")
        time.sleep(0.7)


def picture(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def mixer_log():
    """When and how loud: a list of (seconds, decibels) for the last ten or twenty seconds."""
    steps = {}
    for block in re.split(r"Signal power history(?: \(resolution: 50\.0 ms\))?:\n", tv("dumpsys media.audio_flinger"))[1:]:
        for line in block.splitlines():
            match = re.match(r"\s*(\d\d-\d\d \d\d:\d\d:\d\d\.\d\d\d):[ \[]*([-\d. ]+)", line)
            if not match:
                break
            start = datetime.datetime.strptime("2000-" + match[1], "%Y-%m-%d %H:%M:%S.%f").timestamp()
            for i, level in enumerate(match[2].split()):
                steps[start + i * STEP] = float(level)
    return sorted(steps.items())


class Take:
    """What came out, with times in seconds since it began."""

    def __init__(self, steps):
        self.began = steps[0][0] if steps else 0
        self.steps = [(at - self.began, level) for at, level in steps]

    def levels(self, start=0.0, end=math.inf):
        return [level for at, level in self.steps if start <= at < end]

    def level(self, start, end):
        """Average level from one second to another, in decibels relative to full scale."""
        levels = self.levels(start, end)
        return 10 * math.log10(sum(10 ** (level / 10) for level in levels) / len(levels)) if levels else -math.inf

    def loudest(self, start, end):
        return max(self.levels(start, end), default=-math.inf)


class Recorder:
    """Collects the log while something plays, because it only goes back a few seconds."""

    def __init__(self):
        old = mixer_log()
        self.last = old[-1][0] if old else -math.inf
        self.steps = []

    def run(self, seconds):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            time.sleep(min(2.0, max(0.0, end - time.monotonic())))
            for at, level in mixer_log():
                # Times are not exact to the millisecond, so half a step decides what is new.
                if at > self.last + STEP / 2:
                    self.steps.append((at, level))
                    self.last = at

    def take(self, name):
        take = Take(self.steps)
        takes[name] = [[round(at, 3), level] for at, level in take.steps]
        return take


def start_player(parts, *more):
    tv(f"am start -n {PLAYER}/.PlayerActivity --es play {parts} {' '.join(more)}")


def play(name, parts, *more):
    recorder = Recorder()
    start_player(parts, *more)
    recorder.run(sum(float(part.split(":")[1]) for part in parts.split(",")) + 3)
    return recorder.take(name)


def volume():
    """The volume of the TV and the highest it can have."""
    match = re.search(r"STREAM_MUSIC:.*?Max: (\d+).*?streamVolume:(\d+)", tv("dumpsys audio"), re.S)
    return (int(match[2]), int(match[1])) if match else (None, None)


def set_volume(step):
    said = tv(f"cmd media_session volume --stream 3 --set {step} 2>&1 || media volume --stream 3 --set {step} 2>&1").strip()
    for _ in range(40):
        now, highest = volume()
        if now is None or now == step:
            break
        press("VOLUME_UP" if now < step else "VOLUME_DOWN")
    say(f"  volume {now} of {highest}{'' if now == step else f', wanted {step}: {said}'}")


def guard():
    return tv(f"pidof {APP}:guard").strip()


def processor_time(pid):
    """Seconds that a process has kept a processor busy."""
    fields = tv(f"cat /proc/{pid}/stat").rpartition(")")[2].split()
    return (int(fields[11]) + int(fields[12])) / 100 if len(fields) > 12 else 0


def bang(name, kind="tone"):
    """Eight seconds of speech, two of something loud, and speech again."""
    take = play(f"{name}, {kind}", f"speech:8:{SPEECH},{kind}:2:{LOUD},speech:6:{SPEECH}")
    speech = take.level(4, 7.8)
    say(
        f"  {name}, {kind}: speech {speech:.1f} dB, loudest moment {take.loudest(4, 7.8) - speech:+.1f}. "
        f"Loud sound {take.level(8.2, 9.8) - speech:+.1f}, first moment {take.loudest(7.9, 8.2) - speech:+.1f}, "
        f"loudest moment {take.loudest(7.9, 10.1) - speech:+.1f}. Speech afterwards {take.level(11, 15) - speech:+.1f}"
    )
    return take


def rises(take):
    """How much louder the loud sound is than the speech before it."""
    return take.level(8.2, 9.8) - take.level(4, 7.8)


def set_up(app):
    result = subprocess.run([ROOT / "scripts" / "setup-tv.sh", app], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False)
    say(result.stdout)
    check(result.returncode == 0, "the set-up script finds everything in order")
    # The guard first finds out how the TV handles sound, for which it plays something very quiet.
    time.sleep(8)
    picture("protection")
    (OUT / "mixer.txt").write_text(tv("dumpsys media.audio_flinger"))


def with_protection(plain):
    before = processor_time(guard())
    began = time.monotonic()
    held = {kind: bang("held down", kind) for kind in plain}
    say(f"  the guard kept a processor busy for {100 * (processor_time(guard()) - before) / (time.monotonic() - began):.0f} % of the time")
    for kind, take in held.items():
        check(abs(take.level(4, 7.8) - plain[kind].level(4, 7.8)) < 3, f"speech before the {kind} sounds as it does without protection")
        check(rises(take) < 8, f"the {kind} hardly stands out")
        check(abs(take.level(11, 15) - plain[kind].level(11, 15)) < 3, f"speech after the {kind} is back")
    check("loudDb" in tv(f"run-as {APP} cat files/loud.json"), "the loud moment is in the list")
    for file in ("guard.json", "loud.json", "keeper.json", "owed.json"):
        say(f"  {file}: {tv(f'run-as {APP} cat files/{file}').strip()}")


def lower_volume(step):
    set_volume(step)
    check(rises(bang("at a lower volume")) < 8, "a loud sound is held down at a lower volume as well")


def advertisement():
    take = play("advertisement", f"speech:8:{SPEECH},ad-speech:15:{SPEECH + 10},speech:6:{SPEECH}")
    speech = take.level(4, 7.8)
    parts = ", ".join(f"{take.level(8 + at, 10 + at) - speech:+.1f}" for at in range(0, 14, 2))
    say(f"  an advertisement that is 10 dB louder than the film, every two seconds: {parts}. Speech afterwards {take.level(25, 29) - speech:+.1f}")
    check(take.level(12, 22) - speech < 4, "an advertisement comes down to the level of the film")


def guard_dies():
    recorder = Recorder()
    start_player(f"speech:6:{SPEECH},tone:20:{SPEECH + 14}")
    recorder.run(14)
    pid = guard()
    # Before Android 14, a computer may not send the first of these signals.
    said = tv(f"run-as {APP} kill -9 {pid} 2>&1 || run-as {APP} kill {pid} 2>&1; date +'%m-%d %H:%M:%S.%N'").strip()
    time.sleep(0.2)
    check(guard() != pid, "the guard has an accident")
    recorder.run(10)
    take = recorder.take("guard dies")
    match = re.search(r"(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})", said)
    died = datetime.datetime.strptime("2000-" + match[1], "%Y-%m-%d %H:%M:%S.%f").timestamp() - take.began
    held = take.level(died - 3, died - 0.5)
    after = [(at - died, level - held) for at, level in take.steps if died - 0.5 <= at < died + 9]
    loud = [at for at, rise in after if rise > 3]
    say(f"  process {pid} is now {guard()}, volume {volume()[0]}. {said}")
    say("  level around the end of the guard: " + " ".join(f"{rise:+.0f}" for _, rise in after))
    say(f"  louder by more than 3 dB for {len(loud) * STEP:.2f} seconds, {f'from {loud[0]:.2f} to {loud[-1]:.2f}' if loud else ''}, by {max(rise for _, rise in after):.1f} dB at most")
    check(guard() not in ("", pid), "the guard comes back after an accident")


def subtitles():
    tv(f"am start -n {MAIN}")
    time.sleep(4)
    press("DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER")
    time.sleep(6)
    picture("subtitles-page")
    start_player(f"speech:60:{SPEECH}")
    for second in (20, 35, 50):
        time.sleep(15 if second > 20 else 20)
        picture(f"subtitles-{second}")
    check("accessibilitv" in tv("dumpsys media_projection"), "the app hears what others play")
    start_player(f"speech:25:{SPEECH}", "--ez private true")
    time.sleep(15)
    tv(f"am start -n {MAIN}")
    time.sleep(3)
    picture("subtitles-private")
    time.sleep(10)


def restart():
    adb("reboot", seconds=60)
    time.sleep(10)
    adb("wait-for-device", seconds=300)
    booted = wait_until("the TV restarts", lambda: tv("getprop sys.boot_completed").strip() == "1", 300)
    back = wait_until("the guard is back after a restart", guard, 120)
    if booted is None or back is None:
        return
    say(f"  the guard runs {back:.1f} seconds after the TV says that it has started")
    result = subprocess.run([ROOT / "scripts" / "setup-tv.sh", "--check"], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False)
    say(result.stdout)
    check(result.returncode == 0, "nothing is missing after a restart")
    time.sleep(20)
    home = tv("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME").strip().splitlines()[-1:]
    say(f"  the home screen is {home}, in front is {tv('dumpsys activity activities | grep -m 1 ResumedActivity').strip()}")
    check("accessibilitv" in tv("dumpsys media_projection"), "subtitles are back by themselves")
    check(rises(bang("after a restart")) < 8, "a loud sound is held down after a restart")
    start_player(f"speech:30:{SPEECH}")
    time.sleep(15)
    picture("restarted")


def dump_from_an_app():
    """Android says exactly where the sound of an app goes. This finds out whether an app may read that, too."""
    tv(f"pm grant {PLAYER} android.permission.DUMP")
    start_player("silence:1:0", "--es dump media.audio_flinger")
    time.sleep(5)
    say("  " + tv("logcat -d -s Player | grep dump | tail -n 4").strip().replace("\n", "\n  "))


def trial(title, run, *words):
    say(title)
    try:
        return run(*words)
    except Exception:  # One trial that breaks must not hide what the others say.
        traceback.print_exc(file=sys.stdout)
        failures.append(title)
        return None


def keep_log(name):
    """What our own processes said, what Android said about them, and whatever crashed."""
    log = tv("logcat -d", seconds=300)
    pids = re.findall(r"Start proc (\d+):com\.danielpetty", log)
    ours = re.compile(rf"^\S+ \S+ +(?:{'|'.join(pids) or 'none'}) ")
    words = re.compile(r" E AndroidRuntime| F DEBUG|Fatal signal|danielpetty|(?:audioserver|surfaceflinger).*(?:died|kill|exit)|avc: +denied.*audio", re.I)
    noise = re.compile(r"ziparchive|StorageService: Copy|eglCodecCommon|HostConnection|GraphicsEnvironment|CompatibilityChangeReporter|EGL_emulation")
    lines = (line for line in log.splitlines() if (ours.match(line) or words.search(line)) and not noise.search(line))
    (OUT / f"{name}.txt").write_text("\n".join(lines))


def main():
    app, player = sys.argv[1:]
    OUT.mkdir(parents=True, exist_ok=True)
    say(f"{tv('getprop ro.product.model').strip()}, Android {tv('getprop ro.build.version.release').strip()}, {tv('getprop ro.build.type').strip()}")
    adb("install", "-r", player)
    adb("logcat", "-G", "16M")
    highest = volume()[1] or 15
    set_volume(round(highest * 0.7))
    plain = trial("Without protection", lambda: {kind: bang("as it is", kind) for kind in ("tone", "noise")})
    check(plain and all(rises(take) > 15 for take in plain.values()), "the loud sounds stand out")
    trial("What an app may read", dump_from_an_app)

    trial("Setting the TV up", set_up, app)
    if plain:
        trial("With protection", with_protection, plain)
    trial("Advertisement", advertisement)
    trial("An accident", guard_dies)
    trial("At a lower volume", lower_volume, round(highest * 0.4))
    trial("Subtitles", subtitles)
    keep_log("log")
    trial("After a restart", restart)
    keep_log("log-restarted")

    (OUT / "mixer-playing.txt").write_text(tv("dumpsys media.audio_flinger"))
    (OUT / "takes.txt").write_text(json.dumps(takes))
    if failures:
        say("\nWent wrong: " + "; ".join(failures))
        sys.exit(1)
    say("\nEverything went well.")


if __name__ == "__main__":
    main()
