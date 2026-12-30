# bitchat Privacy Policy

*Last updated: December 2026*

## Our Commitment

bitchat is designed with privacy as its foundation. We believe private communication is a fundamental human right. This policy explains how bitchat protects your privacy.

## Summary

**WE DO NOT COLLECT ANY INFORMATION.**

- **No personal data collection** - We don't collect names, emails, or phone numbers
- **No location data collection** - Location is accessed only for local processing (BLE/Geohash) and is never collected or sent to us
- **Hybrid Functionality** - bitchat offers two modes of communication:
  - **Bluetooth Mesh Chat**: This mode is completely offline, using peer-to-peer Bluetooth connections. It does not use any servers or internet connection.
  - **Geohash Chat**: This mode uses an internet connection to communicate with others in a specific geographic area. It relies on Nostr relays for message transport.
- **No tracking** - We have no analytics, telemetry, or user tracking
- **Open source** - You can verify these claims by reading our code

## What Information bitchat Stores

### On Your Device Only

1. **Identity Key** 
   - A cryptographic key generated on first launch
   - Stored locally in your device's secure storage
   - Allows you to maintain "favorite" relationships across app restarts
   - Never leaves your device

2. **Nickname**
   - The display name you choose (or auto-generated)
   - Stored only on your device
   - Shared with peers you communicate with

3. **Message History** (if enabled)
   - When room owners enable retention, messages are saved locally
   - Stored encrypted on your device
   - You can delete this at any time

4. **Mesh Chat History**
   - Messages, photos, voice notes, videos and files of the public mesh chat, sent and received
   - Kept on your device so they are still there when you reopen the app within 6 hours after they were sent
   - Deleted after that. What the open app still shows, and its files, stay until the app ends; if the app is not running, deletion waits until it runs again
   - Message contents are stored encrypted; message IDs, times and sizes are not. Media files are stored in the app's private storage
   - You can delete it at any time with `/clear`

5. **Favorite Peers**
   - Public keys of peers you mark as favorites
   - Stored only on your device
   - Allows you to recognize these peers in future sessions

### Temporary Session Data

During each session, bitchat temporarily maintains:
- Active peer connections (forgotten when app closes)
- Routing information for message delivery
- Cached messages for offline peers (12 hours max)

## What Information is Shared

### With Other bitchat Users

When you use bitchat, nearby peers can see:
- Your chosen nickname
- Your ephemeral public key (changes each session)
- Messages you send to public rooms or directly to them
- Your approximate Bluetooth signal strength (for connection quality)

### With Room Members

When you join a password-protected room:
- Your messages are visible to others with the password
- Your nickname appears in the member list
- Room owners can see you've joined

### With Public Media Servers

Photos and voice notes for a mutual favorite who is out of mesh range are sent over the internet:
- The file is encrypted on your device and stored on a public Blossom server that we do not operate
- The server sees the encrypted file, its size, and your IP address (unless Tor is enabled), but not its contents, your identity, or the recipient
- Only the recipient gets the key, inside an encrypted private message
- The server decides how long the encrypted file is kept
- Receiving works the same way: media from favorites and verified contacts is downloaded automatically, media from anyone else only when you tap it

## What We DON'T Do

bitchat **never**:
- Collects personal information
- Collects location history
- Transmits any data to us (the developers)
- Stores data on servers of our own
- Shares data with third parties
- Uses analytics or telemetry
- Creates user profiles
- Requires registration

## Encryption

All private messages use end-to-end encryption:
- **X25519** for key exchange
- **AES-256-GCM** for message encryption
- **Ed25519** for digital signatures
- **Argon2id** for password-protected rooms

## Your Rights

You have complete control:
- **Delete Everything**: Triple-tap the logo to instantly wipe all data
- **Leave Anytime**: Close the app and your presence disappears
- **No Account**: Nothing to delete from servers because there are none
- **Portability**: Your data never leaves your device unless you export it

## Location Data & Permissions

bitchat asks for location only when you use a feature that needs it, and never for the "all the time" location permission:

