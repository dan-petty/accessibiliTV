#!/usr/bin/env python3
"""Tries the app out on a virtual Android TV and measures what comes out of its mixer.

    virtual-tv/try.py APP.apk PLAYER.apk [HUB]

Start a virtual TV first, with an "Android TV" image of the Android SDK. Android keeps a log of the sound that the mixer
hands on to the speakers, after all sound effects: one level for every 50 ms. This script plays the same sounds with and
without the protection and compares the two logs.

HUB is the folder of a home server that runs on this computer. With it, the script connects the TV the way a person does,
and tries what the server does for the TV instead. CLASSPATH has to lead to the tests of :connect then.
.github/workflows/home-server.yml shows how.

The script reads the screen with tesseract. Dumps, levels and pictures of the screen end up in build/virtual-tv.
"""

import datetime
import json
import math
import os
import pathlib
import re
import statistics
import subprocess
import sys
import time
import traceback

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "build" / "virtual-tv"
APP = "com.danielpetty.accessibilitv.debug"
MAIN = f"{APP}/com.danielpetty.accessibilitv.ui.MainActivity"
GUARD = f"{APP}/com.danielpetty.accessibilitv.guard.GuardService"
PLAYER = "com.danielpetty.accessibilitv.player"

# Speech at the level at which streaming services mix it, and sounds that are about twenty decibels louder.
SPEECH = -32
LOUD = -10

STEP = 0.05
failures = []
takes = {}


class Frozen(Exception):
    """The virtual TV does nothing any more."""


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


def check_within(seconds, test, what):
    took = wait_until(what, test, seconds)
    if took is not None:
        say(f"  [ok] {what} after {took:.0f} seconds")


def press(*keys):
    for key in keys:
        tv(f"input keyevent KEYCODE_{key}")
        time.sleep(0.7)


def save_text(name, text):
    (OUT / f"{name}.txt").write_text(text)


