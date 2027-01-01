# One-off setups

Optional extras that need a key or a sign-in.

## Google Drive sync (one-off setup)

Flicker signs in to Google with the "TV" sign-in (a code you type on your phone) and only asks to see files it makes itself in Drive (`drive.file` – a non-sensitive permission, so Google doesn't need to review the app; TV sign-in doesn't allow the hidden app-data folder).

1. Go to https://console.cloud.google.com and create a project (e.g. "Flicker").
2. **APIs & Services › Library**: search for **Google Drive API** and press **Enable**.
3. **APIs & Services › OAuth consent screen** (Google Auth Platform): choose **External**, app name **Flicker**, your email for support and developer contact. Under **Data access / Scopes**, add `.../auth/drive.file`. Then **Publish app** (to "In production") – in "Testing" Google signs devices out every 7 days.
4. **Credentials › Create credentials › OAuth client ID**, application type **TVs and Limited Input devices**, name it "Flicker TV". Copy the **Client ID** and **Client secret**.
5. On GitHub: **Settings › Secrets and variables › Actions › New repository secret** – add `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET`. (For builds on your PC, put `google_client_id=…` and `google_client_secret=…` lines in `keys.properties`.)
6. Push and make a release. Then on each device: Settings › ☁ Sync between houses › Sign in with Google.

Sign-in is kept on each device and never put in backups or copied between TVs.

## YouTube (one-off setup)

In the same Google Cloud project as Google Drive sync:

1. **APIs & Services › Library**: search for **YouTube Data API v3** and press **Enable**.
2. **APIs & Services › Credentials › Create credentials › API key**. Edit the key: under **API restrictions** pick **Restrict key › YouTube Data API v3**, and **Save**. Copy the key into a GitHub secret called `YOUTUBE_KEY` (or `youtube_key=…` in `keys.properties`). This is for searching.
3. **Google Auth Platform › Data access › Add or remove scopes**: add `.../auth/youtube` (seeing your subscriptions, and liking and subscribing from Flicker) and `.../auth/youtube.readonly`, then **Save**. It's a "sensitive" permission, so Google shows "Google hasn't verified this app" when you sign in – press **Advanced › Go to Flicker** (fine for your own family; up to 100 people can sign in like this).

Searches use about 100 of the project's 10,000 free daily units each (roughly 100 searches a day); playing videos uses next to none, and the subscriptions row uses about one unit per channel every few hours. Related videos in the player (▼) are a search too, done when you move down to them and remembered for that video; *Up next* and *Because you watched* do at most 15 searches a day on each device. A like or subscribe is 50 units.

To make the allowance go further:
- Flicker's main Search doesn't search YouTube as you type. It shows a **▶ Search YouTube for "…"** button instead.
- The same search within a few hours is answered from what was found last time, for free, even after Flicker restarts.
- YouTube › Library › Settings shows roughly how many searches are left today (going by this device's own use; every device shares the allowance). It starts again at midnight California time, about 8am in the UK.
- Once YouTube says the allowance is used up, Flicker stops asking until it starts again, and offers to search in the YouTube app instead (not on kids' profiles).
- **Explore** (YouTube's categories): a category's trending list costs 1 unit. Its *New this week*, *Most popular this month* and *Live now* rows are a search each, made only when you scroll down to them and then kept for most of a day. *From your channels* costs nothing.

## IMDb ratings (optional)

Films and series show their real rating – **IMDb 7.3** – instead of the provider's own numbers (which are often missing or a flat 10.0). Flicker finds each title on TMDB (your TMDB key), then asks OMDb for its IMDb rating; without an OMDb key it shows TMDB's score (★ 7.1) instead. Ratings are remembered for a month.

1. Go to **omdbapi.com › API Key**, choose **FREE (1,000 daily limit)**, enter your email, and click the link in the email to turn the key on.
2. Add it as a GitHub secret called `OMDB_KEY` (or `omdb_key=…` in `keys.properties`), and make a new release.

## Trakt (optional, one-off setup)

1. Sign in at trakt.tv, go to Settings › Your API Apps (trakt.tv/oauth/applications) and choose **New application**.
2. Name it Flicker and use `urn:ietf:wg:oauth:2.0:oob` as the redirect URI. Save it.
3. In GitHub, go to the repo › Settings › Secrets and variables › Actions. Add **TRAKT_CLIENT_ID** and **TRAKT_CLIENT_SECRET** from the app page.
4. After the next build, go to Settings › Trakt on the TV and enter the code at trakt.tv/activate.

Films and episodes you finish on grown-up profiles are logged, and films Trakt says you've seen count as watched in Flicker. Letterboxd has no public API, so it can't be added.
- **🎤 Say a channel** – say a channel's name or number into any 🎤 Say it button ("BBC One", "Sky Sports Main Event", "101") and Flicker goes straight to it. Anything else is searched for.
