"""Tries the released app on an emulator, from outside: it presses what is on the screen, and Android gets made-up SMS.

Started by .github/workflows/emulator.yml, with an emulator running:
    python check.py receive NEW.apk [OLD.apk]
    python check.py send NEW.apk
Two halves that need nothing from each other, so they run at the same time.
The pictures, and what went wrong, are in the folder "emulator-results" afterwards.
"""
import os
import re
import subprocess
import sys
import time
import traceback
import xml.etree.ElementTree as ET
from pathlib import Path

APP = "messages.app"
RESULTS = Path("emulator-results")
# Numbers that belong to nobody (Ofcom keeps them free for films)
ANNA, BEN, CARL, DORA = "+447700900101", "+447700900102", "+447700900103", "+447700900104"
# The emulator itself: what is sent to it may come back
ITSELF = "+15555215554"

RECEIVED, SENT = 1, 2


class Problem(Exception):
    pass


def adb(*args, timeout=60, check=True):
    done = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    out = done.stdout.decode("utf-8", "replace")
    if check and done.returncode != 0:
        raise Problem(f"adb {' '.join(args)}: {out} {done.stderr.decode('utf-8', 'replace')}")
    return out


def shell(command, **more):
    return adb("shell", command, **more)


def wait(what, look, seconds=30):
    end = time.monotonic() + seconds
    while True:
        found = look()
        if found:
            return found
        if time.monotonic() > end:
            raise Problem(f"Waited {seconds} s for: {what}")
        time.sleep(1)


# --- The screen ---

class Node:
    def __init__(self, element):
        self.text = element.get("text") or ""
        self.label = element.get("content-desc") or ""
        self.package = element.get("package") or ""
        self.can_check = element.get("checkable") == "true"
        self.is_checked = element.get("checked") == "true"
        self.box = [int(n) for n in re.findall(r"-?\d+", element.get("bounds") or "0 0 0 0")]

    @property
    def middle(self):
        left, top, right, bottom = self.box
        return (left + right) // 2, (top + bottom) // 2

    def holds(self, x, y):
        left, top, right, bottom = self.box
        return left <= x <= right and top <= y <= bottom


def screen():
    # Android gives up if something on the screen is still moving
    for _ in range(5):
        shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)
        text = shell("cat /sdcard/ui.xml", check=False)
        if text.startswith("<?xml"):
            try:
                return [Node(e) for e in ET.fromstring(text.strip().encode("utf-8")).iter("node")]
            except ET.ParseError:
                pass
        time.sleep(1)
    return []


def find(words, whole=False):
    wanted = words.lower()
    for node in screen():
        for text in (node.text.lower(), node.label.lower()):
            if text == wanted or not whole and wanted in text:
                return node
    return None


def see(words, seconds=20, whole=False):
    return wait(f'"{words}" on the screen', lambda: find(words, whole), seconds)


def tap(node, x=None):
    middle, y = node.middle
    shell(f"input tap {x or middle} {y}")
    time.sleep(1)


def press(words, seconds=20, whole=True):
    tap(see(words, seconds, whole))


def write(text):
    # Letters get lost while the keyboard is still opening
    time.sleep(3)
    for attempt in range(3):
        try:
            # In pieces: Android loses the end of a long one. "input" takes %s for a space.
            for at in range(0, len(text), 30):
                shell("input text '" + text[at:at + 30].replace(" ", "%s") + "'")
                see(text[:at + 30].strip(), 10)
            return
        except Problem:
            if attempt == 2:
                raise
            print(f'Typing "{text[:30]}" again', flush=True)
            shell("input keyevent MOVE_END" + " DEL" * (len(text) + 5))
            time.sleep(2)


def key(code):
    shell(f"input keyevent {code}")
    time.sleep(1)


def picture(name):
    done = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    (RESULTS / f"{name}.png").write_bytes(done.stdout)


# --- The app and its messages ---

def start_app():
    # From the beginning, so that no check depends on what the last one left open
    shell("cmd statusbar collapse")
    shell(f"am start -S -W -n {APP}/.MainActivity")
    see("Menu", whole=True)


def close_app():
    key("HOME")

    def is_gone():
        shell(f"am kill {APP}")
        return not shell(f"pidof {APP}", check=False).strip()
    wait("the app to be closed", is_gone)


