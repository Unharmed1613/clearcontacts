# Trash and history as card files

Every deleted contact and every earlier version of a raw contact is a vCard file of its own, in the format of the safety copies, in `files/trash` and `files/history`. The file is written, synced and read back before anything is deleted or changed. After 30 days it is removed.

## Considered options

- **A vCard file per entry** (chosen). Writing, checking, comparing and most of restoring already exist for safety copies. What a vCard cannot hold is missing.
- **A database with all rows.** It could also hold the data of other apps. But it would be a second format, and the ids of groups and the rows of other apps are often no longer valid once a contact is created anew.
- **The existing safety copies.** They need no new storage. But there are only three of them, and each holds all contacts, so a single deletion would push out the state before an import.

## Consequences

- Groups, ringtones, data of other apps, the voicemail and SIM settings and a few rare details are not in the trash. Bringing back a version leaves them untouched, because it changes the contact that is there.
- Contacts from the trash are always created anew. They are never matched with a contact on the phone by name or number, because a namesake or the other half of a duplicate would be changed. Only a part with the very id that was deleted counts as still there.
- Without an entry in the trash nothing is deleted or merged. An edit is saved even if the version before it cannot be kept; the app says so.
- The history belongs to the id of a raw contact. It follows a move and a restore from the trash. If a sync gives the contact a new id, its history is not found any more.
- The files hold contact data, so they are left out of Android's backup and are gone when the app is uninstalled.
