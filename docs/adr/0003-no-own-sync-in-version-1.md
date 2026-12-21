# No sync of our own in version 1

Version 1 reads and writes the contacts Android holds and does not request the INTERNET permission. Google syncs through the Google account, CardDAV servers such as Nextcloud through DAVx⁵. A CardDAV sync of our own would bring sign-in, stored passwords, conflict handling and background work, and it is last on the list of later features.

The sister app clearcal decided differently and ships its own CalDAV sync in its MVP. If clearcontacts gets a sync, it should follow the same shape: an Android account with a sync adapter, so that other apps see the contacts too.
