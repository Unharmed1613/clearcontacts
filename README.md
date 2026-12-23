# clearcontacts

A plain address book for Android. It works directly on the contacts that are already on the phone and keeps no address book of its own. No ads, no account, no tracking, no internet permission.

**Status:** version 1 is built. It has not been released. It has been checked twice in an emulator with Android 16, with made-up contacts. In the second round 175 device tests ran: none failed, and 11 were skipped, 9 of them because they need a Google account. What the second round found by hand has been changed since, and that has not been checked on a device yet. Not tested at all: accounts that really sync, such as Google or DAVx⁵, a real phone or SIM card, other Android versions, TalkBack and restarting the phone. So do not trust it with your only copy of your contacts yet.

## What version 1 can do

- Show the contacts of all accounts on the phone in one list, favorites first, and hide accounts from it.
- Search in all fields, also by company, city or note.
- Call, write or find the way to a contact with one tap. The phone, message, email or map app does the rest.
- Create, edit and delete contacts, with photos, birthdays and custom fields such as a customer number. Custom fields are stored as readable lines in the note of the contact.
- Import and export vCard files (`.vcf`).
- Suggest duplicates, and link or merge them.
- Move a contact to another account.
- List birthdays and remind of them once a day, if you switch that on.

The app is in English and German and runs on Android 8.0 and newer.

## What it does not do

- It does not sync. It shows the contacts of accounts that other apps sync, for example Google through the Google account, or Nextcloud through [DAVx⁵](https://www.davx5.com).
- It has no trash, no history, no groups and no widget. It is not a phone app: there is no dial pad and no call log.
- When contacts are moved or merged, some data cannot go along, such as group memberships when moving. The app names that beforehand.
- Reminders can come up to an hour late, or later with battery saver, because the app does without the permission for exact alarms.

## Permissions

| Permission | Why |
| --- | --- |
| `READ_CONTACTS` | To show the contacts. |
| `WRITE_CONTACTS` | To create, change and delete them. |
| `POST_NOTIFICATIONS` | For the reminder of birthdays. Only asked for when you switch it on. |
| `RECEIVE_BOOT_COMPLETED` | To set the reminder again after a restart. |

There is no permission for internet access, calls or the camera. Photos are taken by the camera app. The libraries used add one more entry, a permission of the app's own that keeps other apps from sending it certain messages.

## Safety copies

Before every import, merge, move and restore, clearcontacts writes a copy of all contacts by itself. If that fails, nothing is changed. While you clean up duplicates, one copy usually covers the whole visit. A copy can be shared as a file, and single contacts can be restored from it.

The limits:

- Only the last three copies with contacts in them are kept. There can be a few more while you clean up duplicates, and the copy of a restore that was cut off stays until the app has told you about it. A copy made for an action that changed nothing at all is deleted again.
- They are in the app's own storage. **Uninstalling the app deletes them**, and Android's backup leaves them out. They do not replace a backup elsewhere.
- There is no copy before you edit or delete a single contact. A deletion can be taken back for a moment, and usually an edit as well; the app says when it cannot.
- Not in them: groups, data that other apps keep with a contact, ringtones, the setting for sending calls to voicemail, the SIM card chosen for a number, the protection of entries against changes, and a few rare details such as the office location of a company.
- A photo that cannot be read in full is only in them as a small image, or missing.
- Restoring creates deleted contacts anew. Contacts added since then stay as they are.

## Building

You need JDK 17 or newer and the Android SDK (platform 37.1). Please read the license below first: building needs permission.

```
./gradlew testDebugUnitTest lintDebug assembleDebug
```

`assembleRelease` gives an unsigned release build, and `assembleCheck` the same one signed with the debug key and under a package name of its own, to try it out. The device tests (`connectedDebugAndroidTest`) create and delete contacts named `ZZ Test`, copy all contacts of the device for a while and switch its default account. Run them only on an emulator without real contacts.

- [GLOSSARY.md](GLOSSARY.md): the terms used in code and documents
- [docs/adr](docs/adr): decisions and their reasons

Kotlin and Jetpack Compose.

## License

The source code is public so that anyone can read and review it. It is **not open source**: using, running, building, copying, modifying or distributing it requires written permission from the rights holder, Timo Genzen. See [LICENSE](LICENSE).

The libraries in the app are under their own licenses. The app shows them under Settings, About clearcontacts; the texts are in [app/src/main/assets/licenses](app/src/main/assets/licenses).
