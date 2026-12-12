# Selection v2: smarter Best, bursts, stories (design)

Source: research by an Opus 5.5 subagent, 2026-10-21, condensed. Fable's independent design will be merged in when it arrives.

## Diagnosis

The current pipeline ranks by AVA-style aesthetics (TOPIQ IAA) plus exposure and sharpness. AVA models learn photo-contest taste, which rewards insect macros, product shots and minimalism. Swapping in a better AVA model will not fix this. The products that work (Google Top Shot, Google Photos Stacks, Apple Photos, Aftershoot, Narrative Select, FilterPixel) are **people-first**: technical quality is judged on the subject, duplicates are grouped into stacks, the user overrides, and aesthetics is only a minor term.

## 1. Goodness per photo (all terms rank- or z-normalised within the trip)

```
g = sigmoid(1.0*zK + 0.5*zT' + 0.8*P*[has people] + b_role + pers) * (1 - U)^2
```

**K (keepability)**
- Interim: 0.6*rank(TOPIQ IAA) + 0.4*rank(zero-shot "memory value"). Memory value = mean sigmoid over positive prompts minus max over negative prompts.
- Phase 3: a student MLP on the SigLIP2 768-d embedding, 768 -> 256 (GELU, dropout 0.2) -> 1.
  - Trained on the desktop from a teacher ensemble: OneAlign, Aesthetic Predictor v2.5, TOPIQ, a PARA head, and an LMM pairwise judge on the owner's own trip pairs.
  - Training data: AVA, PARA, SPAQ/KonIQ and Photo Triage, plus the owner's library.
  - Multi-task loss: 0.4 aesthetic + 0.4 pairwise + 0.2 utility.
  - Ships as raw weights (~800 KB); a Kotlin matmul takes microseconds and needs no NPU.
  - Drop the TOPIQ IAA pass once K beats it on the evaluation.

**T' (technical, with artistic exceptions)**
- With faces: measured on the face crops (subject sharpness).
- No faces, low global blur, `p_art = max(p("intentional motion blur / long exposure"), p("silhouette"), p("dramatic low-key"))` > 0.5, and K in the top 40%: T' = max(T, 0.6).
- Exposure is never a positive term. It is only a penalty when clipping is above 25% and the shot is not artistic.

**U (utility / non-memory gate)**
- U = max over a SigLIP prompt bank: receipt, document, page of text, ticket, boarding pass, menu, sign or notice, information board, screenshot, photo of a screen, whiteboard, QR code, parking, close-up of an insect, product on a plain background, price tag, map, accidental floor or pocket photo.
- Calibrate the shift per prompt on the owner's labels. Use 3-5 phrasings per concept.

**b_role**

| Role | Bias |
|---|---|
| owner solo | +0.6 |
| owner with others | +0.7 |
| group (3+ known faces) | +0.5 |
| scene / landscape / city | 0 |
| food | -0.2 |
| friend solo | -0.3 in Best, excluded from owner stories |
| detail / object | -0.6 |

Biases are learned per kind later.

## 2. People score P

New model: MediaPipe Face Landmarker on face crops (box expanded 25%), with blendshapes and the head transform. It gives:
- mouthSmile, eyeBlink, eyeSquint, jawOpen, eyeLook*
- head pose
- blink vs laugh (laugh = squint + smile + jawOpen)

Optional: HSEmotion enet_b0 (AffectNet, valence; ONNX, ~16 MB). Keep Qualcomm face attributes as a second opinion on eyes. Sunglasses means unknown, not closed.

Per face:
```
eyes  = 1 - max(blinkL, blinkR)        (laughing or |yaw| > 45 deg: max(eyes, 0.7); sunglasses: 0.8)
expr  = 0.7*smile + 0.3*max(0, valence) (grimace: jawOpen > 0.5 with smile < 0.2 => -0.2)
sharp = Laplacian variance of the eye region / trip p75
gaze  = from eyeLook*, only if |yaw| < 30 deg
frame = 1 - 0.5*[cut by edge] - 0.3*[head cut]
q_f   = 0.30 eyes + 0.25 expr + 0.20 sharp + 0.10 gaze + 0.05 frontal + 0.10 frame
```

