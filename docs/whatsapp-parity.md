# WhatsApp parity checklist

The owner's requirement (2026-12-21): Family Chat has **every WhatsApp
function and behaves the same way**, with these exemptions only:

- **No AI of any kind** (owner). That also rules out: Meta AI chat, AI
  photo touch-ups, AI call backgrounds, AI chat themes, voice-message
  transcripts and message translation (both need a speech/language model).
- **No parent-managed accounts** (owner).
- **No business features and no payments** (owner): WhatsApp Business,
  catalogues, business profiles and IDs, paid service messages, payments.
- **No macOS app, no iPad app, no watch apps** (owner).
- **No Communities** (owner).

Sources: whatsapp.com feature pages, Wikipedia "WhatsApp" (Features),
2026 update round-ups, checked 2026-12-21. Where WhatsApp's behaviour is
not certain, look it up before building — do not guess.

Status: `done` = on the owner's phone · letter = build step below ·
`n/a` = cannot exist here, reason given.

## Build order

| Step | Content |
|---|---|
| A | Hands-free voice recording (slide up to lock, pause, delete, send) |
| B | Groups |
| C | Voice and video calls: one-to-one, then group voice and group video calls |
| D | Message actions, chat list tools, presence and privacy switches |
| E | Getting the app: download page, in-app update, move to a new phone |
| F | Status and About |
| G | Locks, disappearing messages, view once, extra message types |
| H | Linked devices (web, Windows), channels, broadcast lists |
| I | Backup (last, by the owner's decision of 2026-12-21) |

Order changed by the owner on 2026-12-21: calls come straight after groups; backup is the last feature.
The step letters in the tables below still use the earlier lettering for calls (D) and message actions (C);
backup rows marked E belong to step I.

## Task list (owner, 2026-12-22)

The owner went through what was still missing and handed this back as the list to build, in this order.
Each block is one or more releases; backup stays last.

| # | Block | Content |
|---|---|---|
| 1 | Messages | **done in 0.7.0:** reply by swipe, reactions, edit, delete for everyone and for me, forward, star (with the list of starred messages), copy, the restyled chat, dark look as the default with a Theme choice · **done in 0.7.1:** bold / italic / strikethrough / code formatting and tappable web addresses, drafts, search (all chats or one chat), message info (delivered and read times, per member in a group), chat wallpaper and font size · **done in 0.7.2:** scheduled messages (hold the send button; text only, kept on the phone until their time), link previews (fetched by the writer's phone only, with a switch in Settings), pinned messages (a day, a week or a month; three per chat), online / last seen under a person's name (with a switch in Settings that works both ways), a screen instead of a crash when the data is newer than the app |
| 2 | Chat list | **done in 0.8.0:** hold a chat to pick it (several at once), then pin (three at most), archive (archived chats sit behind one row and stay quiet), mute (8 hours, 1 week, always), mark as unread, add to favourites or to an own list, delete · filters All / Unread / Favourites / Groups and own lists · clear chat (starred messages stay unless ticked) · block (no messages, calls or typing from them, one tick on their side, nobody sees the other online; shared groups go on) with the list of blocked contacts in Settings · report (the last five messages go to the administrator as a normal message, with "block contact and delete chat") |
| 3 | Sharing | **done in 0.9.0:** polls (one or several answers, votes shown to everyone, "View votes"), events (date, time, place, description; Going / Maybe / Can't go; add to the phone's calendar; the writer can cancel it), contact cards (from the phone's address book or a member; "Message" and "Add to contacts") — each also travels as plain words, so an older app version shows it as text · **done in 0.9.1:** location on the free OpenStreetMap maps — send where you are or any place picked on the map, share your live location for 15 minutes, 1 hour or 8 hours (a notification shows while it runs; "Stop sharing" on the message, on the map and in the notification), a map of its own for every place, "Open in a maps app"; the message carries a small picture of the map, so looking at it asks no map server for anything · **done in 0.9.2:** a review screen before photos and videos are sent (a caption for each, crop, rotate, draw in eight colours, write words on the picture, undo, take one out again); the app's own camera (tap for a photo, hold for a video, or "Video" to record hands-free; flash, front and back camera; no other camera app is opened); an HD switch for each sending (photos up to 3200 px, videos up to 1080p); round video notes (tap the microphone button to switch it to video, hold to record up to one minute, slide up to lock, slide left to cancel; shown as a circle that plays silently, a tap plays it with sound) — an older app version shows a round note as an ordinary video · **done in 0.9.3 (asked for by the owner):** the viewer leafs through all photos and videos of a chat by swiping (with "3 of 12", who sent it and when; a zoomed photo is moved instead; a video reached by swiping waits for Play; one that is not loaded yet can be loaded there); several messages picked in a chat, or several entries picked in "Media and files" (long press, "Select all"), are saved to the phone in one go — photos and videos to the gallery, documents and voice messages to Downloads, folder "Family Chat" · **done in 0.9.4:** files up to 2 GB (sent in pieces; an upload or download that breaks off goes on where it stopped, also after the app was closed; the message shows how far it is; refused with a reason if the phone has no room), auto-download rules per connection (mobile data / Wi-Fi / roaming × photos, audio, videos, documents; voice messages and video notes always; over 100 MB never by itself) |
| 4 | Voice messages | **done in 0.9.5:** the sound of a voice message is drawn as bars (measured while recording, sent along with the message; a message from an older app shows an even line); a tap or a drag on the bars plays from that place; speed 1× / 1.5× / 2× (kept for the next message); a microphone on each voice message that turns to the "read" colour once it was listened to — on a sent message when the other person has played it (in a group: everybody), told to the sender alone and also shown, with the time, under "Message info"; a message keeps playing when the chat is left (a bar above the chats and in other chats shows who is speaking, with pause, speed and stop; a tap leads back to the chat) and when the app is left (a notification with pause and stop); the next voice message in the chat follows by itself; a call or another player pauses it; held to the ear it plays in the earpiece with the screen off |
| 5 | Groups | **done in 0.10.0:** permissions — a group's admins decide whether every member or only admins may edit the name, picture and description, send messages, and add members ("Group permissions" on the group's page; a new group starts open like WhatsApp's, a group made before keeps "admins only" for editing and adding until an admin changes it; removing people, naming admins and the rules themselves stay with the admins); @mentions — "@" in a group offers its members and "@all", the name is shown in bold, and being called by name notifies even in a muted group; a group admin can delete anyone's message for everyone ("Deleted by admin Anna"); "Groups in common" on a person's page · **done in 0.10.1:** invite link and QR — an admin makes the group's link ("Invite via link" on the group's page: link, QR code, copy, share, reset), anyone with an account on the server who follows it is asked whether to join and is let in by an admin's phone, or waits for an admin's yes when "Approve new members" is on (the waiting list is on the group's page, a line in the chat says that somebody waits); the link carries the group in the part after "#", so the server never learns which group it is; removing someone from the group makes a new link by itself, so that they cannot walk back in with the one they knew (the link is as trustworthy as the people who hold it — every member's phone does — and "Approve new members" is the gate for groups that want one); recent history for new members — whoever adds people can tick "Share recent messages": the newcomers get the messages of the last 14 days (50 at most), marked "From before you joined · shared by …" · **not built:** scanning a group's QR code inside the app (the phone's camera opens the link), sharing history with people who join by link |
| 6 | Calls | **done in 0.11.0:** call waiting — someone who calls a phone that is in a call no longer hears "busy": they hear it ring, and the phone in the call shows who it is, with a soft tone, and offers "Decline" and "End & accept" (on the call screen, or as a notification when the call screen is not in front); left alone the waiting call becomes a missed call, and it rings normally if the running call ends first; one call waits at a time, a further caller hears busy; a group's call waits the same way · ringing only some members — starting a group call lists the members with a tick each; unticked members do not ring and get no missed call, but see the call running and can join · emoji into a call (six ready ones behind the "more" button, shown floating with the sender's name on every phone in the call) and, in group calls, raise hand (a hand on that person's tile until it is lowered) · picture-in-picture — a call with a camera on shrinks to a small window when one leaves the call screen (Home or Back), with buttons for the microphone and to hang up · sound output — with a cable or Bluetooth headset connected the loudspeaker button becomes a choice of Phone / Speaker / Headset / the Bluetooth device by name; a headset connected during the call takes the sound, one that goes away gives it back. Phones with an older app ignore emoji and hands silently and answer a second caller with "busy" as before. **Done in 0.11.1:** call links — "Create call link" at the top of the Calls tab makes a link for a voice or video call, to copy or share (also into a chat, where a tap opens it in the app); whoever follows it is asked first and told who is in the call, nobody is rung, the first one waits there for the others (up to 15 minutes), and the call is listed in the Calls tab as "Call link" with a button to go in again. Anyone on this server who has the link can come in (up to 8 at a time); the server only keeps, in memory and under a hash of the link, who is in the call right now, so that the phones find each other — and a phone goes only to people who show that they have the link, so the server cannot put anyone into the call; whoever one has blocked is not met there; a call that comes in while one waits alone is heard as a waiting call · scheduled calls — an event can be given a voice or video call ("Call" in the event's editor): the event's card shows it with a "Join call" button, and each phone that got the event and did not answer "Can't go" reminds its owner when the event starts. **Done in 0.11.2:** screen sharing — "Share screen" under the call's "More" button, in a call that runs (between two, in a group, in a link call once someone is there). Android asks each time whether the screen may be shown; after the yes the others see the screen in place of the camera picture (one picture per person: the camera goes off for as long as the screen is shown and comes back on afterwards if it was on; turning the camera on ends the showing). Whoever shows their screen is told so on the call screen and in the call's notification, each with "Stop sharing"; Android's own stop, the screen going dark (switched off, locked, run out) or the end of the call end it too. On the other side the screen is shown whole (not cropped like a camera picture, and not beneath the call's buttons) with "<name> is sharing their screen"; in a group it gets the room and the others stand in a row beneath it (with two screens, tap the one to see). A voice call's sound moves to the loudspeaker on both sides while a screen is shown. A screen on which nothing moves is sent again once a second, so that whoever joins late sees it at once. The sound of the phone (a video's sound, say) is not sent along, only the picture. A phone with an older app version sees the screen as a camera picture, cropped at the edges. **Not built:** background blur — cutting a person out of the camera picture needs an AI model, which this app does not have by the owner's rule |
| 7 | Status | **done in 0.12.0:** the Updates tab between Chats and Calls (with the number of people who have something new) · a status of words on one of eight colours, or a photo or a video (up to 60 seconds; from the camera or the gallery, through the same look-before-sending page as in a chat, each picked item becoming a status of its own) · it reaches everyone on the server except blocked people and is gone everywhere after 24 hours · the list: My status, Recent updates, Viewed updates, Muted updates (hold a person to mute or unmute); a ring around each picture with one piece per status · looking at them: one after the other with a bar for each, a tap on the right goes on, on the left goes back, holding stops it, pulling down closes; photos load by the photo auto-download rule, videos when they are looked at · under someone's status: answer (the answer lands in the chat with that person and quotes the status) and a heart · under one's own: who has looked at it and who liked it, and "Delete status", which also takes it from everyone it went to · blocking someone takes one's statuses back from them and hides theirs · status files are end-to-end encrypted like chat files and the server deletes them after 25 hours (**needs the server of 0.12.0**) · **still open (0.12.1):** voice status, the About note with its 24-hour timer and replies, mentioning people in a status, status in groups · choosing who sees a status comes with Privacy (block 8) · not built: cutting a longer video down to 60 seconds (a longer one is refused with a notice) |
| 8 | Privacy | who sees last seen / photo / About, read receipts on/off, disappearing messages, app lock and chat lock |
| 9 | Contacts | import contacts from the phone's address book and send them an invite link (the address book stays on the phone) |
| 10 | Notifications | separate tones per chat or group, reaction notifications |
| 11 | Devices and data | move chats to a new phone, storage management, export chat, delete account, linked devices (web, Windows, Linux app), two accounts in one app |
| 12 | Broadcast lists and channels | |
| 13 | Languages | **done in 0.13.0:** the whole app in English, German and Portuguese (Brazilian wording, shown on every Portuguese phone) · the app follows the phone's language; "App language" in the settings picks another one, and Android 13 and later also list the three on their own "App languages" page · the change is taken at once, without starting the app again: screens, notifications, the names of the notification kinds in Android's settings, and the way times and dates are written · the pages a browser shows — invitation, group link, call link, download — are written in the browser's language · a shared place without a name is called "Location" in each phone's own language |
| 14 | Backup | last, by the owner's decision |

Not on this list, so not built unless the owner asks: GIFs and stickers, view-once media (and with it screenshot
blocking for view once), playback speed for voice messages.

## Account and profile

| WhatsApp | Here |
|---|---|
| Sign up with phone number + SMS code | n/a — invite from the admin instead (no SMS provider, no address-book upload); decided in the design |
| Name, photo, About line | done (About note with 24 h timer and replies: F) |
| Usernames | n/a — people are found by name in the closed member list |
| Two-step verification PIN/password, passkeys, e-mail codes | n/a — there is no number to steal; the account is the key on the phone. Moving phones: E |
| Two accounts in one app | H |
| Change number, delete my account, request account info | E (delete account, export my data) |
| QR code to add a person | done (invite link/QR), member list |

## Chats

| WhatsApp | Here |
|---|---|
| Text, emoji, ticks sent/delivered/read, typing | done |
| "recording audio…" indicator | C |
| Online / last seen | C |
| Bold, italic, strikethrough, monospace, code, quote, lists | C |
| Link previews (made on the sender's phone) | C |
| Drafts kept per chat, shown in the chat list | C |
| Swipe to reply, reply privately from a group | C |
| Reactions (emoji), who reacted | C |
| Edit within 15 minutes, marked "edited" | C |
| Delete for me / for everyone (about 2 days), "This message was deleted" | C |
| Forward (up to 5 chats, "Forwarded" label), copy, select several | C |
| Star messages, starred list | C |
| Pin messages in a chat (24 h, 7 d, 30 d), up to 3 | C |
| Message info: delivered/read times, per person in groups | C |
| Search in a chat and across all chats, by text/media/links/docs | C |
| Jump to date, scroll-to-bottom with unread count, unread divider | C |
| Wallpaper and chat theme, font size, dark mode | dark mode done; rest C |
| Scheduled messages (2026) | C |

## Chat list

| WhatsApp | Here |
|---|---|
| Unread counts, last-message preview with media icons | done |
| Archive (stays archived), pin up to 3, mark unread | C |
| Mute 8 hours / 1 week / always | C |
| Filters: All, Unread, Favourites, Groups, custom lists | C |
| Delete chat, clear chat (keep or drop starred/media) | delete done; clear C |
| Block and report, blocked list | C (report goes to the admin) |

## Media and files

| WhatsApp | Here |
|---|---|
| Photos, videos, documents, several at once, captions | done |
| Camera inside the app (photo and video) | photo done; video C |
| HD / standard quality switch | C (standard is the default to save server space) |
| Editor before sending: crop, rotate, draw, text, emoji, blur | G |
| Any file up to 2 GB | done in 0.9.4, with uploads and downloads that go on where they stopped |
| Media, links and docs overview per chat | media and docs done; links C |
| Save to gallery, share, auto-download rules (Wi-Fi/mobile/roaming) | save/share done; rules C |
| View once photos, videos, voice | G |
| GIFs and stickers, sticker packs, favourites, own stickers from photos | G (packs shipped inside the app; no outside search service) |
| Contact cards | C |
| Location: current, live (15 min / 1 h / 8 h) | G (OpenStreetMap) |
| Polls (single/multiple choice) | G |
| Events in chats (date, place, RSVP, reminder) | G |

## Voice messages

| WhatsApp | Here |
|---|---|
| Hold to record, release to send, slide left to cancel | done |
| Slide up to lock (hands-free), pause/resume, delete, send | A |
| Listen to the draft before sending | A |
| Waveform, seek, speed 1× / 1.5× / 2× | done in 0.9.5 |
| Played (blue microphone), keeps playing when leaving the chat, earpiece when held to the ear | done in 0.9.5 (the microphone takes the colour the "read" ticks have here); the earpiece part is not yet tried on a real phone |
| Consecutive voice messages play one after the other | done in 0.9.5 |
| Video notes (round, up to 60 s) | G |
| Transcripts | excluded (AI) |

## Groups

| WhatsApp | Here |
|---|---|
| Create, name, photo, description | B |
| Add/remove people, make/dismiss admins, leave, delete group | B |
| Up to 1024 members | B (sized for a family server; limit 256) |
| Invite link and QR, reset link, approve join requests | done (0.10.1); no QR scanner in the app — the phone's camera opens the link |
| Permissions: who may edit info, send messages, add members | done (0.10.0) |
| Who may add me to groups (privacy) | C |
| @mentions, @all, member tags | @mentions and @all done (0.10.0); member tags not built |
| Group media overview, search, mute, per-person read info | B/C |
| Sender names and colours in bubbles, system notes ("Anna added Ben") | B |
| Admin deletes anyone's message | done (0.10.0) |
| Recent history for new members (2026) | done (0.10.1) for people added by hand: last 14 days, 50 messages at most |
| Groups in common with a person | done (0.10.0) |

## Calls

| WhatsApp | Here |
|---|---|
| One-to-one voice and video, end-to-end encrypted | done (0.4.0) |
| Ringing on the lock screen, swipe up to accept / decline / reply with message | done (0.4.0; swipe and reply with message 0.5.0) |
| Speaker, mute, camera flip, camera off, switch voice↔video, picture-in-picture | done (0.4.0); picture-in-picture and choosing the sound output (phone, speaker, cable headset, Bluetooth) done (0.11.0) |
| Call waiting: a second caller during a call, decline or end & accept | done (0.11.0), also for a group's call; one call waits at a time |
| Tabs at the bottom (Chats, Updates, Calls), swipe between them, unread and missed counts | Chats and Calls done (0.5.0); the Updates tab done (0.12.0); Communities is out of scope |
| Calls tab with history, new call, missed-call notification | done (0.5.0) |
| Group calls up to 32, join a running call, add people | done (0.6.0, hardened in 0.6.1) for up to 8 people, phone to phone (no media server; see the calls design): voice and video, everyone in the group rings, a running call can be joined from the group chat and the Calls tab. Choosing only some members to ring: done (0.11.0) |
| Call links, scheduled calls, silent group calls | call links and scheduled calls (a call set for an event, with a reminder when it starts) done (0.11.1); a group call that rings nobody is not offered (the caller would wait alone) — untick all but one instead |
| Screen sharing, emoji reactions, raise hand | emoji reactions and raise hand done (0.11.0; the hand in group calls); screen sharing done (0.11.2; the picture only, without the phone's sound) |
| Background blur / filters | not built: needs an AI model to tell the person from the background, excluded with the other AI features |
| Guests without the app | n/a — closed server, members only |

## Status / Updates

| WhatsApp | Here |
|---|---|
| Text, photo, video, voice status for 24 hours | text, photo and video done (0.12.0; a video up to 60 seconds, no cutting tool); voice status: Status part 2 |
| Who can see it: all contacts / except… / only… | everyone on the server except blocked people (0.12.0); the choice comes with Privacy (block 8) |
| Viewers list, replies, likes, mentions, mute a person's status | viewers list, replies, likes and mute done (0.12.0); mentions: Status part 2 |
| Status in groups (2026) | 0.12.1 |
| The About note (a line under one's name, optionally for 24 hours, with replies) | 0.12.1 |

## Privacy and security

| WhatsApp | Here |
|---|---|
| End-to-end encryption, security code, change warning | done |
| Last seen / online / photo / About / status visibility | C |
| Read receipts on/off | C |
| Disappearing messages 24 h / 7 d / 90 d, default timer | G |
| App lock with fingerprint; chat lock with secret code | G |
| Hide IP in calls (relay only) | done (0.4.0): Settings → Protect IP address in calls |
| Encrypted backup with password or 64-digit key | E (to the owner's server or a file; no Google Drive) |
| Screenshot blocking for view once | G |

## Notifications

| WhatsApp | Here |
|---|---|
| Message notifications with reply and mark-as-read | done |
| Separate tones/vibration for chats, groups, calls; per-chat custom | C |
| Reaction notifications, high-priority previews | C |

## Storage, transfer, devices

| WhatsApp | Here |
|---|---|
| Download page and updates | done (0.5.0; notification about a new version from 0.6.2): `/download` and the invitation page offer the app; the app updates itself from the own server |
| Move chats to a new phone by QR | E |
| Storage management (largest files, per chat) | E |
| Export chat | E |
| Linked devices: web and Windows (up to 4) | H |
| iPhone | n/a for now — Android phones only (design non-goal) |

## Channels, broadcast

| WhatsApp | Here |
|---|---|
| Broadcast lists | H |
| Channels (one-way posts, follow, reactions) | H (inside the family server; no public directory) |
| Paid subscriptions, promoted channels, status ads | n/a — no ads, no money |

## Not built

| WhatsApp | Why |
|---|---|
| Any AI feature, transcripts, translation | owner's exemption |
| Parent-managed accounts | owner's exemption |
| macOS app, iPad app, Wear OS and Apple Watch | owner's exemption |
| Communities | owner's exemption |
| Payments, WhatsApp Business (catalogues, business profiles, automated replies) | owner's exemption |
| Languages: 60 on Android | English, German and Portuguese (0.13.0), picked in the settings or taken from the phone |
