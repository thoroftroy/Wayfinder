# Wayfinder changelog

## v0.12.0

- **Privacy fix: a locked Safe folder could still show what is in it** (reported 1 January). If you left Wayfinder with a photo or video from the Safe folder open, it locked, but the next time the open viewer was still there: every name could be read and swiped through, and only the pictures were black. Locking now takes away everything that was being looked at, and nothing from the Safe folder is drawn while it is locked. After five minutes without use even the list can't be read any more, not just the files
- **The Safe folder locks when you leave it**: another tab, another app or the screen going off, and after files were moved into it
- The password box is ready to type in when it opens
- **A folder on your computer works like any other folder** (reported 29 December): copy, move, rename, delete, ZIP and unpack, sort, pictures or list, hidden files, select several, share and properties, also between the computer and the phone
- **Fixed: a crash in the background** after long or many file jobs. Wayfinder now ends its background work when Android's time limit is reached and says so, and no longer keeps the phone awake with nothing to do
- A problem on one screen no longer stops the files that are still waiting to be copied, and cancelling a waiting job leaves the running one alone
- On a computer, **Home, the Ripple folder and the whole disk are one tap away**, with the path you are in below them
- Opening a folder from the launcher closes a search that was still open, and Search is ready to type in
- **Every question and name box follows your look.** Many of them had stock purple buttons, and stayed light in the dark looks

## v0.11.0

- **Things in the Safe folder have all their options** (reported 24 December), in the list and while you look at them: Edit and Studio for photos, Edit for videos, Play in Memories, Share until it locks, Rename, Details, Copy out, Move out and Delete. Editing needs Memories 0.14.0, and the result goes back into the Safe folder: next to the original or in its place
- Show the Safe folder as pictures or as a list, sort it, and show only photos or videos
- Two things changing the Safe folder at the same moment can no longer undo each other's change to its list
- Locking the Safe folder also takes back the permission to edit
- Back closes an open menu again. On Android 13 and later it did nothing

## v0.10.0

- **Fixed: files in the Safe folder still showed up in other apps.** They were encrypted and deleted, but Android's media library kept their entries, so apps like Discord listed them with a black picture. The entries go too now, also those of files you hid earlier (open the Safe folder once)
- **The Safe folder's password isn't saved in Vault any more**, and autofill is kept away from it. If an earlier version saved it there, delete the "Wayfinder Safe folder" entry in Vault yourself
- Videos and music in the Safe folder play straight from the encrypted file, without waiting and without a readable copy on the phone
- An original is only deleted after its encrypted copy has been read back whole. Items have small pictures, and the Safe folder can't be captured in screenshots or seen in Recents
- **A notification for as long as the Safe folder is unlocked**, naming the apps you gave a file to. Swipe it away or tap Lock and it locks at once: those apps lose access and the notification goes
- **Share until it locks**: another app reads a shared file straight from the Safe folder, only while it is unlocked. Before, a readable copy was made for sharing
- The Launcher's floating button (0.15.0) can lock and unlock it
- Memories (0.13.0) can move photos and videos here
- **Search in Ripple folders**: the folder you are in and everything under it

## v0.9.5

- **Text files on a computer open in Scribble where they are**, not as a copy on the phone: edits are saved back to the computer. Other files open as before

## v0.9.4

- **Zooming and closing photos is easier.** Pinching works even when your first finger had already started to move the picture sideways, and a quick flick up or down closes it
- The seek bar always jumps to the right place, also right after a file opens
- Opening a file from the Safe folder names the file being decrypted

## v0.9.3

- Double-tap a word in any text box to select it, like everywhere else on the phone. Before, a double tap only moved the cursor

## v0.9.2

- **Recent files open.** Tapping a recent file on Home opens it in its app (a note in Scribble, a PDF in Pages and so on) instead of showing an empty folder
- **Share works.** Sharing one file sends it with its real type, so apps that only take single files (chat apps, mail) show up and can read it; several files are shared together typed by what they have in common
- **Previews everywhere.** Free up space, Recent files and the file picker show the actual picture or a frame of the video (with a play badge) instead of a generic icon

## v0.9.1

- **Folders on a computer or server say so.** Browsing a computer through Ripple, or a network server, shows a bright "On (name), not on this phone" tag at the top of the list, the same tag Memories and Scribble use, so it's never mistaken for phone storage
- Fixed a possible crash when a copy, move or network share started while the phone was busy: Android could close Wayfinder if the progress notification came up a moment late

## v0.9.0

