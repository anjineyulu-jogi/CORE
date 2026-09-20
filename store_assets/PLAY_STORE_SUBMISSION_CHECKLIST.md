# Google Play Store Submission Guide & Checklist for CORE

This guide provides the exact answers, file paths, and instructions needed to successfully submit **CORE Document Reader** to the Google Play Console with zero rejections.

---

## 1. App Information & Store Listing

| Field | Value / Content | Notes |
| :--- | :--- | :--- |
| **App Name** | `CORE Document Reader` | Max 30 characters |
| **Short Description** | `Accessibility-first DOCX reader with 1:1 TalkBack audio-to-visual semantics.` | Max 80 characters |
| **Category** | `Productivity` (or `Tools`) | Primary category |
| **Tags** | `Document Reader`, `Accessibility`, `DOCX`, `Screen Reader`, `TalkBack` | Up to 5 tags |
| **Contact Email** | *(Your personal or developer email)* | Required by Google Play |
| **Privacy Policy URL** | `https://anjineyulu-jogi.github.io/CORE/` | Hosted live via GitHub Pages |

### Full Description (Copy-Paste Ready)
```text
CORE (Contextual Object Render Engine) is a modern, accessibility-first document reader engineered to provide guaranteed 1:1 visual-to-TalkBack semantic audio layouts for Word (.docx) documents.

What you see on screen is exactly what TalkBack reads into your ears.

CORE removes visual ambiguity, fragmented screen reader navigation, and clunky document viewers by providing strict semantic hierarchy, multi-level list announcements, and cell-by-cell interactive table navigation.

KEY FEATURES:

• Strict 1:1 TalkBack Semantics:
  Headings, paragraphs, bullet points, and tables are mapped with spatial accessibility landmarks and granular audio descriptions.

• Advanced DOCX Table Navigation:
  Navigate complex multi-column tables with merged cells (colSpan & rowSpan) using the dedicated Cell Inspector.

• Embedded Media & Image Support:
  Renders original high-resolution images bundled inside DOCX documents with accessibility alt-text.

• Hierarchical Lists & Numbering:
  Properly formats numbered outlines (1., 2., 3.) and nested bullet tiers (•, ◦, ▪).

• De-duplicated Document Library:
  Quickly access recently opened files. Your reading history is tracked cleanly without duplicate entries.

• 100% Offline & Private:
  All document parsing, formatting, and rendering occur strictly on your device. No cloud uploads, no tracking, no ads, and zero network permissions required.
```

---

## 2. Store Graphic Assets Checklist

All required graphical assets have been pre-rendered and placed in `store_assets/`:

- [x] **App Icon (512x512 PNG, 32-bit color, max 1024KB)**:
  - File: `store_assets/play_store_512.png`
- [x] **Feature Graphic (1024x500 PNG/JPEG, 24-bit color, no alpha, max 15MB)**:
  - File: `store_assets/feature_graphic_1024x500.png`
- [x] **Phone Screenshots (Min 2, 1080x2400 PNG)**:
  - `store_assets/screenshots/screenshot_1_home.png` (Home Screen & Benchmark Engine)
  - `store_assets/screenshots/screenshot_2_reader_table.png` (DOCX Reader & Table Cell Inspector)
  - `store_assets/screenshots/screenshot_3_library.png` (De-duplicated Document Library)
  - `store_assets/screenshots/screenshot_4_drawer.png` (Accessibility Navigation Drawer)

---

## 3. Data Safety Form Answers (Cheatsheet)

Because CORE is 100% offline with zero analytics, answer as follows:

1. **Does your app collect or share any user data?**
   - **Answer: NO.**
2. **Is all user data collected by your app encrypted in transit?**
   - N/A (No data collected).
3. **Do you provide a way for users to request data deletion?**
   - **Answer: YES.** (Users can delete document history directly within the Library tab via the trash icon, and all local app data is erased when uninstalled).

---

## 4. Content Rating Questionnaire

Navigate to **Policy and programs > Content rating** in Play Console:
1. **Category**: Select **Utility, Productivity, Communication, or Other**.
2. **Violence**: NO
3. **Sexuality / Adult Content**: NO
4. **Language (Profanity)**: NO
5. **Controlled Substances (Drugs/Alcohol/Tobacco)**: NO
6. **User Interaction**: NO (Does not allow users to interact or exchange text/voice messages).
7. **Physical Location Sharing**: NO
8. **Digital Purchases**: NO
*Result: Guaranteed PEGI 3 / Everyone (E) rating.*

---

## 5. Target Audience & Content Policy

1. **Target Age Group**: Select **18 and over** (or 13+).
2. **Could the store listing appeal to children?** Select **No**.
3. **Government Apps**: Select **No**.
4. **Financial Features**: Select **No**.
5. **Health & Medical**: Select **No**.

---

## 6. App Release & Upload Files

Navigate to **Testing > Closed testing** (or **Production**):

1. **App Bundle (.aab)**:
   - File: `app/build/outputs/bundle/release/app-release.aab`
   - Size: ~3.4 MB
   - Pre-signed with release key (`release-key.jks`).
2. **ProGuard / R8 De-obfuscation Mapping File**:
   - File: `app/build/outputs/mapping/release/mapping.txt`
   - Upload this to the Play Console under the release details so all future stack traces are automatically symbolicated into human-readable line numbers.

---

## 7. Activating Live Privacy Policy on GitHub Pages

To make the Privacy Policy URL active:
1. Open your repository on GitHub: `https://github.com/anjineyulu-jogi/CORE`
2. Go to **Settings > Pages**.
3. Under **Build and deployment > Branch**:
   - Select branch: `main`
   - Select folder: `/docs`
   - Click **Save**.
4. Within 1-2 minutes, your Privacy Policy will be live at:
   `https://anjineyulu-jogi.github.io/CORE/`

---

## 8. Closed Testing (14 Days / 20 Testers) Requirement

For individual developer accounts registered after November 2023:
1. Create a Closed Testing track in Play Console.
2. Under **Testers**, create an email list with 20+ testers (friends, colleagues, or community members).
3. Share the opt-in link provided by Play Console.
4. Keep the test running continuously for 14 days with active opt-in.
5. After 14 days, click **Apply for production access**.
