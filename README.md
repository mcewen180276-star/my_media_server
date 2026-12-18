# My Media Server V1 · Android
Native Java Android app. Package `com.mike.mymediaserver`; version 1.0 / versionCode 1. No paid SDKs or runtime third-party libraries.

## Build using GitHub
1. Create a GitHub repository (private recommended).
2. Extract this ZIP and upload **the contents** of the MyMediaServer folder, including `.github/workflows/build.yml`. The root of the repo must contain settings.gradle, build.gradle, app, tests, and .github.
3. In Actions, select **Build Android APK** → Run workflow. It also runs on pushes to main/master.
4. Download the MyMediaServer-V1-APK artifact. Extract the downloaded artifact ZIP and install the APK on the phone. Allow install from your browser/file manager if prompted.

### Permanent signing: do this before installing your long-term APK
The workflow builds a test/debug APK automatically when no signing secrets are set. Its signing key is temporary and future test builds may not install over it. To preserve app data across upgrades, create a permanent private signing key once:
- On a computer with Java JDK, Git Bash/Linux/macOS and openssl, run `bash signing/create-signing-key.sh`. It creates the key and two secret text files in your HOME folder outside the project.
- Open your repository → Settings → Secrets and variables → Actions → New repository secret. Name the secrets `MEDIA_SIGNING_KEY` and `MEDIA_KEY_PASSWORD`; paste the contents of their matching text files. Never commit the signing key or the secret text files. Keep a private backup.
- Run the workflow again. The artifact will contain MyMediaServer-V1.apk (not TEST).
- Keep the same repository, secrets, key alias and applicationId for every future upgrade, and increment versionCode. A test APK must be uninstalled once before switching to the permanent APK (its selected folders/settings will be lost).

## Use
- Join the same trusted Wi-Fi as your television (not a guest network or mobile data).
- Open My Media Server, grant notification permission if requested, tap Add folder and choose a local folder. Add more if desired. Android restricts selecting certain roots, e.g. shared storage root and the Downloads root; choose subfolders.
- Tap Start server. A persistent notification shows the server, with a Stop action. Wait for files to index and for the discovery indicator.
- Samsung: look in Sources, Connected Devices or the TV media player. LG: look in Media Player, Smart Share or Photo & Video. Menu names and DLNA support vary by TV model/firmware.
- Select My Media Server, then Videos, Music or Photos. Start with H.264/AAC MP4, MP3 or JPEG.
- If TV discovery fails, enter the displayed HTTP address in a browser on the TV (if supported), laptop, tablet or phone. Browser playback depends on its supported formats.
- Rescan after adding files. Remove a folder to stop sharing immediately; restart to share remaining folders.
- Stop when finished. The server keeps CPU/Wi-Fi locks while enabled, uses battery and is not started automatically at boot. If Android/Samsung stops it while the screen is off, consider Settings → Apps → My Media Server → Battery → Unrestricted. Restart if Wi-Fi changes.

## Network and privacy
- IPv4 Wi-Fi only, binds to Wi-Fi address (default port 8192, alternate port if busy).
- SSDP multicast on UDP 1900 with alive/byebye announcements and M-SEARCH replies. HTTP access and discovery replies restricted to the same IPv4 subnet.
- No Internet/cloud relay, uploads, remote access, file deletion, directory traversal or writable API. The only content served is indexed media in explicitly selected folders, via opaque file IDs.
- DLNA normally uses unencrypted HTTP and no login. ANY device on the permitted Wi-Fi subnet can read the media while running. Use only a trusted network; don't port-forward or expose the server to the Internet. Browser Origin and Host checked. No claim of full security audit.
- Recent devices show IP, user-agent and last requested file, not guaranteed current playback. Counts refreshed periodically.
- Provider folders must expose file sizes and usually seekable file descriptors. Unknown-size files omitted; scan capped at 50,000 media entries. No DRM circumvention.

## Scope and testing
- UPnP MediaServer:1, ContentDirectory Browse (root, categories, metadata, pagination), ConnectionManager protocol listing, HTTP GET/HEAD, single byte ranges, MIME type handling, browser catalog. No transcoding, full UPnP event subscription, search, thumbnails or hotspot support in V1. A TV requiring additional UPnP actions or DLNA profiles may not discover or play everything. Not a certified DLNA product.
- The phone serves original files. TV hardware must support their formats and codecs.
- Host-side Java protocol tests: `bash tests/run.sh`. Tests cover ranges (including suffix and invalid), GET/HEAD, SOAP browse, browser listing, unknown ID and subnet restriction. GitHub Actions runs them before compiling APK. The environment where this source ZIP was created had no Android SDK/Gradle, so Android compilation, real Samsung/LG discovery, seek on TV, and screen-off streaming are not yet verified.
