# clearcontacts

A plain address book for Android. It works directly on the contacts that are already on the phone and keeps no address book of its own. No ads, no account, no tracking. Nothing is sent anywhere unless you turn on the address search.

**Status:** version 1.3 is built. Version 1.2 is in a closed test on Google Play. The device tests below were run on version 1. That version was checked in an emulator with Android 16, with made-up contacts. In the last run of the device tests 173 passed, none failed, and 11 were skipped, 9 of them because they need a Google account. The birthday reminder was also checked by hand after a restart of the phone, on the following day and after a change of the clock. Not tested: accounts that really sync, such as Google or DAVx⁵, a real phone or SIM card, other Android versions, and TalkBack. So do not trust it with your only copy of your contacts yet.

## What it can do

- Show the contacts of all accounts on the phone in one list, favorites first, and hide accounts from it.
- Search in all fields, also by company, city or note.
- Call, write or find the way to a contact with one tap. The phone, message, email or map app does the rest.
- Create, edit and delete contacts, with country codes from a list, photos, birthdays and custom fields such as a customer number. Custom fields are stored as readable lines in the note of the contact.
- Import and export vCard files (`.vcf`).
- Suggest duplicates, and link or merge them.
- Move a contact to another account.
- Work together with other apps: save a number from the phone app as a new contact or add it to one that is there, let an app have a contact, number, email or postal address chosen, and show or edit a contact for it. Nothing is saved before you tap on save.
- List birthdays and remind of them once a day, if you switch that on.

The app is in 17 languages and runs on Android 8.0 and newer.

## What it does not do

- It does not sync. It shows the contacts of accounts that other apps sync, for example Google through the Google account, or Nextcloud through [DAVx⁵](https://www.davx5.com).
- It has no groups and no widget. It is not a phone app: there is no dial pad and no call log.
- When contacts are moved or merged, some data cannot go along, such as group memberships when moving. The app names that beforehand.
- It does not take over from another contacts app by itself. The first time an app asks for a contact, Android lets you choose which one is to answer. Apps can also insist on a certain contacts app.
- On Android 17, apps made for that version get the system's own picker when they have a contact chosen, not clearcontacts.
- Reminders can come up to an hour late, or later with battery saver, because the app does without the permission for exact alarms.

## Permissions

| Permission | Why |
| --- | --- |
| `READ_CONTACTS` | To show the contacts. |
| `WRITE_CONTACTS` | To create, change and delete them. |
| `POST_NOTIFICATIONS` | For the reminder of birthdays. Only asked for when you switch it on. |
| `RECEIVE_BOOT_COMPLETED` | To set the reminder again after a restart. |

There is no permission for internet access, calls or the camera. If you turn on the address search, clearcontacts hands the address you look up to the address service of the phone, usually Google's, and that service goes online. Photos are taken by the camera app. The libraries used add one more entry, a permission of the app's own that keeps other apps from sending it certain messages.

## Safety copies

Before every import, merge, move and restore, clearcontacts writes a copy of all contacts by itself. If that fails, nothing is changed. While you clean up duplicates, one copy usually covers the whole visit. A copy can be shared as a file, and single contacts can be restored from it.

The limits:

- Only the last three copies with contacts in them are kept. There can be a few more while you clean up duplicates, and the copy of a restore that was cut off stays until the app has told you about it. A copy made for an action that changed nothing at all is deleted again.
- They are in the app's own storage. **Uninstalling the app deletes them**, and Android's backup leaves them out. They do not replace a backup elsewhere.
- Not in them: groups, data that other apps keep with a contact, ringtones, the setting for sending calls to voicemail, the SIM card chosen for a number, the protection of entries against changes, and a few rare details such as the office location of a company.
- A photo that cannot be read in full is only in them as a small image, or missing.
- Restoring creates deleted contacts anew. Contacts added since then stay as they are.

## Trash and history

What clearcontacts itself deletes or changes can be taken back for 30 days.

- **Trash:** contacts that you delete, and those that go when two are merged. If a contact cannot be put into the trash, it is not deleted. A restored contact is always a new one, for Google and other apps as well, and never replaces another contact.
- **History:** each contact as it was before you edited it, before another one was merged into it, and before it was restored. You see what would change and can bring back an earlier version. The favorite star and links are not part of it.

Their limits:

- They only know what clearcontacts does. Deletions and changes by Google, other apps or other devices are not in them; look in the trash of that provider.
- Like safety copies, they are in the app's own storage. **Uninstalling the app deletes them**, and Android's backup leaves them out.
- The same data is missing as in safety copies. When you bring back an earlier version, all of that stays as it is, because the contact itself stays.
- If a sync gives a contact a new number inside Android, its history can no longer be found.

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

The libraries in the app are under their own licenses. The app shows them on its Info page; the texts are in [app/src/main/res/raw](app/src/main/res/raw).
