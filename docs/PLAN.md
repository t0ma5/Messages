# Plan

Messages (`messages.app`) is a new, simple SMS app for Android 11 and up, arm64. It has the look of Gallery and NoteSync, and takes
[Fossify Messages](https://github.com/FossifyOrg/Messages) 1.10.3 as its guide for what an SMS app must do. English only, dark by
default. No internet permission, no Google Play services, no ads, no tracking.

A step is done when its tests are green. Nothing is built, locally or on GitHub, before the owner says so.

**26 December 2026:** steps 1, 2, 3, 5 and 6 are written, with tests. Step 4 is put off (owner). Read through by a second
model and corrected on 27 December. It builds on GitHub since 26 December and makes a signed APK. 27 of the 31 tests passed there; the other four failed because of the test setup, which is corrected but has not run again. Nothing was tried on a phone yet, so no step is done. There are no pictures in the README.

## Decided by the owner, 26 December 2026

- MMS is received, not sent. Pictures and group messages arrive; what is written goes out as SMS.
- Your own messages have a thin square border at the right, those of others are plain text at the left.
- Delete happens at once, with "Undo" for 5 seconds. No bin.
- "Copy code" in the notification is in the first version. Automatic backup, a folder for blocked messages and scheduled
  messages are not.

Taken over from Gallery and Contacts, not asked again: the name of the package, Android 11 and up, new code instead of a fork,
AGPL-3.0, tests on GitHub.

## What it can't do

- **RCS.** The chats of Google Messages with "typing" and read marks don't work here: Android has no open way in for other apps, as far
  as known. Someone who uses them should turn RCS off in Google Messages before changing over, or messages sent as RCS may not
  arrive here.
- **Send pictures.** People with an iPhone or another SMS app can send them to you, you can't send any back.
- **Be offline in every sense.** The app can't go online. SMS itself goes through the phone company, which can read it.

## Steps

1. **Read**: project, look, becoming the SMS app, list of conversations, one conversation, names from the contacts, light theme.
2. **Send and receive SMS**: long messages, two SIMs, sent / failed / delivered, notifications with "Reply", "Mark as read" and "Copy code", drafts.
3. **Order**: search, select several, delete with undo, pin, archive, mute, block.
4. **Receive MMS**: pictures, videos, sound, contact cards, group messages. Put off. Until then only the notice of a waiting message is kept,
   with the address it can be loaded from. The phone company deletes the message itself after some days.
5. **Files and other apps**: export, import, "Send message" from the phone app and Contacts, shared text.
6. **Release**: icon, README with pictures, GitHub workflow with the check that the app can't go online, first APK.

**Try it on a real phone after step 2**, with a real SIM, and not as the only SMS app before step 4: until then a picture message
is only shown as "Picture message, can't be opened yet".

## Pages

| Page | What is there |
|---|---|
| Messages | Title row with search, plus and menu. Rows: name, last message in one line, time at the right. Unread: brighter, and a count. "Draft" and "Not sent" as words at the right |
| Conversation | Name, call (opens the phone app), menu. Messages by day, time below the last of a group. Field and "Send" at the bottom, the SIM beside it if there are two. From 2 parts on: "2 messages" |
| New message | Name or number, contacts below while typing. Several people: each gets an SMS of their own, and the page says so |
| Group message (MMS) | The name of the sender above each message. Instead of the field: "Write to one person", as an answer to all would be an MMS |
| Settings | Notifications (opens Android's page, also for the lock screen), delivery reports, light theme, blocked numbers, import, export, licences, source |

Main menu: Select, Archive, Settings. Menu of a conversation: Search, Mute, Pin, Archive, Add to contacts, Block, Delete.
Long press on a message: Copy, Select text, Share, Details, Delete.

## How the hard parts work

**The messages are Android's.** They stay in Android's own store (`Telephony`), so changing to this app and away from it loses nothing and
needs no import. Fossify keeps a second copy in a database of its own, and several of its bugs come from the two differing. Here
there is none. Only what Android has no place for (pinned, muted, archived) is in a small file.

**The SMS app of the phone.** Only one app at a time may write messages. Without that role the app shows what is there and a notice with
"Make this the SMS app". From Android 13 or 15 on, depending on the phone, Android may refuse this to an app installed from a file until
"Allow restricted settings" is chosen in its app info. The app explains this if the role is refused. To check on a real phone.

**No message may be lost.** This comes before everything else:

- An SMS is saved first and shown second. If names or the notification fail, the message is still there.
- A long SMS is joined before it is saved.
- A sent message is saved as "Sending" before it goes out. If the phone stops in between, it is shown as "Not sent" with "Try again",
  and is never sent twice by itself.
- If an MMS can't be loaded, the notice of it stays in the conversation with "Load again".

**Receiving MMS without internet permission.** Android itself loads the message from the phone company
(`SmsManager.downloadMultimediaMessage`) and gives the app a file. Fossify works the same way and has no internet permission either.
The app then takes the file apart. For that, the parser from [mmslib](https://github.com/FossifyOrg/mmslib) is taken over (Apache-2.0, the
folder `pdu_alt`, at most 9,000 lines), not the whole library with its 41,000 lines, old network code and parts that go online by themselves.

Some companies send an MMS again until its arrival is confirmed. So the same message is never saved twice, and the confirmation is sent
through Android as well. Whether every company accepts that can't be known beforehand.

A received file is untrusted: a broken one must not crash the app, and pictures are only decoded at the size they are shown.

**Delete with undo.** The message disappears at once and is deleted when the 5 seconds are over or the app is left. If the app is
stopped before that, it is still there. Only the messages that were there when "Delete" was pressed are deleted, not one that arrives meanwhile.

**Copy code.** 4 to 8 digits, or letters with digits, and only if a word like "code" is near. Better no button than one that copies an
amount or a phone number. The copied code is marked as sensitive, so Android doesn't show it. Android 17 holds back such messages for three
hours from most apps, but the SMS app is excepted.

**Links** in messages open only after a question that shows the whole address, as SMS is what most fraud comes by.

**Block** uses Android's own list, shared with the phone app. Android then drops those messages before any app sees them.
They can't be looked at later. A folder for them would need a list of its own.

**Export** writes the JSON of Fossify, with MMS, so it can be read there too. Import reads that and the XML of "SMS Backup &
Restore". The same file imported twice doesn't make everything double. The file is not encrypted: "Everyone who has the file can read it."

## Technology

- The versions of Gallery: Kotlin 2.5.0, AGP 9.5.3, Compose BOM 2026.12.00, `minSdk` 30, `targetSdk` 37, one module, no Hilt, no Room.
- Added: nothing. The parser above comes with step 4. Pictures are decoded by Android, videos and sound open in another app.
- No native code, so one APK runs on arm64 without being split.
- Permissions: read, send and receive SMS, receive MMS, read contacts (optional), phone state (for two SIMs), notifications. No exact alarms,
  no start after a reboot, no calls.
- `ui/` comes from the design skill. `data/` has one file each for reading, sending, receiving, MMS, files and settings.
- Tests with Robolectric and a pretend message store, screenshots in dark and light, at normal and largest font, 360 dp wide.
  Must hold: 50,000 messages scroll smoothly, broken MMS files don't crash, export and import give the same messages back.
- Android 17 (API 37) is not installed on this PC, only 34 and 36. Tests and builds run on GitHub like those of Gallery, or the SDK is
  installed first.

## Only a real phone can show

- Sending and receiving at all, two SIMs, delivery reports.
- MMS with your phone company, and whether one arrives twice.
- "Allow restricted settings", and what Samsung or Xiaomi do to notifications.

## Features of Fossify Messages

| Feature | Here |
|---|---|
| Conversations, search, drafts, pin, archive, two SIMs, delivery reports, quick reply | yes |
| Import and export | yes |
| Receiving MMS, contact cards | yes |
| Sending MMS, group messages to all | later, only if missed |
| Copy a code from the notification ([PR 750](https://github.com/FossifyOrg/Messages/pull/750), still open there) | yes |
| Blocked numbers | yes, Android's list |
| Blocked words, spam folder, blocking unknown numbers | later |
| Scheduled messages | later |
| Automatic backup | later. Contacts gets one, its code can then be used here |
| Bin | no, by decision |
| App lock | later. Gallery has one that can be used here |
| Colors, icon colors, font size, date format, send with Enter, character counter, message size limit | no. Font size follows Android |
| Languages | English first, all texts are in `strings.xml` |

## Licence

AGPL-3.0 like Gallery and NoteSync. Parts from Fossify stay GPL-3.0 and are named, with its text in `docs/`. The parser: Apache-2.0.
Montserrat: OFL.
