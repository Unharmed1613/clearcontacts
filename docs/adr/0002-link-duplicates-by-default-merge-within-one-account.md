# Link duplicates by default, merge only within one account

Duplicates are linked by default: the raw contacts stay in their accounts, Android shows them as one contact, and the link can be undone. A real merge, which deletes the surplus raw contacts, is offered only within one account. Every pair is previewed and confirmed on its own.

## Consequences

- Version 1 offers the merge although the trash comes later. Until then the safety copy is the only way back (Timo, 22.12.2026). Since version 1.1 this no longer holds: the deleted contact goes to the trash, and the other one is kept in the history as it was before, both for 30 days. Without the trash entry nothing is merged.
- One safety copy covers a whole visit to the duplicates screen and is taken before its first merge. Only the last three copies are kept, so one copy per merge would lose the original state after a few pairs (Timo, 22.12.2026).
- Restoring creates new raw contacts, so a restored contact has a new identity for Google and other apps.
- Restoring shows the differences and lets the user choose. It never deletes contacts created since the safety copy.
