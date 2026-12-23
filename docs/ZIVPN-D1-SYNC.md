# ZIVPN D1 synchronization API

Branch: `feature/zivpn-d1-sync-api`

## Endpoint

`GET /internal/zivpn/sync`

The endpoint is deliberately separate from XXX-CORE client routes. It returns only
ZIVPN rows whose status is `active` and whose `expires_at` is later than the
Worker's current Unix time.

Authentication: `Authorization: Bearer <ZIVPN_SYNC_TOKEN>`.
No token is accepted in a URL or query string. Responses are marked
`Cache-Control: no-store` by the shared JSON helper.

## Required Worker secrets

Configure these as Cloudflare Worker secrets (never commit them):

- `ZIVPN_SYNC_TOKEN`: a random, high-entropy secret used by the Termux synchronizer.
- `ZIVPN_SYNC_ENCRYPTION_KEY`: Base64 encoding of exactly 32 random bytes for AES-256-GCM.

Generate values locally in Termux:

```sh
openssl rand -base64 32
openssl rand -base64 32
```

Use the first output as `ZIVPN_SYNC_TOKEN`, and the second as
`ZIVPN_SYNC_ENCRYPTION_KEY`. Keep both private. The first is a bearer token;
the second decrypts stored ZIVPN engine passwords.

## Database migration

Apply `migrations/0007_zivpn_password_ciphertext.sql` to the existing D1 database
before deploying this branch. The migration adds a nullable encrypted-password
column and does not alter XXX-CORE tables.

Existing `password_hash` values are one-way PBKDF2 hashes. They cannot be
converted back into passwords and are intentionally never sent to the ZIVPN engine.
A ZIVPN account must have a separately generated engine password, encrypted with
AES-256-GCM using the Worker encryption key, then stored in `password_ciphertext`.
The ciphertext format is:

`v1.<base64-12-byte-iv>.<base64-ciphertext-and-16-byte-tag>`

Use a fresh cryptographically random 12-byte IV for every encryption. Never reuse
an IV with the same AES-GCM key.

## Response

A successful response has this shape:

```json
{
  "status": "ok",
  "generated_at": 1798000000,
  "count": 1,
  "accounts": [
    {
      "username": "example",
      "password": "engine-password",
      "expires_at": 1799000000,
      "quota_bytes": 0,
      "upload_bytes": 0,
      "download_bytes": 0
    }
  ]
}
```

The example is illustrative only. Do not use the example credentials.

## Important limitations

- This endpoint is read-only. It does not create accounts, change passwords,
  enforce quotas, measure traffic, or revoke an already-connected ZIVPN session.
- The current ZIVPN config format uses a flat password list. The Termux adapter
  must map the returned password values to that list; username and quota metadata
  are not enforced by the engine itself.
- Do not deploy until the migration and both Worker secrets are configured.
- Do not expose the endpoint response in logs, screenshots, shell history, or a
  public repository. It contains live credentials.
