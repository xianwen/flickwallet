# App reference

Flick Wallet is an Android app with a touch interface. It has no API, no command line and no
web interface. This page describes what you can enter in the app and what the app shows, opens
or sends in return.

The app shows English, Spanish or Portuguese (Brazil), following the phone's language. Some
screens and messages are in English in every language, including:
- Settings, and the Servers and own-server screens with their encryption and privacy warnings
  ("Not encrypted. Use https://", "Public servers still see your addresses.")
- the message that blocks Send and Receive when the stored addresses do not match the phrase
  ("Addresses don't match this phrase")
- the Receive lines that say which assets an address is for
- notifications, including the "New transaction" lock-screen text
- the update and Version screens

It needs Android 12 or later on an arm64 phone.

For how keys are protected and which servers the app contacts, see
[security/architecture.md](security/architecture.md). To report a security problem, see
[SECURITY.md](../SECURITY.md).

## Android interface

- The app's manifest declares one activity, its main screen, which opens from the launcher. It
  declares no deep links, no links that open it from a web page, and no way to receive shared
  text from other apps.
- The app has no camera or QR scanner. You enter addresses and phrases by typing or pasting.
- The app opens other apps when you tap:
  - Share on the Receive screen: Android's share menu, with your address as plain text
  - the explorer button on a transaction: the web browser
  - Update, in Settings or on Home's update banner: flickwallet.app in the web browser
  - the links in the Version dialog (Settings > About): the GitHub repository or flickwallet.app
    in the web browser
  - Notifications in Settings, when the app's switch is on and Android blocks notifications,
    once the app has asked Android (Android 12 and earlier has no question): Android's
    notification settings