Weights:
- importance: owner 1.0, known person 0.7, other clustered person 0.4, stranger 0.05
- size: s = min(1, face area fraction / 0.015)

Per photo:
```
P = 0.7 * sum(i*s*q)/sum(i*s) + 0.3 * min(q over important faces)
```

Roles:
- **owner present:** an owner face with s >= 0.3
- **group:** 3 or more faces with s >= 0.3, or 2 or more including the owner
- **friend solo:** exactly one important non-owner face

## 3. Bursts (stacks) vs moments

**Burst:** the same shot attempted several times. Frames are **stacked, never rejected**. One pick is suggested; the owner flips through and chooses.

Membership uses complete linkage: a frame joins only if it is compatible with every member, or with the medoid and the previous frame. Two frames are compatible when all of these hold:
- **Time:** 8 s apart or less (20 s if both have faces and the same people), and the burst spans 45 s or less.
- **Similarity:** SigLIP cosine >= 0.93.
- **People:** the same set of important people (strangers ignored). If the face count differs, it is not a burst.
- **Composition:**
  - With faces: face boxes matched by identity, mean centre shift <= 0.08, size ratio 0.75-1.33, head pose change <= 20 deg, colour grid within tolerance.
  - Without faces: dHash <= 12, or colour grid within tolerance and cosine >= 0.95.
- **Camera:** same orientation, front vs back camera, focal ratio 0.8-1.25.
- **Tuning:** calibrate for burst precision >= 0.95. Merging two different shots is worse than missing a duplicate.

**Moment:** used for diversity only. Up to 5 minutes apart, cosine >= 0.85, within 150 m, people-set Jaccard >= 0.5.

**Rank within a burst** (Top Shot style, additive so the reason can be shown):
```
r = 1.0*P*[faces] + 0.6*sharp_subject + 0.4*zK + 0.3*zT + 0.2*colour/exposure + pers
```
- Without faces: sharpness 0.8, K 0.6, T 0.4.
- Each time the owner changes a pick, record "chosen beats each other frame" pairs and use them for pairwise logistic regression.
- Cold-start the weights from the Photo Triage pairs.
- Show badges: eyes open, smiling, sharpest.

## 4. Best of trip and stories: constrained submodular selection

**Pool:** one representative per burst, minus photos with U > 0.6.

**Budget:** k = round(N/12), capped at 1.5 times the number of moments. Never fill the budget with photos whose g is below the trip's p20.

**Objective:**
```
F(S) = sum g_i
     + l_cov * sum_j w_j * max_{i in S} K_ij                  (facility location)
     + l_fac * sum_facets psi_c * sqrt(sum_{i in S and c} g_i)  (concave over modular)
K_ij = 0.55*cos + 0.25*exp(-km/0.5) + 0.20*exp(-|dt|/2h), sparse top 30
w_j  = sqrt(g_j)
```
- Facets: location cluster, day, kind, location x kind, important person. Owner psi = 2x, friends = 0.7x.
- Start with l_cov = 0.5 and l_fac = 1.0.
- The sqrt is what kills "5 portraits from one spot": a second portrait from the same spot adds 0.41x the value of the first.

**Constraints:**
- At most 1 per burst and 2 per moment.
- At most max(2, ceil(0.3*quota)) per location x kind cell.

**Seeds first** (each must have g >= trip p40):
- every location cluster with 15+ photos
- the best owner photo at each location where the owner appears (up to 35% of k)
- one group shot per day
- one scene per location

**Solver:** lazy greedy, well under 1 s in Kotlin.

**Stories:**
- Eligible roles: owner solo, owner with others, group, scene. Food and detail together make up at most 10%. Friend solo is excluded unless the story is filtered to that person.
- At least 50% of the people photos must include the owner, when the trip has enough of them.
- Each day/place segment runs the same greedy with owner psi = 3 and opens with a hero shot.

## 5. Learning the owner's taste (on device)

