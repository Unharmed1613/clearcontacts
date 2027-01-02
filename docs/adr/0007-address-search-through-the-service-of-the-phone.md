# Address search through the service of the phone

Typing a whole address takes five fields. clearcontacts can complete a rough one such as "Hauptstr 5 Bremen", and no list on the phone could know all streets, so this needs an online service. It asks the one that Android offers every app (`Geocoder`), on most phones that of Google.

## Considered options

- **The address service of Android, asked by a button** (chosen). No key, no server and no account of ours, and the app still needs no `INTERNET` permission, because the service of the phone goes online, not the app (tried on Android 16 on 2 January 2027). It promises neither results nor speed, and some phones have none.
- **A paid service with suggestions for every letter.** Handier, but every half-typed address goes to another company, it can cost money, and the key would be in a public app.
- **Only addresses of the own contacts.** Nothing is sent, but new addresses are never found.

## Consequences

- Until this, the app sent nothing anywhere. So it asks first, when somebody begins to type an address, and sends nothing before the user has agreed and taps on "Look up address". Then only the five address fields go out. The answer can be changed in the settings. It is not backed up, because another phone can have another service.
- "No internet permission" is still true, but must not be used as a promise that nothing is sent.
- What is found only fills the form. It is stored when the user saves.
- Without a service (`Geocoder.isPresent()`), there is no question, no button and no setting.
