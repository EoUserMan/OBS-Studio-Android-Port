# OBS Android — YouTube metadata service

This Rust service keeps the Google OAuth client secret and YouTube refresh token off the Android APK. The app exchanges the one-time server auth code here, then sends the edited title, description and JPEG thumbnail before starting RTMP.

## Required Google Cloud setup

1. Enable **YouTube Data API v3** in the same Google Cloud project as the Android/Web OAuth clients.
2. Configure the OAuth consent screen and add the channel account as a test user while the app is in testing.
3. Use the existing Web OAuth client ID configured in `AccountsActivity.kt` as `GOOGLE_CLIENT_ID`.
4. Copy that same Web OAuth client's secret to `GOOGLE_CLIENT_SECRET`. Never put the secret in the Android project or GitHub source.
5. The OAuth authorization must include the YouTube scope requested by the app.

## Deploy on Render

1. In Render, create a Blueprint from this repository and select the `render.yaml` file.
2. Set `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` on the service. Render generates `SESSION_SECRET`.
3. Keep the persistent disk enabled: it stores refresh tokens in SQLite. The disk requires a paid Render instance; removing it means tokens can be lost on restart/redeploy.
4. After deployment, copy the service HTTPS URL into `YOUTUBE_BACKEND_URL` in `android/app/build.gradle`, replacing the placeholder host, then rebuild the APK.

## API

- `GET /health` — service health.
- `POST /oauth/exchange` — JSON `{"code":"..." }`; exchanges the one-time Google server auth code, validates the Google ID token, stores the refresh token, and returns a short-lived app session token.
- `POST /youtube/metadata` — Bearer session token plus multipart fields `title`, `description`, and `thumbnail` (JPEG, maximum 2 MB). Updates the first upcoming broadcast, or the active broadcast if no upcoming one exists, and uploads the thumbnail.

The service deliberately does not create a new YouTube broadcast. Create/schedule the event in YouTube Studio first; the app updates that event before it starts the RTMP connection. If no upcoming or active broadcast exists, the service returns an error and the app does not start the stream.

## Important

The Android UI and client code are integrated, but they cannot successfully sync until this service is deployed, the Google Cloud API/OAuth setup is complete, and the backend URL is configured in the Android build. A successful API response is required before the app proceeds to screen capture/RTMP.
