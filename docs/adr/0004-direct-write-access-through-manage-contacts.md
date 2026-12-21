# Direct write access, through MANAGE_CONTACTS from API 38

clearcontacts edits contacts itself instead of handing over to the system editor, because delete, merge, move, import and restore have no system intent. It uses WRITE_CONTACTS as long as it targets API 37 or lower. For apps that target API 38 or higher, WRITE_CONTACTS no longer allows any change, so the app must then use the special access MANAGE_CONTACTS, which the user grants in the system settings.

## Consequences

- Google Play requires a declaration for MANAGE_CONTACTS. It names contact managers as a typical case but promises nothing. If it is refused, most of the app's editing features cannot ship at API 38.
- All writes go through one place in the code, so the switch touches one module and the permission screen.
- READ_CONTACTS needs its own Play declaration from API 37.

Sources, read on 22.12.2026: [Android developers blog](https://developer.android.com/blog/posts/reliable-way-to-add-and-edit-contacts-android), [Play Console Help](https://support.google.com/googleplay/android-developer/answer/16935362).
