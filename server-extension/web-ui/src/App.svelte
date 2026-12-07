<script>
  import { onMount, onDestroy } from 'svelte';
  import {
    apiFetch,
    formatBytes,
    formatTime,
    mediaUrl,
    resolutionBadge,
    setStoredToken
  } from './lib/api.js';
  import PairingScreen from './lib/PairingScreen.svelte';
  import VideoPlayerModal from './lib/VideoPlayerModal.svelte';
  import MediaImage from './lib/MediaImage.svelte';
  import NowPlayingOverlay from './lib/NowPlayingOverlay.svelte';

  const THEME_KEY = 'jk_web_theme';
  const ANIM_KEY = 'jk_web_animations';
  const LIKED_KEY = 'jk_web_liked_tracks';
  const RECENT_KEY = 'jk_web_recent_tracks';

  let checkingAuth = $state(true);
  let authenticated = $state(false);
  let sessionInfo = $state(null);

  // Preferences
  let themeMode = $state('dark');
  let resolvedTheme = $state('dark');
  let animationsEnabled = $state(true);

  // Navigation
  let activeTab = $state('music'); // music | videos | settings
  let musicCollectionView = $state(null); // null (Home) | { title, tracks, isOnline? }
  let videoSubTab = $state('folders'); // folders | all
  let selectedVideoFolder = $state('');
  let searchQuery = $state('');

  // Local Library
  let summary = $state(null);
  let tracks = $state([]);
  let albums = $state([]);
  let artists = $state([]);
  let musicFolders = $state([]);
  let videos = $state([]);
  let videoFolders = $state([]);
  let devices = $state([]);
  let loadingData = $state(false);

  // User Local Collections (Liked & Recently Played)
  let likedTracks = $state([]);
  let recentlyPlayed = $state([]);

  // Online Music Extension (JKM Extension)
  let onlineAvailable = $state(false);
  let onlineExtensions = $state([]);
  let loadingOnlineHome = $state(false);
  let onlineQuickPicks = $state([]);
  let onlineMoodChips = $state([]);
  let onlineTrending = $state([]);
  let onlineAlbums = $state([]);
  let activeMood = $state(null);
  let moodTracks = $state([]);
  let loadingMood = $state(false);
  let loadingOnlineAlbum = $state(false);

  // Unified Online Search
  let onlineSearchTracks = $state([]);
  let searchingOnline = $state(false);
  let searchTimer = null;

  // Audio Player State
  let audioEl;
  let queue = $state([]);
  let currentIndex = $state(-1);
  let isPlaying = $state(false);
  let currentTime = $state(0);
  let duration = $state(0);
  let volume = $state(0.9);
  let muted = $state(false);
  let shuffle = $state(false);
  let repeatMode = $state('off'); // off | all | one
  let showNowPlaying = $state(false);
  let radioLoading = $state(false);
  let lastRadioSeedKey = '';

  // Video Player Modal
  let activeVideo = $state(null);

  const currentTrack = $derived(
    currentIndex >= 0 && currentIndex < queue.length ? queue[currentIndex] : null
  );

  const safeDuration = $derived(
    Number.isFinite(duration) && duration > 0 ? duration : (currentTrack?.durationMs || 0) / 1000
  );
  const audioSeekPct = $derived(
    safeDuration > 0 ? Math.min(100, Math.max(0, (currentTime / safeDuration) * 100)) : 0
  );
  const audioVolPct = $derived(muted ? 0 : Math.min(100, Math.max(0, volume * 100)));

  const likedIds = $derived(new Set(likedTracks.map((t) => String(t.id))));

  const topAlbums = $derived(
    [...albums].sort((a, b) => (b.trackCount || 0) - (a.trackCount || 0)).slice(0, 14)
  );
  const topArtists = $derived(
    [...artists].sort((a, b) => (b.trackCount || 0) - (a.trackCount || 0)).slice(0, 14)
  );

  const localSearchTracks = $derived.by(() => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return [];
    return tracks
      .filter(
        (t) =>
          t.title.toLowerCase().includes(q) ||
          t.artist.toLowerCase().includes(q) ||
          t.album.toLowerCase().includes(q)
      )
      .slice(0, 40);
  });

  const filteredVideos = $derived.by(() => {
    let list = videos;
    if (selectedVideoFolder) list = list.filter((v) => v.folder === selectedVideoFolder);
    const q = searchQuery.trim().toLowerCase();
    if (q) {
      list = list.filter(
        (v) => v.title.toLowerCase().includes(q) || v.folder.toLowerCase().includes(q)
      );
    }
    return list;
  });

  function loadStoredCollections() {
    try {
      likedTracks = JSON.parse(localStorage.getItem(LIKED_KEY) || '[]');
      recentlyPlayed = JSON.parse(localStorage.getItem(RECENT_KEY) || '[]');
    } catch {
      likedTracks = [];
      recentlyPlayed = [];
    }
  }

  function toggleLike(track) {
    if (!track) return;
    const key = String(track.id);
    if (likedIds.has(key)) {
      likedTracks = likedTracks.filter((t) => String(t.id) !== key);
    } else {
      likedTracks = [track, ...likedTracks.filter((t) => String(t.id) !== key)].slice(0, 300);
    }
    try { localStorage.setItem(LIKED_KEY, JSON.stringify(likedTracks)); } catch {}
  }

  function recordRecentlyPlayed(track) {
    if (!track) return;
    const key = String(track.id);
    recentlyPlayed = [track, ...recentlyPlayed.filter((t) => String(t.id) !== key)].slice(0, 60);
    try { localStorage.setItem(RECENT_KEY, JSON.stringify(recentlyPlayed)); } catch {}
  }

  function applyTheme(mode) {
    themeMode = mode;
    try { localStorage.setItem(THEME_KEY, mode); } catch {}
    const prefersDark = window.matchMedia?.('(prefers-color-scheme: dark)')?.matches ?? true;
    resolvedTheme = mode === 'system' ? (prefersDark ? 'dark' : 'light') : mode;
    document.documentElement.setAttribute('data-theme', resolvedTheme);
  }

  function applyAnimations(enabled) {
    animationsEnabled = enabled;
    try { localStorage.setItem(ANIM_KEY, enabled ? 'on' : 'off'); } catch {}
    document.documentElement.setAttribute('data-animations', enabled ? 'on' : 'off');
  }

  function artSrc(url) {
    if (!url) return '';
    if (url.startsWith('http://') || url.startsWith('https://')) return url;
    return mediaUrl(url);
  }

  async function checkSession() {
    checkingAuth = true;
    try {
      const s = await apiFetch('/api/v1/auth/session');
      if (s.authenticated) {
        sessionInfo = s;
        authenticated = true;
        await loadAllLibrary(false);
      } else {
        authenticated = false;
      }
    } catch {
      authenticated = false;
    } finally {
      checkingAuth = false;
    }
  }

  async function loadOnlineHome(nonce = 0) {
    loadingOnlineHome = true;
    try {
      const data = await apiFetch(`/api/v1/online/home?nonce=${nonce}`);
      onlineQuickPicks = data.quickPicks || [];
      onlineMoodChips = data.moodChips || [];
      onlineTrending = data.trending || [];
      onlineAlbums = data.albums || [];
    } catch {
    } finally {
      loadingOnlineHome = false;
    }
  }

  async function loadAllLibrary(forceRefresh = false) {
    loadingData = true;
    const qs = forceRefresh ? '?refresh=1' : '';
    try {
      const sum = await apiFetch(`/api/v1/library/summary${qs}`);
      summary = sum;
      if (!sum.musicEnabled && sum.videoEnabled) activeTab = 'videos';

      const calls = [];
      if (sum.musicEnabled) {
        calls.push(
          apiFetch(`/api/v1/music/tracks${qs}`).then((r) => (tracks = r.tracks || [])),
          apiFetch('/api/v1/music/albums').then((r) => (albums = r.albums || [])),
          apiFetch('/api/v1/music/artists').then((r) => (artists = r.artists || [])),
          apiFetch('/api/v1/music/folders').then((r) => (musicFolders = r.folders || [])),
          apiFetch('/api/v1/online/status').then((r) => {
            onlineAvailable = !!r.available;
            onlineExtensions = r.extensions || [];
            if (onlineAvailable && (!onlineQuickPicks.length || forceRefresh)) {
              loadOnlineHome(forceRefresh ? Math.floor(Math.random() * 999) : 0);
            }
          })
        );
      }
      if (sum.videoEnabled) {
        calls.push(
          apiFetch(`/api/v1/videos/list${qs}`).then((r) => (videos = r.videos || [])),
          apiFetch('/api/v1/videos/folders').then((r) => (videoFolders = r.folders || []))
        );
      }
      calls.push(apiFetch('/api/v1/devices').then((r) => (devices = r.devices || [])));
      await Promise.allSettled(calls);
    } catch (e) {
      if (e.status === 401) {
        authenticated = false;
        setStoredToken('');
      }
    } finally {
      loadingData = false;
    }
  }

  async function selectMood(chip) {
    if (activeMood?.params === chip.params) {
      activeMood = null;
      moodTracks = [];
      return;
    }
    activeMood = chip;
    loadingMood = true;
    try {
      const res = await apiFetch(`/api/v1/online/mood?params=${encodeURIComponent(chip.params)}`);
      moodTracks = res.tracks || [];
    } catch {
      moodTracks = [];
    } finally {
      loadingMood = false;
    }
  }

  async function openOnlineAlbum(alb) {
    loadingOnlineAlbum = true;
    musicCollectionView = {
      title: alb.title,
      subtitle: `${alb.artist}${alb.year ? ` • ${alb.year}` : ''}`,
      artUrl: alb.artworkUrl,
      isOnline: true,
      tracks: []
    };
    try {
      const res = await apiFetch(`/api/v1/online/album?id=${encodeURIComponent(alb.id)}`);
      musicCollectionView = { ...musicCollectionView, tracks: res.tracks || [] };
    } catch {
    } finally {
      loadingOnlineAlbum = false;
    }
  }

  function openLocalCollection(title, subtitle, list, artUrl = '') {
    musicCollectionView = { title, subtitle, artUrl, isOnline: false, tracks: list };
  }

  // Unified search: automatically queries Online extension when user types
  $effect(() => {
    const q = searchQuery.trim();
    clearTimeout(searchTimer);
    if (!q || !onlineAvailable || !authenticated) {
      onlineSearchTracks = [];
      searchingOnline = false;
      return;
    }
    searchingOnline = true;
    searchTimer = setTimeout(async () => {
      try {
        const res = await apiFetch(`/api/v1/online/search?q=${encodeURIComponent(q)}`);
        onlineSearchTracks = res.tracks || [];
      } catch {
        onlineSearchTracks = [];
      } finally {
        searchingOnline = false;
      }
    }, 350);
  });

  async function maybePopulateOnlineRadio(seedTrack) {
    if (!seedTrack?.isOnline || !seedTrack.authority || !seedTrack.trackKey) return;
    if (radioLoading) return;
    const seedKey = `${seedTrack.authority}|${seedTrack.trackKey}`;
    if (seedKey === lastRadioSeedKey && queue.length - currentIndex > 2) return;
    lastRadioSeedKey = seedKey;
    radioLoading = true;
    try {
      const res = await apiFetch(
        `/api/v1/online/related?authority=${encodeURIComponent(seedTrack.authority)}&key=${encodeURIComponent(seedTrack.trackKey)}`
      );
      const related = res.tracks || [];
      if (related.length) {
        const existingIds = new Set(queue.map((t) => String(t.id)));
        const fresh = related.filter((t) => !existingIds.has(String(t.id)));
        if (fresh.length) queue = [...queue, ...fresh];
      }
    } catch {
    } finally {
      radioLoading = false;
    }
  }

  function playOnlineTrackWithRadio(track) {
    if (!track) return;
    queue = [track];
    currentIndex = 0;
    lastRadioSeedKey = '';
    startCurrentTrack();
    maybePopulateOnlineRadio(track);
  }

  function playFromList(list, index) {
    if (!list || !list.length) return;
    queue = [...list];
    currentIndex = Math.max(0, Math.min(index, list.length - 1));
    startCurrentTrack();
    const active = queue[currentIndex];
    if (active?.isOnline && queue.length - currentIndex <= 2) {
      maybePopulateOnlineRadio(active);
    }
  }

  function addToQueue(track) {
    queue = [...queue, track];
    if (currentIndex === -1) {
      currentIndex = 0;
      startCurrentTrack();
    }
  }

  function startCurrentTrack() {
    const tr = queue[currentIndex];
    if (!tr || !audioEl) return;
    currentTime = 0;
    duration = (tr.durationMs || 0) / 1000;
    audioEl.src = mediaUrl(tr.streamUrl);
    audioEl.volume = muted ? 0 : volume;
    audioEl.play().catch(() => {});
    recordRecentlyPlayed(tr);
    updateMediaSession(tr);
    if (tr.isOnline && queue.length - currentIndex <= 2) {
      maybePopulateOnlineRadio(tr);
    }
  }

  function updateMediaSession(tr) {
    if (!('mediaSession' in navigator) || !tr) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: tr.title,
        artist: tr.artist,
        album: tr.album,
        artwork: tr.artUrl ? [{ src: artSrc(tr.artUrl), sizes: '512x512', type: 'image/jpeg' }] : []
      });
      navigator.mediaSession.setActionHandler('play', () => audioEl?.play());
      navigator.mediaSession.setActionHandler('pause', () => audioEl?.pause());
      navigator.mediaSession.setActionHandler('previoustrack', prevTrack);
      navigator.mediaSession.setActionHandler('nexttrack', nextTrack);
    } catch {}
  }

  function toggleAudioPlay() {
    if (!audioEl || !currentTrack) return;
    if (audioEl.paused) audioEl.play().catch(() => {});
    else audioEl.pause();
  }

  function seekAudio(sec) {
    if (audioEl) audioEl.currentTime = sec;
    currentTime = sec;
  }

  function nextTrack() {
    if (!queue.length) return;
    if (repeatMode === 'one') {
      seekAudio(0);
      audioEl?.play().catch(() => {});
      return;
    }
    if (shuffle && queue.length > 1) {
      let nextIdx = currentIndex;
      while (nextIdx === currentIndex) nextIdx = Math.floor(Math.random() * queue.length);
      currentIndex = nextIdx;
      startCurrentTrack();
      return;
    }
    if (currentIndex + 1 < queue.length) {
      currentIndex += 1;
      startCurrentTrack();
    } else if (repeatMode === 'all') {
      currentIndex = 0;
      startCurrentTrack();
    }
  }

  function prevTrack() {
    if (!queue.length) return;
    if (audioEl && audioEl.currentTime > 3) {
      seekAudio(0);
      return;
    }
    if (currentIndex > 0) {
      currentIndex -= 1;
      startCurrentTrack();
    } else if (repeatMode === 'all') {
      currentIndex = queue.length - 1;
      startCurrentTrack();
    }
  }

  function cycleRepeat() {
    repeatMode = repeatMode === 'off' ? 'all' : repeatMode === 'all' ? 'one' : 'off';
  }

  function openVideo(vid) {
    if (audioEl && !audioEl.paused) audioEl.pause();
    activeVideo = vid;
  }

  async function logout() {
    try { await apiFetch('/api/v1/auth/logout', { method: 'POST' }); } catch {}
    setStoredToken('');
    authenticated = false;
    sessionInfo = null;
    if (audioEl) audioEl.pause();
    activeVideo = null;
    showNowPlaying = false;
  }

  function handleGlobalKey(e) {
    if (!authenticated || activeVideo) return;
    if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return;
    if (e.key === ' ' && currentTrack) {
      e.preventDefault();
      toggleAudioPlay();
    } else if (e.key === 'ArrowRight' && currentTrack) {
      seekAudio(Math.min(safeDuration || 0, currentTime + 10));
    } else if (e.key === 'ArrowLeft' && currentTrack) {
      seekAudio(Math.max(0, currentTime - 10));
    } else if (e.key.toLowerCase() === 'm' && currentTrack && audioEl) {
      muted = !muted;
      audioEl.muted = muted;
    } else if (e.key === 'Escape') {
      showNowPlaying = false;
    }
  }

  onMount(() => {
    loadStoredCollections();
    try {
      applyTheme(localStorage.getItem(THEME_KEY) || 'dark');
      applyAnimations(localStorage.getItem(ANIM_KEY) !== 'off');
    } catch {
      applyTheme('dark');
      applyAnimations(true);
    }
    checkSession();
    window.addEventListener('keydown', handleGlobalKey);
  });

  onDestroy(() => {
    clearTimeout(searchTimer);
    window.removeEventListener('keydown', handleGlobalKey);
  });
