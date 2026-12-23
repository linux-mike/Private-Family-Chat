# Private Family Chat

A private messenger for family and friends: an Android app plus a small server that you run yourself.

- **End-to-end encrypted** with the Signal protocol (the official `libsignal` library). The server only passes on
  what it cannot read and deletes it once it is delivered.
- **Invite-only.** Nobody can sign up without a code from you. No phone numbers.
- **No Google services, no analytics, no advertising, no AI.**
- Everything runs on your own machine, in three Docker containers.

What works today (version 0.13.0): one-to-one chats and groups (with permissions, @mentions, admins who can
delete any message, invitation links with QR code, and recent messages for new members), delivered/read ticks, typing indicator, replies,
reactions, editing and deleting, starred and pinned messages, photos (with an editor) and videos, files up to
2 GB, voice messages (with the shape of their sound, speed, a "listened to" mark, and playing on when the chat is
left), round video notes, location and live location on OpenStreetMap, polls, events, contact cards, voice and
video calls between two people and in groups (up to 8 people, phone to phone, joinable while they run; with call
waiting, picture-in-picture, a choice of sound output, emoji and raised hands, screen sharing, and ringing only some of a group), call links and calls set for an event, a Calls
tab, status updates that disappear after 24 hours (words, photos and videos, with replies, likes and a list of who looked), notifications with reply, security codes, blocking and reporting, invites by link or QR code with the app
download, updates from your own server, member administration. The app and its web pages speak English, German and
Portuguese. What is planned next is listed in
[docs/whatsapp-parity.md](docs/whatsapp-parity.md).

