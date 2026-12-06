# Temporary read-only security audit

This feature is isolated from the permanent administrator login.

## Worker configuration

In Cloudflare Dashboard, open **Workers & Pages** → **frankdev-xxxcore-server** → **Settings** → **Variables and Secrets**.

Add these Worker settings:

- `XXXCORE_AUDIT_SECRET`: a newly generated random secret with at least 32 characters. Store it as a **Secret**, never in Git, a URL, or chat.
- `XXXCORE_AUDIT_EXPIRES_AT`: a Unix timestamp in seconds, no more than 24 hours in the future when the audit login is attempted. This is a regular variable.

The audit session expires at the earlier of the configured key expiry or one hour after login. The permanent `XXXCORE_ADMIN_SECRET` is not changed.

## D1 schema

Before deploying the Worker, apply only `migrations/0005_admin_audit_sessions.sql` to the production D1 database. Back up the database first. Do not run the general migration workflow unless every pending migration has been reviewed, because that workflow applies all pending migrations, not only migration 0005.

## Deployment and use

Deploy the Worker only after reviewing the branch and confirming the D1 table exists. Then open:

`https://frankdev-xxxcore-server.fotsofrancklin020.workers.dev/audit.html`

The page authenticates through `POST /audit/login` and reads the isolated audit status through `GET /audit/security`. The audit token is stored only in page memory, is not persisted to local storage, and is not accepted by normal administrator-session checks.

The audit scope currently exposes configuration/session-separation checks only. It does not expose client, subscription, VPN-session, or other administrator data and cannot perform administrative mutations.

## Revocation

Use the page's logout button to revoke the current audit session. To revoke the audit credential completely, remove `XXXCORE_AUDIT_SECRET` from Worker settings (and its expiry variable), then revoke any remaining rows in `admin_audit_sessions` if needed. Do not delete or rotate the permanent administrator secret for this audit.
