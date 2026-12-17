# End-to-End Public Internet Deployment Guide (For Everyone to Use)

This guide covers all **4 layers** required to make **Becoming (`com.becoming.dashboard`)** live on the internet for anyone in the world—on **Web (iPhone/Android/Laptop browsers)**, **Direct Android APK Download**, **Google Play Store**, and **Multi-User Cloud Sync (Supabase)**.

---

## Phase 1: Immediate Public Download Website (Already Ready via GitHub Pages + Releases)
Anyone with an Android phone can install the app immediately without needing Google Play approval:
1. **Public Landing Page (`docs/index.html`)**:
   - Hosted free on GitHub Pages at: `https://pusalalaxmi41-ctrl.github.io/becoming-dashboard/`
   - Users tap **"Download Android App (.APK)"**, which downloads `BecomingDashboard.apk` directly from GitHub Releases over global CDN.
2. **Publishing Future Updates**:
   ```powershell
   .\gradlew.bat assembleRelease
   gh release create v1.0.1 "app\build\outputs\apk\release\app-release.apk#BecomingDashboard.apk" --title "Becoming v1.0.1"
   ```
   Because the landing page points to `/releases/latest/download/BecomingDashboard.apk`, every new GitHub Release automatically becomes the live download button!

---

## Phase 2: Deploy the Interactive Web App (PWA) for iPhone, Mac, Windows & Browser Users (Free on Vercel or Cloudflare Pages)
Your Expo web project at `C:\projects\becoming` builds into a static Progressive Web App (`dist/`) that works in **every browser** (iOS Safari "Add to Home Screen", Chrome, Edge, Desktop):

### Option A — 2-Minute Deploy on Vercel (Recommended, Free HTTPS + Global CDN)
1. Push `C:\projects\becoming` to a repo (or run Vercel CLI directly inside `C:\projects\becoming`):
   ```powershell
   cd C:\projects\becoming
   npx expo export --platform web
   npx vercel --prod
   ```
2. **Vercel Settings** (if connected via GitHub at `https://vercel.com/new`):
   - **Build Command**: `npx expo export --platform web`
   - **Output Directory**: `dist`
   - **SPA Rewrite Rule** (create `vercel.json` in `C:\projects\becoming`):
     ```json
     {
       "rewrites": [{ "source": "/(.*)", "destination": "/index.html" }]
     }
     ```
3. Result: You immediately get a live global HTTPS URL (e.g., `https://becoming-app.vercel.app`) + custom domain support (e.g., `app.yourdomain.com`) that iPhone and desktop users can install as a PWA!

---

## Phase 3: Multi-User Cloud Backend & Cross-Device Sync (Supabase — Free Tier Supports 50,000 Monthly Active Users)
Right now, the app works **100% offline** on every user's own phone. To let thousands of public users sign in (Email Magic Link / Google Sign-In) and sync across their phone and laptop privately:

1. **Create a Production Supabase Project**:
   - Go to `https://supabase.com/dashboard` → **New Project** (select region closest to users, e.g., Mumbai `ap-south-1`).
2. **Apply the Included Row-Level Security (RLS) Database Migration**:
   - Every table in [`supabase/migrations/20261206000001_personal_dashboard_sync.sql`](./supabase/migrations/20261206000001_personal_dashboard_sync.sql) is already multi-tenant (`owner_id uuid REFERENCES auth.users(id)`) with strict `auth.uid() = owner_id` RLS policies so **User A can never read or modify User B's data**!
   - Open Supabase Dashboard → **SQL Editor** → paste the contents of `supabase/migrations/20261206000001_personal_dashboard_sync.sql` → click **Run**.
3. **Enable User Authentication**:
   - In Supabase Dashboard → **Authentication → Providers**, enable **Email (OTP / Magic Link)** and/or **Google OAuth**.
4. **Compile the Public App With Your Publishable Supabase Keys**:
   - Copy **Project URL** and **anon (publishable) key** from **Supabase → Project Settings → API** (NEVER put the `service_role` secret key inside any mobile/web app!).
   - Build the release APK / AAB with:
     ```powershell
     .\gradlew.bat bundleRelease assembleRelease `
       -PSUPABASE_URL="https://YOUR_PROJECT_ID.supabase.co" `
       -PSUPABASE_ANON_KEY="YOUR_PUBLISHABLE_ANON_KEY"
     ```

---

## Phase 4: Publish to Google Play Store (So Anyone Can Search & Install Without Sideloading)
1. **Create a Google Play Developer Account** (`https://play.google.com/console`, one-time `$25` registration).
2. **Generate a Dedicated Production Upload Keystore** (keep backed up safely offline):
   ```powershell
   keytool -genkeypair -v -keystore becoming-upload.jks -alias upload -keyalg RSA -keysize 2048 -validity 10000
   ```
3. **Build the Signed Android App Bundle (`.aab`)**:
   - Google Play requires `.aab` targeting **Android 14 (`targetSdk = 34`, already configured in `app/build.gradle.kts`)**:
   ```powershell
   .\gradlew.bat bundleRelease
   ```
   - Output file: `app\build\outputs\bundle\release\app-release.aab`.
4. **Important Google Play Policy Checklist (AccessibilityService Disclosure)**:
   - Because `Becoming` includes an *optional* `AccessibilityService` for the 2-minute Instagram Reels / YouTube Shorts reminder:
     - **Option 4A (Fastest Play Store Approval)**: If publishing primarily as a Daily Planner + Focus Timer + Habit Tracker, remove the `<service android:name=".GuardianAccessibilityService" .../>` block in a Play-Store build flavor so the app requires **zero special Play Console declarations** and approves rapidly.
     - **Option 4B (Include Feed Reminder on Play Store)**: Keep the prominent in-app disclosure screen (`Enable feed reminders` with explicit `Continue offline / Later` skip button—already implemented!), host a public **Privacy Policy URL** on your GitHub Pages / Vercel site stating that Accessibility is optional, user-initiated, and never reads/transmits private messages or personal text, and complete the **AccessibilityService Declaration + 30-second demo video** in Google Play Console → **App Content**.