def sms(sender, text):
    adb("emu", "sms", "send", sender, text)


def stored():
    out = shell("content query --uri content://sms --projection type:read:address:body")
    return [(int(kind), read == "1", address, body.strip())
            for kind, read, address, body in re.findall(r"^Row: \d+ type=(\d+), read=(\d), address=(.*?), body=(.*)$", out, re.M)]


def saved(text, kind=RECEIVED, seconds=45):
    wait(f'"{text[:40]}" to be saved', lambda: any(m[3] == text and m[0] == kind for m in stored()), seconds)
    # A second copy would come a little later
    time.sleep(2)
    count = sum(m[3] == text and m[0] == kind for m in stored())
    if count != 1:
        raise Problem(f'"{text[:40]}" was saved {count} times')


def notices():
    out = shell("dumpsys notification --noredact")
    return [line for line in out.splitlines() if "NotificationRecord(" in line and f"pkg={APP} " in line]


def notified(seconds=30):
    wait("a notification", notices, seconds)


def open_shade(button):
    shell("cmd statusbar expand-notifications")
    time.sleep(2)
    found = find(button, whole=True)
    if not found:
        # Closed notifications show no buttons
        for node in screen():
            if node.label.lower() == "expand":
                tap(node)
                break
        found = see(button, whole=True)
    return found


def clear_notices():
    if not notices():
        return
    shell("cmd statusbar expand-notifications")
    press("Clear all")
    close_shade()
    wait("the notifications to go", lambda: not notices())


def close_shade():
    shell("cmd statusbar collapse")
    time.sleep(2)


def open_chat(text):
    start_app()
    press(text, whole=False)
    see("Write a message", whole=True)


def switch_of(words):
    for _ in range(6):
        nodes = screen()
        name = next((n for n in nodes if n.text == words), None)
        if name:
            around = [n for n in nodes if n.can_check and n.holds(*name.middle)]
            if around:
                return around[-1]
        shell("input swipe 500 1500 500 700 400")
        time.sleep(1)
    raise Problem(f'No switch "{words}"')


def open_settings():
    start_app()
    press("Menu")
    press("Settings")


def be_sms_app():
    shell(f"cmd role add-role-holder --user 0 android.app.role.SMS {APP}")
    wanted = ["READ_CONTACTS", "READ_PHONE_STATE"] + (["POST_NOTIFICATIONS"] if SDK >= 33 else [])
    for one in wanted:
        shell(f"pm grant {APP} android.permission.{one}")
    start_app()
    if find("This is not your SMS app") or find("Make this the SMS app"):
        raise Problem("Android didn't make it the SMS app")


# --- What is checked, in this order ---

def installs():
    adb("install", str(NEW), timeout=180)
    be_sms_app()


def updates():
    """Install the old version, use it, install the new one over it"""
    adb("install", str(OLD), timeout=180)
    be_sms_app()
    sms(ANNA, "Written before the update")
    saved("Written before the update")
    open_settings()
    tap(switch_of("Light theme"))
    if not switch_of("Light theme").is_checked:
        raise Problem("The light theme didn't go on in the old version")
    close_app()
    adb("install", "-r", str(NEW), timeout=180)
    # Not opened since the update. Only the SMS app gets it.
    sms(ANNA, "Written after the update")
    saved("Written after the update")
    notified()
    start_app()
    see("Written after the update")
    picture("after the update, light")
    open_settings()
    light = switch_of("Light theme")
    if not light.is_checked:
        raise Problem("The setting is lost")
    tap(light)


def icon():
    key("HOME")
    shell("input swipe 540 1350 540 200 200")
    time.sleep(3)
    for _ in range(4):
        if any(n.text == "Messages" for n in screen()):
            break
        shell("input swipe 540 1600 540 800 400")
        time.sleep(2)
    picture("icon")


def receives():
    """An SMS arrives while the app is closed"""
    close_app()
    sms(BEN, "Are you coming tonight?")
    saved("Are you coming tonight?")
    notified()
    shell("cmd statusbar expand-notifications")
    see("Are you coming tonight?")
    picture("notification")
    close_shade()
    start_app()
    see("Are you coming tonight?")


def long_message():
    text = "This is a long message " + "that goes on and on " * 14 + "until the end."
    close_app()
    sms(CARL, text)
    saved(text)
    open_chat("This is a long message")
    if not any(n.text == text for n in screen()):
        raise Problem("Not whole on the screen")


