# NotifSense Mobile Walkthrough

This walkthrough shows the default user journey in the Android app.

## 1. Open App: Insights Dashboard
`docs/screenshots/01_insights.png`

What you see:
- Daily summary stats
- Focus score preview
- Weekly report entry point
- Bottom navigation (`Timeline`, `Insights`, `Apps`)

## 2. Timeline
Tap `Timeline` in bottom nav.

`docs/screenshots/02_timeline.png`

What you see:
- Reverse chronological decision history
- App package, decision label, confidence
- Safety/decision badges
- Tap rows for explainable detail view

## 3. App Intelligence
Tap `Apps` in bottom nav.

`docs/screenshots/03_apps.png`

What you see:
- Per-app notification volume
- Suppression rate and confidence
- Distraction level highlighting
- Entry point to per-app detailed insight

## 4. Settings
Tap `Settings` in top-right action.

`docs/screenshots/04_settings.png`

What you can configure:
- Temporal smoothing
- Run on boot
- LLM reasoning toggle (gated by backend/safety)
- Privacy mode
- AI mode and diagnostics
- Model install / quick import / remove

## 5. LLM Model Install Flow
From Settings:
1. Go to **LLM Model** section.
2. Tap **Install** and pick `.gguf` via system picker.
3. Or tap **Quick Import** after placing file in:
   - `/sdcard/Android/data/com.notifsense/files/Download/`
4. Enable **LLM reasoning** when backend + safety allow.

## 6. Safety Behavior (Expected)
If resources are constrained:
- LLM auto-skips
- HAR may be reduced
- App degrades to safer decision path
- Status reasons are visible in Settings