- **Free up space.** Home › Storage › Free up space finds what is filling your phone: files of 100 MB or more, duplicates (only files that are the same byte for byte, with the oldest copy kept by Select extra copies), installer files left after installing apps, and downloads untouched for 90 days. Tick what you want gone and move it to Trash, where you can still put it back for 30 days

## v0.8.4

- Swiping through videos uses much less memory: only the video on screen is loaded and the ones beside it show a still picture

## v0.8.3

- Fixed the thin bright horizontal lines across the moving background: the strips of light were drawn overlapping by a pixel, so every strip edge showed. They now meet exactly and fade smoothly

## v0.8.2

- Rows that scroll sideways (chips, filters, tabs) now fade at the edge where there is more, show a small arrow you can tap, and nudge once when first shown, so it is clear there is more to scroll to

## v0.8.1

- The moving background holds still while Battery Saver is on, so it uses next to no power then. It still changes with what the app is doing

## v0.8.0

- The background compass swings to a heading of its own for each folder you open, its route races while files copy or move, and a tide shows the job's progress (or on Home, how full the storage is)
- The background answers your finger: a tap sends rings out and pops what it lands on, and dragging or scrolling leaves a wake and stirs the scene. Saving, adding, deleting and finishing things send a wave of colour through it, and an error gives a red shudder
- Folders open much faster: names, sizes and dates appear at once and item counts fill in a moment later, folders you have just been in show instantly, and the likeliest next folders are read ahead
- The animated background now has a picture of its own behind everything: a compass over a dotted route, as on a map. It is faint, so text stays easy to read
- Aqua changes far more through the day: a rose dawn, gold sunrise, turquoise morning, deep azure noon, warm afternoon, orange sunset, violet dusk and a real dark night with the moon shimmering through the water and glowing plankton. Now and then a cloud passes over and the light dims
- Super's space changes with the time of day too: a dark night with brighter stars, a rose dawn, teal morning, cobalt noon and a red and amber sunset
- Opening the app no longer sprays a burst of fast symbols across the background; celebrations are a gentle lift of a few symbols, and only for something you just did

## v0.7.0

- Previews of pictures on a computer appear much faster: up to four load at once, and ones you have scrolled past no longer hold up the ones on screen
- The background follows what you are doing: a hushed violet with locks in the Safe folder, arrows racing while files copy or move, a quieter scene in the Recycle bin, and on Home a warning amber and then red as your storage fills up

## v0.6.8

- Previews of pictures and videos in a computer's folders load much faster: a tiny preview first, then a sharper one, kept on the phone so they are never fetched twice

## v0.6.7

- The symbols drifting in the background are smaller and fainter so they no longer crowd text; selected segments and chips are readable in every look (including Super); the warning banner at the top has a solid backing so its text is easy to read

## v0.6.6

- The animated background is now drawn directly on the screen at full sharpness instead of a small picture stretched up, so it is smooth and no longer looks pixelated; the grain over it is much subtler, and long tab names (like Feedback) shrink to fit instead of being cut off
- Long-press selects a file or folder (in the Safe folder and on computer folders too) so you can pick many and move, save or delete them together
- A Sort button on the toolbar (name, date, size, type, either direction); folders now default to most recently changed first
- Files you save, move or download show up in Memories and other gallery apps straight away

## v0.6.5

- Safe folder: a photo or video you open now sits in the whole folder, so you can swipe to the others like any normal folder, and photos have an Edit button that opens them in the Memories editor

## v0.6.4

- Forgot the Safe folder password? After three wrong tries, the unlock screen offers to erase the Safe folder so you can set a new password

## v0.6.3

- Videos and photos open in Memories (Cinema has been merged into it), and a folder of videos opens as a whole folder to swipe through

## v0.6.2

- Wayfinder has your new icon: a tall ship sailing in front of a folder
- At night the animated background gets a stronger wash, so text stays easy to read on dark scenes

## v0.6.1

- Each app's animated scene now has its own drifting symbols (maths signs in Abacus, notes in Echo, arrows in Wayfinder and so on), and the scene is a little clearer while text stays easy to read
- Animated backgrounds reworked after your report: they are drawn at a higher resolution and smoothly at 24 frames a second without slowing the app down, and no longer show horizontal lines

## v0.6.0

- Photos and videos open with the rest of their folder to swipe through, for phone folders and for folders on your computers (Ripple), and Back returns to the folder
- Photos and videos in a computer folder show small previews as you scroll
- Every app window now has the animated scene behind it, in the app's own colour (for example orange water in Abacus, green in Pulse, purple in Scribble), following your Aqua, Bliss or Super look and the real sunrise and sunset. Motion Reduced shows a still picture and Off turns it off
- Help buttons (?) explain the more confusing settings