- With no web browser on the phone, the app copies the link instead.
- The Android permissions the app asks for, the reason for each, and the components in the
  built app are listed in [security/architecture.md](security/architecture.md#permissions).
- The app does not put a recovery phrase or a key on the clipboard. What it copies is public
  data, such as addresses and transaction IDs.

## Set up a wallet

### First start

The first screen offers Create wallet and Import wallet. Both start with Set PIN: a 6-digit PIN
that you enter twice. The app refuses a PIN that is too easy to guess.

### Create a wallet

- The app makes a new 12-word recovery phrase from the English BIP-39 word list.
- To back up, write the words down. The app then asks for 3 of the words, one at a time. Each
  time it offers 6 words from the same phrase (fewer if the phrase repeats words).
- Until the wallet is backed up, Home shows Back up wallet. The first time you open Receive,
  the app asks you to back up first. You can choose Back up or Receive anyway.

### Import a wallet

- Enter or paste a 12-word or 24-word phrase from the English BIP-39 word list. Capital letters
  and extra spaces are fixed for you. Suggestions appear as you type.
- What the app says when the phrase cannot be used:
  - "Check word N": word N is not in the word list.
  - "Invalid phrase": every word is in the list, but the phrase's checksum is wrong.
  - "Already added: name": this phrase is already a wallet on this phone.
- The app does not support a BIP-39 passphrase (sometimes called a 25th word).
- After the save, the app checks the first 5 accounts of the phrase before it stores any account.
  If an account above account 1 has funds or has been used, "Import N accounts" lists account 1 up
  to the last such account, including empty accounts in between. The list cannot be changed. Done
  imports all of them and opens Home; Back cancels the import.
- If no account above account 1 has been used, or the check cannot run (for example, with no
  network), the app imports account 1 only and opens Home. It does not add accounts later. You can
  add more in Edit accounts.

The app derives these addresses from the phrase, so the same phrase shows the same addresses in
other wallets that use these standard paths (account `n` starts at 0):

| Network | Path | Address type |
|---|---|---|
| Bitcoin | `m/84'/0'/n'/0/0` | native SegWit (`bc1q...`) |
| Ethereum | `m/44'/60'/0'/0/n` | `0x...` |
| Tron | `m/44'/195'/0'/0/n` | `T...` |
| Solana | `m/44'/501'/n'/0'` | Base58 |

Bitcoin change goes to `m/84'/0'/n'/1/...`.

### More wallets and accounts

- Settings > Wallets > Add wallet creates or imports another wallet. The Add wallet button at the
  end of Edit accounts opens the same screen.
- The accounts sheet on Home switches between accounts. Its Edit button opens Edit accounts,
  where you can add an account to a wallet, rename it, hide or show it, or remove it (with Undo
  for 5 seconds).

## Receive

- Receive lists one address per network, each with what it is for:
  - Bitcoin: for BTC
  - Ethereum: for ETH, USDT and USDC on Ethereum
  - Tron: for TRX and USDT on Tron
  - Solana: for SOL, USDC and USDT on Solana
- A tap on a row copies its address. The QR button opens a sheet with:
  - a QR code that holds the address only (no amount and no payment link)
  - the full address in groups of 4 characters
  - Copy address and Share
- Each wallet has one Bitcoin receive address per account. The app does not make a new address
  for each payment.
- Receive is turned off when the app finds that the stored addresses do not match the wallet's
  phrase. The app then shows "Addresses don't match this phrase".

## Send

Send has the same steps on every network: choose an asset, enter a recipient and an amount,
check the Review screen, and confirm. Some details differ by network (see
[Differences between networks](#differences-between-networks)).

### Assets

Bitcoin; ETH, USDC and USDT on Ethereum; TRX and USDT on Tron; SOL, USDC and USDT on Solana.

### Recipient

Type or paste an address. The app works out the network from the address and offers only the
assets that can go there.

| Network | Accepted recipient |
|---|---|
| Bitcoin | Mainnet addresses starting with `1`, `3`, `bc1q` or `bc1p`. A pasted `bitcoin:` link fills in the address and, if the link has `amount=`, the amount. Other link fields, such as a label or a message, are not used. |
| Ethereum | `0x` followed by 40 hex characters. If the address mixes capital and small letters, they must match the address checksum (EIP-55). Names such as ENS names are not accepted. |
| Tron | 34 characters in Base58, starting with `T`, with a valid checksum. |
| Solana | A Solana wallet address (Base58). Program-derived addresses are refused. |

Send reads no other kind of payment link. Only `bitcoin:` links are read.

Spaces at the start or end of a pasted address are removed, and the app says so.

What the app says about a recipient it will not use, for example:

- Any network:
  - "Not a Bitcoin, Ethereum, Tron or Solana address."
  - "USDT can't go to a Bitcoin address."
- Ethereum:
  - "This address has a typo: its capital letters don't match. Copy it again."
  - "This address has hidden or unusual characters. Copy it again from where you got it."
  - "This is the zero address. Anything sent to it is lost."
  - "USDT contract. Funds sent here are lost." The address is that token's own contract, and the
    app does not send.
  - "Contract address. Check it accepts USDT." This one is a warning, and you can still send.
- Tron: "This address has a typo. Check it."
- Solana: "This is not a Solana address." (also shown for a program-derived address)

### Amount and fee

- Enter the amount, or tap Max. Max exists on every network.
- A comma followed by exactly three digits, such as "1,000", is refused because it could mean
  one thousand or one. Any other comma counts as a decimal point.
- An amount with more decimals than the asset takes is refused ("Max 8 decimals"). ETH takes up
  to 8 decimals in this field.
- Review shows the network fee before you confirm.

### Review and confirm

- Review shows the amount, the full recipient address, the network, the fee and what will be
  left. With two or more wallets on the phone, it also shows which account the send is from.
- Review warns about a look-alike recipient: an address whose first 4 and last 4 characters
  (after the part every address of that kind shares, such as `0x`) match one of your own
  addresses or an address you sent to before, but which is a different address. "Sent to
  before" means a send from the account you are sending from that the network confirmed.
  Addresses of your other accounts count as your own. An address that only sent you funds does
  not count. The warning reads, for example,
  "Middle differs from an address you sent to." and offers Edit address or Send anyway. Send
  anyway needs a second tap. This check runs on every network.
- Every send asks for your PIN. If you turned on fingerprint unlock and the phone has a strong
  biometric set up, the phone's biometric sheet (fingerprint or face, as your phone offers)
  opens first, and Use PIN brings back the PIN pad. The phone's own screen-lock PIN, pattern or
  password does not unlock a send.
- If the wallet's key on this phone was lost, for example after a change to the phone's
  security, the app does not send and says "Enter phrase to send."

### What leaves the phone

The app builds and signs the transaction on the phone. The recovery phrase and private keys never
leave it, and the only transaction it broadcasts is the signed one, after you confirm.

Before you confirm, the app asks the network's servers for balances and fees. These requests
contain your address, and on some networks also the recipient and the amount. On Ethereum, the
balances of up to 10 accounts are read in one request, so the server can see that those
addresses belong together.

| Network | Before you confirm, the servers also receive |
|---|---|
| Bitcoin | Nothing about the recipient or the amount. Your own addresses are read for balances and coins, and fee rates are read with no address. |
| Ethereum | The recipient, the amount and the call data, for the gas estimate and a check of whether the recipient is a contract. |
| Tron | The recipient, for an account check. For USDT, an energy estimate of a 1-unit transfer to the recipient, not your amount. |
| Solana | The recipient and the amount, in the unsigned transaction used for the fee and a simulation. |

Which servers these are is in
[security/architecture.md](security/architecture.md#before-you-confirm-a-send).

### After you send

The result is one of:

- "Sent"
- "Sent, pending"
- "Not sent", with the reason
- "No answer yet"
- "Still sending. May already be sent."
- "Rejected. Nothing sent."

A send that stopped before it left the phone says "Nothing was sent." followed by why.

### Differences between networks

- Speed choice: Bitcoin and Ethereum offer up to three speeds (Slow, Normal and Fast). A slower
  speed that would cost the same as a faster one is not shown.
  Tron and Solana show one fee.
- Tron: Review shows the estimated fee and, when the send could cost more, the maximum fee.
- Solana: sending a token to an address that does not hold that token yet adds an account setup
  cost, shown on Review.
- Your own address as the recipient: Ethereum and Bitcoin show "Your own address. You only pay
  the fee." Tron and Solana refuse it ("Your own address. Can't send."). On Bitcoin, the app
  recognises only the account's main receive address as your own.

## Activity

- Home shows the 5 newest transactions of the open account, across all assets (more when more
  than 5 sends are still in flight). It has no date headers and never shows hidden transfers.
- Activity lists that account's transactions newest first under date headers, with filters,
  search and the "N hidden" lines.
- Filters: one asset or all, and a time range (All time, Last 7 days, Last 30 days, Last 90 days
  or Last 12 months).
- Search matches a transaction ID, an address, the name of one of your accounts, an asset name or symbol, a network
  or an amount. While you search, the filters do not apply.
- Small incoming transfers that look like spam are hidden behind a "N hidden" line for that day.
  The app treats a transfer as likely spam when the amount is tiny, or when it is a small amount
  from an address that imitates one you know. Tap the line to show them. Search lists a hidden
  transfer only for a query of 6 or more characters that matches its sender's address or its
  transaction ID.
- Incoming transfers of zero never appear in Home or Activity, not even under "N hidden".
- Transaction details let you copy the address and the transaction ID. The explorer button opens
  the transaction in the browser:

| Network | Explorer |
|---|---|
| Bitcoin | mempool.space |
| Ethereum | etherscan.io |
| Tron | tronscan.org |
| Solana | explorer.solana.com |

The explorer button appears only for a transaction the network has seen. If the phone has no
browser, the app copies the link instead.

## Settings

### Assets

Sort Home's assets by Default, Balance or Custom order. Hide balances under $1 hides small
balances from Home. You can also mark each asset Always shown or Always hidden.

### Wallets

Each wallet has Rename, Recovery phrase and Remove wallet. Removing a wallet asks for your PIN
(or opens the biometric sheet first, if fingerprint unlock is on). Add wallet creates or imports
another one.

### General

- Notifications: see [Notifications](#notifications).
- App lock: Off, Immediately, After 1 minute away (the default) or After 5 minutes away. Choosing
  a less strict setting asks for your PIN first (or the biometric sheet, if fingerprint unlock is
  on).
- Change PIN: needs your current PIN. A biometric cannot change the PIN.
- Fingerprint unlock: shown when the phone has a strong biometric, such as a fingerprint, set
  up.
- PIN checks: shown when fingerprint unlock is on and App lock is not Off. The app asks you to
  enter your PIN 3, 7, 14 and 30 days after you last entered it, then every 90 days.
- Forgot PIN? on a PIN screen sets a new PIN with your recovery phrase. There is no other way to
  reset the PIN.

### Servers

Servers lists, for each network, the servers the app uses and whether each one answers. The
list of servers and what each one receives is in
[security/architecture.md](security/architecture.md#servers-the-app-contacts).

You can add your own server for two networks:

- Ethereum: an RPC URL. A URL without `https://` is read as https. The public servers stay in
  use as backups.
- Bitcoin: an Electrum server's host and port. The app tries an encrypted (TLS) connection
  first. A server with its own certificate can be trusted by checking its fingerprint. While
  your own Bitcoin server is on, Bitcoin uses only that server, so if it is down, Bitcoin
  sending pauses.

A server without encryption is accepted only at a private home-network or local address. The
app cannot reach `.onion` addresses.

### About

- Check for updates checks for a newer version. When one exists, Update available opens
  flickwallet.app in the browser. The app also checks by itself, except when it was installed by
  an F-Droid client.
- Version shows the installed version. A tap opens a dialog where you can copy the version
  line.

## Notifications

- The app can notify you when money arrives: "Received 0.0125 ETH", with the account's name
  (with two or more wallets, the wallet's name and the account's name). Two or more payments to
  one account are grouped ("3 received").
- On Android 13 and later, Android must allow notifications too. The app does not ask at
  start-up. The first time money arrives, Home offers "Get notified when money arrives" with
  Turn on, which opens Android's question. You can also tap Notifications in Settings, which
  opens the same question the first time. If Android has already been asked and still blocks
  notifications (or on Android 12 and earlier), that row shows "Off in Android settings" and a tap
  opens Android's notification settings.
- If the phone hides sensitive content on the lock screen, the notification there says only
  "New transaction".
- No notification for:
  - transactions from before the account was added to this phone
  - transfers between your own accounts on this phone
  - transfers the app hides as likely spam, and zero amounts
  - the account you are looking at in the app at that moment
  - an account you have hidden
- The app checks for new payments while it is open and, in the background, about every 15
  minutes when the phone has a network and the battery is not low.
- A tap on a notification opens the app on that account, at that transaction. If the transaction
  is no longer there, or the tap was on a group, it opens the account's Activity.
