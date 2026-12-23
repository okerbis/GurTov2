# Optional Gmail integration (prepared, not implemented)

Status: **design only**. Nothing in the code calls the Gmail API. Notification-based Gmail support (Sprint 2)
already covers new-mail alerts without any account access.

## Why it might be wanted
Reading a whole thread, searching mail or drafting replies needs the Gmail API, which notifications cannot do.

## Zero-cost route
* The Gmail API has no charge and needs no billing account. Create a Google Cloud project **without** a billing
  account, enable the Gmail API, and create an OAuth client of type *Desktop app*.
* While the consent screen is in "Testing", only listed test users (the user) can sign in and refresh tokens
  expire after 7 days; publishing for personal use requires Google verification for restricted scopes. Start with
  `gmail.readonly`; add `gmail.compose` (drafts only) later if needed. Never `gmail.send` without a confirmation gate.
* Runs on the PC agent: installed-app OAuth flow (loopback redirect), token stored outside Git and encrypted with
  Windows DPAPI next to the other agent data in `%LOCALAPPDATA%\Jarvis`. The phone never holds Google credentials.

## Rules if implemented
* Requests carrying mail content are personal data: local models only (`personal_data=True`), codes removed with
  the same rules as `SensitiveFilter`.
* Any send/draft/delete is EXTERNAL or DESTRUCTIVE in `security/policy.py` and always confirmed on the phone.
* The user must create the OAuth client and sign in; Claude/Codex never handle the credentials.

## User decisions needed
1. Is Gmail API access wanted at all, or are notifications enough?
2. Read-only first?
