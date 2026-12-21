# Troubleshooting

## Extension Does Not Appear in JK Media Player
- Confirm the extension APK is installed and not force-stopped or disabled by Android battery optimization.
- Reopen **Settings → Extensions** in JK Music or JK Videos to refresh installed extensions.

## Online Songs Skip or Fail on Mobile Data (5G / 4G)
- Make sure both **JK Media Player** and **JKM Online Music** are updated to the latest release (includes Cloudflare DNS-over-HTTPS `1.1.1.1`, IPv4-first resolution, and localhost stream proxy).
- Check that no VPN or private DNS filter is blocking streaming endpoints.

## Cannot Open `http://jkmedia.local:8080` in Browser
- Ensure your phone and desktop/browser are connected to the **same local Wi-Fi network** (disable AP isolation on your router if enabled).
- If your device or OS does not resolve `.local` mDNS hostnames, use the direct local IP URL (e.g., `http://192.168.x.x:8080`) shown in **Settings → Media Server**.
- Allow unrestricted battery usage for **JK Media Server** so Android does not sleep the background HTTP server.

## Video Has No Audio or Subtitles in Web UI
- Use the **Audio** and **CC (Subtitles)** menus in the bottom-right corner of the web video player.
- Unsupported browser audio codecs (AC3, E-AC3, DTS) automatically switch to Live fMP4 Remux mode.
- Text-based embedded subtitles (SRT, ASS/SSA, WebVTT, `mov_text`) and external `.srt`/`.vtt` files are supported; image-based bitmap tracks (PGS/VobSub) are skipped automatically.