### 1. Bluetooth Low Energy (BLE) Scanning (Android 11 and lower only)
- **Why we need it:** Android 11 and lower require Location permission to scan for nearby Bluetooth LE devices. This is a system-level requirement because Bluetooth scans can theoretically be used to derive location. On Android 12 and newer, nearby chat needs no location access, and bitchat declares to the system that it never derives location from Bluetooth scans.
- **How we use it:** We use this permission strictly to discover other bitchat peers nearby for the "Bluetooth Mesh Chat" mode.
- **Privacy protection:** We do not record or store your location during this process. The data is processed instantaneously by the Android system to facilitate the connection.

### 2. Geohash Chat Functionality
- **Why we need it:** The "Geohash Chat" mode allows you to communicate with others in your approximate geographic area.
- **How we use it:** If you enable this mode, we access your location to calculate a "geohash" (a short alphanumeric string representing a geographic region). This geohash is used to find and subscribe to relevant channels on decentralized Nostr relays.
- **Privacy protection:** 
  - Your precise GPS coordinates are **never** sent to any server or peer.
  - Only the coarse geohash (representing an area, not a pinpoint) is shared with the Nostr network.
  - You can use the "Bluetooth Mesh Chat" mode without this feature if you prefer.

### 3. Crew Radar in Private Groups
- **Why we need it:** To show how far away, and in which direction, members of your group are.
- **How we use it:** Showing you on the radar needs only your permission to use your location. The other three are separate switches, all off by default:
  - **Showing you on the radar** reads your location only while the radar is open and someone else in the group shares theirs or was last seen somewhere, and only if you allowed the app to use your location. It stays on your device and is never sent.
  - **Share live location** sends your precise position to the members of that group for the time you choose. It keeps running with the app closed, a notification shows it, and you can stop it there at any time.
  - **Let my crew find me** sends an encrypted beacon over Bluetooth about every minute, and when a phone nearby connects, until you turn it off, also with the app closed unless you turned off running in the background. It holds your position if your device knows it. Phones nearby whose owners help can pass it on to your group, together with where they heard it, without being able to read it or tell who you are.
  - **Help others be found** sends your precise position when your phone hears the beacon of someone in another group. It is encrypted for that group, goes through public Nostr relays, and does not say who you are. A member of that group can see where a phone was, not whose it was. The relays see your IP address unless you use Tor.
- **If live sharing breaks off:** While you share your live location, your device sends the same beacons, and if it has internet it also leaves them, encrypted for your group, with public Nostr relays about every 5 minutes. If the share breaks off, for example because the battery dies, your group can see your last position for up to 24 hours. When you stop sharing or the time you chose is up, your group's devices are asked to delete it.
- **On a watch:** Showing you on the radar has its own switch, off by default. That, sharing and being found use the watch's own location, and it is sent over Bluetooth only. Phones that help may pass its beacons on.
- **Privacy protection:** Shared positions are end-to-end encrypted and disappear within two minutes after you stop sharing. Where members were last seen, which includes the last position of a share that broke off, is kept on your device in an encrypted file for at most 24 hours. When you turn off **Let my crew find me** or stop sharing, your group's devices are asked to delete it, which reaches those that are nearby or online.

**We do not collect, store, or share your location history.** Location data is processed locally on your device to enable these specific features.

## Children's Privacy

bitchat does not knowingly collect information from children. The app has no age verification because it collects no personal information from anyone.

## Data Retention

- **Messages**: Deleted from memory when app closes (unless room retention is enabled)
- **Mesh Chat**: Kept on your device for 6 hours, or longer while the app keeps running (see above)
- **Identity Key**: Persists until you delete the app
- **Favorites**: Persist until you remove them or delete the app
- **Everything Else**: Exists only during active sessions

## Security Measures

- All communication is encrypted
- No data transmitted to us (we run no servers)
- Open source code for public audit
- Regular security updates
- Cryptographic signatures prevent tampering

## Changes to This Policy

If we update this policy:
- The "Last updated" date will change
- The updated policy will be included in the app
- No retroactive changes can affect data (since we don't collect any)

## Contact

bitchat is an open source project. For privacy questions:
- Review our code: https://github.com/yourusername/bitchat
- Open an issue on GitHub
- Join the discussion in public rooms

## Philosophy

Privacy isn't just a feature—it's the entire point. bitchat proves that modern communication doesn't require surrendering your privacy. No accounts, no servers, no surveillance. Just people talking freely.

---

*This policy is released into the public domain under The Unlicense, just like bitchat itself.*