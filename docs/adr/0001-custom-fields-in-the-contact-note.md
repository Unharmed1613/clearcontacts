# Custom fields live in the contact note

clearcontacts keeps all contact data in Android's contacts and has no private store for it. Custom fields such as a customer number are written as a marked block of "label: value" lines inside the contact's note. The note is a standard field that travels with Google and CardDAV and stays readable in any contacts app.

## Considered Options

- Our own data type in Android's contacts: cleaner to read and write, but Google does not sync it, so the fields would be lost on a new phone.
- A database inside clearcontacts: simple, but the fields would exist only in this app.

## Consequences

- Other apps can edit the block. Reading must tolerate damaged lines and must never drop text it does not understand.
- Whether line breaks and length survive the trip through Google and DAVx⁵ has to be checked before the format is fixed.
