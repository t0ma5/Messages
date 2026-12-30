# Plan

Messages (`messages.app`) is a new, simple SMS app for Android 11 and up, arm64. It has the look of Gallery and NoteSync.
English only, dark by default. No internet permission, no Google Play services, no ads, no tracking.

A step is done when its tests are green. Nothing is built, locally or on GitHub, before the owner says so.

**28 December 2026:** all steps are written, with tests. Step 4 (receiving MMS) and the parts under "Added on 28 December" are new. All of it was read through by a second
model and corrected. It builds on GitHub since 26 December and makes a signed APK. On a phone the app lock, the backup with a password and the search work. Sending and receiving were not tried there yet, so no step is done. 0.1.16 is out, the first that isn't called a test version any more, by decision of the owner.

On an emulator with Android 11 and 17, all checks of 0.1.16 are green: sending, long messages, "Reply", airplane mode and "Try again", receiving, also closed, after an update and after a restart, copying codes, quiet reactions, and notifications that come back.
**All versions before 0.1.15 have a bug in sending:** messages go out, but stay at "Sending", and after 10 minutes count as "Not sent". "Try again" then sends them twice.
Android begins every message with the error number -1, and the app only expected 0. The pretend store of the tests now does the same as Android.

## Decided by the owner, 26 December 2026

- MMS is received, not sent. Pictures and group messages arrive; what is written goes out as SMS.
- Your own messages have a thin square border at the right, those of others are plain text at the left.
- Delete happens at once, with "Undo" for 5 seconds. No bin.
- "Copy code" in the notification is in the first version. Automatic backup, a folder for blocked messages and scheduled
  messages are not. (Automatic backup was added on 28 December.)

## Added on 28 December 2026

- **Swipes** in the lists of conversations: left deletes with "Undo", right marks as unread, or as read if it is unread. Only the way counts
  (40% of the width), not the speed. For those who can't swipe the same is in the actions of the screen reader and in the menu while selecting.
- **Wait before sending**, off at first. The message is saved as "queued", which Android has a place for, and goes out when "Undo" is gone:
  after 5 seconds, when another message takes the place of this one, or when the app is left. If the phone stops in between, it is "Not sent". "Undo"
  and sending change the same row with a condition, so only one of them can win. Answers from the notification and "Try again" don't wait.
- **Unknown senders**, off at first. Unknown is who is not in the contacts, never got a message from here, has no draft and was not moved out by
  hand. Without access to the contacts nobody is unknown. No notifications for them, except when the newest message has a code to log in. A row
  above the list tells how many new ones there are.
- **Reactions of iPhones** are only shown differently: "👍 to: ...". The store keeps the words as they came, and copying gives those.
  Only in English, only if the whole message has exactly that form.
- **Automatic backup** once a day if messages came or went, with Android's `JobScheduler` (WorkManager would bring a network permission along).
  The same file as the export. The newest 5 that this phone made stay. A new file is complete before an old one is removed. An empty store writes nothing.
- **Search** marks the word in names too: the rest of the name turns quiet.

The same day, after 0.1.11:

- **Password for backups**, none at first. It counts for the automatic backup, and for an export if one wants to. One field, and what is typed can be
  seen: a mistake would lock the files for good. At least 8 characters. The phone keeps a key made from it, not the password, so it can write the daily file and read its
  own files without asking. The files that are there when it is set stay as they are, until 5 newer ones have pushed them out: nothing is deleted
  early. The format is described at the top of `Sealed.kt`.
- **App lock**, off at first, taken over from Gallery: fingerprint, face or PIN after a minute in the background, and after each new start. The list of recent apps
  shows no picture. Notifications say "New message" or "A message was not sent" and nothing else, without buttons, because those work without unlocking. The only ones that still show their words
  are about messages that couldn't be saved: the words are nowhere else. It is no encryption, other apps that may read SMS still can.
- **Search without accents**, in names and messages, for Latin, Greek and Cyrillic letters. SQLite looks through everything for the plain letters, which is
  fast. Only texts with other letters than those of English are read by the app and compared there. Leaving it all to SQLite's `GLOB` was the first idea, and 20 to 100 times slower.
