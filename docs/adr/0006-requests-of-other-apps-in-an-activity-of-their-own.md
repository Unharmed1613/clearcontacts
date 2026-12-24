# Requests of other apps in an activity of their own

Phone, mail and parcel apps ask Android for a contacts app to have a contact chosen, or a number saved. clearcontacts answers that in `RequestActivity`, which shows the same list and the same form as the app itself and ends as soon as the answer is given.

## Considered options

- **An activity of its own that uses the existing screens** (chosen). It is part of the other app's task or a task of its own. A half-filled form in clearcontacts stays as it is, and Back always leads to the other app.
- **Everything through `MainActivity`.** Less code at first. But a request could land on top of a form that is still open, and every screen of the app would have to know whether it ends by giving an answer.
- **Small windows of their own, without the existing screens.** Quick to open. But choosing the account, checking the input, conflicts and the history would have to be built and kept right twice.

Only showing a contact goes through `MainActivity`, because nobody waits for an answer.

## Consequences

- Whoever has a contact or number chosen gets the right to read exactly that entry, even without access to the contacts: the user chose it for that app. After saving, the other app only learns which contact it is, and gets no right to read it.
- What other apps send is only filled into the form. Nothing is written before the user taps on save, and the account they propose is not looked at. What the form has no place for is left out, and the form says so.
- There is no filter for `GET_CONTENT`. It would list clearcontacts wherever an app wants to have any file chosen.
- For apps made for Android 17, that system shows its own picker instead of asking a contacts app. Apps made for older versions still reach clearcontacts. The system's picker cannot be replaced by another app.