**Features:** phi = SigLIP 768 dims plus about 20 handcrafted ones (K, T, P, U, eyes, smile, sharpness, face count, owner present, role, night, clipping).

**Pairs from the owner's actions:**

| Action | Pairs | Weight |
|---|---|---|
| Changes the pick in a stack | chosen beats each sibling | 1.0 |
| Favourites a photo | favourite beats a same-kind non-favourite | 1.5 |
| Removes a photo from Best | kept beats removed | 0.5 |
| Adds a photo to Best | added beats the lowest pick there | 1.0 |
| Deletes a photo | kept beats deleted | 0.7 |

**Model:**
- `s = K + dw*phi`, trained with L2-regularised pairwise logistic loss (lambda = 1). Fit nightly in Kotlin, which takes milliseconds.
- Applied as `pers = alpha * dw*phi`, with alpha = n/(n+50).
- Per-kind Beta-Bernoulli acceptance rates feed into b_role.
- Prototype feature: cos(x, mean of favourites) - cos(x, mean of rejects).
- Gate: promote a new dw only if it beats the current one on held-out recent decisions.
- Keep about 5% exploration slots.

## 6. Evaluation (before any change ships)

**Harness:** a desktop replay of the exported SQLite database, plus a parity test that the phone and the desktop give identical outputs.

**Owner labels**, from 4-6 trips of different styles (about 2-3 hours in total):
- (a) blind top-N picks per trip, graded 0-3
- (b) 300-500 "which would you keep?" swipes, sampled one third same burst, one third same moment, one third cross-kind
- (c) 300 burst pairs, labelled same shot / same moment / different
- (d) 300 photos, labelled memory vs information
- (e) for 2 trips, story photos marked "not mine"

**Metrics:**
- **Best:** P@k, R@k and NDCG@k. A pick counts as a hit if it is in the same burst as an owner pick.
- **Coverage:** locations covered, distinct locations among owner portraits, max picks per cell, owner share, utility leak (target 0).
- **Pairwise accuracy:** reported separately for same-burst, same-moment and cross-kind pairs.
- **Bursts:** precision >= 0.95; stack pick top-1 agreement with the owner.
- **Stories:** "not mine" rate.

**Rules:**
- Split by trip.
- Freeze 2 trips as a test set.
- Every scoring change reports old and new numbers.

## Phases

0. **Measurement:** harness, parity test, eval-mode labelling UI, metric script, baseline numbers.
1. **Quick wins with existing signals:** rank normalisation, U gate, roles from faces + is-me + tags, the burst redefinition with stacking, submodular Best with facets and seeds, artistic exceptions, interim K, friend-solo exclusion in stories.
2. **People:** MediaPipe Face Landmarker blendshapes + pose + gaze, eye-region sharpness, framing, the P score, the burst ranker with badges. Optional: HSEmotion.
3. **Student keepability head:** trained on the desktop, shipped as weights, then the TOPIQ IAA pass is dropped.
4. **Personalisation:** pair logging, the nightly dw fit, the held-out gate, per-kind biases.
5. **Optional:** on-device VLM rerank, memorability.

## Key references

- Google Top Shot: research.google/blog/top-shot-on-pixel-3
- Q-Align / OneAlign (ICML 2024): github.com/Q-Future/Q-Align
- Aesthetic Predictor v2.5 (SigLIP): pypi aesthetic-predictor-v2-5
- PARA (CVPR 2022)
- Photo Triage (Chang et al. 2016): pixl.cs.princeton.edu
- MediaPipe Face Landmarker: developers.google.com/edge/mediapipe/solutions/vision/face_landmarker
- HSEmotion: github.com/HSE-asavchenko/hsemotion-onnx
- Submodular summarisation: arXiv 2202.00132, arXiv 1511.02163
- Personalised aesthetics caveat (Goree et al., AAAI 2023)

## Merge with Fable's independent design (2026-10-21)