def letters():
    """Letters that need another kind of SMS"""
    # No emoji: the emulator breaks them before they get to Android
    sms(CARL, "Hyvää yötä, до завтра, 你好")
    saved("Hyvää yötä, до завтра, 你好")


def copies_code():
    # Several would be folded into one, without the buttons
    clear_notices()
    close_app()
    sms(DORA, "Your code is 482913")
    saved("Your code is 482913")
    notified()
    button = open_shade("Copy code")
    picture("copy code")
    tap(button)
    close_shade()
    # What Android shows about the copying covers the field
    time.sleep(8)
    open_chat("Are you coming tonight?")
    press("Write a message")
    key("PASTE")
    see("482913", whole=True)
    picture("code pasted")
    for _ in range(6):
        key("DEL")
    see("Write a message", whole=True)


def copies_code_in_chat():
    close_app()
    sms(DORA, "Your next code is 739205")
    saved("Your next code is 739205")
    open_chat("Your next code is 739205")
    press("Copy code")
    time.sleep(8)
    press("Write a message")
    key("PASTE")
    see("739205", whole=True)
    picture("copy code in the conversation")
    for _ in range(6):
        key("DEL")
    see("Write a message", whole=True)


def about_notices():
    """What Android has written down about the notifications of the app. Not about the folder it puts several into."""
    out = adb("logcat", "-b", "events", "-d", check=False)
    return [line for line in out.splitlines() if ("notification_enqueue" in line or "notification_alert" in line) and APP in line and "Aggregate" not in line]


# In notification_alert, from Android 15 or so on: why there was no sound. This one: the app wanted it so.
WANTED_SILENT = 2048


def wish():
    """What the app asked for with its last notification: "loud", "quiet", or None without any.
    Not whether it could be heard: Android itself can mute one, for example when many come."""
    last = None
    for line in about_notices():
        if "notification_enqueue" in line:
            last = "quiet" if "groupKey=silent" in line else "loud"
        else:
            numbers = line.rsplit("|", 1)[1].rstrip("] ").split(",")
            if len(numbers) >= 6 and int(numbers[5]) & WANTED_SILENT:
                last = "quiet"
    return last


def sounds():
    """How often one made a sound or shook the phone"""
    alerts = [line.rsplit("|", 1)[1].split(",") for line in about_notices() if "notification_alert" in line]
    # After the number of the app: shakes, sounds, blinks
    return sum("1" in (one[1], one[2]) for one in alerts)


def must_be(wanted):
    # Android writes its part a moment later
    time.sleep(4)
    now, heard = wish(), sounds()
    print(f"  asked for: {now}, made a sound: {heard}")
    if now != wanted:
        for line in about_notices():
            print("  " + line[:150])
        raise Problem(f"The app asked for {now}, not {wanted}")
    if wanted == "quiet" and heard:
        raise Problem("It made a sound")


def forget_sounds():
    adb("logcat", "-b", "events", "-c")


def is_conversation():
    """Whether the app told Android which conversation its last notification belongs to"""
    lines = [line for line in about_notices() if "notification_enqueue" in line]
    return bool(lines) and re.search(r"shortcut=\d+", lines[-1]) is not None


def known_people():
    """How many conversations Android keeps for its share menu"""
    return shell("dumpsys shortcut").count(f"packageName={APP}")


def share_menu():
    """Android knows the conversations, until the app lock is turned on"""
    if not known_people():
        raise Problem("Android knows no conversation")
    shell("locksettings set-pin 1234")
    try:
        open_settings()
        tap(switch_of("App lock"))
        if not switch_of("App lock").is_checked:
            raise Problem("The app lock didn't go on")
        wait("Android to forget the conversations", lambda: not known_people())
    finally:
        shell("locksettings clear --old 1234", check=False)


def stars():
    """A star is kept in Android's own store, and has a page"""
    open_chat("Are you coming tonight?")
    x, y = see("Are you coming tonight?").middle
    shell(f"input swipe {x} {y} {x} {y} 900")
    press("Star")
    see("· Starred")
    picture("star")
    if "locked=1" not in shell("content query --uri content://sms --projection locked:body"):
        raise Problem("Android has no star")
    start_app()
    press("Menu")
    press("Starred")
    see("Are you coming tonight?")
    picture("starred")


