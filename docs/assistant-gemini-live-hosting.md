# Assistant: Gemini Live vs. the classic voice plate (investigation notes)

Status: **parked**. We chose to force the classic voice plate instead (see end). These
notes capture the Gemini Live hosting path so it can be picked up later.

## The problem that started this

Opening the custom car assistant with the Google-app copy
`com.google.android.googlequicksearchbox.morphe` (ReVanced/Morphe "Gemini microG"
patches, running on microG-RE `app.revanced.android.gms`) said **"oops, something went
wrong."**

Root cause of the "oops": the patched Google app had **never completed its first-run
setup / account access** for the microG-RE account. Every voice request to Google's S3
speech service came back `PERMISSION_DENIED: Permission denied on the service`
(`iadn` / `S3ResponseObserver#onError` / `ErrorRenderer`). It was **not** a wrong
identity header or a stale OAuth token:

- The Morphe patches already make the S3 request carry the stock identity. The request
  builder (`ejaf.call` in the Google app) recognizes the `.morphe` package as itself and
  sends `X-Android-Package = com.google.android.googlequicksearchbox`, the matching
  `X-Android-Cert`, and the AGSA `X-Goog-Api-Key`.
- GmsCore (`org.microg.gms.common.PackageSpoofUtils` + `AuthManager`) issues valid
  `auth/assistant` tokens under the spoofed stock identity. Forcing a fresh token (temp
  hook that skipped the stored one) still got `PERMISSION_DENIED` — so the token was never
  the problem.

**Fix for the "oops": complete the Gemini first-run setup once** (Gemini Morphe launcher
`com.google.android.apps.bard.morphe` → "Account access for Gemini" → grant GET_ACCOUNTS
and the microG `app.revanced.gms.EXTENDED_ACCESS`, finish OOBE, send one chat). After
that, no more `PERMISSION_DENIED`.

## What finishing setup changed (the second problem)

Same installed build, two runs, only the account/OOBE state differed:

| | before setup | after setup |
|---|---|---|
| S3 `PERMISSION_DENIED` | 17 | 0 |
| Gemini Live active (`enableLiveOnAap`, `Ma-Robin-Chat-Live`, `gemini micboost`) | no | yes |
| launches `...voice.robin.main.MainActivity` | no | yes (6×) |

So completing setup both fixed auth **and** flipped the app into **Gemini Live**.

- **Classic Google Assistant** renders a small projected **voice plate** via the Android
  Auto projection protocol. Our app hosts that plate (`ProjectionHost` → `SurfaceView`).
  This is what stock Google (17.82.15) and the pre-setup morphe app used — it works.
- **Gemini Live** does not use the plate. It opens Gemini's full conversation activity
  `com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity` on
  the main display. It takes focus, so our `AssistantActivity` hits `onStop()` / `onEnded()`
  → `finish()` — "Gemini introduces himself, then it closes."

This is **not a version difference** (stock 17.82.15 vs morphe 17.82.19, both classic vs
Live by configuration). The Morphe `Enable assistant overlay` patch force-enables the
Gemini overlay; microG can't serve the account Phenotype flags that would otherwise gate
it, so the patch takes the force-enabled branch.

## Gemini Live hosting — feasibility (CONFIRMED)

`robin.main.MainActivity` manifest: `exported=false`, `launchMode=1` (singleTop),
`taskAffinity=""`, resizeable. It is a normal phone activity, **not** an AA-projected car
app, so `ProjectionHost` (AA projection protocol) cannot render it.

Hosting approach that works: put it on a **secondary display we own** and show that
display's surface in a car pane.

Probe (root): created a simulated display via
`settings put global overlay_display_devices "1280x720/213"`, then
`su -c 'am start --display 2 -n <robin MainActivity>'`. Logs confirmed it relocated and
rendered on display 2: `move to vdisplayTask ... robin MainActivity`, `ROBIN_STARTUP end`,
`Ma-Robin-Chat-Live: Checking if Live session should be started`,
`VRI[MainActivity]: performTraversals`. So **a non-exported Gemini activity can render on
a display we control, with root.**

### Sketch of the hosting build (if resumed)