## v0.5.32

- The new Wayfinder icon: a tall ship in front of a folder, drawn by you
- Fixed a gap above the keyboard in screens with a bottom tab bar: the tab bar now steps aside while you type, so you can see what you are writing

## v0.5.31

- Sharing (Stop) and file jobs (Cancel) also show as a card on the Wonderdesk Launcher's floating button, when it is in use

## v0.5.30

- Fixed tapping a playing video never bringing the controls back

## v0.5.29

- Videos and music on a Ripple computer open straight in Cinema or Bliss Player without asking, and start playing before the file has downloaded

## v0.5.28

- Opening a big file from a Ripple computer no longer copies the whole thing to your phone first: it opens right in the viewer and is read as you watch, so videos start in seconds. Needs the newest Ripple too

## v0.5.27

- Category names on Home are no longer cut off

## v0.5.26

- New settings: open in a chosen folder instead of Home

## v0.5.25

- New sidebar in landscape and on tablets: storage, places, file types, bookmarks, network, safe folder and recycle bin are one tap away. Turn it off in Settings

## v0.5.24

- Text size and accent colour chosen in Control Room now apply here
- New Rotate with the phone switch in Settings. Rotates by default

## v0.5.23

- New browsing settings: show hidden files, grid or list, folders first, grid tile size and reverse sort order

## v0.5.22

- Loading screens now say what they are doing instead of showing a bare spinner
- Wording tidied so no sentence needs a dash

## v0.5.21

- Opening a Ripple file now shows live progress from the first byte with time left, instead of a spinner with no numbers
- Cancel in the progress card or the notification now stops the download at once, even on a stalled connection. A short file that ends early reports the cutoff instead of opening half a file

## v0.5.20

- Ripple file paths stay absolute on the phone side. Photos and other files in the Ripple folder open instead of reporting a relative path as missing
- Copy helper in the open failure dialog reworded. It now reads as two short sentences

## v0.5.19

- A failed file open now pops up with the real reason and one-tap copy, instead of preparing forever and going quiet

## v0.5.18

- Failed file opens now say why out loud instead of preparing forever and going quiet. The real reason shows as a message

## v0.5.17

- Ripple computers open straight into the shared Ripple folder (which always exists) instead of the whole computer

## v0.5.16

- Ripple computers appear automatically through the same-key link. No manual connecting step. If that link can't be used, the one-time system-picker grant is still there as a fallback
- Ripple browser's New folder starts with a name, avoids clashes, and opens the folder it just made

## v0.5.15

- Ripple computers connect through the system folder picker (Android doesn't let apps read another app's file provider directly, which is why the list came back empty): pick a computer once, Wayfinder remembers it and browses its files right here. Files stay on the computer, nothing downloads unless you tap “Save to phone”

## v0.5.14

- Network tab: Ripple computers now open right inside Wayfinder. Browse your PC's files with no downloading, files stay on the computer and stream straight into viewers; long-press a computer for options, "Save to phone" keeps an offline copy only when you ask

## v0.5.13

- Home Recent files is now a toggle (Settings) and sits below Places instead of at the very top
- Network tab: paired Ripple computers appear as shares. Open one in Ripple's file browser

## v0.5.12

- Wayfinder is a file picker for other apps and websites: when something asks for a file (Upload in a browser, Attach in a mail app, Open in an editor), choose Wayfinder to pick from your whole storage, including hidden files, with quick links to Downloads, Pictures and more
- Apps that ask where to save a file (Save as, Export) can use Wayfinder too: choose a folder, name the file and save
- Picking several files at once works, and only files of the type the app asked for are shown

## v0.5.11

- Recent files on Home: documents, downloads and other files changed in the last two weeks, newest first, one tap to open

## v0.5.10