def tells_the_number():
    """Do Not Disturb finds favorites by the number in the notification"""
    records = shell("dumpsys notification --noredact").split("NotificationRecord(")[1:]
    return any(f"pkg={APP} " in one.splitlines()[0] and "android.people.list=" in one for one in records)


def reacts():
    """A reaction of an iPhone: shown, but without a sound"""
    clear_notices()
    close_app()
    forget_sounds()
    sms(BEN, "Is this one loud?")
    saved("Is this one loud?")
    must_be("loud")
    if not is_conversation():
        raise Problem("Android wasn't told which conversation it is")
    if not tells_the_number():
        raise Problem("Do Not Disturb can't know who it is from")
    clear_notices()
    forget_sounds()
    sms(BEN, 'Liked "See you at six"')
    saved('Liked "See you at six"')
    notified()
    must_be("quiet")
    shell("cmd statusbar expand-notifications")
    see("to: See you at six")
    picture("reaction")
    close_shade()


def answers():
    """An answer from the notification, while the app is closed"""
    clear_notices()
    close_app()
    sms(ANNA, "Can you answer from here?")
    saved("Can you answer from here?")
    notified()
    tap(open_shade("Reply"))
    write("Yes I can")
    picture("reply")
    press("Send")
    close_shade()
    saved("Yes I can", SENT)
    if any(m[3] == "Can you answer from here?" and not m[1] for m in stored()):
        raise Problem("Answered, but still unread")


def unread():
    close_app()
    sms(BEN, "First unread one")
    saved("First unread one")
    sms(CARL, "Second unread one")
    saved("Second unread one")
    start_app()
    press("Menu")
    press("Unread")
    see("First unread one")
    see("Second unread one")
    picture("unread")
    press("First unread one", whole=False)
    see("Write a message", whole=True)
    press("Back")
    see("Second unread one")
    if find("First unread one"):
        raise Problem("Read, but still in the list")


def numbers():
    """A phone number in a message: Android's own search finds it, not the one of the tests"""
    sms(DORA, "+44 20 7946 0958 is my new number")
    saved("+44 20 7946 0958 is my new number")

    def open_box():
        open_chat("is my new number")
        text = see("is my new number")
        # The number is at the beginning
        tap(text, text.box[0] + 60)
        see("Phone number", whole=True)
    open_box()
    picture("number")
    press("Write")
    see("Write a message", whole=True)
    if find("is my new number"):
        raise Problem('"Write" stayed in the same conversation')
    see("7946 0958")
    open_box()
    press("Call")

    def is_dialed():
        return any("442079460958" in re.sub(r"\D", "", n.text) and n.package != APP for n in screen())
    wait("the number in the phone app", is_dialed)
    picture("phone app")


def write_to(number, text):
    start_app()
    press("New message")
    # The field has the focus already
    write(number)
    press("Send to", whole=False)
    press("Write a message")
    write(text)


def sends():
    write_to(ITSELF, "Sent from the app")
    press("Send")
    saved("Sent from the app", SENT)
    see("· Sent")
    picture("sent")


def sends_long():
    text = "A long one " + "with many words in it " * 10 + "and an end"
    write_to(ITSELF, text)
    see("2 messages")
    press("Send")
    saved(text, SENT)
    picture("sent long")


def fails():
    """Airplane mode: the message is kept, and goes out later"""
    shell("cmd connectivity airplane-mode enable")
    try:
        time.sleep(5)
        write_to(ITSELF, "Written in a plane")
        press("Send")
        see("Not sent", 40)
        picture("airplane mode")
    finally:
        shell("cmd connectivity airplane-mode disable")
    time.sleep(25)
    press("Try again")
    saved("Written in a plane", SENT)


def restarts():
    """The phone was restarted and nobody has opened the app yet"""
    close_app()
    sms(DORA, "Swiped away before")
    saved("Swiped away before")
    notified()
    clear_notices()
    sms(CARL, "Not read before")
    saved("Not read before")
    notified()
    time.sleep(3)
    keep_log("before restart")
    adb("reboot")
    time.sleep(20)
    adb("wait-for-device", timeout=300)
    wait("Android to start", lambda: shell("getprop sys.boot_completed", check=False).strip() == "1", 300)
    # Until the pretend phone network is there
    time.sleep(40)
    shell("wm dismiss-keyguard", check=False)
    notified(60)
    must_be("quiet")
    forget_sounds()
    shell("cmd statusbar expand-notifications")
    see("Not read before")
    picture("back after the restart")
    if find("Swiped away before"):
        raise Problem("Swiped away, but it came back")
    close_shade()
    sms(BEN, "Good morning after the restart")
    saved("Good morning after the restart", seconds=90)
    wait("two notifications", lambda: len(notices()) >= 2)
    must_be("loud")