1. A car pane with a `SurfaceView`; create a `VirtualDisplay` (DisplayManager) backed by
   its `Surface`, sized to the pane.
2. Put `robin.main.MainActivity` on that display. It's `exported=false`, so either:
   - root `am start --display <id>` / move the task, or
   - hook the Google app's `startActivity` in `aahook` and inject
     `ActivityOptions.setLaunchDisplayId(<id>)`. The display id must cross processes — pass
     it from our app via the existing content-provider bridge (see `AssistantBridge`
     `OUR_SESSION` call, like the mic/media/session bridges).
   - Mind the persistent singleTop instance: it survives on display 0; may need a
     force-stop / fresh task so it lands on our display.
3. Forward touch/input to the virtual display (see `CarProjectionActivity` input
   forwarding for the pattern used with AA projection; a VirtualDisplay needs its own
   input routing).
4. Lifecycle: end our session / tear down the display when Gemini's session ends; don't
   let robin on display 0 steal focus (the current `onStop`/`onEnded` → `finish()` in
   `AssistantActivity`).

### Open risks for the hosting path

- VirtualDisplay created by an ordinary app is private; launching another app's activity
  onto it generally needs the display to be public or system privilege. We have root, so a
  system-owned/overlay display or relaxing the check is the likely route — not yet proven
  beyond the `overlay_display_devices` probe.
- Input routing to the VirtualDisplay (the overlay probe showed
  `Focused display #2 does not have a focused window` until it drew).
- Gemini Live is a phone-shaped full chat UI, not a glanceable driving bar.

## Attempt: force the classic voice plate (hit an audio wall)

Implemented in `aahook/AssistantBridge.java`:
- `forceClassicPlate()`: hooks `alnq.f()` (the `enableLiveOnAap` gate) to return false during
  our session, gated by `ours()`. Result: the projected voice plate draws and
  `robin.main.MainActivity` no longer launches. Works. Obfuscated class, version-pinned.
- Mic provider lookup: Gemini Live's audio path (`fnpu.createAudioUriStream`) first calls
  `PackageManager.resolveContentProvider(gearhead mic authority)` and aborts with "content
  provider not found" when no real AA is installed, before the `ContentResolver.open*` the
  reroute hooks. Added a hook on `ApplicationPackageManager.resolveContentProvider` to point
  that lookup at our provider during our session, so it proceeds to the open (which
  `listenThroughOurMicrophone` then redirects). Result: the mic URI opens
  (`createAudioUriStream returning AudioPfdStream`).

**But the session still dies ~0.17s in and the activity closes** (the car launcher
`com.dudu.autoui` then slides back in front via our `onStop()`→`finish()`, which is a
symptom, not the cause). Root cause, from comparing runs:

- Gemini Live run: `Opening mic directly with audio library` present, **no** `AudioPfdStream`
  — the app captures the mic directly, single path, and it works (user heard Gemini speak).
  The `MODIFY_AUDIO_ROUTING` / "cannot register the focus policy" denials are present here too
  and are non-fatal.
- Classic-forced run: **both** `Opening mic directly` **and** `AudioPfdStream` (our car URI
  stream). Two concurrent mic captures (our provider's `AudioRecord` + the app's direct
  capture) conflict; the app tears the session down (`result stopped, processed N bytes`,
  `AudioPfdStream closed intentionally`, `abandonAudioFocus`).

So forcing the classic plate reverts the UI but not the audio model: the post-Gemini app no
longer uses the pure Android-Auto "car provides the mic over a URI" model our mic provider
(`AssistantMicProvider`) was built for — it also opens the device mic directly, and the two
collide. The denials are a red herring (Live has them and works).

### Open options from here

1. **Host Gemini Live after all** (see the hosting section above). Its audio works cleanly
   (single direct capture); only the screen needs a home in the car UI. More robust.
2. **Make the classic path use a single mic source**: stop our provider opening its own
   `AudioRecord` and let the app's direct capture be the only one (then the URI stream is
   moot), or suppress the app's direct open so only our URI stream feeds it. Both are
   speculative and fight the newer pipeline.

Separately (still wanted): auto-trigger the Gemini first-run setup when detected as not done,
to avoid the confusing silent failure recurring.