- Rename many files at once: select them and choose “Rename all…”. Use a pattern with a number (Holiday ### gives Holiday 001, 002…) or find and replace, with a live preview of every new name. Extensions are kept
- Copy path (or paths) of the selected files from the menu

## v0.5.9

- Lighter on the battery: in the Super look the drifting sparkles settle after a few seconds without a touch (the next tap wakes them), so a screen you're reading no longer redraws 25 times a second

## v0.5.8

- Changing the look in Control Room now restyles this app's widgets straight away, with no refresh or restart

## v0.5.7

- Widgets: choose the title colour in each widget's settings (automatic, white, dark, Aqua blue, Super pink or gold), on top of the background looks

## v0.5.6

- The Safe folder works with Vault: tap “Use the password in Vault” to unlock with your fingerprint instead of typing, and new Safe passwords can be kept in Vault

## v0.5.5

- Widgets can now match your look: new Bliss blue and Super neon backgrounds, and “Match my Wonderdesk look” follows whatever Control Room is set to

## v0.5.4

- Fixes from a full round of stress testing on every screen

## v0.5.3

- The viewer follows your look: glass title bar and themed background instead of plain black, with PDF pages and text on glass panels
- Videos and music play with the suite's own glass controls (gel play button, ±10 s, scrubber, speed, loop, mute) instead of Android's stock player
- Swipe a photo up or down to close it; pinch zooms around your fingers
- Tap the tab you're already on to glide back to the top of its list
- Nothing required stays hidden: if Android is blocking something the app needs, a slim banner says what and takes you straight to the switch, and Settings › Permissions and access lists everything with its state

## v0.5.2

- Opening a folder slides in from the right and going back slides from the left; the loading spinner only appears if a folder is slow to read
- Viewer: double-tap zoom animates, panning stops at the photo's edges, and one-finger swipes go to the next photo
- Smoother everywhere: new screens, tabs and Settings ease in instead of snapping, and buttons, tabs, chips and switches give a light tap you can feel (following your phone's touch-feedback setting)
- Android's predictive back: the back gesture shows a live preview of where you're going
- New built-in viewer: photos (swipe between them, pinch and double-tap to zoom), video and music, text and code, and PDFs
- Photos, videos and documents in the Safe folder now open right inside Wayfinder, so they never leave it
- Files open in the built-in viewer when the matching Wonderdesk app isn't installed
- Fixed a crash in the Safe folder and network shares when the list changed while it was on screen
- Storage widget shrinks cleanly to small sizes
- Super look: tap sparkles now match Bliss Player: soft glowing sparks with trails, drifting rainbow colours and a faint aurora, instead of big solid circles

## v0.5.1

- Much faster and smoother: the app is now built optimised (the way Play Store apps are), so screens open quicker, scrolling is fluid and the APK is about a quarter of the size
- Screens and lists no longer decode pictures on the main thread, and skip redrawing parts that didn't change

## v0.5.0

- Fixed a crash when Wi-Fi sharing switched itself off
- Storage widget settings: pick any four shortcuts (Downloads, Camera, Pictures, Documents, Music, Movies, Safe folder, Network, Recycle bin, Internal storage) and the background
- Widget shortcuts now work when Wayfinder is already open
- Works properly in landscape: tabs move to a rail at the side so the content keeps its height, and screens that ran out of room now scroll
- If the app ever crashes it says so next time it opens and offers to send a report (only the error, app version and phone model, with file names and links removed). Turn on automatic sending in Control Room › Wonderdesk
- Lists can no longer crash when two items share a name

## v0.4.0

- The Safe folder has its own password, separate from your screen lock and fingerprint, with a hint, a way to change the password, and a way to erase everything
- Safe folder files use a new chunked format: huge files move in and out with real progress and can be cancelled straight away. Older Safe folders are upgraded automatically
- Copy, move, delete, compress, extract and Safe folder jobs run in the background with a progress notification, time left and a working Cancel button; they keep going when you leave the app
- Search can be stopped at any time
- New Storage widget with shortcuts to Downloads, Camera, Documents and the Safe folder
- Files changed a moment ago say “Just now” instead of “0 minutes ago”
- If the app ever crashes or freezes, a report goes to Control Room so it can be shared and fixed
- App icon art is larger and fills its tile without being cut off

## v0.3.1

- Network: browse Windows, Mac, Linux and NAS shares (SMB 2/3), with passwords stored encrypted
- Share this phone over Wi-Fi with a web page anyone can open in a browser (with uploads) and an FTP server for PCs and file managers. Optional password, read-only mode, and it stops by itself when idle
- Safe folder: move files into an encrypted folder that only opens with your fingerprint, face or screen lock
- USB drives and SD cards appear and disappear live, with an Eject shortcut
- Much faster: folders load in the background so scrolling never waits on the disk, categories come straight from Android's media index, search shows results as it finds them, and thumbnails load in parallel
- App icon redrawn so nothing is cut off: round icons fill the space, the rest sit on an Aqua tile
- Smoother and lighter on the battery: the window background no longer animates, tap effects sleep until you tap, and nothing ticks while the app is in the background
- Opening the app no longer waits on Control Room to read the suite look

## v0.3.0

- Full file manager with all files access
- Copy, move, recycle bin, search and ZIP tools
- Opens files in the matching Wonderdesk app
