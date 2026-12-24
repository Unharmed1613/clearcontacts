# clearcontacts

A plain Android address book that works on the contacts the phone already holds, shared with Google and other apps.

## Contacts

**Contact**:
One person or organization as the user sees it, made of one or more **Raw contacts**.
_Avoid_: person, entry, address

**Raw contact**:
The data about a **Contact** that belongs to exactly one **Account**.
_Avoid_: record, sub-contact

**Account**:
The place a **Raw contact** is stored and synced from, such as Google, a DAVx⁵ account or the **Device account**.
_Avoid_: source, storage, folder

**Device account**:
The **Account** for contacts that live only on the phone and are not synced.
_Avoid_: local contacts, phone storage

**Custom field**:
A label and value the user adds to a **Contact** beyond Android's own fields, such as a customer number. It is part of the contact's note.
_Avoid_: extra field, custom data

**Favorite**:
A **Contact** the user starred; it is listed first.
_Avoid_: pinned contact

**Quick action**:
A one-tap way to reach a **Contact**: call, message, email or route.
_Avoid_: shortcut

## Duplicates and moving

**Duplicate**:
Two **Contacts** that clearcontacts suspects to be the same person. It stays a suggestion until the user confirms it.
_Avoid_: match, double

**Link**:
Show several **Raw contacts** as one **Contact** while each stays in its **Account**. A link can be undone.
_Avoid_: join, merge

**Merge**:
Combine **Raw contacts** of the same **Account** into one and delete the others.
_Avoid_: link, join

**Move**:
Bring a **Raw contact** from one **Account** to another, so that it no longer exists in the first.
_Avoid_: transfer, copy

## Safety

**Bulk change**:
An action that can alter many **Contacts** or cannot be undone by hand: import, **Merge**, **Move**, restore.
_Avoid_: batch, mass edit

**Safety copy**:
The copy of all **Contacts** that clearcontacts makes by itself before a **Bulk change**.
_Avoid_: backup, export (an export is a file the user asks for)

**Trash**:
**Contacts** deleted in clearcontacts within the last 30 days, which can be restored. Deletions made elsewhere never appear in it.
_Avoid_: recycle bin, archive

**Version**:
A **Raw contact** as it was before clearcontacts changed it, kept for 30 days. All versions of a **Contact** are its history.
_Avoid_: revision, snapshot

## Later

**Group**:
A named set of **Contacts**, such as family or work. Groups with the same name in different **Accounts** count as one.
_Avoid_: label, tag, category
