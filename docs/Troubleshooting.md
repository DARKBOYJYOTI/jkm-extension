# Troubleshooting

### Extension does not appear in JK Music → Settings → Extensions
- Make sure both **JK Media Player** (extension-enabled build) and **JKM Extension** are installed.
- Tap the **Refresh** icon at the top right of **Settings → Extensions**.

### Search returns empty or playback shows "Could not resolve stream"
- Check your internet connection.
- Upstream YouTube endpoints periodically change signature/token rules. When that happens, updating `NewPipeExtractor` in `jkm-extension` fixes playback without needing to update JK Media Player itself.
