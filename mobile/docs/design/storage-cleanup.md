# Storage cleanup (design, research 2026-10-21)

Measured on the owner's own files (Z:/Ladakh/Photos, S24 Ultra output) with software encoders. The phone's hardware HEVC is about 20-40% less efficient. Benchmark script: scratchpad bench.py.

## Findings

- **Video is the biggest lever.**
  - Ladakh folder: 71 MP4s = 6.0 of 9.7 GB.
  - Source: 1080p60 HEVC at about 22-24 Mbps. Re-encoded at 6 Mbps it scores VMAF 96.8 (29% of the size); at 10 Mbps, VMAF 98.0 (47%).
  - Estimated savings on a 35k-photo library: about 50-60 GB. Everything else combined is about 25 GB.
- **S24U camera JPEGs are near-lossless** (luma quantisation table all 1s, roughly q99).
  - JPEG q90 keeps 33% of the size (SSIM 0.990); q93 keeps 41%.
  - In-place JPEG to JPEG keeps the name, URI and MIME type.
- **S24U HEICs carry an HDR gain map** (`hdrgm`) and are already about 1.8 MB: never recompress them.
- **One UI saves screenshots as JPG by default.**
  - From a PNG source, WebP q85 keeps 15-20%; from JPG, about 40-50%.
  - Downscale only when the long edge is over 2400 px.
- **WhatsApp images are already q75 at 1600 px:** leave them alone.
- **Burst as video is not worth it.**
  - On a real S24U burst, inter-frame HEVC is only about 15% smaller than intra-frame (sensor noise; consecutive-frame SSIM 0.58).
  - Keeping best + 1 and trashing the rest saves about 67%; also re-encoding the kept JPEGs to q92 brings it to about 87%.
- **Samsung marks bursts in the SEF trailer:** read the last 8 bytes for `SEFT`.
  - `Burst_Shot_Info` gives the group id; `BurstShot_Best_Photo_Info` gives the camera's best frame.
  - Burst frames are JPEG, named `YYYYMMDD_HHMMSS_NNN.jpg`.
  - This is exact grouping, used ahead of the visual heuristics.

## Safety rules

- **Location:** request `ACCESS_MEDIA_LOCATION` and always open with `MediaStore.setRequireOriginal(uri)`, or GPS is redacted in the bytes read and lost on rewrite.
- **Consent:**
  - `createWriteRequest` / `createTrashRequest`, chunked to 200-500 URIs.
  - Or ask once for MANAGE_MEDIA (`Settings.ACTION_REQUEST_MANAGE_MEDIA`, check `MediaStore.canManageMedia()`), so writes need no dialog.