- **Contacts missing**: the app doesn't stop any more on a phone where the storage of the contacts is missing or turned off. Found by reading, not seen on a phone.

After 0.1.13:

- **SIM cards by name** next to "Send", and a **new icon**: a speech bubble with its rectangle in the middle, instead of the M.
- **Phone numbers can be pressed**: "Call", "Write", "Copy". Only numbers with a country or with a 0 at the beginning, because others are too often a code, an amount or an order.
  So a number without a 0 in countries that have none, such as Norway, Denmark or the USA, is only found with its country. Android's own rules (`PhoneNumberUtils`) say whether a number
  exists, for the country of the SIM card. The box shows the number before anything happens, and "Call" only opens the phone app.
- **Unread**: a page of its own like the archive, in the menu as long as something is unread. Who is in "Unknown senders" or in the archive isn't in it.

## Added on 30 December 2026

Ideas from looking through the features and requests of QUIK, another SMS app. No code was taken over.

- **Notifications come back after a restart**, without a sound. Android forgets them when the phone is turned off. The app keeps the numbers of the conversations that have one right now.
  Android tells when one is swiped away, so that one stays away, as does what was read or muted.
- **"Copy code" in the conversation**, below the newest message with a code, among the last 20. Older codes don't work any more. The same rules as in the notification, and the copied code is marked as sensitive too.
- **Reactions make no sound**, always, without a setting. Whether it is one is decided by the message that has just arrived, not by the newest one: a real message at the same moment still makes its sound.

On Android 17 a real message can stay without a sound too: the system mutes some by itself ("notification cooldown"), seen on the emulator for normal messages also before a restart. The app asks for the sound each time. See below for what helps.
Notifications also come back when the app was force stopped in Android's settings and is opened again: from Android 15 on it is told the same as after a restart.

Later that day, in 0.1.16 too, which was made again under the same number by decision of the owner. The number inside it is higher, so phones take it as an update:

- **Conversations are known to Android** (`Shortcuts.kt`). Each notification says which conversation it belongs to. Android 15 and up then mutes it less often, for example right after a restart.
  It doesn't promise a sound for every message. How much it helps is not measured yet.
- **People in the share menu**, and when the icon of the app is held: those who wrote or were written to last. Only text can be shared to them, and it only goes into the field.
  Companies with a name instead of a number, and groups, are not in the share menu, as nothing can be sent to them.
- Android keeps the names for this. So with the app lock on nothing is given, and what was there is taken back. Deleting a conversation takes it back too.
  A person put on the home screen by hand stays there until it is removed by hand.

- **Favorites get through Do Not Disturb**, if Android is set so. It looks for them by the number (`tel:`) in the notification, and there was only a name. Found in a report about Goodwy's Messages.
  In a group only the one who wrote last counts. With the app lock on the number is left out, because apps for watches and the like can read notifications. So favorites don't get through then.
- **Stars** for messages: in the menu of a message, "Starred" below it, and a page in the main menu as long as there are any. Android's store has a place for it, the column `locked`, so nothing is kept in
  the app, and other SMS apps may show it too. Export, import and the automatic backup have it. Only the SMS app can set one. Deleting a message or a conversation takes its stars along, with the usual "Undo".

Ideas from Goodwy's Messages, looked through on the same day, that were left out: sorting into promotions and transactions, suggested answers, previews of links, colors. No code was taken over.

Looked at and left out: scheduled messages (Android may delay them, and nothing goes out while the phone is off), blocked words, automatic deletion of old messages, a widget, signatures, themes for each contact.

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
4. **Receive MMS**: pictures, videos, sound, contact cards, group messages. Loaded at once when the notice comes, while roaming only by "Load". Written on 28 December.
5. **Files and other apps**: export, import, "Send message" from the phone app and Contacts, shared text.
6. **Release**: icon, README with pictures, GitHub workflow with the check that the app can't go online, first APK.

**Try it on a real phone**, with a real SIM, and not as the only SMS app before SMS and MMS have arrived there.

## Pages