def picture(name):
    (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def read(name):
    """Takes a picture of the screen and returns the words in it."""
    picture(name)
    return words_in(name)


def words_in(name):
    return subprocess.run(["tesseract", OUT / f"{name}.png", "-", "--psm", "11"], text=True, capture_output=True, check=True).stdout


def shows(words, name):
    return words in " ".join(read(name).split())


def glimpse(words, name, seconds, known=lambda: False):
    """
    Whether these words are on the screen at any moment from now on. Reading a picture takes longer than taking one, so that
    has to wait. [known] says whether something is there that a busy picture behind it may hide from tesseract.
    """
    names, there = [], []
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        names.append(f"{name}-{len(names)}")
        picture(names[-1])
        if known():
            there.append(names[-1])
    seen = next((name for name in names if words in " ".join(words_in(name).split())), None)
    # There are many of them, and one says it all.
    keep = seen or (there or names)[len(there or names) // 2]
    for name in names:
        if name != keep:
            (OUT / f"{name}.png").unlink()
    say(f"  \"{words}\" is in {seen or 'none'} of {len(names)} pictures{f', and Android shows something during {len(there)}, see {keep}' if there else ''}")
    return bool(seen or there)


def message():
    """What Android says about the short message that an app shows at the bottom of the screen."""
    windows = re.split(r"\n(?=  Window #)", tv("dumpsys window windows"))
    return next((window for window in windows if re.match(r"  Window #\d+ Window\{\S+ \S+ Toast\}", window) and "isOnScreen=true" in window), None)


def mixer_report():
    return tv("dumpsys media.audio_flinger")


def seconds_of(stamp):
    """A time as Android writes it into its logs, in seconds."""
    return datetime.datetime.strptime("2000-" + stamp, "%Y-%m-%d %H:%M:%S.%f").timestamp()


# Says what time it is on the TV, in the same way.
DATE = "date +'%m-%d %H:%M:%S.%N' | cut -c 1-18"


def mixer_log(report):
    """When and how loud: a list of (seconds, decibels) for the last ten or twenty seconds."""
    steps = {}
    for output in re.split(r"\n(?=(?:Output|Input) thread )", report):
        now = output.partition("\n  Local log:")[0]
        # While there are subtitles, another output carries a copy of the sound that nobody hears.
        if not now.startswith("Output") or "AUDIO_DEVICE_OUT_SPEAKER" not in now:
            continue
        # Newer versions of Android keep a second log with one level for each second.
        for log in re.findall(r"Signal power history(?: \(resolution: 50\.0 ms\))?:\n(.*?)(?=Signal power history|\Z)", now, re.S):
            for stamp, levels in re.findall(r"^\s*(\d\d-\d\d \d\d:\d\d:\d\d\.\d\d\d):[ \[]*([-\d. ]+)", log, re.M):
                for i, level in enumerate(levels.split()):
                    steps[seconds_of(stamp) + i * STEP] = float(level)
    return sorted(steps.items())


class Take:
    """What came out, with times in seconds since it began."""

    def __init__(self, steps):
        self.began = steps[0][0] if steps else 0
        self.steps = [(at - self.began, level) for at, level in steps]

    def levels(self, start=0.0, end=math.inf):
        return [level for at, level in self.steps if start <= at < end]

    def level(self, start, end):
        """Average level from one second to another, in decibels relative to full scale. What was not measured passes no check."""
        levels = self.levels(start, end)
        return 10 * math.log10(sum(10 ** (level / 10) for level in levels) / len(levels)) if levels else math.nan

    def loudest(self, start, end):
        return max(self.levels(start, end), default=math.nan)

    def is_whole(self, seconds):
        """
        Whether nothing is missing of a sound that is this long, and nothing else is on the recording. Android leaves complete
        silence out of its history, so a hole can also mean that somebody has muted the TV.
        """
        hole = max((after[0] - before[0] for before, after in zip(self.steps, self.steps[1:])), default=math.inf)
        return hole < 0.5 and abs(self.steps[-1][0] - seconds) < 1

    def until(self, end):
        return Take([step for step in self.steps if step[0] < end])


class Recorder:
    """Collects the log while something plays, because it only goes back a few seconds."""

    def __init__(self):
        self.began = time.monotonic()
        self.last = seconds_of(tv(DATE).strip())
        self.report = ""
        self.steps = []

    def run(self, seconds):
        end = time.monotonic() + seconds
        asked = 0
        # Now and then a report takes ten seconds, and it only holds what came out before that. So the last one is asked for after the end.
        while asked < end:
            time.sleep(min(2.0, max(0.0, end - time.monotonic())))
            asked = time.monotonic()
            self.report = mixer_report()
            for at, level in mixer_log(self.report):
                # Times are not exact to the millisecond, so half a step decides what is new.
                if at > self.last + STEP / 2:
                    self.steps.append((at, level))
                    self.last = at

    def take(self, name):
        steps = self.steps
        # Now and then a TV puts its clock right. More time seems to have gone by then than really has.
        if steps and steps[-1][0] - steps[0][0] > time.monotonic() - self.began + 1:
            gap, jump = max((after[0] - before[0], i + 1) for i, (before, after) in enumerate(zip(steps, steps[1:])))
            say(f"  the clock of the TV went ahead by {gap:.1f} seconds during \"{name}\"")
            steps = steps[:jump] + [(at - gap + STEP, level) for at, level in steps[jump:]]
        take = Take(steps)
        takes[name] = [[round(at, 3), level] for at, level in take.steps]
        return take


def start_player(parts, *more):
    tv(f"am start -n {PLAYER}/.PlayerActivity --es play {parts} {' '.join(more)}")


def play(name, parts, *more, tries=2):
    """Plays something and returns what came out. When some of it was not measured, it plays it once more."""
    seconds = sum(float(part.split(":")[1]) for part in parts.split(","))
    recorder = Recorder()
    start_player(parts, *more)
    recorder.run(seconds + 3)
    # In the silence after it, the guard plays a quiet tone. Android notes that with the time when its output fell asleep, 3 seconds after the end.
    take = recorder.take(name).until(seconds + 2)
    if take.is_whole(seconds):
        return take
    say(f"  {len(take.steps) * STEP:.1f} seconds of \"{name}\" were measured instead of {seconds:.0f}, see report-{name}.txt")
    save_text(f"report-{name}", recorder.report)
    if tries > 1:
        return play(name, parts, *more, tries=tries - 1)
    check(False, f"all of \"{name}\" can be heard")
    return take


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


def check_volume(before, what):
    """A guard that comes back first has to hear how loud the TV was. While a TV starts, that can take some seconds."""
    check_within(20, lambda: volume()[0] == before, what)
    say(f"  volume {before} before, {volume()[0]} now")


def version():
    """The version of Android as a number, for example 34 for Android 14."""
    return int(tv("getprop ro.build.version.sdk"))


def guard():
    return tv(f"pidof {APP}:guard").strip()


def guard_runs():
    """Its process alone proves nothing, because the access to notifications lives in it as well."""
    return "GuardStatus(" in tv(f"dumpsys activity service {GUARD}")


def switch_guard(on):
    if on:
        tv(f"settings put secure enabled_accessibility_services {GUARD}; settings put secure accessibility_enabled 1")
    else:
        tv("settings delete secure enabled_accessibility_services")
        time.sleep(3)


def outputs():
    """What the guard has found out about the speakers of this TV."""
    return json.loads(tv(f"run-as {APP} cat files/guard.json") or "{}").get("outputs") or {}


def processor_time(pid):
    """Seconds that a process has kept a processor busy."""
    fields = tv(f"cat /proc/{pid}/stat").rpartition(")")[2].split()
    return (int(fields[11]) + int(fields[12])) / 100 if len(fields) > 12 else 0


def bang(name, kind="tone", begin=0, *more):
    """
    Eight seconds of speech, two of something loud, and speech again. The guard learns what it hears twice, so [begin] makes it
    new. The last seconds before the loud sound are equally loud when it is 0, 1 or 10.
    """
    take = play(f"{name}, {kind}", f"speech:8:{SPEECH}:{begin},{kind}:2:{LOUD},speech:6:{SPEECH}", *more)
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


def steps(name, last):
    """What the page "Set-up" says about its steps, up to the [last] one. They do not all fit on the screen. The focus has to be on the first."""
    states = {}
    for number in range(1, last + 1):
        if number > 1:
            press("DPAD_DOWN")
        if number not in (1, 4, 6, 8):
            continue
        title = None
        for line in read(f"{name}-{number}").splitlines():
            if begins := re.match(r"(\d)\. ", line):
                title = int(begins[1])
            elif title and (state := re.search(r"\b(Done|To ?do)$", line)):
                states[title], title = state[1], None
    say(f"  the page \"Set-up\" says: {states}")
    return {number: state for number, state in states.items() if number <= last}


def set_up_script(*words):
    result = subprocess.run([ROOT / "scripts" / "setup-tv.sh", *words], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=600, check=False)
    say(result.stdout)
    return result


def set_up(app):
    result = set_up_script(app)
    check(result.returncode == 0, "the set-up script finds everything in order")
    # The guard first finds out how the TV handles sound, for which it plays something very quiet. It does so twice.
    time.sleep(25)
    picture("protection")
    known = outputs()
    check(known and all(output["heard"] for output in known.values()), "the guard knows how this TV handles sound")
    press(*["DPAD_DOWN"] * 6, "DPAD_RIGHT")
    # The fifth one is a check of the apps, and never done.
    check(steps("set-up", 8) == dict.fromkeys((1, 2, 3, 4, 6, 7, 8), "Done"), "the page \"Set-up\" says that everything is done")
    press("BACK", *["DPAD_UP"] * 6)


def choose(name):
    """
    Presses the middle key and waits until something covers the page. That can take ten seconds on a busy computer. Whatever
    leaves a key without an answer for five seconds gets closed by Android, together with the page behind it.
    """
    picture(name)
    before = (OUT / f"{name}.png").read_bytes()

    def is_covered():
        picture(f"{name}-opened")
        return (OUT / f"{name}-opened.png").read_bytes() != before

    press("DPAD_CENTER")
    # The page itself shows for a moment that somebody has pressed the key.
    time.sleep(4)
    wait_until(f"something opens for {name}", is_covered, 60)
    time.sleep(2)
    picture(f"{name}-opened")


def set_up_by_hand(app):
    """Not everybody has a computer that runs the script. Then some things stay forbidden, and what a person can allow has to do."""
    adb("uninstall", APP)
    adb("install", app)
    tv("settings put global encoded_surround_output 0")
    tv(f"am start -n {MAIN}")
    time.sleep(6)
    press(*["DPAD_DOWN"] * 6, "DPAD_RIGHT")
    # What the TV shows for each step differs from one version of Android to the next.
    for step in ("accessibility", "loudness", "notifications", "surround"):
        choose(f"by-hand-{step}")
        # Android itself asks about the second one, and its first answer is "Allow" or "While using the app".
        if step == "loudness":
            press("DPAD_CENTER")
            if version() >= 33:
                time.sleep(2)
                picture("by-hand-messages")
                press("DPAD_CENTER")
        else:
            front = tv("dumpsys activity activities | grep -m 1 ResumedActivity").strip()
            say(f"  {front}")
            check(APP not in front, f"the step \"{step}\" opens a page of the TV")
            press("BACK")
        time.sleep(2)
        press("DPAD_DOWN")
    allowed = tv(f"dumpsys package {APP}")
    check("RECORD_AUDIO: granted=true" in allowed, "the TV lets a person allow the app to see how loud it is")
    if version() >= 33:
        check("POST_NOTIFICATIONS: granted=true" in allowed, "the TV lets a person allow the app to say that the protection has stopped")
    # The other three take many steps through settings that every TV arranges in its own way.
    switch_guard(on=True)
    tv(f"cmd notification allow_listener {APP}/com.danielpetty.accessibilitv.guard.SessionListener")
    tv("settings put global encoded_surround_output 1")
    time.sleep(25)
    check(rises(bang("set up by hand", begin=1)) < 8, "a loud sound is held down without the help of a computer")
    say(tv(f"dumpsys activity service {APP}"))
    tv(f"am start -n {MAIN}")
    time.sleep(4)
    press(*["DPAD_UP"] * 5)
    check(steps("by-hand-done", 4) == dict.fromkeys((1, 2, 3, 4), "Done"), "the page \"Set-up\" says that the first four steps are done")


def guard_says(what):
    """The guard has written this into the log of the TV, and nothing newer about the same thing."""
    lines = [line for line in tv("logcat -d -s Guard").splitlines() if "Android says that sound goes" in line]
    if lines:
        say(f"  {lines[-1].partition('Guard')[2].lstrip(' :')}")
    return bool(lines) and what in lines[-1]


def questions():
    """The guard asks Android's sound system where sound goes. While that answers, it holds its mixers still."""
    # Now and then an answer takes ten seconds, and the tone is over by then. So it plays once more.
    for _ in range(3):
        start_player(f"tone:16:{SPEECH}")
        time.sleep(6)
        is_guarded = guard_says(" GUARDED:")
        recorder = Recorder()
        tv("for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do dumpsys media.audio_flinger >/dev/null; done")
        recorder.run(4)
        levels = recorder.take("questions").levels(0, 4)
        time.sleep(6)
        if len(levels) * STEP > 3:
            break
    check(is_guarded, "Android says that the sound goes through the guard")
    save_text("mixer-playing", recorder.report)
    jump = max((abs(a - b) for a, b in zip(levels, levels[1:])), default=math.inf)
    say(f"  a steady tone while the report was read twenty times: {len(levels)} levels, the biggest step between two of them is {jump:.2f} dB")
    # A gap of five milliseconds would show up as half a decibel.
    check(jump < 0.5, "reading the report leaves no mark in the sound")


def open_inputs():
    """The channels and HDMI inputs that are open, as the guard has last heard it from Android."""
    said = re.search(r"Open inputs: (.*)", tv(f"dumpsys activity service {GUARD}"))
    return said[1] if said else ""


def channel():
    """
    No app plays the sound of the TV's own channels and HDMI inputs, so the guard has to ask Android which of them are open. This
    TV has none. But Android says the same about the channels that apps bring along. Those go through the guard like all else.
    """
    before = volume()[0]
    tv(f"am start -n {PLAYER}/.PlayerActivity --ez channel true")
    mine = f"[OpenInput(id={PLAYER}/.ChannelService, app={PLAYER})]"
    check_within(20, lambda: open_inputs() == mine, "the guard knows which channel is open, and in which app")
    time.sleep(8)
    picture("channel")
    check("isInput=false" in tv(f"dumpsys activity service {GUARD}") and volume()[0] == before, "the guard does not take it for one of the TV itself")
    press("HOME")
    check_within(20, lambda: open_inputs() == "[]", "the guard knows that nobody watches it any more")
    say(f"  open inputs: {open_inputs()}")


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
    return held


def surround_sound(stereo):
    """
    A film with six channels, and its voices in the one in the middle. Android mixes that down to the two speakers of this TV.
    Until version 12, it halves it on the way.
    """
    take = bang("six channels", "tone", 10, "--ez surround true")
    halves = version() < 32
    lower = take.level(4, 7.8) - stereo.level(4, 7.8)
    say(f"  speech from six channels compared with two: {lower:+.1f} dB")
    check(abs(lower - (-6 if halves else 0)) < 1, f"this version of Android {'halves' if halves else 'does not halve'} surround sound")
    check(("isHalved=true" in tv("logcat -d -s Guard")) == halves, "the guard knows that")
    check(rises(take) < 4, "a loud sound is held down as far as in other films")


def lower_volume(step):
    set_volume(step)
    check(rises(bang("at a lower volume", begin=1)) < 8, "a loud sound is held down at a lower volume as well")


def advertisement():
    take = play("advertisement", f"speech:8:{SPEECH},ad-speech:15:{SPEECH + 10},speech:6:{SPEECH}")
    speech = take.level(4, 7.8)
    parts = ", ".join(f"{take.level(8 + at, 10 + at) - speech:+.1f}" for at in range(0, 14, 2))
    say(f"  an advertisement that is 10 dB louder than the film, every two seconds: {parts}. Speech afterwards {take.level(25, 29) - speech:+.1f}")
    check(take.level(12, 22) - speech < 4, "an advertisement comes down to the level of the film")


def comes_again():
    """The same tune eight times, each time after other words. It gets loud after four seconds, and in the end the guard is ready for that."""
    airings = []
    for i in range(8):
        begin = 3 * i % 11
        take = play(f"airing {i + 1}", f"speech:6:{SPEECH}:{begin},tune:4:{SPEECH},tune:5:{LOUD}:4,speech:4:{SPEECH}:{begin + 6}")
        quiet, ahead, first = take.level(6.5, 9), take.level(9.5, 9.85), take.loudest(9.9, 10.3)
        say(
            f"  airing {i + 1}: the tune {quiet:.1f} dB, right before it gets loud {ahead:.1f}, first moment of the loud part {first:.1f}, "
            f"its first second {take.level(10, 11):.1f}, the rest {take.level(11, 14.8):.1f}"
        )
        airings.append((quiet, ahead, first))
    learned = re.search(r"learned=(null|Learned\(.*?\))", tv(f"dumpsys activity service {APP}"))
    say(f"  the guard says {learned and learned[1]}")
    say(f"  files: {tv(f'run-as {APP} ls -l files/sounds').strip()}")
    if learned and learned[1] == "null" and any(output["meterAfterEffect"] for output in outputs().values()):
        say("  on this TV, the guard cannot tell how loud a sound was before the protection, so it learns nothing")
        return
    check(learned and learned[1] != "null" and "trusted=0" not in learned[1], "the guard gets to know what comes again")
    # It takes a few airings until the guard is sure. How many shows only here, because one that was not measured whole was played twice.
    ready = [ahead < quiet - 3 for quiet, ahead, _ in airings]
    check(ready[-1] and not ready[0], "a loud sound that came before is turned down ahead of time")
    firsts = {knew: [first for (_, _, first), at in zip(airings, ready) if at == knew] for knew in ready}
    check(len(firsts) == 2 and statistics.median(firsts[True]) < statistics.median(firsts[False]) - 1.5, "its first moment is quieter than it was before that")


def set_by_ear():
    """
    After a loud video, a quieter one starts out too quiet, and somebody turns the TV up. The next loud one must not get louder by
    that. In the pause after it, the volume goes back to where it was, and nobody hears that.
    """
    # What still plays has to end first.
    time.sleep(16)
    before, highest = volume()
    # About 4 dB. The guard holds the quieter video down by a little more than that.
    presses = 1 if highest <= 15 else 2
    recorder = Recorder()
    # With subtitles, the guard hears that somebody speaks, and brings the voices back by itself. Here they cannot listen.
    start_player(f"speech:110:{SPEECH + 14},speech:33:{SPEECH},speech:17:{SPEECH + 14}", "--ez private true")
    recorder.run(122)
    press(*["VOLUME_UP"] * presses)
    higher = volume()[0]
    recorder.run(46)
    after = volume()[0]
    take = recorder.take("set by ear")
    later = play("after a pause", f"speech:11:{SPEECH}", "--ez private true")
    say(f"  volume {before} at first, {higher} after {presses} on the remote, {after} in the next pause, {volume()[0]} in the end")
    check(higher == before + presses and after == before == volume()[0], "in a pause, the volume goes back to where it was")
    if not take.is_whole(160):
        return check(False, f"all of it can be heard, and not only {len(take.steps) * STEP:.1f} seconds")
    # The voice begins again every eleven seconds, so these are the same words each time.
    loud, quiet = take.level(99, 110), take.level(113, 117)
    louder, loud_again, afterwards = take.level(135, 139) - quiet, take.level(149, 160) - loud, later.level(3, 7) - take.level(135, 139)
    say(f"  the quieter video {quiet - loud:+.1f} dB, and {louder:+.1f} dB after that. The next loud one {loud_again:+.1f}, voices after the pause {afterwards:+.1f}")
    check(louder > 2, "whoever turns the TV up for a quieter video hears that")
    check(loud_again < 1.5, "the next loud video is no louder than the one before")
    check(abs(afterwards) < 1.5, "nobody hears that the volume has gone back")


def switched_off():
    """In the settings of the TV, for example. To the app, the line with which somebody sets up another one can look just like that."""
    before = volume()[0]
    switch_guard(on=False)
    check(glimpse("protection is off", "switched-off", 6, known=message), "a message on the screen says that the protection is off")
    last = (messages() or [None])[-1]
    check(last == "Sound protection is off. Open accessibiliTV to switch it on.", f"the message says what to do: {last}")
    check(volume()[0] == before, "the TV is as loud as before")
    switch_guard(on=True)
    check_within(30, guard_runs, "the guard is back when somebody switches it on again")


def past_the_guard():
    """On some TVs, sound in a hurry goes past all effects if it was there before them. The guard has to notice that."""
    switch_guard(on=False)
    # The number is Android's name for the kind of effect that the guard uses. Only effects at work have a dash before it.
    check("- TYPE: 7261676f-6d75-7369-6364-28e2fd3ac39e" not in mixer_report(), "nothing of the guard is left when it is switched off")
    tv("logcat -c")
    before = volume()[0]
    start_player(f"speech:30:{SPEECH}", "--ez hurried true")
    time.sleep(3)
    switch_guard(on=True)
    time.sleep(8)
    picture("past-the-guard")
    if "on the shortcut" in tv("logcat -d -s Player"):
        check(guard_says(" PAST:"), "Android says that the sound goes past the guard")
        check(volume()[0] < before, "the TV is turned down when sound goes past the guard")
    else:
        say("  this TV has no shortcut for sound")
        check(guard_says(" GUARDED:"), "Android says that the sound goes through the guard")
    start_player(f"speech:12:{SPEECH}")
    time.sleep(8)
    say(f"  volume {before} before, {volume()[0]} now")
    check(guard_says(" GUARDED:") and volume()[0] == before, "the next film is protected, at the volume from before")


def clicks():
    """A guard that knows nothing finds out how the TV handles sound, while the menus of the TV click."""
    known = outputs()
    switch_guard(on=False)
    tv(f"run-as {APP} rm files/guard.json")
    press("HOME")
    switch_guard(on=True)
    time.sleep(7)
    recorder = Recorder()
    for key in ("DPAD_RIGHT", "DPAD_DOWN", "DPAD_LEFT", "DPAD_UP", "DPAD_RIGHT", "DPAD_LEFT"):
        press(key)
        recorder.run(1.3)
    levels = recorder.take("clicks").levels()
    say(f"  menus click: {tv('settings get system sound_effects_enabled').strip()}. Loudest levels: {sorted(levels)[-12:]}. The guard believes {outputs()}")
    time.sleep(30)
    say(f"  in peace it finds {outputs()}")
    check(known and outputs() == known, "clicks of the menus do not mislead the guard")


def guard_dies():
    recorder = Recorder()
    start_player(f"speech:6:{SPEECH},tone:20:{SPEECH + 14}")
    recorder.run(14)
    pid = guard()
    # Before Android 14, a computer may not send the first of these signals.
    said = tv(f"run-as {APP} kill -9 {pid} 2>&1 || run-as {APP} kill {pid} 2>&1; {DATE}").strip()
    time.sleep(0.2)
    check(guard() != pid, "the guard has an accident")
    recorder.run(10)
    take = recorder.take("guard dies")
    died = seconds_of(said[-18:]) - take.began
    held = take.level(died - 3, died - 0.5)
    after = [(at - died, level - held) for at, level in take.steps if died - 0.5 <= at < died + 9]
    loud = [at for at, rise in after if rise > 3]
    say(f"  process {pid} is now {guard()}, volume {volume()[0]}. {said}")
    say("  level around the end of the guard: " + " ".join(f"{rise:+.0f}" for _, rise in after))
    say(f"  louder by more than 3 dB for {len(loud) * STEP:.2f} seconds, {f'from {loud[0]:.2f} to {loud[-1]:.2f}' if loud else ''}, by {max(rise for _, rise in after):.1f} dB at most")
    check(guard() not in ("", pid), "the guard comes back after an accident")
    check(len(loud) * STEP < 3, "the TV is turned down soon after an accident")


def guard_crashes_twice():
    """After a second crash in a short time, Android itself would only bring the guard back after half an hour."""
    before = volume()[0]
    for crash in ("first", "second"):
        pid = guard()
        tv(f"am crash {pid}")
        check_within(30, lambda: guard() not in ("", pid) and guard_runs(), f"the guard is back after the {crash} crash")
    say(tv(f"logcat -d | grep 'Scheduling restart of crashed service .*{APP}' | tail -n 4").rstrip())
    time.sleep(3)
    check_volume(before, "the TV is as loud as before")


def end_app():
    """
    Ends all of the app at once, the way some TVs do in standby or for the sake of another app. They also keep Android from
    starting it again. Here, Android gives a service up after its first crash.
    """
    tv("settings put global activity_manager_constants service_crash_max_retry=1")
    time.sleep(1)
    rest = tv(f"pidof {APP}").strip()
    tv(f"run-as {APP} kill -9 {rest} 2>&1 || run-as {APP} kill {rest} 2>&1; am crash {guard()}")
    time.sleep(3)
    tv("settings delete global activity_manager_constants")
    say(f"  of the app, this is left: {tv(f'pidof {APP} {APP}:guard').strip() or 'nothing'}")
    check(not guard_runs(), "the TV ends the guard for good")


def watch_says():
    say(tv("logcat -d -s Watch Keeper | tail -n 8").rstrip())
    changes = tv("dumpsys audio").partition("volume changes (")[2].partition("\n\n")[0].splitlines()[1:]
    say("\n    ".join(["  Android's own list of volume changes:", *changes[-8:]]))


def messages():
    """What the app has wanted to say on the screen, as far as the log of the TV goes back."""
    return [line.partition("on the screen: ")[2].strip() for line in tv("logcat -d -s Watch").splitlines() if "on the screen: " in line]


def says_that_it_has_stopped(said, advice):
    """The app only does so when it has tried in vain, and then looked once more. Before, it had [said] these."""
    check_within(150, lambda: len(messages()) > len(said), "the app wants to say that the protection has stopped")
    check(glimpse("protection has stopped", f"stopped-{len(said)}", 4, known=message), "a message on the screen says that the protection has stopped")
    last = (messages() or [None])[-1]
    check(last == f"Sound protection has stopped. {advice}", f"the message gives the right advice: {last}")


def lives_for_a_minute():
    """A guard that dies again sooner is brought back less and less often."""
    time.sleep(65)
    check(guard_runs(), "the guard lives for a minute")


def forced_to_stop(by_hand):
    """
    "Force stop" in the settings ends all of the app and switches its accessibility service off, and so do some apps that clean
    up. After ten seconds, Android starts the part again that has access to notifications. Then the app looks after the guard.
    """
    lives_for_a_minute()
    before, said = volume()[0], messages()
    press("HOME")
    tv(f"am force-stop {APP}")
    check(not guard_runs(), "the TV ends the guard and switches it off")
    if by_hand:
        check_within(60, lambda: volume()[0] < before, "the TV is turned down when the app may not switch the guard on")
        says_that_it_has_stopped(said, "Open accessibiliTV to switch it on.")
        switch_guard(on=True)
        time.sleep(15)
        if version() == 30 and not guard_runs():
            # It can take the guard for one that has crashed. The app says that it has to go off and on again then.
            say("  Android 11 has not started it, so off and on again")
            switch_guard(on=False)
            switch_guard(on=True)
    check_within(60, guard_runs, "the guard is back after a forced stop")
    time.sleep(3)
    check_volume(before, "the TV is as loud as before")
    watch_says()


def keep_processor_awake(seconds):
    """A virtual TV with Android 10 sometimes freezes when its processor sleeps as well. Apps only care about the screen."""
    start_player("silence:1", f"--ei awake {seconds}")
    wait_until("the processor is kept awake", lambda: "player:awake" in tv("dumpsys power"), 10)


def ended_in_standby():
    """Nothing of the app is left that could notice. So Android has it look again and again, and at once when the TV wakes up."""
    lives_for_a_minute()
    before, said = volume()[0], messages()
    if version() == 29:
        keep_processor_awake(180)
    press("HOME", "SLEEP")
    time.sleep(5)
    end_app()
    time.sleep(110)
    say(f"  while the TV sleeps, the guard {'is back already' if guard_runs() else 'stays away'}, volume {before} before, {volume()[0]} now")
    press("WAKEUP")
    # The connection to a virtual TV with Android 10 sometimes breaks at that moment. What follows needs a new one, and soon.
    answers(within=10)
    if version() > 29:
        check_within(40, guard_runs, "the guard is back after standby")
        time.sleep(3)
        check_volume(before, "the TV is as loud as before")
    else:
        # Android 10 does not start it again before the TV does. This TV is also silent while it sleeps.
        check_within(110, lambda: 0 < volume()[0] < before, "the TV is turned down when nothing brings the guard back")
        says_that_it_has_stopped(said, "Restart the TV to get it back.")
    watch_says()


def ended_without_script():
    """Then the app may not switch the guard on, and can only turn the TV down until a person does it."""
    lives_for_a_minute()
    before, said = volume()[0], messages()
    press("HOME")
    time.sleep(3)
    end_app()
    check_within(150, lambda: volume()[0] < before, "the TV is turned down when the app cannot bring the guard back")
    says_that_it_has_stopped(said, "Open accessibiliTV to switch it on." if version() > 29 else "Restart the TV to get it back.")
    watch_says()
    if version() > 29:
        switch_guard(on=False)
        switch_guard(on=True)
        check_within(30, lambda: guard_runs() and volume()[0] == before, "whoever switches the guard off and on again has the TV as it was")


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
    save_text("mixer-subtitles", mixer_report())
    check("accessibilitv" in tv("dumpsys media_projection"), "the app hears what others play")
    start_player(f"speech:25:{SPEECH}", "--ez private true")
    time.sleep(15)
    tv(f"am start -n {MAIN}")
    time.sleep(3)
    picture("subtitles-private")
    time.sleep(10)


def listens(report):
    """Whether somebody hears what other apps play."""
    threads = re.split(r"\n(?=(?:- )?(?:Output|Input) thread )", report)
    return any(thread.startswith("Input") and "AUDIO_DEVICE_IN_REMOTE_SUBMIX" in thread and "Standby: no" in thread for thread in threads)


def limiters_built():
    return tv("logcat -d -s DynamicsProcessing").count("attaching a DynamicsProcessing")


def standby():
    """Whoever listens while the TV sleeps keeps it half awake. Afterwards the very first sound counts."""
    check(listens(mixer_report()), "the app listens for the sake of subtitles")
    built = limiters_built()
    keep_processor_awake(60)
    press("SLEEP")
    time.sleep(8)
    say(f"  {tv('dumpsys power | grep -m 1 mWakefulness=').strip()}, held awake by {re.findall('PARTIAL_WAKE_LOCK.*', tv('dumpsys power'))}")
    asleep = mixer_report()
    save_text("mixer-asleep", asleep)
    check(not listens(asleep), "nobody listens while the TV sleeps")
    press("WAKEUP")
    # Once more would not be right after standby.
    take = play("after standby", f"tone:3:{LOUD},speech:9:{SPEECH}", tries=1)
    speech = take.level(5, 11.5)
    say(f"  right after standby: loud sound {take.level(0.5, 2.8) - speech:+.1f}, first moment {take.loudest(0, 0.3) - speech:+.1f}, loudest moment {take.loudest(0, 3.1) - speech:+.1f}")
    check(take.level(0.5, 2.8) - speech < 8 and take.loudest(0, 3.1) - speech < 11, "a loud sound right after standby is held down from its start")
    start_player(f"speech:20:{SPEECH}")
    time.sleep(12)
    picture("after-standby")
    check(listens(mixer_report()), "subtitles are back after standby")
    # Each time, sound stops for a moment.
    check(limiters_built() == built, "the limiter stays in place when subtitles stop and start to listen")
    time.sleep(8)


def restart(chosen):
    adb("reboot", seconds=60)
    time.sleep(10)
    adb("wait-for-device", seconds=300)
    booted = wait_until("the TV restarts", lambda: tv("getprop sys.boot_completed").strip() == "1", 300)
    back = wait_until("the guard is back after a restart", guard_runs, 120)
    if booted is None or back is None:
        return
    say(f"  the guard runs {back:.1f} seconds after the TV says that it has started")
    result = set_up_script("--check")
    check(result.returncode == 0, "nothing is missing after a restart")
    check_volume(chosen, "the TV is as loud as before the restart")
    time.sleep(20)
    home = tv("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME").strip().splitlines()[-1:]
    say(f"  the home screen is {home}, in front is {tv('dumpsys activity activities | grep -m 1 ResumedActivity').strip()}")
    say(tv(f"dumpsys activity service {APP}"))
    check("accessibilitv" in tv("dumpsys media_projection"), "subtitles are back by themselves")
    check(rises(bang("after a restart", begin=10)) < 8, "a loud sound is held down after a restart")
    start_player(f"speech:30:{SPEECH}")
    time.sleep(15)
    picture("restarted")


def connect_computer(hub):
    """A person opens the page for it, runs pair.sh, points a phone at the code on the screen, and types what pair.sh shows."""
    tv(f"am start -n {MAIN}")
    time.sleep(4)
    press("DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_CENTER")
    time.sleep(3)
    picture("computer-code")
    shown = subprocess.run([hub / "pair.sh"], text=True, stdout=subprocess.PIPE, check=True).stdout
    values = re.search(r"Address +(\S+)\s+Subtitles +port (\d+), password (\S+)\s+Sounds +port (\d+), code (\S+)", shown).groups()
    typed = [f"{name}={value}" for name, value in zip(("address", "port", "password", "sounds-port", "code"), values)]
    phone = ["java", "-cp", os.environ["CLASSPATH"], "com.danielpetty.accessibilitv.connect.phone.PlayPhoneKt", OUT / "computer-code.png"]
    place, _, sent = subprocess.run([*phone, *typed], stdout=subprocess.PIPE, check=True).stdout.partition(b"\n")
    # The TV listens for phones in its own network. This computer is not in there, so the TV itself passes on what the phone sends.
    answer = subprocess.run(["adb", "shell", "-T", f"nc {place.decode()}"], input=sent, stdout=subprocess.PIPE, timeout=60, check=False).stdout
    check(answer.startswith(b"HTTP/1.1 200"), "the TV takes what was typed on the phone")
    # The app counts how fast the computer is. Here it has to be a TV at the same time, so it may well be called too slow.
    check_within(120, lambda: re.search("The computer is (ready|too slow)", read("computer")), "the computer understands a recorded speech")
    text = read("computer")
    say("  " + " | ".join(line for line in text.splitlines() if line.strip()))
    check("Say what loud sounds were" in text, "the code lets the TV ask what a sound was")


def subtitles_from_computer():
    press("BACK", "DPAD_UP", "DPAD_UP", "DPAD_RIGHT", "DPAD_CENTER")
    check_within(60, lambda: shows("The computer in your home listens", "computer-listens"), "the app says who listens")
    start_player(f"speech:60:{SPEECH}")
    time.sleep(8)
    seen = []
    for number in range(12):
        seen.append(" ".join(read(f"computer-subtitles-{number}").split()))
        say(f"  {seen[-1]}")
        time.sleep(2)
    # The TV itself writes everything small, so capital letters come from the computer.
    missing = [words for words in ("Americans", "ask not", "country", "do for you") if not any(words in text for text in seen)]
    check(not missing, f"the words of the speech are on the screen{f', but not {missing}' if missing else ''}")
    time.sleep(10)


def name_of_a_sound():
    # Words come first on the screen. This computer has to be a TV at the same time, and is seconds late with them.
    start_player(f"speech:8:{SPEECH},speech:3:-90,siren:5:{LOUD},speech:15:-90")
    time.sleep(12)
    check(glimpse("[siren]", "computer-siren", 16), "the name of the sound is on the screen for a moment")
    names = [moment.get("what") for moment in json.loads(tv(f"run-as {APP} cat files/loud.json"))["moments"]]
    check("siren" in names, f"the list of loud moments says that it was a siren: {names}")


def computer_goes_away(hub):
    """The TV has to manage by itself then, and to notice when the computer is back."""
    start_player(f"speech:240:{SPEECH}")
    time.sleep(5)
    subprocess.run(["docker", "compose", "stop", "subtitles"], cwd=hub, check=True)
    time.sleep(40)
    say("  " + " ".join(read("computer-gone").split()))
    tv(f"am start -n {MAIN}")
    check_within(60, lambda: shows("Subtitles come from the TV itself", "computer-gone-page"), "the app says that the TV itself listens")
    subprocess.run(["docker", "compose", "up", "--detach", "--wait", "subtitles"], cwd=hub, check=True)
    check_within(120, lambda: shows("The computer in your home listens", "computer-back-page"), "the app says that the computer listens again")


def trial(title, run, *words):
    say(title)
    try:
        return run(*words)
    except Exception:  # One trial that breaks must not hide what the others say.
        traceback.print_exc(file=sys.stdout)
        failures.append(title)
    if not answers():
        raise Frozen(f"the TV has stopped answering during \"{title}\"")
    return None


# What keeps the emulator busy when the TV does not answer. Then comes a new connection to it, in case only that has broken.
STATE = """
exec 2>&1
timeout 20 adb emu avd status
top -H -b -n 2 -d 5 -w 120 | awk '/^top/ { looks++ } looks == 2' | head -n 20
timeout 20 adb reconnect
timeout 40 adb wait-for-device
"""


def answers(within=60):
    for _ in range(2):
        try:
            return "here" in tv("echo here", seconds=within)
        except subprocess.TimeoutExpired:
            say(subprocess.run(STATE, shell=True, text=True, capture_output=True, check=False).stdout)
    return False


def keep_log(name):
    """What our own processes said, what Android said about them, and whatever crashed."""
    log = tv("logcat -d", seconds=300)
    pids = re.findall(r"Start proc (\d+):com\.danielpetty", log) + tv(f"pidof {APP} {APP}:guard").split()
    ours = re.compile(rf"^\S+ \S+ +(?:{'|'.join(pids) or 'none'}) ")
    words = re.compile(r" E AndroidRuntime| F DEBUG|Fatal signal|danielpetty|ANR in |Force finishing|(?:audioserver|surfaceflinger).*(?:died|kill|exit)|avc: +denied.*audio", re.I)
    noise = re.compile(r"ziparchive|StorageService: Copy|eglCodecCommon|HostConnection|GraphicsEnvironment|CompatibilityChangeReporter|EGL_emulation")
    lines = [line for line in log.splitlines() if (ours.match(line) or words.search(line)) and not noise.search(line)]
    save_text(name, "\n".join(lines))
    # The rows below such a line begin with a tab, and say where it happened. The last two are for native code, and for a process that hangs.
    fault = re.compile(
        r" E (?:Guard|Home|Listening) *: [^\t]| W Guard *: .* failed: | E AndroidRuntime: Process: com\.danielpetty"
        r"| F DEBUG +: .*>>> com\.danielpetty| E ActivityManager: ANR in com\.danielpetty"
    )
    # Some of the crashes are part of the trials.
    wrong = [line for line, after in zip(lines, [*lines[1:], ""]) if fault.search(line) and "shell-induced crash" not in after]
    check(not wrong, "\n    ".join(["nothing goes wrong inside the app", *wrong[:6]]))


def with_computer(app, hub):
    trial("Setting the TV up", set_up, app)
    trial("Connecting a home computer", connect_computer, hub)
    trial("Subtitles from the home computer", subtitles_from_computer)
    trial("The name of a loud sound", name_of_a_sound)
    trial("The home computer goes away", computer_goes_away, hub)
    trial("The log", keep_log, "log")


def by_itself(app, highest):
    plain = trial("Without protection", lambda: {kind: bang("as it is", kind) for kind in ("tone", "noise")})
    check(plain and all(rises(take) > 15 for take in plain.values()), "the loud sounds stand out")

    trial("Setting the TV up", set_up, app)
    held = plain and trial("With protection", with_protection, plain)
    if held:
        trial("Surround sound", surround_sound, held["tone"])
    trial("Questions to Android", questions)
    trial("A channel", channel)
    trial("Advertisement", advertisement)
    trial("A sound that comes again", comes_again)
    trial("An accident", guard_dies)
    lower = round(highest * 0.4)
    trial("At a lower volume", lower_volume, lower)
    trial("Subtitles", subtitles)
    trial("Standby", standby)
    trial("The log", keep_log, "log")
    trial("Switched off", switched_off)
    trial("Past the guard", past_the_guard)
    trial("Clicks of the menus", clicks)
    trial("The log", keep_log, "log-past-the-guard")
    trial("Two crashes in a row", guard_crashes_twice)
    trial("A forced stop", forced_to_stop, False)
    trial("An app that the TV ends in standby", ended_in_standby)
    trial("The log", keep_log, "log-ended")
    trial("After a restart", restart, lower)
    trial("Set by ear", set_by_ear)
    trial("The log", keep_log, "log-restarted")
    tv("logcat -c")
    trial("Set up by hand", set_up_by_hand, app)
    trial("A forced stop, without the script", forced_to_stop, True)
    trial("An app that the TV ends, without the script", ended_without_script)
    trial("The log", keep_log, "log-by-hand")


def main():
    app, player, *hub = sys.argv[1:]
    OUT.mkdir(parents=True, exist_ok=True)
    say(f"{tv('getprop ro.product.model').strip()}, Android {tv('getprop ro.build.version.release').strip()}, {tv('getprop ro.build.type').strip()}")
    adb("install", "-r", player)
    adb("logcat", "-G", "16M")
    highest = volume()[1] or 15
    set_volume(round(highest * 0.7))
    try:
        if hub:
            with_computer(app, pathlib.Path(hub[0]).resolve())
        else:
            by_itself(app, highest)
    except Frozen as frozen:
        failures.append(str(frozen))
    save_text("takes", json.dumps(takes))
    if failures:
        say("\nWent wrong: " + "; ".join(failures))
        sys.exit(1)
    say("\nEverything went well.")


if __name__ == "__main__":
    main()
