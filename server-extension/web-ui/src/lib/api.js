const TOKEN_KEY = 'jk_media_server_token';
let memoryToken = '';

export function getStoredToken() {
  if (memoryToken) return memoryToken;
  try {
    const t = localStorage.getItem(TOKEN_KEY) || '';
    if (t) memoryToken = t;
    return t;
  } catch {
    return memoryToken;
  }
}

export function setStoredToken(token) {
  memoryToken = token || '';
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token);
    else localStorage.removeItem(TOKEN_KEY);
  } catch {}
}

export function detectDeviceName() {
  const ua = navigator.userAgent || '';
  const os = /Windows/i.test(ua)
    ? 'Windows'
    : /Macintosh|Mac OS/i.test(ua)
      ? 'macOS'
      : /Linux/i.test(ua) && !/Android/i.test(ua)
        ? 'Linux'
        : /Android/i.test(ua)
          ? 'Android'
          : /iPhone|iPad/i.test(ua)
            ? 'iOS'
            : 'Desktop';
  const browser = /Edg\//i.test(ua)
    ? 'Edge'
    : /Firefox/i.test(ua)
      ? 'Firefox'
      : /Chrome/i.test(ua)
        ? 'Chrome'
        : /Safari/i.test(ua)
          ? 'Safari'
          : 'Browser';
  return `${os} • ${browser}`;
}

export async function apiFetch(path, options = {}) {
  const token = getStoredToken();
  const headers = { ...(options.headers || {}) };
  if (token) headers['Authorization'] = `Bearer ${token}`;
  if (options.body && !headers['Content-Type']) {
    headers['Content-Type'] = 'application/json';
  }
  const controller = new AbortController();
  const timeoutMs = options.timeoutMs || 15000;
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  let res;
  try {
    res = await fetch(path, {
      ...options,
      headers,
      credentials: 'same-origin',
      signal: options.signal || controller.signal
    });
  } finally {
    clearTimeout(timer);
  }
  const text = await res.text();
  let data = {};
  try {
    data = text ? JSON.parse(text) : {};
  } catch {
    data = { raw: text };
  }
  if (!res.ok) {
    const err = new Error(data.error || `HTTP ${res.status}`);
    err.status = res.status;
    err.data = data;
    throw err;
  }
  return data;
}

export function mediaUrl(path) {
  // Rely on the HttpOnly SameSite=Strict session cookie (jkm_session) instead of
  // leaking the session token in image/media query URLs. That ensures copying an
  // album-art URL into an unauthenticated/Incognito tab always returns 401.
  return path;
}

export function fullStreamUrl(path) {
  // Explicit "Copy Stream URL for VLC / MPV" attaches the token only for external players.
  const token = getStoredToken();
  if (!token) return `${window.location.origin}${path}`;
  const sep = path.includes('?') ? '&' : '?';
  return `${window.location.origin}${path}${sep}token=${encodeURIComponent(token)}`;
}

export function formatTime(msOrSec, isSeconds = false) {
  const totalSec = Math.max(0, Math.floor(isSeconds ? msOrSec : (msOrSec || 0) / 1000));
  const h = Math.floor(totalSec / 3600);
  const m = Math.floor((totalSec % 3600) / 60);
  const s = totalSec % 60;
  if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  return `${m}:${String(s).padStart(2, '0')}`;
}

export function formatBytes(bytes) {
  if (!bytes || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB'];
  let v = bytes;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v.toFixed(v >= 100 || i === 0 ? 0 : 1)} ${units[i]}`;
}

export function resolutionBadge(w, h) {
  const maxDim = Math.max(w || 0, h || 0);
  if (maxDim >= 3800) return '4K';
  if (maxDim >= 2500) return '2K';
  if (maxDim >= 1900) return '1080p';
  if (maxDim >= 1200) return '720p';
  if (maxDim > 0) return `${Math.min(w, h)}p`;
  return '';
}