| Page | What is there |
|---|---|
| Messages | Title row with search, plus and menu. Rows: name, last message in one line, time at the right. Unread: brighter, and a count. "Draft" and "Not sent" as words at the right |
| Conversation | Name, call (opens the phone app), menu. Messages by day, time below the last of a group. Field and "Send" at the bottom, the name of the SIM beside it if there are two ("SIM 1" if the names are the same or missing), a press changes it. From 2 parts on: "2 messages" |
| New message | Name or number, contacts below while typing. Several people: each gets an SMS of their own, and the page says so |
| Unread | Like the list of messages, only those with new ones. In the menu if there are any |
| Starred | The messages with a star, of all conversations. A press opens the conversation there. In the menu if there are any |
| Group message (MMS) | The name of the sender above each message. Instead of the field: "Write to one person", as an answer to all would be an MMS |
| Unknown senders | Like the list of messages. Only if turned on |
| Settings | Notifications (opens Android's page, also for the lock screen), wait before sending, unknown senders apart, delivery reports, blocked numbers, app lock, light theme, automatic backup, password for backups, export, import, updates, licences, source |

Main menu: Select, Unread and Starred (if there are any), Archive, Unknown senders (if turned on), Settings. Menu of a conversation: Search, Mute, Pin, Archive, Add to contacts, Block, Delete.
Long press on a message: Copy, Select text, Share, Star, Details, Delete.

## How the hard parts work

**The messages are Android's.** They stay in Android's own store (`Telephony`), so changing to this app and away from it loses nothing and
needs no import. Some apps keep a second copy in a database of their own, and get bugs when the two differ. Here there is none. Only what Android has no place for (pinned, muted, archived, moved out of the unknown senders) is in a small file.

**The SMS app of the phone.** Only one app at a time may write messages. Without that role the app shows what is there and a notice with
"Make this the SMS app". From Android 13 or 15 on, depending on the phone, Android may refuse this to an app installed from a file until
"Allow restricted settings" is chosen in its app info. The app explains this if the role is refused. To check on a real phone.

**No message may be lost.** This comes before everything else:

- An SMS is saved first and shown second. If names or the notification fail, the message is still there.
- A long SMS is joined before it is saved.
- A sent message is saved as "Sending" before it goes out. If the phone stops in between, it is shown as "Not sent" with "Try again",
  and is never sent twice by itself.
- If an MMS can't be loaded, the notice of it stays in the conversation with "Load". It is only removed when the message is saved whole.
  If the phone company says that the message is gone, the notice says so.

**Receiving MMS without internet permission.** Android itself loads the message from the phone company
(`SmsManager.downloadMultimediaMessage`) and gives the app a file.
The app then takes the file apart with a small parser of its own (`MmsFile.kt`, about 300 lines). Taking over the one of mmslib was the first
idea, but that is 9,000 lines, mostly for sending.

A message to several people is a group. The own number is left out if the SIM card knows it. Many don't, and then it is shown as one of the group.

Some companies send an MMS again until its arrival is confirmed. So the same message is never saved twice, and the confirmation is sent
through Android as well. Whether every company accepts that can't be known beforehand.

A received file is untrusted: a broken one must not crash the app, and pictures are
decoded with at most 1024 pixels on a side, 5 of a message at first. A message can have 50 parts at most.

**Delete with undo.** The message disappears at once and is deleted when the 5 seconds are over or the app is left. If the app is
stopped before that, it is still there. Only the messages that were there when "Delete" was pressed are deleted, not one that arrives meanwhile.

**Copy code.** 4 to 8 digits, or letters with digits, and only if a word like "code" is near. Better no button than one that copies an
amount or a phone number. The copied code is marked as sensitive, so Android doesn't show it. Android 17 holds back such messages for three
hours from most apps, but the SMS app is excepted.

**Links** in messages open only after a question that shows the whole address, as SMS is what most fraud comes by.

**Phone numbers** in messages open a box with the number, as calling some of them is expensive.

**Block** uses Android's own list, shared with the phone app. Android then drops those messages before any app sees them.
They can't be looked at later. A folder for them would need a list of its own.

**Export** writes a JSON file, with MMS, that some other SMS apps can read too. Import reads that and the XML of "SMS Backup &
Restore". The same file imported twice doesn't make everything double. Without a password it is not encrypted: "Everyone who has the file can read it."
With one, only this app can read it, so an export asks each time.

## Technology

- The versions of Gallery: Kotlin 2.5.0, AGP 9.5.3, Compose BOM 2026.12.00, `minSdk` 30, `targetSdk` 37, one module, no Hilt, no Room.
- Added: nothing. Pictures are decoded by Android, videos and sound open in another app.
- No native code, so one APK runs on arm64 without being split.
- Permissions: read, send and receive SMS, receive MMS, read contacts (optional), phone state (for two SIMs), notifications, and after a
  reboot (only so that the daily backup goes on), fingerprint (for the app lock). No exact alarms, no calls.
- `ui/` comes from the design skill. `data/` has one file each for reading, sending, receiving, MMS, files and settings.
- Tests with Robolectric and a pretend message store, screenshots in dark and light, at normal and largest font, 360 dp wide.
  Must hold: 50,000 messages scroll smoothly, broken MMS files don't crash, export and import give the same messages back.
- Android 17 (API 37) is not installed on this PC, only 34 and 36. Tests and builds run on GitHub like those of Gallery, or the SDK is
  installed first.

## On an emulator

`.github/workflows/emulator.yml` tries the app on Android 11 and 17. **Each release goes through it first**, with exactly the file that will be published, installed over the version before. If a check
fails, nothing is published. If only the emulator had a bad day, "Re-run failed jobs" tries it again. It can also be started by hand for a release that is out already, or for a build that isn't published:
`.github/emulator/check.py` presses what is on the screen, as a person would, and the emulator gets made-up SMS: updating, receiving, "Copy code", "Reply", unread ones, phone
numbers, sending, airplane mode, a restart, stars, the share menu with the app lock. The table with the results is on the page of the run, the pictures are below it.

```
gh workflow run emulator.yml -R t0ma5/Messages --ref main
gh workflow run android.yml -R t0ma5/Messages --ref main -f emulator=true
```

Until 30 December it only ran after a release, so a bug would have been out already.

## The picture in the README

`ReadmeTest.kt` takes the screens on GitHub, `docs/pictures.json` says which ones are shown. The script that puts them into phones is the one for all the owner's apps, it is not in this repo.

## Only a real phone can show

- Sending and receiving with a phone company, two SIMs, delivery reports.
- MMS with your phone company, and whether one arrives twice.
- "Allow restricted settings", and what Samsung or Xiaomi do to notifications.
- The app lock with a real finger, and what the list of recent apps shows.

## What other SMS apps have

| Feature | Here |
|---|---|
| Conversations, search, drafts, pin, archive, two SIMs, delivery reports, quick reply | yes |
| Import and export | yes |
| Receiving MMS, contact cards | yes |
| Sending MMS, group messages to all | later, only if missed |
| Copy a code | yes, from the notification and in the conversation |
| Notifications after a restart | yes, without a sound |
| People in Android's share menu | yes, not with the app lock on |
| Blocked numbers | yes, Android's list |
| Phone numbers in messages can be pressed | yes, with a country or a 0 at the beginning |
| Only unread ones | yes |
| Stars | yes |
| Favorites get through Do Not Disturb | yes |
| Unknown senders apart, without notifications | yes, a setting |
| Blocked words, spam folder | later |
| Swipe to delete, to mark as unread | yes |
| Delayed sending | yes, a setting |
| Reactions of iPhones | shown, in English, without a sound. Not sent |
| Scheduled messages | later |
| Automatic backup | yes |
| Bin | no, by decision |
| App lock | yes, a setting |
| Encrypted backup | yes, with a password |
| Colors, icon colors, font size, date format, send with Enter, character counter, message size limit | no. Font size follows Android |
| Languages | English first, all texts are in `strings.xml` |

## Licence

AGPL-3.0 like Gallery and NoteSync. Parts that follow a GPL-3.0 app stay GPL-3.0. The app names it under Licences, and the text of
that licence is in `docs/`.
Montserrat: OFL.
