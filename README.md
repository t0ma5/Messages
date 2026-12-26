# Messages

Minimalist SMS app with privacy in mind, for Android 11+ on phones with arm64. No internet permission, no Google Play services, no ads, no tracking.

**[Download the test version](https://github.com/t0ma5/Messages/releases)**, about 3 MB. Open the APK on the phone to install it. Sending and receiving have not been tried on a real phone yet, so don't use it as your only SMS app.

![Three phones: the list of conversations, a conversation about a trip to a lake, and a search in the light theme](docs/pictures/phone.png)

<sub>The pages are from the real app. The people and messages are made up.</sub>

## What it does

- **Conversations**: unread ones stand out, drafts, pin, mute, archive, several at once, dark and light.
- **Write**: long messages, two SIMs, to several people at once (everyone gets a message of their own), "Not sent" with "Try again", delivery reports.
- **Notifications**: answer, mark as read, and copy a login code with one press.
- **Search** in all conversations or in one.
- **Delete with undo** for 5 seconds. After that a message is gone for good.
- **Block** numbers with the list of the phone.
- **Export and import**: writes a JSON file that some other SMS apps can read too, and reads that and the XML of SMS Backup & Restore. The file is not encrypted.
- **Links** open only after you have seen the whole address.

Messages stay in Android's own store. Changing to this app or away from it loses nothing.

## What it doesn't do

- **Picture messages (MMS)** can't be loaded yet. The app shows that one is waiting, and pictures that another app has loaded before. It can't send any.
- **RCS chats** of Google Messages. Turn RCS off there before you change over, or some messages may not arrive.
- Answers to a whole group.

If Android refuses to make it the SMS app: open the app info, press the three dots, "Allow restricted settings", and try again.

The plan and the choices behind it are in [docs/PLAN.md](docs/PLAN.md).

## Licence

[AGPL-3.0](LICENSE). Work of others in it keeps its own licence. The full list is in the app: Settings, Licences. Among it:

- The font Montserrat, [SIL Open Font License](docs/OFL.txt)
- The phone icon from [Feather](https://feathericons.com), MIT, and the mark of GitHub from Octicons, MIT
