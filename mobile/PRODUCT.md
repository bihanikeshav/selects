# Product

## Users

Photographers and travellers making a first pass through selected photos on their phone. The user explicitly chose a standalone app that imports and processes photos on the phone, rather than a desktop companion.

## Purpose

Carry Selects' local-first review workflow onto Android. Surface useful technical signals, keep originals untouched, and leave every decision with the person reviewing the photos.

## Visual direction

Photo-led and quiet, with the photos as the page. Follow the system theme: light and dark are both first-class, because people review outside during a trip and indoors later. Controls are monochrome (white on black in dark, black on white in light); green and red only for keeping and going, and a rare spot of logo yellow. Glass (blur, tint, hairline) only on the floating layer: the tab bar, the top bar once content scrolls under it, action bars, sheets and the viewer chrome; content stays solid. Type is Funnel Display for titles and Bricolage Grotesque for text and labels. Native Android behaviour (Back, predictive back, ripples, switches, sheets) stays. The full system is in DESIGN.md.

## Interaction principles

Support the whole accessible phone gallery, complete albums, and bulk selection in a native gallery app. Originals stay where they are; store URI references and compact analysis, and use Android's thumbnail cache for display. Explain full versus selected-photo access. Suggest groups using capture dates, album context, and embedded locations, then ask the person to confirm the split. Never invent locations. Offer whole-gallery cleanup review for exact duplicates, similar images, very low detail, and explicit rejects. Nothing is selected for deletion automatically. Protect kept photos and a representative of each duplicate group. Use Android's recoverable trash flow with final system confirmation. Show determinate scan and analysis progress with pause/resume. Preserve decisions and skip unchanged analysis.

## Limits

Do not present technical scores as aesthetic understanding. No decorative onboarding, account requirement, or desktop connection step. Cleanup flags are suggestions, not judgments about whether a photo matters. Location metadata is optional. A third-party gallery controls its own selection UI; the in-app album browser guarantees complete-album selection independently.
