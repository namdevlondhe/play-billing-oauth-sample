# Play Billing subscriptions + Google, Microsoft and Dropbox sign-in

![CI](https://github.com/namdevlondhe/play-billing-oauth-sample/actions/workflows/ci.yml/badge.svg)
![Play Billing](https://img.shields.io/badge/Play%20Billing-8.3-34A853)
![OAuth](https://img.shields.io/badge/OAuth%202.0-PKCE-EB5424)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![License](https://img.shields.io/badge/license-MIT-blue)

The two parts of an Android app that are easy to get almost right: **selling subscriptions** with Google Play
Billing, and **signing in** with Google, Microsoft and Dropbox. The rules for both are plain Kotlin, tested on the
JVM, and the app runs end to end **without any account or console setup**. A demo store and a demo identity
provider stand in behind the same interfaces as the real ones.

![Demo: sign in, free trial, upgrade, failed renewal, account hold, token refresh](docs/demo.gif)

*Rendered by the tests on the JVM with the real controller, demo store and demo identity provider.*

## Subscriptions

- **The right offer for each user.** Play only returns offers the user is eligible for. The app shows the cheapest
  over the first year, so a free trial or intro price wins, and a used trial disappears. Prices are worded like a
  paywall should: *7-day free trial, then $4.99/month*; *$4.99/month for 3 months, then $9.99/month*;
  *Save 16%* on yearly (rounded down, never more than the real saving).
- **Verify, grant, acknowledge, in that order.** Purchases go to a backend check first. Unacknowledged purchases
  are refunded by Play after three days, so a failed acknowledgement keeps access and is retried on the next sync.
  Purchases arrive twice (listener and query), so processing is idempotent and serialised per token.
- **Every subscription state has a message.** Grace period keeps access and asks to fix the payment by a date;
  account hold locks features and links to Play; paused, cancelled (*ends on …*), pending payment and expired
  are all distinct.
- **Plan changes chosen by rule.** Upgrades apply now and charge the prorated difference; downgrades wait for the
  renewal (*Switch at renewal*); monthly ↔ yearly credits unused time. Holds and pauses go to the Play
  subscription center, since Play refuses changes then. `linkedPurchaseToken` replaces the old subscription.
- **A subscription belongs to an account, not a phone.** Purchases carry `obfuscatedAccountId`, a SHA-256 of the
  app's user ID, so no personal data goes to Play. Signing in with another account does not inherit someone
  else's plan.
- **Play Billing Library 8.3.** Suspended subscriptions are queried (`includeSuspendedSubscriptions`), and
  automatic service reconnection is on, with back-off for the first connection. The callbacks are wrapped in
  coroutines here, because billing-ktx 8.x needs a newer Kotlin compiler.

## Sign-in

- **OAuth 2.0 authorization code flow with PKCE** (RFC 7636, checked against its test vector), as a public client:
  no secret in the APK. `state` blocks forged redirects, and `nonce` blocks replayed ID tokens.
- **Custom Tabs, not a WebView.** The user sees the provider's real page and their saved passwords. A
  translucent activity receives the redirect. The pending sign-in survives the process being killed while the
  browser is open.
- **Microsoft** (identity platform v2.0, `common` tenant) signs in with OpenID Connect: the ID token's issuer,
  audience, nonce and expiry are checked. **Dropbox** is plain OAuth 2.0: the profile comes from its account API.
  Refresh tokens come from `offline_access` and `token_access_type=offline` respectively.
- **Google** uses Credential Manager ("Sign in with Google"), the current replacement for the deprecated
  Google Sign-In SDK. Audience and nonce are checked.
- **Tokens refresh on demand, once.** Ten API calls after a long pause cause one refresh, not ten. That matters
  with Microsoft's rotating refresh tokens, where a second refresh would use a dead token. A revoked grant marks
  the account *sign in again* instead of crashing or looping.
- **Encrypted at rest.** Accounts and tokens are one AES-256-GCM blob whose key lives in the Android Keystore.
  They are kept in `noBackupFilesDir` with backups off. An unreadable vault (for example after a restore) is wiped,
  and the user signs in again. Tokens never appear in `toString()`.

## Architecture

```mermaid
flowchart LR
    subgraph App["app (Android)"]
        UI["Compose UI<br/>HomeScreen · sheets"]
        Ctl["AppController<br/>AppState · actions"]
        GW["BillingGateway<br/>PlayBillingGateway | DemoBillingGateway"]
        Auth["Custom Tabs · OAuthRedirectActivity<br/>Credential Manager · Keystore vault"]
    end
    subgraph Billing["billing-core (pure Kotlin)"]
        Off["Offers · OfferPicker · OfferText"]
        Ent["EntitlementResolver"]
        Chg["PlanChangePolicy"]
        Proc["PurchaseProcessor<br/>verify → grant → acknowledge"]
        DS["DemoStore<br/>Play + backend stand-in"]
    end
    subgraph AuthCore["auth-core (pure Kotlin)"]
        Pkce["PKCE · AuthorizationRequest/Response"]
        Tok["TokenClient · IdTokens"]
        Acc["AccountManager<br/>single-flight refresh · vault"]
        IdP["DemoIdentityProvider"]
    end
    UI -- actions --> Ctl
    Ctl -- AppState --> UI
    Ctl --> GW & Auth
    Ctl --> Off & Ent & Chg & Proc
    Ctl --> Pkce & Acc
    Acc --> Tok
    GW -. demo .-> DS
    Acc -. demo .-> IdP
```

Play and provider types stop at the app's `billing` and `auth` packages. Everything that decides what the user
sees or what is allowed lives in the two core modules.

### What the user sees for each state

| Backend state | Access | Message | Plan buttons |
|---|---|---|---|
| Active | yes | *Renews on 6 Dec 2026* | upgrade now / switch at renewal |
| Pending payment | no | *Waiting for your Plus payment to clear* | disabled |
| Grace period | yes | *Your Plus payment didn't go through. Update it by …* + **Fix payment** | as active |
| Account hold | no | *Plus is on hold because a payment failed …* + **Fix payment** | *Manage in Google Play* |
| Paused | no | *Plus is paused until …* + **Resume** | *Manage in Google Play* |
| Cancelled, still paid | yes | *Plus ends on …* + **Resubscribe** | same plan: restore in Play |
| Expired | no | none | buy again |

## Run it

Requires JDK 17 and the Android SDK (platform 35).

```bash
./gradlew :app:installDebug
```

With no configuration this runs fully in **demo mode**:

- *Sign in* shows a consent sheet from the in-app demo provider, with the same PKCE flow and token handling.
- *Subscribe* opens a demo checkout with test cards: approve, slow (pending), decline.
- **Demo controls** at the bottom make things happen on the store's or provider's side: renewal fails, grace ends,
  payment fixed, cancel, pause, expire tokens, revoke Dropbox access, go offline.

Demo tokens last 60 seconds, so a refresh happens within a minute. The demo store lives in memory and starts empty
on each launch.

### With real providers and Play

Put the IDs in `local.properties` (not committed) or pass them with `-P`. Each one switches that part from demo to
real:

```properties
googleServerClientId=1234-abc.apps.googleusercontent.com   # web client ID of your backend
microsoftClientId=00000000-0000-0000-0000-000000000000    # Entra app, "Mobile and desktop" platform
dropboxAppKey=abcdefghijklmno
playBilling=true                                          # use Google Play instead of the demo store
```

- Register `dev.namdev.billingoauth://oauth2redirect` as the redirect URI with Microsoft and Dropbox.
- For Google, also create an Android OAuth client with your signing key's SHA-1.
- For Play, create subscriptions `plus` and `pro`, each with base plans `monthly` and `yearly`, upload a build to
  a test track, and add license testers.
- With `playBilling=true` and no server, purchases are judged by `DeviceOnlyVerifier`, which says in its own
  comment not to ship it. A real backend calls `purchases.subscriptionsv2.get`, listens to real-time developer
  notifications, and implements the same `PurchaseVerifier` interface.

**Checked on an API 37 phone emulator** in demo mode:

- **Sign-in:** works through the consent sheet, and the account survives a force-stop. The vault file holds no
  readable names or tokens.
- **Redirect:** a browser-style link reaches `OAuthRedirectActivity`, and a forged one is refused.
- **Token refresh:** after the 60-second demo token expired, the next API call refreshed it, even after a restart.
- **Purchase:** a free-trial purchase unlocks Plus.

**Not yet checked** against real Google, Microsoft or Dropbox client IDs, or real Play products. The Play mapping
is tested with the Billing Library's own `ProductDetails` and `Purchase` classes.

## Tests

```bash
./gradlew detekt :billing-core:test :auth-core:test testDebugUnitTest
./gradlew :app:recordRoborazziDebug && python3 scripts/make_demo_gif.py   # re-render docs/demo.gif
```

106 tests, all on the JVM:

- **billing-core (42):**
  - ISO 8601 billing periods and price wording;
  - first-year cost and offer choice;
  - yearly saving (rounded down, no comparison across currencies);
  - entitlements for every state, including a higher tier on hold next to an active lower one;
  - plan-change rules;
  - error rules and reconnect back-off;
  - the purchase processor:
    - it verifies before it acknowledges;
    - it rejects forged purchases;
    - two concurrent deliveries of one token are acknowledged once;
    - a failed acknowledgement is retried;
    - other accounts' purchases are not granted;
    - upgrades replace the old subscription;
    - sync asks the backend about subscriptions Play stopped listing;
  - the demo store run through the real processor: trial eligibility, upgrade, deferred downgrade, grace → hold →
    fixed, pending payment, cancel → expiry.
- **auth-core (38):**
  - the PKCE RFC vector;
  - request parameters and encoding;
  - redirect checks (state, cancel, provider errors, wrong app or provider);
  - token responses:
    - expiry is counted from when the request was sent;
    - `invalid_grant` means signing in again, while 5xx and offline can be retried;
    - only bearer tokens are accepted;
    - a refresh without a new refresh token keeps the old one;
  - ID-token checks (issuer, audience, nonce, expiry with clock skew);
  - full flows against the strict demo provider:
    - a **stolen code is useless without the verifier**;
    - codes work once;
    - a replayed ID token fails the nonce check;
  - single-flight refresh, rotation, revocation, the encrypted vault, and unlinking with revocation.
- **app (26, Robolectric):**
  - Play mapping on real `ProductDetails` / `Purchase` objects, and replacement modes against the library's
    constants;
  - controller flows: sign-in through consent and through the browser redirect (and a stale redirect), trial,
    upgrade, downgrade, yearly saving, grace → hold → fix, pending, declined card, account switching, API refresh
    and revocation;
  - Compose UI tests;
  - the scripted demo tour.

| Consent (demo provider) | Checkout (demo store) | Grace period | Account hold |
|---|---|---|---|
| ![Consent sheet](docs/screens/consent.png) | ![Checkout sheet](docs/screens/checkout.png) | ![Grace period banner](docs/screens/grace-period.png) | ![Account hold banner](docs/screens/account-hold.png) |

## Project layout

```text
billing-core/  BillingPeriod, Offers (picker, wording), Plans, Entitlements, PlanChange, BillingErrors,
               PurchaseProcessor (+ AccountBinding), demo/DemoStore
auth-core/     Pkce, OAuthProvider (Microsoft, Dropbox, demo), Authorization, Tokens, IdToken, SignIn,
               Accounts (vault, AccountManager), demo/DemoIdentityProvider
app/           AppController, SampleApp (wiring), MainActivity
               billing/  BillingGateway, PlayBillingGateway, PlayMapping, DeviceOnlyVerifier, DemoBillingGateway
               auth/     BrowserSignIn (Custom Tabs, redirect), GoogleSignIn, KeystoreSecretBox, UrlConnectionTransport
               ui/       HomeScreen, Cards, Sheets, Theme
scripts/       make_demo_gif.py
```

Provider names are used only to say which service a flow talks to. The app shows neutral letter avatars, not
logos. A shipping app should follow each provider's sign-in button guidelines.

## License

[MIT](LICENSE) © Namdev Londhe
