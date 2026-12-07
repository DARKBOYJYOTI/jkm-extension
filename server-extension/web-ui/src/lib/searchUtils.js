// Exact port of JK Media Player Android search scoring & fuzzy matching logic
// (SearchScreen.kt for Music + VideoSearchScreen.kt for Videos)

export function normalizeSearchText(raw) {
  if (!raw) return '';
  return String(raw)
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9\p{L}\p{N}]+/gu, ' ')
    .trim();
}

export function splitArtistNames(raw) {
  if (!raw) return [];
  return String(raw)
    .split(/\s*(?:,|&|feat\.?|ft\.?|featuring|;|\/|\|)\s*/i)
    .map((s) => s.trim())
    .filter(Boolean);
}

function editDistance(a, b) {
  if (a === b) return 0;
  if (Math.abs(a.length - b.length) > 3) return 9999;
  let prev = new Array(b.length + 1);
  let cur = new Array(b.length + 1);
  for (let j = 0; j <= b.length; j++) prev[j] = j;
  for (let i = 1; i <= a.length; i++) {
    cur[0] = i;
    for (let j = 1; j <= b.length; j++) {
      const cost = a.charCodeAt(i - 1) === b.charCodeAt(j - 1) ? 0 : 1;
      cur[j] = Math.min(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost);
    }
    const tmp = prev;
    prev = cur;
    cur = tmp;
  }
  return prev[b.length];
}

function isSubsequenceWithinSpan(query, target) {
  let qi = 0;
  let first = -1;
  for (let i = 0; i < target.length; i++) {
    if (target[i] === query[qi]) {
      if (first < 0) first = i;
      qi++;
      if (qi === query.length) return i - first + 1 <= query.length * 3;
    }
  }
  return false;
}

/** 0 = no match, higher = better match. Both inputs must already be normalized. */
export function searchScore(query, target) {
  if (!query || !target) return 0;
  if (target === query) return 1000;
  if (target.startsWith(query)) return 850;
  const words = target.split(/\s+/);
  if (words.some((w) => w.startsWith(query))) return 760;
  if (target.includes(query)) return 660;
  const tokens = query.split(/\s+/).filter(Boolean);
  if (tokens.length > 1 && tokens.every((t) => target.includes(t))) return 560;
  const tolerance = query.length >= 7 ? 2 : query.length >= 4 ? 1 : 0;
  if (tolerance > 0) {
    if (words.some((w) => Math.abs(w.length - query.length) <= tolerance && editDistance(query, w) <= tolerance)) {
      return 480;
    }
    if (editDistance(query, target) <= tolerance) return 460;
  }
  if (query.length >= 3 && isSubsequenceWithinSpan(query, target)) return 300;
  return 0;
}

/** Exact port of VideoSearchScreen.kt fuzzyMatches */
export function videoFuzzyMatch(text, query) {
  const q = String(query || '').trim().toLowerCase();
  if (!q) return true;
  const target = String(text || '').toLowerCase();
  if (target.includes(q)) return true;
  const tokens = q.split(/\s+/).filter(Boolean);
  return tokens.every((t) => target.includes(t));
}
