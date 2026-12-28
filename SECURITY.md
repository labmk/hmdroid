# Security

## Report a problem

Use GitHub's private **Report a vulnerability** form on the repository's **Security** tab. Do not open a public
issue for a security problem, and do not put tokens or real account data in a report.

## Supported versions

Only the newest version receives fixes. Older ones are not patched.

## What the app protects

- Passphrases are typed once and never stored. The refresh credential is encrypted with Android Keystore (AES/GCM),
  tied to the server's origin and kept out of backups. Access tokens are never saved.
- The web view receives only a short-lived HttpOnly cookie for HMC's own origin, never the refresh credential.
  Navigation is limited to that origin, and links to other sites open the system browser without credentials.
- HTTPS is the default. Plain `http://` is accepted only when typed, never as a fallback, and TLS errors are never bypassed.
- Every account has its own cache, offline copy and upload queue. Sign-out removes the offline copy and drafts.
- Uploads start only after explicit consent. The app will not send a copy with its location removed.
- Release APKs are signed with a private key kept outside the repository and are not debuggable.
- Credentials and response bodies are not logged.

## Accepted limits

- Anyone who unlocks the phone and the app can use a signed-in session.
- Offline copies and staged uploads sit in the app's private storage on the phone.
- The app cannot protect a server that is itself compromised.
