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

  let checkingAuth = $state(true);
  let authenticated = $state(false);
  let sessionInfo = $state(null);

  // Preferences
  let themeMode = $state('dark');
  let resolvedTheme = $state('dark');
  let animationsEnabled = $state(true);

  // Navigation
  let activeTab = $state('music'); // music | videos | settings
  let musicCollectionView = $state(null); // null (Home) | { title, subtitle, artUrl, isOnline?, kind?, tracks }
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

  // Device-Synced Collections (Two-way sync with JK Media Player on phone)
  let deviceSynced = $state(false);
  let likedTracks = $state([]);
  let recentlyPlayed = $state([]);
  let mostPlayed = $state([]);
  let lastAdded = $state([]);
  let devicePlaylists = $state([]);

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
  let currentSource = $state('All Songs');
  let isPlaying = $state(false);
  let audioLoading = $state(false);
  let currentTime = $state(0);
  let duration = $state(0);
  let volume = $state(0.9);
  let muted = $state(false);
  let shuffle = $state(false);
  let repeatMode = $state('off'); // off | all | one
  let showNowPlaying = $state(false);
  let closingNowPlaying = $state(false);
  let radioLoading = $state(false);
  let lastRadioSeedKey = '';
  let sessionRestoredOnce = false;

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

  function closeNowPlaying() {
    if (!showNowPlaying || closingNowPlaying) return;
    if (!animationsEnabled) {
      showNowPlaying = false;
      return;
    }
    closingNowPlaying = true;
    setTimeout(() => {
      showNowPlaying = false;
      closingNowPlaying = false;
    }, 210);
  }

  function toggleNowPlaying() {
    if (showNowPlaying) closeNowPlaying();
    else {
      closingNowPlaying = false;
      showNowPlaying = true;
    }
  }

  function trackSyncPayload(tr) {
    return {
      id: Number(tr.id) || 0,
      isOnline: !!tr.isOnline,
      title: tr.title || '',
      artist: tr.artist || '',
      album: tr.album || '',
      durationMs: tr.durationMs || 0,
      path: tr.path || '',
      artUrl: tr.artUrl || '',
      authority: tr.authority || '',
      trackKey: tr.trackKey || ''
    };
  }

  async function toggleLike(track) {
    if (!track) return;
    const key = String(track.id);
    if (likedIds.has(key)) {
      likedTracks = likedTracks.filter((t) => String(t.id) !== key);
    } else {
      likedTracks = [track, ...likedTracks.filter((t) => String(t.id) !== key)].slice(0, 300);
    }
    try {
      await apiFetch('/api/v1/sync/like', {
        method: 'POST',
        body: JSON.stringify(trackSyncPayload(track))
      });
    } catch {}
  }

  async function syncPlayToDevice(track) {
    if (!track) return;
    const key = String(track.id);
    recentlyPlayed = [track, ...recentlyPlayed.filter((t) => String(t.id) !== key)].slice(0, 100);
    try {
      await apiFetch('/api/v1/sync/play', {
        method: 'POST',
        body: JSON.stringify(trackSyncPayload(track))
      });
    } catch {}
  }

  async function syncSessionToDevice() {
    const active = queue[currentIndex];
    if (!active) return;
    const remoteTracks = queue.filter((t) => t.isOnline).slice(0, 80).map(trackSyncPayload);
    try {
      await apiFetch('/api/v1/sync/session', {
        method: 'POST',
        body: JSON.stringify({
          trackId: Number(active.id) || 0,
          playlistIds: queue.slice(0, 120).map((t) => Number(t.id) || 0).filter((n) => n !== 0),
          index: currentIndex,
          source: currentSource || 'Web Server',
          remoteTracks
        })
      });
    } catch {}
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
        checkingAuth = false;
        loadAllLibrary(false);
        return;
      } else {
        setStoredToken('');
        authenticated = false;
      }
    } catch {
      authenticated = false;
    } finally {
      checkingAuth = false;
    }
  }

  function handlePaired(res) {
    sessionInfo = {
      authenticated: true,
      deviceId: res?.deviceId || '',
      deviceName: res?.deviceName || 'Web Browser'
    };
    authenticated = true;
    checkingAuth = false;
    loadAllLibrary(false);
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

  async function loadSyncState(forceRefresh = false) {
    try {
      const qs = forceRefresh ? '?refresh=1' : '';
      const s = await apiFetch(`/api/v1/sync/state${qs}`);
      deviceSynced = !!s.synced;
      likedTracks = s.likedTracks || [];
      recentlyPlayed = s.recentlyPlayed || [];
      mostPlayed = s.mostPlayed || [];
      lastAdded = s.lastAdded || [];
      devicePlaylists = s.playlists || [];

      // Restore phone's Last Played track & queue into the player bar on initial load (paused)
      if (!sessionRestoredOnce && !currentTrack && s.lastPlayed?.queue?.length) {
        sessionRestoredOnce = true;
        queue = s.lastPlayed.queue;
        currentIndex = Math.max(0, Math.min(s.lastPlayed.index || 0, queue.length - 1));
        currentSource = s.lastPlayed.source || 'Last Played';
        const tr = queue[currentIndex];
        if (tr && audioEl) {
          duration = (tr.durationMs || 0) / 1000;
          audioEl.src = mediaUrl(tr.streamUrl);
          audioEl.volume = muted ? 0 : volume;
        }
      }
    } catch {}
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
          loadSyncState(forceRefresh),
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
      kind: 'ONLINE ALBUM',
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

  function openLocalCollection(title, subtitle, list, artUrl = '', kind = 'PLAYLIST') {
    musicCollectionView = { title, subtitle, artUrl, isOnline: false, kind, tracks: list };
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
    currentSource = 'Quick Picks';
    lastRadioSeedKey = '';
    startCurrentTrack();
    maybePopulateOnlineRadio(track);
  }

  function playFromList(list, index, source = 'Playlist') {
    if (!list || !list.length) return;
    queue = [...list];
    currentIndex = Math.max(0, Math.min(index, list.length - 1));
    currentSource = source;
    startCurrentTrack();
    const active = queue[currentIndex];
    if (active?.isOnline && queue.length - currentIndex <= 2) {
      maybePopulateOnlineRadio(active);
    }
  }

  function shufflePlayList(list, source = 'Playlist') {
    if (!list || !list.length) return;
    const copy = [...list];
    for (let i = copy.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [copy[i], copy[j]] = [copy[j], copy[i]];
    }
    shuffle = true;
    playFromList(copy, 0, source);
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
    audioLoading = true;
    currentTime = 0;
    duration = (tr.durationMs || 0) / 1000;
    audioEl.src = mediaUrl(tr.streamUrl);
    audioEl.volume = muted ? 0 : volume;
    audioEl.play().catch(() => {
      audioLoading = false;
    });
    syncPlayToDevice(tr);
    syncSessionToDevice();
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
    if (audioEl.paused) {
      if (!audioEl.src) {
        startCurrentTrack();
        return;
      }
      audioLoading = audioEl.readyState < 3;
      audioEl.play().catch(() => (audioLoading = false));
    } else {
      audioEl.pause();
    }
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
      closeNowPlaying();
    }
  }

  onMount(() => {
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
  onloadstart={() => { if (currentTrack) audioLoading = true; }}
  onwaiting={() => (audioLoading = true)}
  oncanplay={() => (audioLoading = false)}
  onplaying={() => {
    isPlaying = true;
    audioLoading = false;
  }}
  onplay={() => (isPlaying = true)}
  onpause={() => {
    isPlaying = false;
    audioLoading = false;
  }}
  onerror={() => {
    isPlaying = false;
    audioLoading = false;
  }}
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
  <PairingScreen onPaired={handlePaired} />
{:else}
  <div class="shell">
    {#if currentTrack && resolvedTheme === 'dark'}
      <div class="ambient-bg" style="background-image: url('{artSrc(currentTrack.artUrl)}')"></div>
    {/if}

    <!-- Clean Desktop / Tablet Sidebar (Always visible even when Big Player is open!) -->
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
              closeNowPlaying();
            }}
          >
            <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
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
              closeNowPlaying();
            }}
          >
            <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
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
            closeNowPlaying();
          }}
        >
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
            <circle cx="12" cy="12" r="3" />
            <path d="M19.4 15a1.65 1.65 0 00.33 1.82l.06.06a2 2 0 11-2.83 2.83l-.06-.06a1.65 1.65 0 00-1.82-.33 1.65 1.65 0 00-1 1.51V21a2 2 0 11-4 0v-.09A1.65 1.65 0 009 19.4a1.65 1.65 0 00-1.82.33l-.06.06a2 2 0 11-2.83-2.83l.06-.06a1.65 1.65 0 00.33-1.82 1.65 1.65 0 00-1.51-1H3a2 2 0 110-4h.09A1.65 1.65 0 004.6 9a1.65 1.65 0 00-.33-1.82l-.06-.06a2 2 0 112.83-2.83l.06.06a1.65 1.65 0 001.82.33H9a1.65 1.65 0 001-1.51V3a2 2 0 114 0v.09a1.65 1.65 0 001 1.51 1.65 1.65 0 001.82-.33l.06-.06a2 2 0 112.83 2.83l-.06.06a1.65 1.65 0 00-.33 1.82V9c.26.604.852.997 1.51 1H21a2 2 0 110 4h-.09a1.65 1.65 0 00-1.51 1z" />
          </svg>
          <span>Settings</span>
        </button>
      </nav>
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
            onfocus={() => closeNowPlaying()}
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
              <section class="section first">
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
                      onclick={() => playFromList(localSearchTracks, idx, 'Search')}
                      onkeydown={(e) => e.key === 'Enter' && playFromList(localSearchTracks, idx, 'Search')}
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
                        <div class="card-sub">{vid.folder}</div>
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
              <!-- Collection / Album / Artist / Playlist / All Songs Detail View with Play All & Shuffle -->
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
                      {#if musicCollectionView.isOnline}🌐 {/if}{musicCollectionView.kind || 'PLAYLIST'}
                    </div>
                    <h1>{musicCollectionView.title}</h1>
                    <p class="hero-sub">{musicCollectionView.subtitle}</p>
                    {#if musicCollectionView.tracks.length}
                      <div class="action-row mt-12">
                        <button
                          class="primary-btn music-bg"
                          onclick={() => playFromList(musicCollectionView.tracks, 0, musicCollectionView.title)}
                        >
                          ▶ Play All
                        </button>
                        <button
                          class="ghost-btn"
                          onclick={() => shufflePlayList(musicCollectionView.tracks, musicCollectionView.title)}
                        >
                          ⇄ Shuffle
                        </button>
                      </div>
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
                      onclick={() => playFromList(musicCollectionView.tracks, idx, musicCollectionView.title)}
                      onkeydown={(e) => e.key === 'Enter' && playFromList(musicCollectionView.tracks, idx, musicCollectionView.title)}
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
              <!-- UNIFIED JK MUSIC HOME -->

              <!-- 1. Mood Chips Bar (🌐 Online) -->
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
                    <div class="action-row">
                      {#if moodTracks.length}
                        <button class="primary-btn music-bg" onclick={() => playFromList(moodTracks, 0, activeMood.title)}>▶ Play All</button>
                        <button class="ghost-btn" onclick={() => shufflePlayList(moodTracks, activeMood.title)}>⇄ Shuffle</button>
                      {/if}
                      <button class="ghost-btn" onclick={() => { activeMood = null; moodTracks = []; }}>Back</button>
                    </div>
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
                <!-- 2. Quick Playlists (Device-Synced: Liked, Recently Played, Last Added, Most Played, All Songs) -->
                <section class="section first">
                  <div class="sec-head">
                    <h2>Quick Playlists</h2>
                    {#if deviceSynced}<span class="sync-pill">Synced with Phone</span>{/if}
                  </div>
                  <div class="qp-playlist-row">
                    <button
                      class="quick-pl-card liked-grad"
                      onclick={() => openLocalCollection('Liked Music', `${likedTracks.length} songs`, likedTracks, likedTracks[0]?.artUrl || '', 'QUICK PLAYLIST')}
                    >
                      <span class="qpl-icon">♥</span>
                      <div>
                        <div class="qpl-title">Liked Music</div>
                        <div class="qpl-sub tabular">{likedTracks.length} songs</div>
                      </div>
                    </button>
                    <button
                      class="quick-pl-card recent-grad"
                      onclick={() => openLocalCollection('Recently Played', `${recentlyPlayed.length} songs`, recentlyPlayed, recentlyPlayed[0]?.artUrl || '', 'QUICK PLAYLIST')}
                    >
                      <span class="qpl-icon">↺</span>
                      <div>
                        <div class="qpl-title">Recently Played</div>
                        <div class="qpl-sub tabular">{recentlyPlayed.length} songs</div>
                      </div>
                    </button>
                    <button
                      class="quick-pl-card added-grad"
                      onclick={() => openLocalCollection('Last Added', `${(lastAdded.length ? lastAdded : tracks.slice(0, 60)).length} songs`, lastAdded.length ? lastAdded : tracks.slice(0, 60), tracks[0]?.artUrl || '', 'QUICK PLAYLIST')}
                    >
                      <span class="qpl-icon">✦</span>
                      <div>
                        <div class="qpl-title">Last Added</div>
                        <div class="qpl-sub tabular">{(lastAdded.length ? lastAdded : tracks.slice(0, 60)).length} songs</div>
                      </div>
                    </button>
                    <button
                      class="quick-pl-card most-grad"
                      onclick={() => openLocalCollection('Most Played', `${mostPlayed.length} songs`, mostPlayed, mostPlayed[0]?.artUrl || '', 'QUICK PLAYLIST')}
                    >
                      <span class="qpl-icon">★</span>
                      <div>
                        <div class="qpl-title">Most Played</div>
                        <div class="qpl-sub tabular">{mostPlayed.length} songs</div>
                      </div>
                    </button>
                    <button
                      class="quick-pl-card all-grad"
                      onclick={() => openLocalCollection('All Songs', `${tracks.length} songs`, tracks, tracks[0]?.artUrl || '', 'LIBRARY')}
                    >
                      <span class="qpl-icon">♪</span>
                      <div>
                        <div class="qpl-title">All Songs</div>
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
                          <button class="primary-btn music-bg" onclick={() => playFromList(onlineQuickPicks, 0, 'Quick Picks')}>▶ Play All</button>
                          <button class="ghost-btn" onclick={() => shufflePlayList(onlineQuickPicks, 'Quick Picks')}>⇄ Shuffle</button>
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
                {/if}

                <!-- 4. Albums (Right after Quick Picks!) -->
                {#if topAlbums.length}
                  <section class="section">
                    <div class="sec-head"><h2>Albums</h2></div>
                    <div class="music-grid">
                      {#each topAlbums as alb (alb.name)}
                        <button
                          class="music-card"
                          onclick={() =>
                            openLocalCollection(
                              alb.name,
                              `${alb.artist} • ${alb.trackCount} songs`,
                              tracks.filter((t) => t.album === alb.name),
                              alb.artUrl,
                              'ALBUM'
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

                <!-- 5. Artists -->
                {#if topArtists.length}
                  <section class="section">
                    <div class="sec-head"><h2>Artists</h2></div>
                    <div class="music-grid">
                      {#each topArtists as art (art.name)}
                        <button
                          class="music-card"
                          onclick={() =>
                            openLocalCollection(
                              art.name,
                              `${art.trackCount} songs • ${art.albumCount} albums`,
                              tracks.filter((t) => t.artist === art.name),
                              art.artUrl,
                              'ARTIST'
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

                <!-- 6. Your Device Playlists (Synced from JK Music App) -->
                {#if devicePlaylists.length}
                  <section class="section">
                    <div class="sec-head"><h2>Your Playlists</h2></div>
                    <div class="music-grid">
                      {#each devicePlaylists as pl (pl.id)}
                        <button
                          class="music-card"
                          onclick={() =>
                            openLocalCollection(
                              pl.name,
                              `${pl.trackCount} songs • Device Playlist`,
                              pl.tracks || [],
                              pl.artUrl,
                              'PLAYLIST'
                            )}
                        >
                          <div class="art-wrap">
                            <MediaImage src={artSrc(pl.artUrl)} alt={pl.name} fallback="♫" />
                            <div class="play-fab music-bg">▶</div>
                          </div>
                          <div class="card-title">{pl.name}</div>
                          <div class="card-sub tabular">{pl.trackCount} songs</div>
                        </button>
                      {/each}
                    </div>
                  </section>
                {/if}

                <!-- 7. New Releases & Trending (🌐) -->
                {#if onlineAvailable && (onlineTrending.length || loadingOnlineHome)}
                  <section class="section">
                    <div class="sec-head">
                      <h2><span class="globe-badge">🌐</span> New Releases &amp; Trending</h2>
                      {#if onlineTrending.length}
                        <div class="action-row">
                          <button class="ghost-btn" onclick={() => playFromList(onlineTrending, 0, 'Trending')}>▶ Play All</button>
                          <button class="ghost-btn" onclick={() => shufflePlayList(onlineTrending, 'Trending')}>⇄ Shuffle</button>
                        </div>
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

                <!-- 8. Online Albums (🌐) -->
                {#if onlineAvailable && (onlineAlbums.length || loadingOnlineHome)}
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

                <!-- 9. Music Folders (Folder shape with thumbnail inside) -->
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
                              mf.artUrl,
                              'FOLDER'
                            )}
                        >
                          <div class="mini-folder-icon music-folder">
                            <span class="mini-folder-tab"></span>
                            <div class="mini-folder-body">
                              <MediaImage src={artSrc(mf.artUrl)} alt={mf.name} />
                            </div>
                          </div>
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
          <!-- JK VIDEOS (Folder shape with thumbnail inside, NO 0 B size, Blacklist skipped!) -->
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
                    <!-- Folder Icon Shape with Thumbnail Inside -->
                    <div class="folder-shape">
                      <div class="folder-tab"></div>
                      <div class="folder-thumb">
                        <MediaImage src={mediaUrl(f.thumbUrl)} alt={f.name} fallback="▶" />
                        <div class="folder-scrim"></div>
                        <span class="folder-count tabular">{f.videoCount} {f.videoCount === 1 ? 'video' : 'videos'}</span>
                      </div>
                    </div>
                    <div class="folder-info">
                      <div class="card-title">{f.name}</div>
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
            <p class="hero-sub">Customize your desktop, tablet &amp; mobile experience</p>

            <div class="settings-card">
              <div class="sc-title">Session</div>
              <div class="sc-row">
                <div>
                  <div class="card-title">{sessionInfo?.deviceName || 'Connected Browser'}</div>
                  <div class="card-sub">
                    {deviceSynced ? 'Two-way synced with JK Media Player on phone' : 'Connected on local Wi-Fi'}
                  </div>
                </div>
                <button class="logout-btn" onclick={logout}>Sign out</button>
              </div>
            </div>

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
                <span>GET /api/v1/sync/state</span>
                <span>GET /api/v1/online/home</span>
                <span>GET /api/v1/music/tracks</span>
                <span>GET /api/v1/videos/folders</span>
                <span>GET /api/v1/videos/:id/tracks</span>
              </div>
            </div>
          </div>
        {/if}
      </div>
    </main>

    <!-- Full Responsive YouTube Music Now Playing Overlay (Sidebar remains visible on Desktop!) -->
    {#if showNowPlaying && currentTrack}
      <NowPlayingOverlay
        track={currentTrack}
        {queue}
        {currentIndex}
        {isPlaying}
        isLoading={audioLoading}
        {currentTime}
        duration={safeDuration}
        {shuffle}
        {repeatMode}
        liked={likedIds.has(String(currentTrack.id))}
        {radioLoading}
        closing={closingNowPlaying}
        artUrlResolver={artSrc}
        onClose={closeNowPlaying}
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

    <!-- YouTube Music-Style Persistent Bottom Player Bar (Bigger icons + Loading Spinner & Grayout) -->
    {#if currentTrack}
      <footer class="ytm-bar" class:is-loading={audioLoading}>
        <!-- Top-edge full-width filled progress line -->
        <input
          class="jk-slider ytm-top-progress"
          type="range"
          min="0"
          max={safeDuration || 1}
          step="0.2"
          value={currentTime}
          aria-label="Seek track"
          style="--pct: {audioSeekPct}%; --fill: {audioLoading ? '#64748b' : 'var(--music)'};"
          oninput={(e) => seekAudio(Number(e.target.value))}
        />

        <div class="ytm-bar-left">
          <button class="ytm-ctrl-btn" onclick={prevTrack} aria-label="Previous" title="Previous">
            <svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor">
              <path d="M6 6h2v12H6zm3.5 6l8.5 6V6z" />
            </svg>
          </button>
          <button class="play-circle" onclick={toggleAudioPlay} aria-label="Play or pause" title="Play / Pause">
            {#if audioLoading}
              <span class="play-spin"></span>
            {:else if isPlaying}
              <svg viewBox="0 0 24 24" width="24" height="24" fill="currentColor">
                <rect x="6" y="4" width="4.5" height="16" rx="1.4" />
                <rect x="13.5" y="4" width="4.5" height="16" rx="1.4" />
              </svg>
            {:else}
              <svg viewBox="0 0 24 24" width="24" height="24" fill="currentColor">
                <path d="M7 4.5v15l13-7.5z" />
              </svg>
            {/if}
          </button>
          <button class="ytm-ctrl-btn" onclick={nextTrack} aria-label="Next" title="Next">
            <svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor">
              <path d="M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z" />
            </svg>
          </button>
          <span class="ytm-time tabular">{formatTime(currentTime, true)} / {formatTime(safeDuration, true)}</span>
        </div>

        <button class="ytm-bar-center" onclick={toggleNowPlaying}>
          <div class="pb-art"><MediaImage src={artSrc(currentTrack.artUrl)} alt="" /></div>
          <div class="pb-info">
            <div class="pb-title">
              {#if currentTrack.isOnline}<span class="globe-mini">🌐</span>{/if}
              {currentTrack.title}
            </div>
            <div class="pb-artist">
              {#if audioLoading}Loading…{:else}{currentTrack.artist} • {currentTrack.album}{/if}
            </div>
          </div>
        </button>

        <div class="ytm-bar-right">
          <!-- Mobile quick play/pause button -->
          <button class="play-circle mobile-only-play" onclick={toggleAudioPlay} aria-label="Play or pause">
            {#if audioLoading}
              <span class="play-spin"></span>
            {:else if isPlaying}
              <svg viewBox="0 0 24 24" width="20" height="20" fill="currentColor">
                <rect x="6" y="4" width="4.5" height="16" rx="1.4" />
                <rect x="13.5" y="4" width="4.5" height="16" rx="1.4" />
              </svg>
            {:else}
              <svg viewBox="0 0 24 24" width="20" height="20" fill="currentColor">
                <path d="M7 4.5v15l13-7.5z" />
              </svg>
            {/if}
          </button>

          <button
            class="ytm-ctrl-btn"
            class:lit={likedIds.has(String(currentTrack.id))}
            onclick={() => toggleLike(currentTrack)}
            aria-label="Like"
            title="Like"
          >
            <svg viewBox="0 0 24 24" width="21" height="21" fill={likedIds.has(String(currentTrack.id)) ? 'currentColor' : 'none'} stroke="currentColor" stroke-width="2">
              <path d="M20.84 4.61a5.5 5.5 0 00-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 00-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 000-7.78z" stroke-linejoin="round" />
            </svg>
          </button>

          <button
            class="ytm-ctrl-btn vol-hide"
            onclick={() => {
              muted = !muted;
              if (audioEl) audioEl.muted = muted;
            }}
            aria-label="Mute"
            title="Mute"
          >
            {#if muted || volume === 0}
              <svg viewBox="0 0 24 24" width="21" height="21" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M11 5L6 9H2v6h4l5 4V5zM23 9l-6 6M17 9l6 6" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
            {:else}
              <svg viewBox="0 0 24 24" width="21" height="21" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M11 5L6 9H2v6h4l5 4V5zM15.5 8.5a5 5 0 010 7M19 5a10 10 0 010 14" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
            {/if}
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

          <button class="ytm-ctrl-btn vol-hide" class:lit={repeatMode !== 'off'} onclick={cycleRepeat} aria-label="Repeat" title="Repeat">
            <svg viewBox="0 0 24 24" width="21" height="21" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M17 1l4 4-4 4" stroke-linecap="round" stroke-linejoin="round" />
              <path d="M3 11V9a4 4 0 014-4h14M7 23l-4-4 4-4" stroke-linecap="round" stroke-linejoin="round" />
              <path d="M21 13v2a4 4 0 01-4 4H3" stroke-linecap="round" stroke-linejoin="round" />
            </svg>
            {#if repeatMode === 'one'}<span class="rep-one">1</span>{/if}
          </button>

          <button class="ytm-ctrl-btn vol-hide" class:lit={shuffle} onclick={() => (shuffle = !shuffle)} aria-label="Shuffle" title="Shuffle">
            <svg viewBox="0 0 24 24" width="21" height="21" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M16 3h5v5M4 20L21 3M21 16v5h-5M15 15l6 6M4 4l5 5" stroke-linecap="round" stroke-linejoin="round" />
            </svg>
          </button>

          <button
            class="ytm-ctrl-btn"
            onclick={toggleNowPlaying}
            aria-label={showNowPlaying ? 'Minimize player' : 'Expand player'}
            title={showNowPlaying ? 'Minimize' : 'Expand Now Playing'}
          >
            <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="2.4">
              {#if showNowPlaying}
                <path d="M6 9l6 6 6-6" stroke-linecap="round" stroke-linejoin="round" />
              {:else}
                <path d="M18 15l-6-6-6 6" stroke-linecap="round" stroke-linejoin="round" />
              {/if}
            </svg>
          </button>
        </div>
      </footer>
    {/if}

    <!-- Mobile Bottom Navigation -->
    <nav class="mobile-nav">
      <button class:active={activeTab === 'music'} onclick={() => { activeTab = 'music'; closeNowPlaying(); }}>JK Music</button>
      <button class:active={activeTab === 'videos'} onclick={() => { activeTab = 'videos'; closeNowPlaying(); }}>JK Videos</button>
      <button class:active={activeTab === 'settings'} onclick={() => { activeTab = 'settings'; closeNowPlaying(); }}>Settings</button>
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
  .play-spin {
    width: 20px; height: 20px; border: 2.5px solid rgba(255, 255, 255, 0.3);
    border-top-color: #fff; border-radius: 50%; animation: spin 0.75s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }

  .music-bg { background: var(--music) !important; color: #fff !important; }
  .mt-12 { margin-top: 12px; }

  .shell {
    --sidebar-w: 236px;
    position: relative;
    height: 100%;
    width: 100%;
    display: grid;
    grid-template-columns: var(--sidebar-w) 1fr;
    overflow: hidden;
  }
  .ambient-bg {
    position: fixed; inset: -10%; background-size: cover; background-position: center;
    filter: blur(95px) saturate(1.35); opacity: 0.14; pointer-events: none; z-index: 0;
  }

  .sidebar {
    position: relative; z-index: 48; display: flex; flex-direction: column;
    padding: 18px 12px 96px; background: var(--bg-sidebar); border-right: 1px solid var(--border);
    backdrop-filter: blur(20px); overflow-y: auto;
  }
  .logo-row { display: flex; align-items: center; gap: 11px; padding: 4px 8px 18px; }
  .logo-title { font-size: 16.5px; font-weight: 700; letter-spacing: -0.02em; }
  .logo-sub { font-size: 11px; color: var(--text-dim); }
  .nav-list { display: flex; flex-direction: column; gap: 4px; flex: 1; }
  .nav-item {
    display: flex; align-items: center; gap: 11px; padding: 10px 12px; border-radius: 12px;
    font-size: 14px; font-weight: 500; color: var(--text-muted);
    transition: background-color 0.14s ease, color 0.14s ease;
  }
  .nav-item:hover { background: var(--bg-row-hover); color: var(--text); }
  .nav-item.active { background: var(--video-soft); color: var(--video-bright); font-weight: 600; }
  .nav-item.music-nav.active { background: var(--music-soft); color: var(--music); }
  .nav-count { margin-left: auto; font-style: normal; font-size: 11.5px; color: var(--text-dim); }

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

  .content { flex: 1; overflow-y: auto; padding: 20px 26px 124px; }
  .section { margin-top: 28px; }
  .section.first { margin-top: 16px; }
  .sec-head { display: flex; align-items: flex-end; justify-content: space-between; gap: 12px; margin-bottom: 14px; flex-wrap: wrap; }
  .sec-head h2 { font-size: 19px; font-weight: 700; letter-spacing: -0.02em; display: flex; align-items: center; gap: 7px; }
  .kicker { font-size: 10.5px; font-weight: 700; letter-spacing: 0.08em; color: var(--text-dim); margin-bottom: 2px; }
  .sync-pill {
    padding: 4px 10px; border-radius: 99px; background: rgba(34, 197, 94, 0.14);
    color: var(--green); font-size: 11.5px; font-weight: 600;
  }
  .globe-badge { font-size: 16px; }
  .globe-mini { font-size: 11.5px; margin-right: 4px; }
  .action-row { display: flex; gap: 8px; flex-wrap: wrap; }
  .primary-btn { padding: 8px 16px; border-radius: 10px; background: var(--video); color: #fff; font-size: 13px; font-weight: 600; }
  .ghost-btn { padding: 8px 14px; border-radius: 10px; background: var(--bg-input); border: 1px solid var(--border); font-size: 13px; font-weight: 600; color: var(--text-muted); }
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
  .qp-playlist-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(168px, 1fr)); gap: 12px; }
  .quick-pl-card {
    display: flex; align-items: center; gap: 12px; padding: 14px 15px; border-radius: var(--radius-md);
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
  .most-grad .qpl-icon { background: linear-gradient(135deg, #f59e0b, #b45309); }
  .all-grad .qpl-icon { background: linear-gradient(135deg, #10b981, #047857); }
  .qpl-title { font-size: 14px; font-weight: 600; }
  .qpl-sub { font-size: 12px; color: var(--text-muted); margin-top: 2px; }

  /* Quick Picks grid */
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
  .music-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(156px, 1fr)); gap: 14px; }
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
    position: absolute; right: 8px; bottom: 8px; z-index: 2; width: 36px; height: 36px; border-radius: 50%;
    display: flex; align-items: center; justify-content: center; font-size: 13px; opacity: 0;
    transition: opacity 0.15s ease;
  }
  .music-card:hover .play-fab { opacity: 1; }
  .card-title { font-size: 13.5px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .card-sub { font-size: 12px; color: var(--text-muted); margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

  /* Music Folders with Thumbnail inside Folder Icon Shape */
  .music-folder-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); gap: 12px; }
  .mf-card {
    display: flex; align-items: center; gap: 12px; padding: 10px 12px; border-radius: 13px;
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
  }
  .mf-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .mini-folder-icon {
    position: relative; width: 52px; height: 46px; padding-top: 6px; flex-shrink: 0;
  }
  .mini-folder-tab {
    position: absolute; top: 0; left: 0; width: 22px; height: 9px;
    border-radius: 5px 5px 0 0; background: var(--music); opacity: 0.85;
  }
  .mini-folder-body {
    width: 100%; height: 40px; border-radius: 0 8px 8px 8px; overflow: hidden;
    border: 1.5px solid var(--music);
  }
  .mf-meta { min-width: 0; }

  /* Collection Detail Header */
  .col-header { margin-bottom: 20px; display: flex; flex-direction: column; gap: 14px; align-items: flex-start; }
  .col-hero { display: flex; align-items: center; gap: 20px; flex-wrap: wrap; }
  .col-cover { width: 148px; height: 148px; border-radius: 16px; overflow: hidden; flex-shrink: 0; }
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

  /* Video Folders (Folder Icon Shape with Thumbnail Inside, NO 0 B size!) */
  .view-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 18px; }
  .seg-tabs { display: inline-flex; gap: 4px; padding: 4px; border-radius: 12px; background: var(--bg-input); border: 1px solid var(--border); }
  .seg-tabs button { padding: 7px 14px; border-radius: 9px; font-size: 13px; font-weight: 600; color: var(--text-muted); }
  .seg-tabs button.active { background: var(--video); color: #fff; }

  .folder-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(226px, 1fr)); gap: 18px; }
  .folder-card {
    padding: 12px; border-radius: var(--radius-md); background: var(--bg-card); border: 1px solid var(--border);
    text-align: left; transition: background-color 0.15s ease, border-color 0.15s ease;
  }
  .folder-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .folder-shape { position: relative; padding-top: 10px; }
  .folder-tab {
    position: absolute; top: 0; left: 0; width: 42%; height: 14px;
    border-radius: 8px 10px 0 0; background: var(--video); opacity: 0.85;
  }
  .folder-thumb {
    position: relative; width: 100%; aspect-ratio: 16 / 9;
    border-radius: 0 11px 11px 11px; overflow: hidden;
    border: 1.5px solid rgba(99, 102, 241, 0.5);
  }
  .folder-scrim { position: absolute; inset: 0; z-index: 2; background: linear-gradient(0deg, rgba(0, 0, 0, 0.65), transparent 55%); pointer-events: none; }
  .folder-count {
    position: absolute; right: 8px; bottom: 7px; z-index: 3; padding: 3px 8px; border-radius: 7px;
    background: rgba(0, 0, 0, 0.74); color: #fff; font-size: 11.5px; font-weight: 600;
  }
  .folder-info { padding: 10px 2px 2px; }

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
  .logout-btn { padding: 8px 16px; border-radius: 10px; background: var(--music-soft); color: var(--music); font-size: 13px; font-weight: 600; }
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

  /* YouTube Music-Style Bottom Player Bar (Bigger Icons + Grayout Loading State) */
  .ytm-bar {
    position: fixed; left: 0; right: 0; bottom: 0; z-index: 55; height: 82px;
    padding: 0 22px; display: grid; grid-template-columns: auto 1fr auto; align-items: center; gap: 20px;
    background: var(--bg-player); border-top: 1px solid var(--border); backdrop-filter: blur(24px);
    transition: opacity 0.2s ease, filter 0.2s ease;
  }
  .ytm-bar.is-loading {
    filter: saturate(0.25);
    opacity: 0.72;
  }
  .ytm-top-progress {
    position: absolute; left: 0; right: 0; top: -3px; width: 100%; height: 4px !important; border-radius: 0 !important;
  }
  .ytm-bar-left { display: flex; align-items: center; gap: 10px; }
  .ytm-time { font-size: 12.5px; color: var(--text-muted); margin-left: 8px; }
  .ytm-bar-center {
    display: flex; align-items: center; justify-content: center; gap: 13px; min-width: 0; max-width: 540px; margin: 0 auto; text-align: left;
  }
  .pb-art { width: 48px; height: 48px; border-radius: 8px; overflow: hidden; flex-shrink: 0; }
  .pb-info { min-width: 0; }
  .pb-title { font-size: 14.5px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .pb-artist { font-size: 12.5px; color: var(--text-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .ytm-bar-right { display: flex; align-items: center; gap: 8px; }
  .pb-vol { width: 92px; }
  .ytm-ctrl-btn {
    position: relative; width: 40px; height: 40px; border-radius: 50%;
    color: var(--text-muted); display: inline-flex; align-items: center; justify-content: center;
    transition: background-color 0.14s ease, color 0.14s ease;
  }
  .ytm-ctrl-btn:hover { color: var(--text); background: var(--bg-row-hover); }
  .ytm-ctrl-btn.lit { color: var(--music); }
  .rep-one {
    position: absolute; font-size: 9px; font-weight: 800; bottom: 5px; right: 5px;
    background: var(--music); color: #fff; width: 13px; height: 13px; border-radius: 50%;
    display: inline-flex; align-items: center; justify-content: center;
  }
  .play-circle {
    width: 46px; height: 46px; border-radius: 50%; background: rgba(255, 255, 255, 0.12); color: var(--text);
    display: inline-flex; align-items: center; justify-content: center;
    transition: background-color 0.14s ease;
  }
  .play-circle:hover { background: var(--music); color: #fff; }
  .mobile-only-play { display: none; width: 40px; height: 40px; background: var(--music); color: #fff; }

  .mobile-nav { display: none; }

  /* Tablet */
  @media (max-width: 1024px) {
    .shell { --sidebar-w: 200px; }
    .content { padding: 18px 18px 124px; }
    .pb-vol { width: 68px; }
  }

  /* Mobile */
  @media (max-width: 860px) {
    .shell { grid-template-columns: 1fr; }
    .sidebar { display: none; }
    .topbar { padding: 10px 12px; }
    .content { padding: 14px 12px 156px; }
    .tr-album, .tr-idx, .ytm-time, .vol-hide { display: none; }
    .ytm-bar { bottom: 56px; height: 68px; padding: 0 12px; grid-template-columns: 1fr auto; gap: 10px; }
    .ytm-bar-left { display: none; }
    .ytm-bar-center { margin: 0; justify-content: flex-start; max-width: none; }
    .mobile-only-play { display: inline-flex; }
    .music-grid { grid-template-columns: repeat(auto-fill, minmax(136px, 1fr)); gap: 10px; }
    .folder-grid { grid-template-columns: repeat(auto-fill, minmax(160px, 1fr)); gap: 12px; }
    .video-grid { grid-template-columns: repeat(auto-fill, minmax(170px, 1fr)); gap: 12px; }
    .mobile-nav {
      position: fixed; left: 0; right: 0; bottom: 0; height: 56px; z-index: 40;
      display: grid; grid-template-columns: repeat(3, 1fr); background: var(--bg-sidebar); border-top: 1px solid var(--border);
    }
    .mobile-nav button { font-size: 13px; font-weight: 600; color: var(--text-muted); }
    .mobile-nav button.active { color: var(--music); }
  }
</style>