> Nothing in this repository is a secret, and nothing secret belongs in it. Passwords, the database name and user,
> your web address and your signing key are created on your own machines and stay there
> (see [Files that must never be committed](#files-that-must-never-be-committed)).

## How it fits together

```
 Android phones ── https / wss (443) ──> nginx ──> server container ──> Postgres container
        │                                (your web address, TLS)   (reachable from the machine itself only)
        └───────── calls, only when two phones cannot reach each other directly ──> relay container
```

| Container | What it does | Reachable from |
|---|---|---|
| `postgres` | The database: members, their public keys, messages waiting to be delivered | the server container only |
| `server` | Sign-up by invite, passing messages on, files in transit | `127.0.0.1` on the machine; the outside world goes through nginx |
| `relay` | Passes call audio/video on when two phones cannot connect directly (TURN, coturn) | the internet, on its own ports |

## What you need

- A Linux machine with a public IPv4 address (1 GB of free memory is plenty), with **Docker** including the Compose
  plugin, **nginx** and **certbot**, and SSH access to it as a user who may run Docker.
- A **web address** for it that you control, for example `chat.example.com`.
- A PC to build on: **JDK 21**, the **Android SDK**, **Docker** (the tests start a throw-away database), `rsync`.
  Without Docker on the PC, run the tests with `FC_TEST_DB=embedded ./gradlew build`: the same database then runs
  as an ordinary process.
- Android phones with Android 8.0 or newer.

`chat.example.com` below always stands for your own address.

## 1. The web address

At your domain provider, add an `A` record for `chat.example.com` that points at the public IPv4 address of your
machine. Wait until it answers:

```bash
getent ahostsv4 chat.example.com
```

## 2. The server: containers and database

On your PC, in the folder of this repository, say where to deploy. Create the file `deploy/deploy.env` (it is not
part of the repository):

```bash
FC_SSH_HOST=my-server          # as you would give it to ssh: a name from ~/.ssh/config, or user@host
FC_DOMAIN=chat.example.com     # your web address
```

Then:

```bash
. ./dev-env.sh        # points at JDK 21 and the Android SDK; adjust the two paths in it to your PC
deploy/deploy.sh
```

The script builds the server, copies it to `/opt/familychat` on your machine and starts the containers. On the
very first run it also creates `/opt/familychat/.env` there, readable by its owner only, with names and secrets it
makes up on the spot. They never leave the machine and you never need to type them:

| Setting in `.env` | Meaning |
|---|---|
| `FC_DB_NAME`, `FC_DB_USER`, `FC_DB_PASSWORD` | Database name, user and password (random) |
| `FC_PUBLIC_URL` | `https://` + your web address; invite links are built from it |
| `FC_HOST_PORT` | The port on `127.0.0.1` that nginx passes requests to (3920) |
| `FC_TURN_SECRET` | Shared by server and call relay (random) |
| `FC_TURN_HOST` | The public IPv4 address phones reach the call relay at (found from your web address) |
| `FC_MEDIA_QUOTA_BYTES` | Optional: how much one member may have waiting on the server, uploads on their way included (default 5 GB) |

**The database needs no setting up by hand.** Postgres creates it on first start from the three `FC_DB_…` settings,
and the server creates and updates its tables by itself each time it starts. The data lives in the Docker volume
`familychat_db`, files in transit in `familychat_media`.

The script ends with the state of the containers and `{"ok":true}` from the server.

<details>
<summary>Without the script</summary>

Build `./gradlew :server:shadowJar :tools:peer:shadowJar`, copy `deploy/Dockerfile`, `deploy/docker-compose.yml`,
`deploy/check-relay.sh`, `server/build/libs/familychat-server.jar` and `tools/peer/build/libs/familychat-peer.jar`
into one folder on the machine, write the `.env` file described above next to them (`chmod 600 .env`), then
`docker compose build server && docker compose up -d postgres server relay`.
</details>

## 3. nginx and the certificate

On the machine, as root. First the certificate (this needs certbot's nginx plugin; it uses the running nginx for a
moment and changes none of your sites):

```bash
certbot certonly --nginx -d chat.example.com
```

Then the site. Copy [deploy/nginx-site.conf.example](deploy/nginx-site.conf.example) from this repository to
`/etc/nginx/conf.d/familychat.conf`, replace `chat.example.com` with your address (four places), and:

```bash
nginx -t && systemctl reload nginx
```

Reload only if `nginx -t` says the configuration is fine. Check from anywhere:

```bash
curl https://chat.example.com/v1/health
```

It answers `{"ok":true}`.

The example switches the access log off on purpose: there is then no record of who talked to the chat server when.

## 4. Ports and firewall

| Port | For | Needed from the internet |
|---|---|---|
| 443 TCP | The app (through nginx) | yes |
| 80 TCP | Renewing the certificate | yes |
| 3479 UDP and TCP | Call relay | yes |
| 31000–31100 UDP | Call relay, the calls themselves | yes |
| 3920 TCP | Server container | **no** — `127.0.0.1` only |
| Postgres | Database | **no** — not published at all |

Docker opens the relay's ports itself. If your provider has a firewall in front of the machine, open them there
too. To check the relay from the machine (it also proves that the relay refuses to reach private addresses):

```bash
cd /opt/familychat && bash check-relay.sh
```

Every line must start with `ok`.

## 5. The app

**Tell the build your server.** Add this line to the file `local.properties` in the folder of the repository
(create the file if it is not there; it is not part of the repository):

```
familychat.serverUrl=https://chat.example.com
```

**Maps (optional).** Places shared in a chat are shown on [OpenStreetMap](https://www.openstreetmap.org/copyright).
The pictures of the map come from OpenStreetMap's own servers, under their
[usage policy](https://operations.osmfoundation.org/policies/tiles/): the app says who it is, keeps what it has
loaded, and only ever asks for the part of the map someone is looking at. Those servers see the internet address
of the phone and which part of the map it asks for — not who is chatting with whom, and nothing of any message. A
shared place carries its own small picture of the map, so reading a chat asks nobody for anything; only opening
the full map, or choosing a place to send, does. To use another source of map pictures (your own, or a paid one),
add a line to `local.properties`:

```
familychat.mapTiles=https://tiles.example.com/{z}/{x}/{y}.png
```

**Create your signing key — once, and keep it for ever.** Android only installs an update over an app signed with
the same key. If the key is lost, everyone has to uninstall and join again.

```bash
mkdir -p ~/.familychat/keystore && chmod 700 ~/.familychat/keystore
keytool -genkeypair -v -keystore ~/.familychat/keystore/release.jks -alias familychat -keyalg RSA -keysize 4096 -validity 10000
```

`keytool` asks you for a password. Then write `~/.familychat/keystore/keystore.properties` (and `chmod 600` it):

```
storeFile=/home/you/.familychat/keystore/release.jks
storePassword=the password you chose
keyAlias=familychat
keyPassword=the password you chose
```

Keep a copy of that folder somewhere safe and private.

**Build:**

```bash
. ./dev-env.sh
./gradlew :app:assembleRelease
```

The app is `app/build/outputs/apk/release/app-release.apk`. The build refuses to make a release app while no server
is set. Install it on a phone connected by USB (with USB debugging switched on):

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

Or send the file to the phone and open it there; Android asks once whether apps from this source may be installed.

**Offer it from your server.** This puts the app where everyone can get it:

```bash
deploy/publish-app.sh
```

It copies the signed file to `/opt/familychat/app/` on the machine (with a small description: version, size,
checksum). From then on

- `https://chat.example.com/download` is a page with the download and the steps to install it,
- every invitation link shows the same download for people who do not have the app yet,
- and the app on every phone finds a newer version by itself (see *Updating*).

The server only hands the file out; it never builds or signs anything.

## 6. The first person, and everyone else

The first person becomes the administrator. On the machine:

```bash
cd /opt/familychat && docker compose exec server java -jar /app/server.jar admin-code
```

It prints a setup code that works once. Open the app, enter the code and a name.

Everyone else is invited from inside the app: Menu → Invite people. That gives a link and a QR code; a link of the
form `https://chat.example.com/i/…` opens the app directly once it is installed. On a phone without the app the
link opens a page with the code, the download and the steps to install (if you published the app, see above).
A code is good for seven days and for one person.

Two members can compare the **security code** the app shows for their chat to be sure that nobody sits in between.

## 7. Updating

Server: `deploy/deploy.sh` again. It restarts only these containers; the database and the files stay.

App: raise `versionCode` and `versionName` in `app/build.gradle.kts`, build, and run `deploy/publish-app.sh`.
Each phone asks the server when the app is opened and, from 0.6.2, about every six hours while it runs in the
background; whoever does not have the app open then gets an **Update available** notification, once per version.
The app shows **Update available** above
the chats; one tap downloads the file, checks it against the published checksum and opens Android's installer.
Android asks the person to confirm — the first time also to allow Family Chat to install apps — and it accepts only
a file signed with your key. Settings → Version looks for an update at once. Phones with a version older than 0.5.0
do not know how to update themselves: give them the app once more (USB, or the `/download` page).

New features only work between phones that both have the new version, so let everyone update before using them.

## 8. Looking after it

On the machine, in `/opt/familychat`:

```bash
docker compose ps                                           # are all three running?
docker compose logs -f server                               # what the server is doing
docker compose exec server du -sh /data/media               # files waiting to be fetched
docker compose exec server java -jar /app/server.jar invite-code    # an invite without the app
docker compose --profile echo up -d echo                    # "Echo", a test contact that answers every message
```

**What the server keeps.** Names, profile photos and public keys of the members; messages and files only until the
recipient's phone has fetched them (30 days at most), and only in encrypted form. The lasting copy of every chat is
on the phones. Photos are shrunk to 1600 px, videos to 720p and voice messages recorded at 24 kbit/s before
sending, so little space is needed (with the "HD" switch, chosen for each sending, photos go up to 3200 px and
videos up to 1080p; round video notes are 480 px). One file may be at most 2 GB; a large file goes up in pieces
of 4 MB, so a connection that drops costs one piece, and a download that broke off fetches only the rest. Which
files a phone loads by itself — per kind of connection: mobile data, Wi-Fi, roaming — is set in the app's settings;
files over 100 MB always wait for a tap. For a call link the server is told nothing about the call itself: while
people are in it, it keeps — in memory only, under a hash of the link — which members are in it right now, so
that their phones find each other; that is gone when the last one leaves or the server restarts. A phone goes
only to members who show that they have the link (a keyed checksum only the link can produce), so the server
cannot put anyone into such a call.

**Backing up the server** saves the member list, so that nobody has to be invited again after a disk failure. It
does not contain anyone's chats:

```bash
docker compose exec postgres sh -c 'pg_dump -U "$POSTGRES_USER" "$POSTGRES_DB"' > familychat-backup.sql
```

Keep that file and `/opt/familychat/.env` private.

## 9. Removing it

```bash
cd /opt/familychat && docker compose --profile echo down    # add -v to delete the database and the files too
rm /etc/nginx/conf.d/familychat.conf && nginx -t && systemctl reload nginx
```

## Files that must never be committed

`.gitignore` already keeps them out; do not force them in.

| File | Where | Holds |
|---|---|---|
| `.env` | on the server, next to `docker-compose.yml` | database name, user and password, relay secret |
| `deploy/deploy.env` | your PC | your server and web address |
| `local.properties` | your PC | your web address, the path of the Android SDK |
| `~/.familychat/keystore/` | your PC, outside the repository | the signing key and its password |
| `*.peer.json` | wherever the command-line client ran | that client's private keys |

## For developers

| Module | What it is |
|---|---|
| `protocol` | What goes over the wire, shared by server and clients |
| `core` | The client engine (encryption, connection, sending and receiving, calls), plain JVM |
| `server` | Ktor + Postgres |
| `tools/peer` | A command-line client; `--echo` answers every message |
| `e2e` | Tests: real clients against a real server |
| `app` | The Android app (Compose, Room on SQLCipher, WebRTC) |
| `deploy` | Dockerfile, Compose file, nginx example, deploy script, relay check |

```bash
. ./dev-env.sh
./gradlew build                              # everything, all JVM tests, Android lint
./gradlew :app:assembleDebug                 # a test app (also runs on the x86_64 emulator)
./gradlew :app:connectedDebugAndroidTest     # the on-device tests, on a running emulator
```

The command-line client:

```bash
java -jar tools/peer/build/libs/familychat-peer.jar register --server URL --invite CODE --name NAME --state FILE
java -jar tools/peer/build/libs/familychat-peer.jar run --state FILE [--echo]
```

The state file holds that client's private keys (written readable by its owner only).

## Licence

GNU AGPL v3, because `libsignal` is. If you run a changed server for other people, you must offer them the source.