</script>

<!-- Hidden persistent HTML5 Audio element -->
<audio
  bind:this={audioEl}
  onplay={() => (isPlaying = true)}
  onpause={() => (isPlaying = false)}
  ontimeupdate={() => (currentTime = audioEl?.currentTime || 0)}
  onloadedmetadata={() => {
    const d = audioEl?.duration;
    if (Number.isFinite(d) && d > 0) duration = d;
  }}
  onended={nextTrack}
></audio>

{#if checkingAuth}
  <div class="splash"><div class="spinner"></div></div>
{:else if !authenticated}
  <PairingScreen onPaired={() => checkSession()} />
{:else}
  <div class="shell">
    {#if currentTrack && resolvedTheme === 'dark'}
      <div class="ambient-bg" style="background-image: url('{artSrc(currentTrack.artUrl)}')"></div>
    {/if}

    <!-- Desktop Sidebar -->
    <aside class="sidebar">
      <div class="logo-row">
        <svg viewBox="0 0 64 64" width="32" height="32">
          <defs>
            <linearGradient id="navLogo" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0%" stop-color="#f43f5e" />
              <stop offset="100%" stop-color="#6366f1" />
            </linearGradient>
          </defs>
          <circle cx="32" cy="32" r="30" fill="url(#navLogo)" />
          <path d="M25 20 L46 32 L25 44 Z" fill="#fff" />
        </svg>
        <div>
          <div class="logo-title">JK Media</div>
          <div class="logo-sub">Music &amp; Videos</div>
        </div>
      </div>

      <nav class="nav-list">
        {#if summary?.musicEnabled !== false}
          <button
            class="nav-item music-nav"
            class:active={activeTab === 'music'}
            onclick={() => {
              activeTab = 'music';
              musicCollectionView = null;
              searchQuery = '';
              showNowPlaying = false;
            }}
          >
            <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M9 18V5l12-2v13" stroke-linecap="round" stroke-linejoin="round" />
              <circle cx="6" cy="18" r="3" />
              <circle cx="18" cy="16" r="3" />
            </svg>
            <span>JK Music</span>
            {#if summary}<em class="nav-count tabular">{summary.trackCount}</em>{/if}
          </button>
        {/if}

        {#if summary?.videoEnabled !== false}
          <button
            class="nav-item video-nav"
            class:active={activeTab === 'videos'}
            onclick={() => {
              activeTab = 'videos';
              selectedVideoFolder = '';
              searchQuery = '';
              showNowPlaying = false;
            }}
          >
            <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2">
              <rect x="2" y="4" width="20" height="16" rx="3" />
              <path d="M10 9l5 3-5 3V9z" fill="currentColor" stroke="none" />
            </svg>
            <span>JK Videos</span>
            {#if summary}<em class="nav-count tabular">{summary.videoCount}</em>{/if}
          </button>
        {/if}

        <button
          class="nav-item"
          class:active={activeTab === 'settings'}
          onclick={() => {
            activeTab = 'settings';
            showNowPlaying = false;
          }}
        >
          <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2">
            <circle cx="12" cy="12" r="3" />
            <path d="M19.4 15a1.65 1.65 0 00.33 1.82l.06.06a2 2 0 11-2.83 2.83l-.06-.06a1.65 1.65 0 00-1.82-.33 1.65 1.65 0 00-1 1.51V21a2 2 0 11-4 0v-.09A1.65 1.65 0 009 19.4a1.65 1.65 0 00-1.82.33l-.06.06a2 2 0 11-2.83-2.83l.06-.06a1.65 1.65 0 00.33-1.82 1.65 1.65 0 00-1.51-1H3a2 2 0 110-4h.09A1.65 1.65 0 004.6 9a1.65 1.65 0 00-.33-1.82l-.06-.06a2 2 0 112.83-2.83l.06.06a1.65 1.65 0 001.82.33H9a1.65 1.65 0 001-1.51V3a2 2 0 114 0v.09a1.65 1.65 0 001 1.51 1.65 1.65 0 001.82-.33l.06-.06a2 2 0 112.83 2.83l-.06.06a1.65 1.65 0 00-.33 1.82V9c.26.604.852.997 1.51 1H21a2 2 0 110 4h-.09a1.65 1.65 0 00-1.51 1z" />
          </svg>
          <span>Settings</span>
        </button>

        {#if summary?.musicEnabled !== false}
          <div class="nav-divider"></div>
          <div class="nav-sec-label">LIBRARY</div>
          <button
            class="nav-item sub"
            onclick={() => {
              activeTab = 'music';
              searchQuery = '';
              showNowPlaying = false;
              openLocalCollection('Liked Music', `${likedTracks.length} songs`, likedTracks);
            }}
          >
            <span class="music-txt">♥</span>
            <span>Liked Music</span>
            <em class="nav-count tabular">{likedTracks.length}</em>
          </button>
          <button
            class="nav-item sub"
            onclick={() => {
              activeTab = 'music';
              searchQuery = '';
              showNowPlaying = false;
              openLocalCollection('Recently Played', `${recentlyPlayed.length} songs`, recentlyPlayed);
            }}
          >
            <span>↺</span>
            <span>Recently Played</span>
            <em class="nav-count tabular">{recentlyPlayed.length}</em>
          </button>
          <button
            class="nav-item sub"
            onclick={() => {
              activeTab = 'music';
              searchQuery = '';
              showNowPlaying = false;
              openLocalCollection('All Local Songs', `${tracks.length} songs`, tracks);
            }}
          >
            <span>♪</span>
            <span>All Songs</span>
            <em class="nav-count tabular">{tracks.length}</em>
          </button>
        {/if}
      </nav>

      <div class="sidebar-footer">
        <div class="session-pill">
          <span class="live-dot"></span>
          <span class="session-name">{sessionInfo?.deviceName || 'Connected'}</span>
        </div>
        <button class="logout-btn" onclick={logout}>Sign out</button>
      </div>
    </aside>

    <!-- Main Workspace -->
    <main class="main">
      <header class="topbar">
        <div class="search-box">
          <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="2">
            <circle cx="11" cy="11" r="7" />
            <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
          </svg>
          <input
            type="text"
            placeholder={onlineAvailable
              ? 'Search local & online songs, albums, artists, videos…'
              : 'Search songs, albums, artists, videos…'}
            bind:value={searchQuery}
            onfocus={() => (showNowPlaying = false)}
          />
          {#if searchingOnline}<span class="mini-spin"></span>{/if}
          {#if searchQuery}
            <button class="clear-btn" aria-label="Clear search" onclick={() => (searchQuery = '')}>✕</button>
          {/if}
        </div>

        <button
          class="top-icon-btn"
          onclick={() => applyTheme(resolvedTheme === 'dark' ? 'light' : 'dark')}
          title="Toggle Dark / Light Mode"
          aria-label="Toggle theme"
        >
          {resolvedTheme === 'dark' ? '☀' : '☾'}
        </button>

        <button class="refresh-btn" onclick={() => loadAllLibrary(true)} disabled={loadingData}>
          {loadingData ? 'Syncing…' : 'Sync'}
        </button>
      </header>

      <div class="content">
        {#if searchQuery.trim()}
          <!-- UNIFIED SEARCH (Online 🌐 + Local Songs + Videos) -->
          <div class="view-animate search-results">
            {#if onlineAvailable}
              <section class="section">
                <div class="sec-head">
                  <h2><span class="globe-badge">🌐</span> Online Music</h2>
                  {#if searchingOnline}<span class="mini-spin"></span>{/if}
                </div>
                {#if onlineSearchTracks.length}
                  <div class="track-list">
                    {#each onlineSearchTracks as tr (tr.id)}
                      <div
                        class="track-row"
                        class:active={currentTrack?.id === tr.id}
                        role="button"
                        tabindex="0"
                        onclick={() => playOnlineTrackWithRadio(tr)}
                        onkeydown={(e) => e.key === 'Enter' && playOnlineTrackWithRadio(tr)}
                      >
                        <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                        <div class="tr-meta">
                          <div class="tr-title"><span class="globe-mini">🌐</span>{tr.title}</div>
                          <div class="tr-sub">{tr.artist} • {tr.album}</div>
                        </div>
                        {#if currentTrack?.id === tr.id && isPlaying}
                          <div class="eq-bars"><span></span><span></span><span></span></div>
                        {/if}
                        <span class="tr-dur tabular">{formatTime(tr.durationMs)}</span>
                        <button
                          class="tr-add"
                          aria-label="Add to queue"
                          onclick={(e) => { e.stopPropagation(); addToQueue(tr); }}
                        >+</button>
                      </div>
                    {/each}
                  </div>
                {:else if !searchingOnline}
                  <div class="empty-inline">No online songs matched "{searchQuery.trim()}".</div>
                {/if}
              </section>
            {/if}

            {#if localSearchTracks.length}
              <section class="section">
                <div class="sec-head"><h2>Local Songs ({localSearchTracks.length})</h2></div>
                <div class="track-list">
                  {#each localSearchTracks as tr, idx (tr.id)}
                    <div
                      class="track-row"
                      class:active={currentTrack?.id === tr.id}
                      role="button"
                      tabindex="0"
                      onclick={() => playFromList(localSearchTracks, idx)}
                      onkeydown={(e) => e.key === 'Enter' && playFromList(localSearchTracks, idx)}
                    >
                      <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                      <div class="tr-meta">
                        <div class="tr-title">{tr.title}</div>
                        <div class="tr-sub">{tr.artist} • {tr.album}</div>
                      </div>
                      {#if currentTrack?.id === tr.id && isPlaying}
                        <div class="eq-bars"><span></span><span></span><span></span></div>
                      {/if}
                      <span class="tr-dur tabular">{formatTime(tr.durationMs)}</span>
                      <button
                        class="tr-add"
                        aria-label="Add to queue"
                        onclick={(e) => { e.stopPropagation(); addToQueue(tr); }}
                      >+</button>
                    </div>
                  {/each}
                </div>
              </section>
            {/if}

            {#if filteredVideos.length}
              <section class="section">
                <div class="sec-head"><h2>Videos ({filteredVideos.length})</h2></div>
                <div class="video-grid">
                  {#each filteredVideos.slice(0, 12) as vid (vid.id)}
                    <button class="video-card" onclick={() => openVideo(vid)}>
                      <div class="thumb-wrap">
                        <MediaImage src={mediaUrl(vid.thumbUrl)} alt={vid.title} fallback="▶" />
                        <div class="thumb-play">▶</div>
                        <span class="dur-pill tabular">{formatTime(vid.durationMs)}</span>
                      </div>
                      <div class="vid-info">
                        <div class="card-title">{vid.title}</div>
                        <div class="card-sub">{vid.folder} • {formatBytes(vid.sizeBytes)}</div>
                      </div>
                    </button>
                  {/each}
                </div>
              </section>
            {/if}

            {#if !onlineSearchTracks.length && !localSearchTracks.length && !filteredVideos.length && !searchingOnline}
              <div class="empty-msg">No results found for "{searchQuery.trim()}".</div>
            {/if}
          </div>

        {:else if activeTab === 'music'}
          <div class="view-animate">
            {#if musicCollectionView}
              <!-- Collection / Album / Folder / Playlist Detail View -->
              <div class="col-header">
                <button class="ghost-btn" onclick={() => (musicCollectionView = null)}>← Back to JK Music</button>
                <div class="col-hero">
                  {#if musicCollectionView.artUrl}
                    <div class="col-cover">
                      <MediaImage src={artSrc(musicCollectionView.artUrl)} alt={musicCollectionView.title} />
                    </div>
                  {/if}
                  <div>
                    <div class="kicker">
                      {#if musicCollectionView.isOnline}🌐 ONLINE ALBUM{:else}PLAYLIST{/if}
                    </div>
                    <h1>{musicCollectionView.title}</h1>
                    <p class="hero-sub">{musicCollectionView.subtitle}</p>
                    {#if musicCollectionView.tracks.length}
                      <button
                        class="primary-btn music-bg mt-12"
                        onclick={() => playFromList(musicCollectionView.tracks, 0)}
                      >
                        ▶ Play All ({musicCollectionView.tracks.length})
                      </button>
                    {/if}
                  </div>
                </div>
              </div>

              {#if loadingOnlineAlbum}
                <div class="skeleton-rows">
                  {#each [1, 2, 3, 4, 5, 6] as _}<div class="sk-row"></div>{/each}
                </div>
              {:else if musicCollectionView.tracks.length}
                <div class="track-list">
                  {#each musicCollectionView.tracks as tr, idx (tr.id + '_' + idx)}
                    <div
                      class="track-row"
                      class:active={currentTrack?.id === tr.id}
                      role="button"
                      tabindex="0"
                      onclick={() => playFromList(musicCollectionView.tracks, idx)}
                      onkeydown={(e) => e.key === 'Enter' && playFromList(musicCollectionView.tracks, idx)}
                    >
                      <span class="tr-idx tabular">{idx + 1}</span>
                      <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                      <div class="tr-meta">
                        <div class="tr-title">
                          {#if tr.isOnline}<span class="globe-mini">🌐</span>{/if}
                          {tr.title}
                        </div>
                        <div class="tr-sub">{tr.artist}</div>
                      </div>
                      <div class="tr-album">{tr.album}</div>
                      <button
                        class="tr-like"
                        class:liked={likedIds.has(String(tr.id))}
                        aria-label="Like song"
                        onclick={(e) => { e.stopPropagation(); toggleLike(tr); }}
                      >
                        {likedIds.has(String(tr.id)) ? '♥' : '♡'}
                      </button>
                      <span class="tr-dur tabular">{formatTime(tr.durationMs)}</span>
                      <button
                        class="tr-add"
                        aria-label="Add to queue"
                        onclick={(e) => { e.stopPropagation(); addToQueue(tr); }}
                      >+</button>
                    </div>
                  {/each}
                </div>
              {:else}
                <div class="empty-msg">No songs in this collection yet.</div>
              {/if}

            {:else}
              <!-- UNIFIED JK MUSIC HOME (Moods, Quick Playlists, Quick Picks 🌐, Trending 🌐, Online Albums 🌐, Local Library) -->

              <!-- 1. Mood Chips Bar (Romance, Energize, Workout, Relax, Focus, Sad, Party...) -->
              {#if onlineAvailable}
                <div class="mood-bar">
                  <button
                    class="mood-chip"
                    class:active={!activeMood}
                    onclick={() => { activeMood = null; moodTracks = []; }}
                  >
                    All
                  </button>
                  {#if loadingOnlineHome && !onlineMoodChips.length}
                    {#each [1, 2, 3, 4, 5, 6] as _}<div class="sk-chip"></div>{/each}
                  {:else}
                    {#each onlineMoodChips as chip}
                      <button
                        class="mood-chip"
                        class:active={activeMood?.params === chip.params}
                        onclick={() => selectMood(chip)}
                      >
                        {chip.title}
                      </button>
                    {/each}
                  {/if}
                </div>
              {/if}

              {#if activeMood}
                <section class="section first">
                  <div class="sec-head">
                    <h2><span class="globe-badge">🌐</span> {activeMood.title} Mix</h2>
                    <button class="ghost-btn" onclick={() => { activeMood = null; moodTracks = []; }}>Back to All</button>
                  </div>
                  {#if loadingMood}
                    <div class="skeleton-rows">
                      {#each [1, 2, 3, 4, 5, 6] as _}<div class="sk-row"></div>{/each}
                    </div>
                  {:else if moodTracks.length}
                    <div class="qp-grid">
                      {#each moodTracks as tr (tr.id)}
                        <div
                          class="track-row"
                          class:active={currentTrack?.id === tr.id}
                          role="button"
                          tabindex="0"
                          onclick={() => playOnlineTrackWithRadio(tr)}
                          onkeydown={(e) => e.key === 'Enter' && playOnlineTrackWithRadio(tr)}
                        >
                          <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                          <div class="tr-meta">
                            <div class="tr-title"><span class="globe-mini">🌐</span>{tr.title}</div>
                            <div class="tr-sub">{tr.artist}</div>
                          </div>
                          {#if currentTrack?.id === tr.id && isPlaying}
                            <div class="eq-bars"><span></span><span></span><span></span></div>
                          {/if}
                          <button class="tr-add" aria-label="Add to queue" onclick={(e) => { e.stopPropagation(); addToQueue(tr); }}>+</button>
                        </div>
                      {/each}
                    </div>
                  {:else}
                    <div class="empty-msg">No tracks returned for {activeMood.title}.</div>
                  {/if}
                </section>
              {:else}
                <!-- 2. Quick Playlists (Liked, Recently Played, Recently Added, All Songs) -->
                <section class="section first">
                  <div class="sec-head"><h2>Quick Playlists</h2></div>
                  <div class="qp-playlist-row">
                    <button
                      class="quick-pl-card liked-grad"
                      onclick={() => openLocalCollection('Liked Music', `${likedTracks.length} songs`, likedTracks)}
                    >
                      <span class="qpl-icon">♥</span>
                      <div>
                        <div class="qpl-title">Liked Music</div>
                        <div class="qpl-sub tabular">{likedTracks.length} songs</div>
                      </div>
                    </button>
                    <button
                      class="quick-pl-card recent-grad"
                      onclick={() => openLocalCollection('Recently Played', `${recentlyPlayed.length} songs`, recentlyPlayed)}
                    >
                      <span class="qpl-icon">↺</span>
                      <div>
                        <div class="qpl-title">Recently Played</div>
                        <div class="qpl-sub tabular">{recentlyPlayed.length} songs</div>
                      </div>
                    </button>
                    <button
                      class="quick-pl-card added-grad"
                      onclick={() => openLocalCollection('Recently Added', `${tracks.slice(0, 50).length} songs`, tracks.slice(0, 50))}
                    >
                      <span class="qpl-icon">✦</span>
                      <div>
                        <div class="qpl-title">Recently Added</div>
                        <div class="qpl-sub tabular">{Math.min(tracks.length, 50)} songs</div>
                      </div>
                    </button>
                    <button
                      class="quick-pl-card all-grad"
                      onclick={() => openLocalCollection('All Local Songs', `${tracks.length} songs`, tracks)}
                    >
                      <span class="qpl-icon">♪</span>
                      <div>
                        <div class="qpl-title">All Local Songs</div>
                        <div class="qpl-sub tabular">{tracks.length} songs</div>
                      </div>
                    </button>
                  </div>
                </section>

                <!-- 3. Quick Picks (🌐 Online Mix with Auto Radio) -->
                {#if onlineAvailable}
                  <section class="section">
                    <div class="sec-head">
                      <div>
                        <div class="kicker">START RADIO FROM A SONG</div>
                        <h2><span class="globe-badge">🌐</span> Quick Picks</h2>
                      </div>
                      <div class="action-row">
                        <button class="ghost-btn" onclick={() => loadOnlineHome(Math.floor(Math.random() * 999))}>Refresh</button>
                        {#if onlineQuickPicks.length}
                          <button class="primary-btn music-bg" onclick={() => playFromList(onlineQuickPicks, 0)}>Play All</button>
                        {/if}
                      </div>
                    </div>
                    {#if loadingOnlineHome && !onlineQuickPicks.length}
                      <div class="qp-grid">
                        {#each [1, 2, 3, 4, 5, 6] as _}<div class="sk-row"></div>{/each}
                      </div>
                    {:else}
                      <div class="qp-grid">
                        {#each onlineQuickPicks.slice(0, 12) as tr (tr.id)}
                          <div
                            class="track-row"
                            class:active={currentTrack?.id === tr.id}
                            role="button"
                            tabindex="0"
                            onclick={() => playOnlineTrackWithRadio(tr)}
                            onkeydown={(e) => e.key === 'Enter' && playOnlineTrackWithRadio(tr)}
                          >
                            <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                            <div class="tr-meta">
                              <div class="tr-title"><span class="globe-mini">🌐</span>{tr.title}</div>
                              <div class="tr-sub">{tr.artist}</div>
                            </div>
                            {#if currentTrack?.id === tr.id && isPlaying}
                              <div class="eq-bars"><span></span><span></span><span></span></div>
                            {/if}
                            <button class="tr-add" aria-label="Add to queue" onclick={(e) => { e.stopPropagation(); addToQueue(tr); }}>+</button>
                          </div>
                        {/each}
                      </div>
                    {/if}
                  </section>

                  <!-- 4. New Releases & Trending (🌐) -->
                  {#if onlineTrending.length || loadingOnlineHome}
                    <section class="section">
                      <div class="sec-head">
                        <h2><span class="globe-badge">🌐</span> New Releases &amp; Trending</h2>
                        {#if onlineTrending.length}
                          <button class="ghost-btn" onclick={() => playFromList(onlineTrending, 0)}>Play All</button>
                        {/if}
                      </div>
                      {#if loadingOnlineHome && !onlineTrending.length}
                        <div class="music-grid">
                          {#each [1, 2, 3, 4, 5, 6] as _}<div class="sk-card"></div>{/each}
                        </div>
                      {:else}
                        <div class="music-grid">
                          {#each onlineTrending.slice(0, 12) as tr (tr.id)}
                            <button
                              class="music-card"
                              class:playing={currentTrack?.id === tr.id}
                              onclick={() => playOnlineTrackWithRadio(tr)}
                            >
                              <div class="art-wrap">
                                <MediaImage src={artSrc(tr.artUrl)} alt={tr.title} />
                                <span class="globe-corner">🌐</span>
                                <div class="play-fab music-bg">▶</div>
                              </div>
                              <div class="card-title">{tr.title}</div>
                              <div class="card-sub">{tr.artist}</div>
                            </button>
                          {/each}
                        </div>
                      {/if}
                    </section>
                  {/if}

                  <!-- 5. Online Albums (🌐) -->
                  {#if onlineAlbums.length || loadingOnlineHome}
                    <section class="section">
                      <div class="sec-head">
                        <h2><span class="globe-badge">🌐</span> Online Albums</h2>
                      </div>
                      {#if loadingOnlineHome && !onlineAlbums.length}
                        <div class="music-grid">
                          {#each [1, 2, 3, 4, 5, 6] as _}<div class="sk-card"></div>{/each}
                        </div>
                      {:else}
                        <div class="music-grid">
                          {#each onlineAlbums.slice(0, 12) as alb (alb.id)}
                            <button class="music-card" onclick={() => openOnlineAlbum(alb)}>
                              <div class="art-wrap">
                                <MediaImage src={alb.artworkUrl} alt={alb.title} />
                                <span class="globe-corner">🌐</span>
                                <div class="play-fab music-bg">▶</div>
                              </div>
                              <div class="card-title">{alb.title}</div>
                              <div class="card-sub">{alb.artist}{alb.year ? ` • ${alb.year}` : ''}</div>
                            </button>
                          {/each}
                        </div>
                      {/if}
                    </section>
                  {/if}
                {/if}

                <!-- 6. Recently Added Local Songs -->
                {#if tracks.length}
                  <section class="section">
                    <div class="sec-head">
                      <h2>Recently Added</h2>
                      <button
                        class="link-btn music-txt"
                        onclick={() => openLocalCollection('All Local Songs', `${tracks.length} songs`, tracks)}
                      >
                        See all ({tracks.length})
                      </button>
                    </div>
                    <div class="music-grid">
                      {#each tracks.slice(0, 12) as tr, idx (tr.id)}
                        <button
                          class="music-card"
                          class:playing={currentTrack?.id === tr.id}
                          onclick={() => playFromList(tracks, idx)}
                        >
                          <div class="art-wrap">
                            <MediaImage src={artSrc(tr.artUrl)} alt={tr.title} />
                            <div class="play-fab music-bg">▶</div>
                          </div>
                          <div class="card-title">{tr.title}</div>
                          <div class="card-sub">{tr.artist}</div>
                        </button>
                      {/each}
                    </div>
                  </section>
                {/if}

                <!-- 7. Top Albums (Local) -->
                {#if topAlbums.length}
                  <section class="section">
                    <div class="sec-head"><h2>Top Albums</h2></div>
                    <div class="music-grid">
                      {#each topAlbums as alb (alb.name)}
                        <button
                          class="music-card"
                          onclick={() =>
                            openLocalCollection(
                              alb.name,
                              `${alb.artist} • ${alb.trackCount} songs`,
                              tracks.filter((t) => t.album === alb.name),
                              alb.artUrl
                            )}
                        >
                          <div class="art-wrap"><MediaImage src={artSrc(alb.artUrl)} alt={alb.name} /></div>
                          <div class="card-title">{alb.name}</div>
                          <div class="card-sub">{alb.artist} • {alb.trackCount} songs</div>
                        </button>
                      {/each}
                    </div>
                  </section>
                {/if}

                <!-- 8. Top Artists (Local) -->
                {#if topArtists.length}
                  <section class="section">
                    <div class="sec-head"><h2>Top Artists</h2></div>
                    <div class="music-grid">
                      {#each topArtists as art (art.name)}
                        <button
                          class="music-card"
                          onclick={() =>
                            openLocalCollection(
                              art.name,
                              `${art.trackCount} songs • ${art.albumCount} albums`,
                              tracks.filter((t) => t.artist === art.name),
                              art.artUrl
                            )}
                        >
                          <div class="art-wrap round"><MediaImage src={artSrc(art.artUrl)} alt={art.name} round={true} fallback="♫" /></div>
                          <div class="card-title">{art.name}</div>
                          <div class="card-sub">{art.trackCount} songs</div>
                        </button>
                      {/each}
                    </div>
                  </section>
                {/if}

                <!-- 9. Music Folders -->
                {#if musicFolders.length}
                  <section class="section">
                    <div class="sec-head"><h2>Music Folders</h2></div>
                    <div class="music-folder-grid">
                      {#each musicFolders as mf (mf.name)}
                        <button
                          class="mf-card"
                          onclick={() =>
                            openLocalCollection(
                              mf.name,
                              `${mf.trackCount} songs in folder`,
                              tracks.filter((t) => t.folder === mf.name),
                              mf.artUrl
                            )}
                        >
                          <div class="mf-thumb"><MediaImage src={artSrc(mf.artUrl)} alt={mf.name} /></div>
                          <div class="mf-meta">
                            <div class="card-title">{mf.name}</div>
                            <div class="card-sub tabular">{mf.trackCount} songs</div>
                          </div>
                        </button>
                      {/each}
                    </div>
                  </section>
                {/if}
              {/if}
            {/if}
          </div>

        {:else if activeTab === 'videos'}
          <!-- JK VIDEOS (Folders + All Videos with Skeleton Shimmer Thumbnails) -->
          <div class="view-animate">
            <div class="view-header">
              <div class="seg-tabs video-seg">
                <button
                  class:active={videoSubTab === 'folders'}
                  onclick={() => { videoSubTab = 'folders'; selectedVideoFolder = ''; }}
                >
                  Folders ({videoFolders.length})
                </button>
                <button
                  class:active={videoSubTab === 'all'}
                  onclick={() => { videoSubTab = 'all'; selectedVideoFolder = ''; }}
                >
                  All Videos ({videos.length})
                </button>
              </div>
              {#if selectedVideoFolder}
                <button class="ghost-btn" onclick={() => (selectedVideoFolder = '')}>← All Folders</button>
              {/if}
            </div>

            {#if videoSubTab === 'folders' && !selectedVideoFolder}
              <div class="folder-grid">
                {#each videoFolders as f (f.name)}
                  <button class="folder-card" onclick={() => (selectedVideoFolder = f.name)}>
                    <div class="folder-thumb">
                      <MediaImage src={mediaUrl(f.thumbUrl)} alt={f.name} fallback="▶" />
                      <div class="folder-scrim"></div>
                      <span class="folder-count tabular">{f.videoCount} videos</span>
                    </div>
                    <div class="folder-info">
                      <div class="folder-name-row">
                        <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="2" class="video-txt">
                          <path d="M22 19a2 2 0 01-2 2H4a2 2 0 01-2-2V5a2 2 0 012-2h5l2 3h9a2 2 0 012 2z" stroke-linejoin="round" />
                        </svg>
                        <span class="card-title">{f.name}</span>
                      </div>
                      <div class="card-sub">
                        {formatBytes(f.totalSizeBytes || 0)}{f.totalDurationMs ? ` • ${formatTime(f.totalDurationMs)}` : ''}
                      </div>
                    </div>
                  </button>
                {/each}
              </div>
            {:else}
              {#if selectedVideoFolder}
                <div class="breadcrumb">
                  <button onclick={() => (selectedVideoFolder = '')}>Folders</button>
                  <span>/</span>
                  <strong>{selectedVideoFolder}</strong>
                  <span class="bc-count tabular">({filteredVideos.length})</span>
                </div>
              {/if}
              <div class="video-grid">
                {#each filteredVideos as vid (vid.id)}
                  <button class="video-card" onclick={() => openVideo(vid)}>
                    <div class="thumb-wrap">
                      <MediaImage src={mediaUrl(vid.thumbUrl)} alt={vid.title} fallback="▶" />
                      <div class="thumb-play">▶</div>
                      <span class="dur-pill tabular">{formatTime(vid.durationMs)}</span>
                      {#if resolutionBadge(vid.width, vid.height)}
                        <span class="res-pill">{resolutionBadge(vid.width, vid.height)}</span>
                      {/if}
                      {#if vid.hasSubtitle}<span class="cc-pill">CC</span>{/if}
                    </div>
                    <div class="vid-info">
                      <div class="card-title">{vid.title}</div>
                      <div class="card-sub">{vid.folder} • {formatBytes(vid.sizeBytes)}</div>
                    </div>
                  </button>
                {/each}
              </div>
            {/if}
          </div>

        {:else if activeTab === 'settings'}
          <div class="view-animate settings-wrap">
            <h1>Settings</h1>
            <p class="hero-sub">Customize your desktop &amp; browser experience</p>

            <div class="settings-card">
              <div class="sc-title">Appearance</div>
              <div class="sc-row">
                <div>
                  <div class="card-title">Theme</div>
                  <div class="card-sub">Switch between Dark, Light (White), or System theme</div>
                </div>
                <div class="seg-tabs">
                  <button class:active={themeMode === 'dark'} onclick={() => applyTheme('dark')}>Dark</button>
                  <button class:active={themeMode === 'light'} onclick={() => applyTheme('light')}>Light</button>
                  <button class:active={themeMode === 'system'} onclick={() => applyTheme('system')}>System</button>
                </div>
              </div>
              <div class="sc-divider"></div>
              <div class="sc-row">
                <div>
                  <div class="card-title">Smooth Animations</div>
                  <div class="card-sub">Subtle transitions &amp; shimmer skeletons</div>
                </div>
                <button
                  class="toggle-pill"
                  class:on={animationsEnabled}
                  aria-label="Toggle smooth animations"
                  onclick={() => applyAnimations(!animationsEnabled)}
                >
                  <span></span>
                </button>
              </div>
            </div>

            <div class="settings-card">
              <div class="sc-title">Online Extension Bridge</div>
              <div class="sc-row">
                <div>
                  <div class="card-title">JKM Extension (Online Music &amp; Radio)</div>
                  <div class="card-sub">
                    {onlineAvailable
                      ? `Connected: ${onlineExtensions.map((e) => e.name).join(', ')}`
                      : 'Not detected on phone'}
                  </div>
                </div>
                <span class="status-pill" class:active={onlineAvailable}>
                  {onlineAvailable ? 'Active' : 'Unavailable'}
                </span>
              </div>
            </div>

            <div class="settings-card">
              <div class="sc-title">Connected Devices ({devices.length})</div>
              <div class="device-list">
                {#each devices as dev (dev.id)}
                  <div class="device-row">
                    <div>
                      <div class="card-title">{dev.deviceName}</div>
                      <div class="card-sub tabular">{dev.ip} • ID: {dev.id}</div>
                    </div>
                    {#if dev.id === sessionInfo?.deviceId}
                      <span class="status-pill active">This Device</span>
                    {/if}
                  </div>
                {/each}
              </div>
            </div>

            <div class="settings-card">
              <div class="sc-title">REST API v1 (Desktop App Ready)</div>
              <code class="api-code">{window.location.origin}/api/v1/</code>
              <div class="api-endpoints">
                <span>GET /api/v1/online/home</span>
                <span>GET /api/v1/online/related</span>
                <span>GET /api/v1/music/tracks</span>
                <span>GET /api/v1/music/folders</span>
                <span>GET /api/v1/videos/folders</span>
                <span>GET /api/v1/stream/video/:id</span>
              </div>
            </div>
          </div>
        {/if}
      </div>
    </main>

    <!-- Full Responsive YouTube Music Now Playing Overlay -->
    {#if showNowPlaying && currentTrack}
      <NowPlayingOverlay
        track={currentTrack}
        {queue}
        {currentIndex}
        {isPlaying}
        {currentTime}
        duration={safeDuration}
        {shuffle}
        {repeatMode}
        liked={likedIds.has(String(currentTrack.id))}
        {radioLoading}
        artUrlResolver={artSrc}
        onClose={() => (showNowPlaying = false)}
        onTogglePlay={toggleAudioPlay}
        onPrev={prevTrack}
        onNext={nextTrack}
        onSeek={seekAudio}
        onToggleShuffle={() => (shuffle = !shuffle)}
        onCycleRepeat={cycleRepeat}
        onToggleLike={toggleLike}
        onSelectQueueIndex={(idx) => {
          currentIndex = idx;
          startCurrentTrack();
        }}
      />
    {/if}

    <!-- YouTube Music-Style Persistent Bottom Player Bar -->
    {#if currentTrack}
      <footer class="ytm-bar">
        <!-- Top-edge full-width filled crimson progress bar -->
        <input
          class="jk-slider ytm-top-progress"
          type="range"
          min="0"
          max={safeDuration || 1}
          step="0.2"
          value={currentTime}
          aria-label="Seek track"
          style="--pct: {audioSeekPct}%; --fill: var(--music);"
          oninput={(e) => seekAudio(Number(e.target.value))}
        />

        <div class="ytm-bar-left">
          <button class="icon-btn" onclick={prevTrack} aria-label="Previous">⏮</button>
          <button class="play-circle" onclick={toggleAudioPlay} aria-label="Play or pause">
            {isPlaying ? '❚❚' : '▶'}
          </button>
          <button class="icon-btn" onclick={nextTrack} aria-label="Next">⏭</button>
          <span class="ytm-time tabular">{formatTime(currentTime, true)} / {formatTime(safeDuration, true)}</span>
        </div>

        <button class="ytm-bar-center" onclick={() => (showNowPlaying = !showNowPlaying)}>
          <div class="pb-art"><MediaImage src={artSrc(currentTrack.artUrl)} alt="" /></div>
          <div class="pb-info">
            <div class="pb-title">
              {#if currentTrack.isOnline}<span class="globe-mini">🌐</span>{/if}
              {currentTrack.title}
            </div>
            <div class="pb-artist">{currentTrack.artist} • {currentTrack.album}</div>
          </div>
        </button>

        <div class="ytm-bar-right">
          <button
            class="icon-btn"
            class:lit={likedIds.has(String(currentTrack.id))}
            onclick={() => toggleLike(currentTrack)}
            aria-label="Like"
          >
            {likedIds.has(String(currentTrack.id)) ? '♥' : '♡'}
          </button>
          <button
            class="icon-btn vol-hide"
            onclick={() => {
              muted = !muted;
              if (audioEl) audioEl.muted = muted;
            }}
            aria-label="Mute"
          >
            {muted || volume === 0 ? '🔇' : '🔊'}
          </button>
          <input
            class="jk-slider pb-vol vol-hide"
            type="range"
            min="0"
            max="1"
            step="0.02"
            value={muted ? 0 : volume}
            aria-label="Volume"
            style="--pct: {audioVolPct}%; --fill: var(--music);"
            oninput={(e) => {
              volume = Number(e.target.value);
              muted = volume === 0;
              if (audioEl) {
                audioEl.volume = volume;
                audioEl.muted = muted;
              }
            }}
          />
          <button class="icon-btn vol-hide" class:lit={repeatMode !== 'off'} onclick={cycleRepeat} aria-label="Repeat">
            {repeatMode === 'one' ? '↻1' : '↻'}
          </button>
          <button class="icon-btn vol-hide" class:lit={shuffle} onclick={() => (shuffle = !shuffle)} aria-label="Shuffle">
            ⇄
          </button>
          <button
            class="icon-btn"
            onclick={() => (showNowPlaying = !showNowPlaying)}
            aria-label="Expand player"
            title={showNowPlaying ? 'Minimize' : 'Expand Now Playing & Up Next'}
          >
            {showNowPlaying ? '▾' : '▴'}
          </button>
        </div>
      </footer>
    {/if}

    <!-- Mobile Bottom Navigation -->
    <nav class="mobile-nav">
      <button class:active={activeTab === 'music'} onclick={() => { activeTab = 'music'; showNowPlaying = false; }}>JK Music</button>
      <button class:active={activeTab === 'videos'} onclick={() => { activeTab = 'videos'; showNowPlaying = false; }}>JK Videos</button>
      <button class:active={activeTab === 'settings'} onclick={() => { activeTab = 'settings'; showNowPlaying = false; }}>Settings</button>
    </nav>

    <!-- Cinema Video Player Modal -->
    {#if activeVideo}
      <VideoPlayerModal video={activeVideo} onClose={() => (activeVideo = null)} />
    {/if}
  </div>
{/if}

<style>
  .splash { height: 100%; display: flex; align-items: center; justify-content: center; }
  .spinner {
    width: 36px; height: 36px; border: 3px solid var(--video-soft);
    border-top-color: var(--video); border-radius: 50%; animation: spin 0.8s linear infinite;
  }
  .mini-spin {
    width: 15px; height: 15px; border: 2px solid var(--music-soft);
    border-top-color: var(--music); border-radius: 50%; animation: spin 0.7s linear infinite; flex-shrink: 0;
  }
  @keyframes spin { to { transform: rotate(360deg); } }

  .music-txt { color: var(--music); }
  .video-txt { color: var(--video); }
  .music-bg { background: var(--music) !important; color: #fff !important; }
  .mt-12 { margin-top: 12px; }

  .shell { position: relative; height: 100%; width: 100%; display: grid; grid-template-columns: 236px 1fr; overflow: hidden; }
  .ambient-bg {
    position: fixed; inset: -10%; background-size: cover; background-position: center;
    filter: blur(95px) saturate(1.35); opacity: 0.14; pointer-events: none; z-index: 0;
  }

  .sidebar {
    position: relative; z-index: 2; display: flex; flex-direction: column;
    padding: 18px 12px 92px; background: var(--bg-sidebar); border-right: 1px solid var(--border);
    backdrop-filter: blur(20px); overflow-y: auto;
  }
  .logo-row { display: flex; align-items: center; gap: 11px; padding: 4px 8px 18px; }
  .logo-title { font-size: 16.5px; font-weight: 700; letter-spacing: -0.02em; }
  .logo-sub { font-size: 11px; color: var(--text-dim); }
  .nav-list { display: flex; flex-direction: column; gap: 3px; flex: 1; }
  .nav-divider { height: 1px; background: var(--border); margin: 12px 6px; }
  .nav-sec-label { font-size: 10.5px; font-weight: 700; letter-spacing: 0.08em; color: var(--text-dim); padding: 4px 10px 6px; }
  .nav-item {
    display: flex; align-items: center; gap: 11px; padding: 9px 11px; border-radius: 11px;
    font-size: 13.5px; font-weight: 500; color: var(--text-muted);
    transition: background-color 0.14s ease, color 0.14s ease;
  }
  .nav-item.sub { font-size: 13px; padding: 8px 11px; }
  .nav-item:hover { background: var(--bg-row-hover); color: var(--text); }
  .nav-item.active { background: var(--video-soft); color: var(--video-bright); font-weight: 600; }
  .nav-item.music-nav.active { background: var(--music-soft); color: var(--music); }
  .nav-count { margin-left: auto; font-style: normal; font-size: 11px; color: var(--text-dim); }
  .sidebar-footer { border-top: 1px solid var(--border); padding-top: 12px; display: flex; flex-direction: column; gap: 8px; }
  .session-pill { display: flex; align-items: center; gap: 8px; font-size: 12px; color: var(--text-muted); padding: 0 6px; }
  .live-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--green); flex-shrink: 0; }
  .session-name { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .logout-btn { padding: 8px 12px; border-radius: 10px; background: var(--music-soft); color: var(--music); font-size: 12.5px; font-weight: 600; }

  .main { position: relative; z-index: 1; display: flex; flex-direction: column; min-width: 0; height: 100%; overflow: hidden; }
  .topbar {
    display: flex; align-items: center; gap: 10px; padding: 13px 24px;
    border-bottom: 1px solid var(--border); background: var(--bg-topbar); backdrop-filter: blur(18px);
  }
  .search-box {
    flex: 1; max-width: 560px; display: flex; align-items: center; gap: 10px;
    padding: 9px 14px; border-radius: 12px; background: var(--bg-input); border: 1px solid var(--border); color: var(--text-muted);
  }
  .search-box:focus-within { border-color: var(--border-strong); }
  .search-box input { flex: 1; background: transparent; border: none; outline: none; font-size: 14px; color: var(--text); }
  .clear-btn { color: var(--text-dim); font-size: 13px; }
  .top-icon-btn, .refresh-btn {
    height: 38px; padding: 0 12px; border-radius: 11px; background: var(--bg-input); border: 1px solid var(--border);
    font-size: 13px; font-weight: 600; color: var(--text-muted); display: inline-flex; align-items: center; justify-content: center;
  }
  .top-icon-btn:hover, .refresh-btn:hover { background: var(--bg-card-hover); color: var(--text); }

  .content { flex: 1; overflow-y: auto; padding: 20px 26px 120px; }
  .section { margin-top: 28px; }
  .section.first { margin-top: 16px; }
  .sec-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; margin-bottom: 14px; }
  .sec-head h2 { font-size: 19px; font-weight: 700; letter-spacing: -0.02em; display: flex; align-items: center; gap: 7px; }
  .kicker { font-size: 10.5px; font-weight: 700; letter-spacing: 0.08em; color: var(--text-dim); margin-bottom: 2px; }
  .globe-badge { font-size: 16px; }
  .globe-mini { font-size: 11.5px; margin-right: 4px; }
  .link-btn { font-size: 13px; font-weight: 600; }
  .action-row { display: flex; gap: 8px; }
  .primary-btn { padding: 8px 16px; border-radius: 10px; background: var(--video); color: #fff; font-size: 13px; font-weight: 600; }
  .ghost-btn { padding: 7px 13px; border-radius: 10px; background: var(--bg-input); border: 1px solid var(--border); font-size: 12.5px; font-weight: 600; color: var(--text-muted); }
  .ghost-btn:hover { color: var(--text); }

  /* Mood Chips Bar */
  .mood-bar { display: flex; gap: 8px; overflow-x: auto; padding-bottom: 6px; scrollbar-width: none; }
  .mood-bar::-webkit-scrollbar { display: none; }
  .mood-chip {
    flex-shrink: 0; padding: 8px 15px; border-radius: 10px; background: var(--bg-input); border: 1px solid var(--border);
    font-size: 13px; font-weight: 600; color: var(--text-muted); transition: background-color 0.14s, color 0.14s;
  }
  .mood-chip:hover { color: var(--text); border-color: var(--border-strong); }
  .mood-chip.active { background: var(--text); color: var(--bg); border-color: var(--text); }

  /* Quick Playlists */
  .qp-playlist-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 12px; }
  .quick-pl-card {
    display: flex; align-items: center; gap: 13px; padding: 14px 16px; border-radius: var(--radius-md);
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
    transition: background-color 0.15s ease, border-color 0.15s ease;
  }
  .quick-pl-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .qpl-icon {
    width: 42px; height: 42px; border-radius: 11px; display: inline-flex; align-items: center; justify-content: center;
    font-size: 19px; color: #fff; flex-shrink: 0;
  }
  .liked-grad .qpl-icon { background: linear-gradient(135deg, #f43f5e, #be123c); }
  .recent-grad .qpl-icon { background: linear-gradient(135deg, #6366f1, #4338ca); }
  .added-grad .qpl-icon { background: linear-gradient(135deg, #0ea5e9, #0369a1); }
  .all-grad .qpl-icon { background: linear-gradient(135deg, #10b981, #047857); }
  .qpl-title { font-size: 14px; font-weight: 600; }
  .qpl-sub { font-size: 12px; color: var(--text-muted); margin-top: 2px; }

  /* Quick Picks 2-col grid */
  .qp-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(290px, 1fr)); gap: 4px 14px; }

  /* Skeleton Shimmer Placeholders */
  .sk-chip, .sk-row, .sk-card {
    background: linear-gradient(110deg, rgba(148, 163, 184, 0.08) 25%, rgba(148, 163, 184, 0.18) 50%, rgba(148, 163, 184, 0.08) 75%);
    background-size: 220% 100%; animation: skWave 1.3s ease-in-out infinite;
  }
  .sk-chip { width: 82px; height: 34px; border-radius: 10px; flex-shrink: 0; }
  .sk-row { height: 58px; border-radius: 11px; }
  .sk-card { aspect-ratio: 1 / 1.28; border-radius: var(--radius-md); }
  .skeleton-rows { display: flex; flex-direction: column; gap: 8px; }
  @keyframes skWave { 0% { background-position: 100% 0; } 100% { background-position: -100% 0; } }

  /* Music Cards & Folders */
  .music-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(154px, 1fr)); gap: 14px; }
  .music-card {
    padding: 11px; border-radius: var(--radius-md); background: var(--bg-card); border: 1px solid var(--border);
    box-shadow: var(--shadow-card); text-align: left; transition: background-color 0.15s ease, border-color 0.15s ease;
  }
  .music-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .music-card.playing { border-color: var(--music); }
  .art-wrap { position: relative; width: 100%; aspect-ratio: 1; border-radius: 10px; overflow: hidden; margin-bottom: 10px; }
  .art-wrap.round { border-radius: 50%; }
  .globe-corner {
    position: absolute; top: 6px; left: 6px; z-index: 2; font-size: 12px;
    padding: 2px 5px; border-radius: 6px; background: rgba(0, 0, 0, 0.65);
  }
  .play-fab {
    position: absolute; right: 8px; bottom: 8px; z-index: 2; width: 34px; height: 34px; border-radius: 50%;
    display: flex; align-items: center; justify-content: center; font-size: 13px; opacity: 0;
    transition: opacity 0.15s ease;
  }
  .music-card:hover .play-fab { opacity: 1; }
  .card-title { font-size: 13.5px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .card-sub { font-size: 12px; color: var(--text-muted); margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

  .music-folder-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 10px; }
  .mf-card {
    display: flex; align-items: center; gap: 12px; padding: 10px 12px; border-radius: 12px;
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
  }
  .mf-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .mf-thumb { width: 44px; height: 44px; border-radius: 9px; overflow: hidden; flex-shrink: 0; }
  .mf-meta { min-width: 0; }

  /* Collection Detail Header */
  .col-header { margin-bottom: 20px; display: flex; flex-direction: column; gap: 14px; align-items: flex-start; }
  .col-hero { display: flex; align-items: center; gap: 20px; flex-wrap: wrap; }
  .col-cover { width: 140px; height: 140px; border-radius: 16px; overflow: hidden; flex-shrink: 0; }
  .col-hero h1 { font-size: 26px; font-weight: 700; }
  .hero-sub { color: var(--text-muted); font-size: 13.5px; margin-top: 4px; }

  /* Track Rows */
  .track-list { display: flex; flex-direction: column; gap: 2px; }
  .track-row {
    display: flex; align-items: center; gap: 12px; padding: 8px 10px; border-radius: 10px;
    cursor: pointer; transition: background-color 0.12s ease;
  }
  .track-row:hover { background: var(--bg-row-hover); }
  .track-row.active { background: var(--music-soft); }
  .tr-idx { width: 24px; text-align: center; font-size: 12px; color: var(--text-dim); flex-shrink: 0; }
  .tr-thumb { width: 42px; height: 42px; border-radius: 8px; overflow: hidden; flex-shrink: 0; }
  .tr-meta { flex: 1.4; min-width: 0; }
  .tr-title { font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .track-row.active .tr-title { color: var(--music); }
  .tr-sub { font-size: 12px; color: var(--text-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .tr-album { flex: 1; min-width: 0; font-size: 12.5px; color: var(--text-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .tr-like { width: 28px; height: 28px; font-size: 15px; color: var(--text-dim); }
  .tr-like.liked { color: var(--music); }
  .tr-dur { font-size: 12px; color: var(--text-dim); min-width: 36px; text-align: right; }
  .tr-add { width: 28px; height: 28px; border-radius: 8px; font-size: 17px; color: var(--text-muted); }
  .tr-add:hover { background: var(--bg-input); color: var(--text); }

  /* Video Folders & Grid */
  .view-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 18px; }
  .seg-tabs { display: inline-flex; gap: 4px; padding: 4px; border-radius: 12px; background: var(--bg-input); border: 1px solid var(--border); }
  .seg-tabs button { padding: 7px 14px; border-radius: 9px; font-size: 13px; font-weight: 600; color: var(--text-muted); }
  .seg-tabs button.active { background: var(--video); color: #fff; }
  .folder-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(230px, 1fr)); gap: 16px; }
  .folder-card { border-radius: var(--radius-md); overflow: hidden; background: var(--bg-card); border: 1px solid var(--border); text-align: left; }
  .folder-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .folder-thumb { position: relative; width: 100%; aspect-ratio: 16 / 9; overflow: hidden; }
  .folder-scrim { position: absolute; inset: 0; z-index: 2; background: linear-gradient(0deg, rgba(0, 0, 0, 0.62), transparent 55%); pointer-events: none; }
  .folder-count { position: absolute; right: 10px; bottom: 8px; z-index: 3; padding: 3px 8px; border-radius: 7px; background: rgba(0, 0, 0, 0.72); color: #fff; font-size: 11.5px; font-weight: 600; }
  .folder-info { padding: 12px 14px; }
  .folder-name-row { display: flex; align-items: center; gap: 8px; }
  .breadcrumb { display: flex; align-items: center; gap: 8px; margin-bottom: 16px; font-size: 15px; }
  .breadcrumb button { color: var(--video); font-weight: 600; }
  .bc-count { font-size: 13px; color: var(--text-dim); }
  .video-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(242px, 1fr)); gap: 16px; }
  .video-card { border-radius: var(--radius-md); overflow: hidden; background: var(--bg-card); border: 1px solid var(--border); text-align: left; }
  .video-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .thumb-wrap { position: relative; width: 100%; aspect-ratio: 16 / 9; overflow: hidden; }
  .thumb-play { position: absolute; inset: 0; z-index: 2; display: flex; align-items: center; justify-content: center; background: rgba(0, 0, 0, 0.32); color: #fff; font-size: 24px; opacity: 0; transition: opacity 0.16s ease; }
  .video-card:hover .thumb-play { opacity: 1; }
  .dur-pill { position: absolute; right: 8px; bottom: 8px; z-index: 3; padding: 3px 7px; border-radius: 7px; background: rgba(0, 0, 0, 0.78); color: #fff; font-size: 11.5px; font-weight: 600; }
  .res-pill, .cc-pill { position: absolute; top: 8px; z-index: 3; padding: 2px 7px; border-radius: 6px; font-size: 10.5px; font-weight: 700; color: #fff; }
  .res-pill { left: 8px; background: rgba(99, 102, 241, 0.88); }
  .cc-pill { right: 8px; background: rgba(15, 23, 42, 0.85); }
  .vid-info { padding: 12px 14px; }

  /* Settings */
  .settings-wrap { max-width: 720px; display: flex; flex-direction: column; gap: 16px; }
  .settings-wrap h1 { font-size: 26px; font-weight: 700; }
  .settings-card { padding: 18px 20px; border-radius: var(--radius-md); background: var(--bg-card); border: 1px solid var(--border); }
  .sc-title { font-size: 11.5px; font-weight: 700; letter-spacing: 0.08em; text-transform: uppercase; color: var(--text-dim); margin-bottom: 14px; }
  .sc-row { display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
  .sc-divider { height: 1px; background: var(--border); margin: 14px 0; }
  .toggle-pill { width: 48px; height: 28px; border-radius: 99px; background: var(--track-bg); padding: 3px; display: flex; align-items: center; }
  .toggle-pill.on { background: var(--video); }
  .toggle-pill span { width: 22px; height: 22px; border-radius: 50%; background: #fff; transition: transform 0.2s ease; }
  .toggle-pill.on span { transform: translateX(20px); }
  .status-pill { padding: 4px 10px; border-radius: 99px; background: var(--bg-input); color: var(--text-muted); font-size: 11.5px; font-weight: 600; }
  .status-pill.active { background: rgba(34, 197, 94, 0.16); color: var(--green); }
  .device-list { display: flex; flex-direction: column; gap: 8px; }
  .device-row { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; border-radius: 10px; background: var(--bg-input); }
  .api-code { display: block; margin-top: 8px; padding: 10px 14px; border-radius: 10px; background: var(--bg-input); color: var(--video); font-size: 13px; }
  .api-endpoints { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
  .api-endpoints span { padding: 4px 10px; border-radius: 8px; background: var(--bg-input); font-size: 12px; color: var(--text-muted); }
  .empty-msg { padding: 42px 0; text-align: center; color: var(--text-dim); }
  .empty-inline { padding: 14px 0; font-size: 13.5px; color: var(--text-dim); }

  /* YouTube Music-Style Bottom Player Bar (Full width, top-edge progress line!) */
  .ytm-bar {
    position: fixed; left: 0; right: 0; bottom: 0; z-index: 50; height: 76px;
    padding: 0 20px; display: grid; grid-template-columns: auto 1fr auto; align-items: center; gap: 18px;
    background: var(--bg-player); border-top: 1px solid var(--border); backdrop-filter: blur(24px);
  }
  .ytm-top-progress {
    position: absolute; left: 0; right: 0; top: -3px; width: 100%; height: 4px !important; border-radius: 0 !important;
  }
  .ytm-bar-left { display: flex; align-items: center; gap: 8px; }
  .ytm-time { font-size: 12px; color: var(--text-muted); margin-left: 8px; }
  .ytm-bar-center {
    display: flex; align-items: center; justify-content: center; gap: 12px; min-width: 0; max-width: 520px; margin: 0 auto; text-align: left;
  }
  .pb-art { width: 46px; height: 46px; border-radius: 8px; overflow: hidden; flex-shrink: 0; }
  .pb-info { min-width: 0; }
  .pb-title { font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .pb-artist { font-size: 12px; color: var(--text-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .ytm-bar-right { display: flex; align-items: center; gap: 6px; }
  .pb-vol { width: 88px; }
  .icon-btn { padding: 7px 8px; border-radius: 8px; color: var(--text-muted); font-size: 15px; }
  .icon-btn:hover { color: var(--text); background: var(--bg-row-hover); }
  .icon-btn.lit { color: var(--music); }
  .play-circle {
    width: 38px; height: 38px; border-radius: 50%; background: var(--music); color: #fff;
    font-size: 14px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center;
  }

  .mobile-nav { display: none; }

  @media (max-width: 860px) {
    .shell { grid-template-columns: 1fr; }
    .sidebar { display: none; }
    .topbar { padding: 10px 12px; }
    .content { padding: 14px 12px 156px; }
    .tr-album, .tr-idx, .ytm-time, .vol-hide { display: none; }
    .ytm-bar { bottom: 54px; height: 66px; padding: 0 12px; grid-template-columns: 1fr auto; gap: 10px; }
    .ytm-bar-left { display: none; }
    .ytm-bar-center { margin: 0; justify-content: flex-start; max-width: none; }
    .mobile-nav {
      position: fixed; left: 0; right: 0; bottom: 0; height: 54px; z-index: 40;
      display: grid; grid-template-columns: repeat(3, 1fr); background: var(--bg-sidebar); border-top: 1px solid var(--border);
    }
    .mobile-nav button { font-size: 12.5px; font-weight: 600; color: var(--text-muted); }
    .mobile-nav button.active { color: var(--music); }
  }
</style>