def keep_log(name):
    (RESULTS / f"log {name}.txt").write_text(adb("logcat", "-d", timeout=120, check=False), encoding="utf-8")
    alerts = [line for line in adb("logcat", "-b", "events", "-d", check=False).splitlines() if "notification_" in line and APP in line]
    (RESULTS / f"notifications {name}.txt").write_text("\n".join(alerts), encoding="utf-8")
    crash = adb("logcat", "-b", "crash", "-d", check=False)
    CRASHES.extend(part for part in crash.split("FATAL EXCEPTION")[1:] if f"Process: {APP}" in part)


def no_crash():
    keep_log("at the end")
    if CRASHES:
        raise Problem(f"{len(CRASHES)} times: {CRASHES[0][:1500]}")


def run(name, check):
    began = time.monotonic()
    try:
        check()
        problem = None
    except Exception as e:  # One that fails doesn't stop the others
        problem = str(e) or type(e).__name__
        traceback.print_exc()
        try:
            picture(f"FAILED {name}")
            (RESULTS / f"FAILED {name}.txt").write_text(
                shell("cat /sdcard/ui.xml", check=False) + "\n\n" + "\n".join(map(str, stored())), encoding="utf-8")
        except Exception:
            traceback.print_exc()
    print(f"{'FAILED' if problem else 'ok'}  {name}  ({time.monotonic() - began:.0f} s)  {problem or ''}", flush=True)
    return name, problem


def main():
    RESULTS.mkdir(exist_ok=True)
    # Notifications that slide in would cover the top row
    shell("settings put global heads_up_notifications_enabled 0")
    shell("settings put secure show_ime_with_hard_keyboard 0")
    shell("svc power stayon true")
    first = ("Update from the version before", updates) if HALF == "receive" and OLD else ("Install", installs)
    results = [run(*first)]
    if results[0][1] and APP not in shell(f"pm list packages {APP}"):
        print("Not installed, so there is nothing to check")
    else:
        receiving = [
            ("Icon (only a picture)", icon),
            ("Receive while closed", receives),
            ("Receive a long message", long_message),
            ("Receive other letters", letters),
            ("Copy code", copies_code),
            ("Copy code in the conversation", copies_code_in_chat),
            ("Star a message", stars),
            ("Quiet reactions", reacts),
            ("List of unread ones", unread),
            ("Phone number in a message", numbers),
            # The last one: it leaves the app lock on
            ("Share menu and app lock", share_menu),
        ]
        sending = [
            ("Reply from the notification", answers),
            ("Send", sends),
            ("Send a long message", sends_long),
            ("Airplane mode, then try again", fails),
            ("Notifications back after a restart", restarts),
        ]
        results += [run(*one) for one in (receiving if HALF == "receive" else sending) + [("No crash", no_crash)]]
    back = any(m[0] == RECEIVED and m[3] == "Sent from the app" for m in stored())
    lines = [f"### Android {shell('getprop ro.build.version.release').strip()}, {HALF}, {NEW.name}" + (f", over {OLD.name}" if HALF == "receive" and OLD else ""), "", "| Check | |", "|---|---|"]
    lines += [f"| {name} | {'**failed**: ' + problem.splitlines()[0].replace('|', '/')[:300] if problem else 'ok'} |" for name, problem in results]
    if HALF == "send":
        lines += ["", f"What was sent to the emulator itself {'came' if back else 'did not come'} back."]
    print("\n".join(lines))
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as file:
            file.write("\n".join(lines) + "\n")
    sys.exit(any(problem for _, problem in results))


if __name__ == "__main__":
    HALF = sys.argv[1]
    NEW = Path(sys.argv[2])
    OLD = next((p for p in map(Path, sys.argv[3:]) if p.exists()), None)
    SDK = int(shell("getprop ro.build.version.sdk"))
    CRASHES = []
    main()