- **Before replacing:** encode to cacheDir, then verify it decodes, the dimensions match, SSIM >= threshold, and it is at least 15% smaller.
- **Metadata:**
  - Copy EXIF incl. `DateTimeOriginal` and `OffsetTimeOriginal` (MediaStore's DATE_TAKEN is read-only and derived from them), XMP, and the Samsung SEF trailer, appended verbatim.
  - Screenshots have no EXIF: write `DateTimeOriginal` from the old DATE_TAKEN.
- **Container change:** insert a new row (same RELATIVE_PATH, IS_PENDING), write it, then trash the original. Show it as "pending reclaim" with a "Free now" button (`createDeleteRequest` on trashed items).
- **Undo:**
  - Container change: the system trash, for 30 days.
  - Same container: a 7-day private backup, capped (e.g. 5 GB), plus a per-file ledger.
- **Cloud backup:** a re-encoded file is new to Google Photos/OneDrive, so it gets duplicated in the cloud. Ask about backup in onboarding.
- **Never touch:** S24U HEICs, files owned by WhatsApp, `.nomedia` folders, pending or DRM items.
- **Encoders:** AVIF (no hardware AV1 encode on 8 Gen 3) and JPEG XL (no Android decoder) are both out.

## Junk detection (precision first)

**Tiers:**
- **A: safe to delete, one tap.**
  - Forwards received 2+ times (dHash <= 6 or cosine >= 0.95 across WhatsApp files on different dates).
  - Greetings without camera EXIF.
  - WhatsApp copies of camera originals.
  - Pocket/black shots.
  - Non-best burst frames.
- **B: review grid.** Memes, posters/flyers, chat/map screenshots older than 30 days, photos of screens, weak shots.
- **C: keep, but declutter.**
  - IDs, tickets, boarding passes, bills, medical reports, receipts. Never suggested for deletion.
  - Offer "Move to Pictures/Documents".
  - Tickets whose OCR date is more than 60 days past drop to Tier B, marked expired.

**Signals:**
- **Path/name:** `IMG-YYYYMMDD-WA####.jpg`, Telegram, Downloads.
- **No camera EXIF:** no Make/Model/FNumber.
- **WhatsApp sizes:** long edge 1600 or 4096.
- **SigLIP contrastive softmax** over a closed list that includes "real photo" anchors, 3-5 templates per class:
  - greetings (good morning with flowers, festival wishes, devotional, quotes)
  - memes, posters, flyers, menus
  - chat/map/payment screenshots, photos of screens
  - IDs, passports, tickets, boarding passes, bills, medical reports, bank statements
  - accidental floor/pocket/finger shots
  - anchors: people photo, travel landscape, food, selfie
- **Calibration:** calibrate per class on about 50 owner-labelled examples. Later, a linear probe on the 768-d embeddings from keep/delete decisions; pick thresholds for >= 98% precision in Tier A.
- **ML Kit text recognition** (only on candidates):
  - characters per megapixel and line count
  - keywords: good morning / suprabhat / shubh / UPI / Ref No / PNR / Aadhaar / PAN
- **ML Kit QR detection:** a QR code on a ticket-like image means Tier C.
- **Other:** age over 90 days; favourites and albums protect a photo.

## Friend-only photos

- **Candidate:** all detected faces belong to person P, with no owner, no other cluster, and no unclustered face over 2% of the frame.
- **Send:**
  - ACTION_SEND_MULTIPLE + ClipData + FLAG_GRANT_READ_URI_PERMISSION, targeted at com.whatsapp.
  - 30 per batch by default (the in-app picker allows 100; the share-intent cap is unverified).
- **Warning:** WhatsApp standard quality is 1600 px. Suggest HD, sending as a document, or Quick Share, so the full-quality copy survives before deleting.
- **Confirming it arrived:** cannot be checked automatically.
  - Ask "Did all 30 arrive?" per batch. Only confirmed batches become trash-eligible.
  - Trash, never delete outright, and keep a ledger ("sent to P on date").

## Storage dashboard

- Device free space from StorageStatsManager.
- Bar by category, with pending trash shown separately.
- Action cards sorted by GB per decision. Each shows count, GB, safety tier and "what you keep".
- Background re-encoding: WorkManager, charging only, foreground notification, thermal guard (`PowerManager.getCurrentThermalStatus`).
- "Recently cleaned" list with restore (`createTrashRequest(..., false)`).
- Verify on the device whether Samsung Gallery's own trash shows MediaStore-trashed items.

## Other ideas

- **Video re-encode** with Media3 Transformer: H.265, `c2.qti.hevc.encoder`, 1080p60 at 9-10 Mbps, 4K60 at 25-30 Mbps, HDR kept, metadata copied. Insert as a new item and trash the original.
- **Optional 4K to 1080p archive mode** for old, non-favourite clips.
- **Motion photo video stripping:** truncate at the `MotionPhoto_Data` trailer and set `Camera:MotionPhoto=0`. Measure how common motion photos are first (Ladakh has none).
- **RAW/DNG files** that have a JPEG/HEIC pair of the same timestamp.
- **HEIC+JPEG pairs** of the same shot.
- **Screen recordings.**

## Roadmap

| Phase | Items | Est. space back |
|---|---|---|
| **P0** | Dashboard by GB per decision; MANAGE_MEDIA + original-bytes plumbing; ledger; SEF burst keep-best; Tier A junk; RAW and HEIC+JPEG pairs | ~10 GB |
| **P1** | Camera JPEG to q92 in place; video re-encode MVP; "Free now" | ~65-75 GB |
| **P2** | OCR + QR + linear probe for tiers B/C; document declutter; screenshots to WebP; WhatsApp video junk | ~5-7 GB |
| **P3** | Friend-only send-then-trash; motion photo stripping; opt-in HEIC; 4K archive mode | ~5-20 GB |
| **Avoid** | Burst-as-video, HEIF sequences, AVIF/JXL, recompressing S24U HEICs or WhatsApp JPEGs, auto-deleting Tier C | - |

## Verify on the device

1. WhatsApp share-intent cap.
2. Whether the JPEG gain map survives `Bitmap.compress`.
3. Samsung trash visibility.
4. Hardware HEVC constant-quality support.
5. Whether Media3 copies metadata.
6. URI limit per consent request.
7. How common motion photos and RAW files are in the library.