Both designs agree on the core: AVA-trained aesthetics is the wrong target. Each recommends:
- a decomposed, learned goodness score (Apple iOS 18 Vision is the precedent: overallScore built from aesthetic, failure and utility parts, plus an `isUtility` flag)
- a utility gate
- people scoring from MediaPipe blendshapes, Qualcomm face attributes and face-crop sharpness
- bursts gated by identity sets and layout, stacked rather than rejected
- set selection with place, day and role quotas
- two-tier taste learning
- an owner gold-set evaluation first

Fable's concrete additions and choices (adopted):
- **Aesthetic head training data:** PARA (31k consumer photos; aesthetic, quality, composition, "willingness to share"), AADB (10k, 11 attributes incl. motion blur), CADB (9.5k composition), and an AVA subset as a weak auxiliary. Validate on EVA (CC0, 4k). Multi-task heads with EMD loss, LayerNorm -> Linear(768, 512) -> GELU -> heads. Expected AVA SRCC 0.68-0.74 (not the goal); judge on PARA/AADB and the owner's gold set.
- **Library-relative percentiles** for every score.
- **G_i:**
  ```
  G_i = tanh(1.0*A + 0.4*C - 1.5*F - 2.0*U + 0.8*(P - 0.5)*has_faces + R + K + delta)
  F = max(0, 0.45 - t)*(1 - art)*(1 - face_sharp_ok)
  ```
  Kind biases: `K = clip(0.5*log((keep+1)/(reject+1)), -1, 1)`, so three rejected macros give about -0.7.
- **Face extras:**
  - facemap_3dmm (Qualcomm, 5.3 MB, 0.14 ms) for pose and 68 landmarks
  - the CavaFace pre-norm magnitude as a quality proxy
  - per-person z-scores for smile and eyes
  - Duchenne smile = smile * squint, which removes the eye penalty when laughing
  - talking = jawOpen * (1 - smile)
- **Per-face score:**
  ```
  f_j = sigmoid(-0.5 + 1.5 eyes + 1.0 smile + 0.5 duchenne - 0.7 talk + 0.5 frontal + 0.4 gaze + 1.0 sharp - 1.0 occl + 0.3 geom)
  P = sum(imp*f)/sum(imp)
  ```
- **Scene cluster vs moment:**
  - **Scene cluster:** gap <= 180 s, or PhotoTOC adaptive gaps; within 75 m; cosine >= 0.75 or 40% of faces matched.
  - **Moment:** within 10 s (45 s if strong); same orientation, focal length and camera; cosine >= 0.90; layout (a 4x4 pooled SigLIP patch-grid signature, cosine >= 0.85) or dHash <= 10; identical identity sets, same face count and mean box IoU >= 0.3.
  - **Fallback for layout:** DINOv2-small.
- **Selection:** fast greedy DPP MAP (Chen et al. 2018) with quality-diversity kernel `L = diag(e^{aG}) K diag(e^{aG})`, theta 0.7.
  - Kernel: `K = 0.5 cos + 0.2 same scene + 0.2 Jaccard(people) + 0.1 same kind`.
  - Run under a partition matroid (place x day quotas with a floor of 1).
  - Role floors: owner 15% spread over distinct scenes, group 10%, landscape/city 20%.
  - Caps: people 50%, food/detail 15%, at most 1 people moment and 2 total per scene cluster.
  - Unmet floors are repaired by swaps.
  - Benchmark evidence: MMR 0.21 vs learned submodular 1.13 (human = 1.0) on holiday albums.
- **Taste:**
  - Tier A: Bayesian logistic over ~25 features with the prior at the hand-set weights (Chapelle & Li 2011); pairwise for burst picks.
  - Tier B: ridge regression on the 768-d embedding, faded in by n/(n+100).
  - An optional 5-minute onboarding: 20 bursts and 30 singles.
- **Realistic ceiling:** humans agree on about 70% of within-series pairs, so target about 70% pairwise accuracy for burst picks.
- **Drop the TOPIQ IAA pass** once the head ships.

Decided order: Phase 1 (existing signals, in progress), then train the aesthetic head on the desktop, then MediaPipe blendshapes and facemap_3dmm for P, then taste learning, then the gold set and evaluation. The gold-set UI needs the owner.
