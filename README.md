# Messages

Minimalist SMS app with privacy in mind, for Android 11+ on phones with arm64. No internet permission, no Google Play services, no ads, no tracking.

**[Download the latest version](https://github.com/t0ma5/Messages/releases/latest)**, about 3 MB. Open the APK on the phone to install it. SMS are checked on emulators with Android 11 and 17. Picture messages have not been tried with a real phone company yet.

![Three phones: the list of conversations, a conversation about a trip to a lake, and a login code with the button "Copy code" below it](docs/pictures/phone.png)

<sub>The pages are from the real app. The people and messages are made up.</sub>

## What it does

- **Conversations**: unread ones stand out, drafts, pin, mute, archive, several at once, dark and light. Swipe left to delete, swipe right to mark as unread or read. It takes a long pull, a quick flick does nothing.
- **Picture messages (MMS)**: receives pictures, videos, sound, contact cards and group messages. They need mobile data. While roaming, and if one didn't load, there is a "Load" button. It can't send any.
- **Write**: long messages, two SIMs (the name of the one that sends is next to "Send", press it to change), to several people at once (everyone gets a message of their own), "Not sent" with "Try again", delivery reports. If you turn on **Wait before sending**, each message waits 5 seconds with "Undo". Answers from the notification go out at once.
- **Phone numbers** in messages can be pressed: call, write or copy. Numbers with a country (+44 ...) or a 0 at the beginning. "Call" opens the phone app with the number in it, it never calls by itself.
- **Unread**: a list of only the conversations with new messages, in the menu.
- **Notifications**: answer, mark as read, and copy a login code with one press. After the phone was restarted, those you have not read or swiped away come back, without a sound.
- **Login codes** have a "Copy code" button in the conversation too, below the newest one.
- **Star** a message to find it again, such as an address or a booking: hold it and press "Star". All of them are in the menu under "Starred". Stars are kept in Android's own store and are in the backups too.
- **Do Not Disturb**: if you let favorites or contacts through there, their messages get through. Not with the app lock on: then the notification doesn't say who it is from.
- **Share menu**: when you share text from another app, Android can offer the people you write with. It only fills in the field, you press "Send". Android keeps their names for that, so with the app lock on they are not there.
- **Unknown senders**, if you turn it on: who is not in your contacts and never got a message from you goes to a list of their own, without notifications. Login codes are still shown.
- **Reactions of iPhones** are shown as "👍 to: See you at six" instead of 'Liked "See you at six"', and make no sound. English ones only.
- **Search** in all conversations or in one. "jose" finds "José" too, and the other way round.
- **Delete with undo** for 5 seconds. After that a message is gone for good.
- **Block** numbers with the list of the phone.
- **App lock**, if you turn it on: asks for your fingerprint, face or PIN after a minute in the background. Notifications then only say that there is a message, without "Reply" and "Copy code", and Android's share menu doesn't show the people you write with.
- **Automatic backup**, if you choose a folder: once a day if messages came or went. The newest 5 files stay.
- **Password for backups**, if you set one: encrypts the automatic backups from then on, and exports if you like (AES-256). If you forget it, nobody can open those files any more. Without a password everyone who has a file can read it.
- **Export and import**: writes a JSON file that some other SMS apps can read too, and reads that and the XML of SMS Backup & Restore. A file with a password can only be read by this app.
- **Links** open only after you have seen the whole address.

Messages stay in Android's own store. Changing to this app or away from it loses nothing.

## What it doesn't do

- **Send picture messages.**
- **RCS chats** of Google Messages. Turn RCS off there before you change over, or some messages may not arrive.
- Answers to a whole group.

If Android refuses to make it the SMS app: open the app info, press the three dots, "Allow restricted settings", and try again.

The plan and the choices behind it are in [docs/PLAN.md](docs/PLAN.md).

## Licence

[AGPL-3.0](LICENSE). Work of others in it keeps its own licence. The full list is in the app: Settings, Licences. Among it:

- The font Montserrat, [SIL Open Font License](docs/OFL.txt)
- The phone icon from [Feather](https://feathericons.com), MIT, and the mark of GitHub from Octicons, MIT
