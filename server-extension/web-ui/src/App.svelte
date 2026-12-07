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

  const THEME_KEY = 'jk_web_theme';
  const ANIM_KEY = 'jk_web_animations';

  let checkingAuth = $state(true);
  let authenticated = $state(false);
  let sessionInfo = $state(null);

  // Theme & Motion preferences
  let themeMode = $state('dark'); // dark | light | system
  let resolvedTheme = $state('dark');
  let animationsEnabled = $state(true);

  let activeTab = $state('home'); // home | music | videos | settings
  let musicSubTab = $state('tracks'); // tracks | albums | artists | online
  let videoSubTab = $state('folders'); // folders | all
  let selectedAlbum = $state('');
  let selectedArtist = $state('');
  let selectedFolder = $state('');
  let searchQuery = $state('');

  let summary = $state(null);
  let tracks = $state([]);
  let albums = $state([]);
  let artists = $state([]);
  let videos = $state([]);
  let folders = $state([]);
  let devices = $state([]);
  let loadingData = $state(false);

  // Online music extension state
  let onlineAvailable = $state(false);
  let onlineExtensions = $state([]);
  let onlineQuery = $state('');
  let onlineTracks = $state([]);
  let onlineLoading = $state(false);
  let onlineDebounce = null;

  // Audio player state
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
  let showQueueDrawer = $state(false);
  let showNowPlaying = $state(false);

  // Video player modal state
  let activeVideo = $state(null);

  const currentTrack = $derived(
    currentIndex >= 0 && currentIndex < queue.length ? queue[currentIndex] : null
  );

  const audioSeekPct = $derived(
    duration > 0 ? Math.min(100, Math.max(0, (currentTime / duration) * 100)) : 0
  );
  const audioVolPct = $derived(muted ? 0 : Math.min(100, Math.max(0, volume * 100)));

  const greeting = $derived.by(() => {
    const h = new Date().getHours();
    if (h < 12) return 'Good morning';
    if (h < 17) return 'Good afternoon';
    if (h < 22) return 'Good evening';
    return 'Late night listening';
  });

  const filteredTracks = $derived.by(() => {
    let list = tracks;
    if (selectedAlbum) list = list.filter((t) => t.album === selectedAlbum);
    if (selectedArtist) list = list.filter((t) => t.artist === selectedArtist);
    const q = searchQuery.trim().toLowerCase();
    if (q) {
      list = list.filter(
        (t) =>
          t.title.toLowerCase().includes(q) ||
          t.artist.toLowerCase().includes(q) ||
          t.album.toLowerCase().includes(q)
      );
    }
    return list;
  });

  const filteredVideos = $derived.by(() => {
    let list = videos;
    if (selectedFolder) list = list.filter((v) => v.folder === selectedFolder);
    const q = searchQuery.trim().toLowerCase();
    if (q) {
      list = list.filter(
        (v) => v.title.toLowerCase().includes(q) || v.folder.toLowerCase().includes(q)
      );
    }
    return list;
  });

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

  function toggleQuickTheme() {
    applyTheme(resolvedTheme === 'dark' ? 'light' : 'dark');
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

  async function loadAllLibrary(forceRefresh = false) {
    loadingData = true;
    const qs = forceRefresh ? '?refresh=1' : '';
    try {
      const sum = await apiFetch(`/api/v1/library/summary${qs}`);
      summary = sum;
      const calls = [];
      if (sum.musicEnabled) {
        calls.push(
          apiFetch(`/api/v1/music/tracks${qs}`).then((r) => (tracks = r.tracks || [])),
          apiFetch('/api/v1/music/albums').then((r) => (albums = r.albums || [])),
          apiFetch('/api/v1/music/artists').then((r) => (artists = r.artists || [])),
          apiFetch('/api/v1/online/status').then((r) => {
            onlineAvailable = !!r.available;
            onlineExtensions = r.extensions || [];
          })
        );
      } else {
        tracks = [];
        albums = [];
        artists = [];
        onlineAvailable = false;
        onlineExtensions = [];
      }
      if (sum.videoEnabled) {
        calls.push(
          apiFetch(`/api/v1/videos/list${qs}`).then((r) => (videos = r.videos || [])),
          apiFetch('/api/v1/videos/folders').then((r) => (folders = r.folders || []))
        );
      } else {
        videos = [];
        folders = [];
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

  function scheduleOnlineSearch(q) {
    onlineQuery = q;
    clearTimeout(onlineDebounce);
    const trimmed = q.trim();
    if (!trimmed) {
      onlineTracks = [];
      onlineLoading = false;
      return;
    }
    onlineLoading = true;
    onlineDebounce = setTimeout(async () => {
      try {
        const res = await apiFetch(`/api/v1/online/search?q=${encodeURIComponent(trimmed)}`);
        onlineTracks = res.tracks || [];
      } catch {
        onlineTracks = [];
      } finally {
        onlineLoading = false;
      }
    }, 350);
  }

  function playFromList(list, index) {
    if (!list || !list.length) return;
    queue = [...list];
    currentIndex = Math.max(0, Math.min(index, list.length - 1));
    startCurrentTrack();
  }

  function shufflePlayAll() {
    const source = musicSubTab === 'online' ? onlineTracks : filteredTracks;
    if (!source.length) return;
    const copy = [...source];
    for (let i = copy.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [copy[i], copy[j]] = [copy[j], copy[i]];
    }
    shuffle = true;
    queue = copy;
    currentIndex = 0;
    startCurrentTrack();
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
    audioEl.src = mediaUrl(tr.streamUrl);
    audioEl.volume = muted ? 0 : volume;
    audioEl.play().catch(() => {});
    updateMediaSession(tr);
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

  function nextTrack() {
    if (!queue.length) return;
    if (repeatMode === 'one') {
      if (audioEl) {
        audioEl.currentTime = 0;
        audioEl.play().catch(() => {});
      }
      return;
    }
    if (shuffle && queue.length > 1) {
      let nextIdx = currentIndex;
      while (nextIdx === currentIndex) {
        nextIdx = Math.floor(Math.random() * queue.length);
      }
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
      audioEl.currentTime = 0;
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
    try {
      await apiFetch('/api/v1/auth/logout', { method: 'POST' });
    } catch {}
    setStoredToken('');
    authenticated = false;
    sessionInfo = null;
    if (audioEl) audioEl.pause();
    activeVideo = null;
  }

  function handleGlobalKey(e) {
    if (!authenticated || activeVideo) return;
    if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return;
    if (e.key === ' ') {
      if (currentTrack) {
        e.preventDefault();
        toggleAudioPlay();
      }
    } else if (e.key === 'ArrowRight' && currentTrack && audioEl) {
      audioEl.currentTime = Math.min(duration || 0, (audioEl.currentTime || 0) + 10);
    } else if (e.key === 'ArrowLeft' && currentTrack && audioEl) {
      audioEl.currentTime = Math.max(0, (audioEl.currentTime || 0) - 10);
    } else if (e.key.toLowerCase() === 'm' && currentTrack && audioEl) {
      muted = !muted;
      audioEl.muted = muted;
    } else if (e.key === 'Escape') {
      showNowPlaying = false;
      showQueueDrawer = false;
    }
  }

  onMount(() => {
    try {
      const savedTheme = localStorage.getItem(THEME_KEY) || 'dark';
      const savedAnim = localStorage.getItem(ANIM_KEY) !== 'off';
      applyTheme(savedTheme);
      applyAnimations(savedAnim);
    } catch {
      applyTheme('dark');
      applyAnimations(true);
    }
    checkSession();
    window.addEventListener('keydown', handleGlobalKey);
  });

  onDestroy(() => {
    clearTimeout(onlineDebounce);
    window.removeEventListener('keydown', handleGlobalKey);
  });
</script>

<!-- Hidden persistent HTML5 Audio element -->
<audio
  bind:this={audioEl}
  onplay={() => (isPlaying = true)}
  onpause={() => (isPlaying = false)}
  ontimeupdate={() => (currentTime = audioEl?.currentTime || 0)}
  onloadedmetadata={() => (duration = audioEl?.duration || (currentTrack?.durationMs || 0) / 1000)}
  onended={nextTrack}
></audio>

{#if checkingAuth}
  <div class="splash">
    <div class="spinner"></div>
  </div>
{:else if !authenticated}
  <PairingScreen onPaired={() => checkSession()} />
{:else}
  <div class="shell">
    <!-- Subtle ambient album-art background glow (dark mode only for crisp light mode) -->
    {#if currentTrack && resolvedTheme === 'dark'}
      <div class="ambient-bg" style="background-image: url('{artSrc(currentTrack.artUrl)}')"></div>
    {/if}

    <!-- Desktop Sidebar -->
    <aside class="sidebar">
      <div class="logo-row">
        <svg viewBox="0 0 64 64" width="34" height="34">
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
          <div class="logo-sub">Unified Server</div>
        </div>
      </div>

      <nav class="nav-list">
        <button class="nav-item" class:active={activeTab === 'home'} onclick={() => (activeTab = 'home')}>
          <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M3 9.5L12 3l9 6.5V20a1 1 0 01-1 1h-5.5v-6.5h-5V21H4a1 1 0 01-1-1V9.5z" stroke-linejoin="round" />
          </svg>
          <span>Home</span>
        </button>

        {#if summary?.musicEnabled !== false}
          <button
            class="nav-item music-nav"
            class:active={activeTab === 'music'}
            onclick={() => {
              activeTab = 'music';
              selectedAlbum = '';
              selectedArtist = '';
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
              selectedFolder = '';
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

        <button class="nav-item" class:active={activeTab === 'settings'} onclick={() => (activeTab = 'settings')}>
          <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2">
            <circle cx="12" cy="12" r="3" />
            <path d="M19.4 15a1.65 1.65 0 00.33 1.82l.06.06a2 2 0 11-2.83 2.83l-.06-.06a1.65 1.65 0 00-1.82-.33 1.65 1.65 0 00-1 1.51V21a2 2 0 11-4 0v-.09A1.65 1.65 0 009 19.4a1.65 1.65 0 00-1.82.33l-.06.06a2 2 0 11-2.83-2.83l.06-.06a1.65 1.65 0 00.33-1.82 1.65 1.65 0 00-1.51-1H3a2 2 0 110-4h.09A1.65 1.65 0 004.6 9a1.65 1.65 0 00-.33-1.82l-.06-.06a2 2 0 112.83-2.83l.06.06a1.65 1.65 0 001.82.33H9a1.65 1.65 0 001-1.51V3a2 2 0 114 0v.09a1.65 1.65 0 001 1.51 1.65 1.65 0 001.82-.33l.06-.06a2 2 0 112.83 2.83l-.06.06a1.65 1.65 0 00-.33 1.82V9c.26.604.852.997 1.51 1H21a2 2 0 110 4h-.09a1.65 1.65 0 00-1.51 1z" />
          </svg>
          <span>Settings</span>
        </button>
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
      <!-- Top Bar -->
      <header class="topbar">
        <div class="search-box">
          <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="2">
            <circle cx="11" cy="11" r="7" />
            <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
          </svg>
          <input
            type="text"
            placeholder={musicSubTab === 'online' && activeTab === 'music'
              ? 'Search online music via extension…'
              : 'Search songs, albums, artists, videos…'}
            value={musicSubTab === 'online' && activeTab === 'music' ? onlineQuery : searchQuery}
            oninput={(e) => {
              const v = e.target.value;
              if (musicSubTab === 'online' && activeTab === 'music') {
                scheduleOnlineSearch(v);
              } else {
                searchQuery = v;
                if (v.trim() && activeTab === 'home') {
                  activeTab = summary?.musicEnabled !== false ? 'music' : 'videos';
                }
              }
            }}
          />
          {#if (musicSubTab === 'online' && activeTab === 'music' ? onlineQuery : searchQuery)}
            <button
              class="clear-btn"
              onclick={() => {
                if (musicSubTab === 'online' && activeTab === 'music') scheduleOnlineSearch('');
                else searchQuery = '';
              }}
            >
              ✕
            </button>
          {/if}
        </div>

        <button class="top-icon-btn" onclick={toggleQuickTheme} title="Toggle Dark / Light Mode">
          {#if resolvedTheme === 'dark'}
            <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2">
              <circle cx="12" cy="12" r="4" />
              <path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41" stroke-linecap="round" />
            </svg>
          {:else}
            <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M21 12.79A9 9 0 1111.21 3 7 7 0 0021 12.79z" stroke-linejoin="round" />
            </svg>
          {/if}
        </button>

        <button
          class="refresh-btn"
          onclick={() => loadAllLibrary(true)}
          disabled={loadingData}
          title="Rescan phone library"
        >
          {loadingData ? 'Syncing…' : 'Sync'}
        </button>
      </header>

      <!-- Scrollable View Area -->
      <div class="content">
        {#key activeTab + ':' + musicSubTab + ':' + videoSubTab + ':' + selectedFolder + ':' + selectedAlbum + ':' + selectedArtist}
          <div class="view-animate">
            {#if activeTab === 'home'}
              <section class="hero">
                <h1>{greeting}</h1>
                <p class="hero-sub">Streaming live from your phone over local Wi-Fi</p>
                {#if summary}
                  <div class="stat-row">
                    <button class="stat-card" onclick={() => (activeTab = 'music')}>
                      <span class="stat-val tabular music-txt">{summary.trackCount}</span>
                      <span class="stat-lbl">Songs</span>
                    </button>
                    <button class="stat-card" onclick={() => { activeTab = 'music'; musicSubTab = 'albums'; }}>
                      <span class="stat-val tabular">{summary.albumCount}</span>
                      <span class="stat-lbl">Albums</span>
                    </button>
                    <button class="stat-card" onclick={() => { activeTab = 'videos'; videoSubTab = 'all'; }}>
                      <span class="stat-val tabular video-txt">{summary.videoCount}</span>
                      <span class="stat-lbl">Videos</span>
                    </button>
                    <button class="stat-card" onclick={() => { activeTab = 'videos'; videoSubTab = 'folders'; }}>
                      <span class="stat-val tabular">{summary.folderCount}</span>
                      <span class="stat-lbl">Video Folders</span>
                    </button>
                  </div>
                {/if}
              </section>

              {#if summary?.recentTracks?.length}
                <section class="section">
                  <div class="sec-head">
                    <h2>Recently Added Music</h2>
                    <button class="link-btn music-txt" onclick={() => (activeTab = 'music')}>See all</button>
                  </div>
                  <div class="music-grid">
                    {#each summary.recentTracks.slice(0, 12) as tr, idx}
                      <button
                        class="music-card"
                        class:playing={currentTrack?.id === tr.id}
                        onclick={() => playFromList(summary.recentTracks, idx)}
                      >
                        <div class="art-wrap">
                          <img src={artSrc(tr.artUrl)} alt={tr.title} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                          <div class="art-fallback">♪</div>
                          <div class="play-fab music-bg">▶</div>
                        </div>
                        <div class="card-title">{tr.title}</div>
                        <div class="card-sub">{tr.artist}</div>
                      </button>
                    {/each}
                  </div>
                </section>
              {/if}

              {#if summary?.recentVideos?.length}
                <section class="section">
                  <div class="sec-head">
                    <h2>Recent Videos</h2>
                    <button class="link-btn video-txt" onclick={() => (activeTab = 'videos')}>See all</button>
                  </div>
                  <div class="video-grid">
                    {#each summary.recentVideos.slice(0, 8) as vid}
                      <button class="video-card" onclick={() => openVideo(vid)}>
                        <div class="thumb-wrap">
                          <img src={mediaUrl(vid.thumbUrl)} alt={vid.title} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                          <div class="thumb-play">▶</div>
                          <span class="dur-pill tabular">{formatTime(vid.durationMs)}</span>
                          {#if resolutionBadge(vid.width, vid.height)}
                            <span class="res-pill">{resolutionBadge(vid.width, vid.height)}</span>
                          {/if}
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

            {:else if activeTab === 'music'}
              <div class="view-header">
                <div class="seg-tabs music-seg">
                  <button class:active={musicSubTab === 'tracks'} onclick={() => { musicSubTab = 'tracks'; selectedAlbum = ''; selectedArtist = ''; }}>
                    All Songs ({tracks.length})
                  </button>
                  <button class:active={musicSubTab === 'albums'} onclick={() => { musicSubTab = 'albums'; selectedAlbum = ''; selectedArtist = ''; }}>
                    Albums ({albums.length})
                  </button>
                  <button class:active={musicSubTab === 'artists'} onclick={() => { musicSubTab = 'artists'; selectedAlbum = ''; selectedArtist = ''; }}>
                    Artists ({artists.length})
                  </button>
                  {#if onlineAvailable}
                    <button class:active={musicSubTab === 'online'} onclick={() => { musicSubTab = 'online'; selectedAlbum = ''; selectedArtist = ''; }}>
                      Online
                    </button>
                  {/if}
                </div>
                <div class="action-row">
                  {#if selectedAlbum || selectedArtist}
                    <button class="ghost-btn" onclick={() => { selectedAlbum = ''; selectedArtist = ''; }}>
                      ← Back
                    </button>
                  {/if}
                  {#if musicSubTab !== 'online' || onlineTracks.length}
                    <button class="primary-btn music-bg" onclick={shufflePlayAll}>Shuffle Play</button>
                  {/if}
                </div>
              </div>

              {#if musicSubTab === 'online'}
                <div class="online-banner">
                  <div class="online-search-bar">
                    <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2">
                      <circle cx="11" cy="11" r="7" />
                      <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
                    </svg>
                    <input
                      type="text"
                      placeholder="Search any song, artist, or album online…"
                      value={onlineQuery}
                      oninput={(e) => scheduleOnlineSearch(e.target.value)}
                    />
                    {#if onlineLoading}<span class="online-spin"></span>{/if}
                  </div>
                  <div class="online-source-note">
                    Powered by {onlineExtensions.map((e) => e.name).join(', ')} on your phone
                  </div>
                </div>

                {#if onlineTracks.length}
                  <div class="track-list">
                    {#each onlineTracks as tr, idx (tr.id)}
                      <div
                        class="track-row"
                        class:active={currentTrack?.id === tr.id}
                        role="button"
                        tabindex="0"
                        onclick={() => playFromList(onlineTracks, idx)}
                        onkeydown={(e) => e.key === 'Enter' && playFromList(onlineTracks, idx)}
                      >
                        <div class="tr-idx tabular">
                          <span class="idx-num">{idx + 1}</span>
                          <span class="idx-play">▶</span>
                        </div>
                        <div class="tr-thumb">
                          <img src={artSrc(tr.artUrl)} alt="" loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                          <span>♪</span>
                        </div>
                        <div class="tr-meta">
                          <div class="tr-title">{tr.title}</div>
                          <div class="tr-sub">{tr.artist}</div>
                        </div>
                        <span class="online-pill">{tr.sourceName || 'Online'}</span>
                        {#if currentTrack?.id === tr.id && isPlaying}
                          <div class="eq-bars"><span></span><span></span><span></span></div>
                        {/if}
                        <span class="tr-dur tabular">{formatTime(tr.durationMs)}</span>
                        <button
                          class="tr-add"
                          title="Add to queue"
                          onclick={(e) => {
                            e.stopPropagation();
                            addToQueue(tr);
                          }}
                        >
                          +
                        </button>
                      </div>
                    {/each}
                  </div>
                {:else if onlineQuery.trim() && !onlineLoading}
                  <div class="empty-msg">No online songs found for "{onlineQuery}".</div>
                {:else if !onlineQuery.trim()}
                  <div class="empty-msg">Type a song or artist name above to stream online music directly on your desktop.</div>
                {/if}

              {:else if musicSubTab === 'albums' && !selectedAlbum}
                <div class="music-grid">
                  {#each albums as alb}
                    <button class="music-card" onclick={() => { selectedAlbum = alb.name; musicSubTab = 'tracks'; }}>
                      <div class="art-wrap">
                        <img src={artSrc(alb.artUrl)} alt={alb.name} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                        <div class="art-fallback">♪</div>
                      </div>
                      <div class="card-title">{alb.name}</div>
                      <div class="card-sub">{alb.artist} • {alb.trackCount} songs</div>
                    </button>
                  {/each}
                </div>
              {:else if musicSubTab === 'artists' && !selectedArtist}
                <div class="music-grid">
                  {#each artists as art}
                    <button class="music-card" onclick={() => { selectedArtist = art.name; musicSubTab = 'tracks'; }}>
                      <div class="art-wrap round">
                        <img src={artSrc(art.artUrl)} alt={art.name} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                        <div class="art-fallback">♫</div>
                      </div>
                      <div class="card-title">{art.name}</div>
                      <div class="card-sub">{art.trackCount} songs • {art.albumCount} albums</div>
                    </button>
                  {/each}
                </div>
              {:else}
                {#if selectedAlbum || selectedArtist}
                  <h2 class="filter-heading">{selectedAlbum || selectedArtist}</h2>
                {/if}
                <div class="track-list">
                  {#each filteredTracks as tr, idx (tr.id)}
                    <div
                      class="track-row"
                      class:active={currentTrack?.id === tr.id}
                      role="button"
                      tabindex="0"
                      onclick={() => playFromList(filteredTracks, idx)}
                      onkeydown={(e) => e.key === 'Enter' && playFromList(filteredTracks, idx)}
                    >
                      <div class="tr-idx tabular">
                        <span class="idx-num">{idx + 1}</span>
                        <span class="idx-play">▶</span>
                      </div>
                      <div class="tr-thumb">
                        <img src={artSrc(tr.artUrl)} alt="" loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                        <span>♪</span>
                      </div>
                      <div class="tr-meta">
                        <div class="tr-title">{tr.title}</div>
                        <div class="tr-sub">{tr.artist}</div>
                      </div>
                      <div class="tr-album">{tr.album}</div>
                      {#if currentTrack?.id === tr.id && isPlaying}
                        <div class="eq-bars"><span></span><span></span><span></span></div>
                      {/if}
                      <span class="tr-dur tabular">{formatTime(tr.durationMs)}</span>
                      <button
                        class="tr-add"
                        title="Add to queue"
                        onclick={(e) => {
                          e.stopPropagation();
                          addToQueue(tr);
                        }}
                      >
                        +
                      </button>
                    </div>
                  {/each}
                  {#if !filteredTracks.length}
                    <div class="empty-msg">No matching songs found.</div>
                  {/if}
                </div>
              {/if}

            {:else if activeTab === 'videos'}
              <div class="view-header">
                <div class="seg-tabs video-seg">
                  <button
                    class:active={videoSubTab === 'folders'}
                    onclick={() => {
                      videoSubTab = 'folders';
                      selectedFolder = '';
                    }}
                  >
                    Folders ({folders.length})
                  </button>
                  <button
                    class:active={videoSubTab === 'all'}
                    onclick={() => {
                      videoSubTab = 'all';
                      selectedFolder = '';
                    }}
                  >
                    All Videos ({videos.length})
                  </button>
                </div>

                {#if selectedFolder}
                  <button class="ghost-btn" onclick={() => (selectedFolder = '')}>
                    ← All Folders
                  </button>
                {/if}
              </div>

              {#if videoSubTab === 'folders' && !selectedFolder && !searchQuery.trim()}
                <div class="folder-grid">
                  {#each folders as f}
                    <button class="folder-card" onclick={() => (selectedFolder = f.name)}>
                      <div class="folder-thumb">
                        <img src={mediaUrl(f.thumbUrl)} alt={f.name} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                        <div class="folder-scrim"></div>
                        <span class="folder-count tabular">{f.videoCount} videos</span>
                      </div>
                      <div class="folder-info">
                        <div class="folder-name-row">
                          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" class="video-txt">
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
                {#if selectedFolder}
                  <div class="breadcrumb">
                    <button onclick={() => (selectedFolder = '')}>Folders</button>
                    <span>/</span>
                    <strong>{selectedFolder}</strong>
                    <span class="bc-count tabular">({filteredVideos.length})</span>
                  </div>
                {/if}

                <div class="video-grid">
                  {#each filteredVideos as vid (vid.id)}
                    <button class="video-card" onclick={() => openVideo(vid)}>
                      <div class="thumb-wrap">
                        <img src={mediaUrl(vid.thumbUrl)} alt={vid.title} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                        <div class="thumb-play">▶</div>
                        <span class="dur-pill tabular">{formatTime(vid.durationMs)}</span>
                        {#if resolutionBadge(vid.width, vid.height)}
                          <span class="res-pill">{resolutionBadge(vid.width, vid.height)}</span>
                        {/if}
                        {#if vid.hasSubtitle}
                          <span class="cc-pill">CC</span>
                        {/if}
                      </div>
                      <div class="vid-info">
                        <div class="card-title">{vid.title}</div>
                        <div class="card-sub">{vid.folder} • {formatBytes(vid.sizeBytes)}</div>
                      </div>
                    </button>
                  {/each}
                  {#if !filteredVideos.length}
                    <div class="empty-msg">No matching videos found.</div>
                  {/if}
                </div>
              {/if}

            {:else if activeTab === 'settings'}
              <div class="settings-wrap">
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
                      <div class="card-sub">Enable subtle view transitions and hover micro-interactions</div>
                    </div>
                    <button
                      class="toggle-pill"
                      class:on={animationsEnabled}
                      onclick={() => applyAnimations(!animationsEnabled)}
                    >
                      <span></span>
                    </button>
                  </div>
                </div>

                <div class="settings-card">
                  <div class="sc-title">Extensions &amp; Capabilities</div>
                  <div class="sc-row">
                    <div>
                      <div class="card-title">Online Music Extension</div>
                      <div class="card-sub">
                        {#if onlineAvailable}
                          Connected to {onlineExtensions.map((e) => e.name).join(', ')} on your phone
                        {:else}
                          No online music extension detected on your phone
                        {/if}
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
                    {#each devices as dev}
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
                  <div class="sc-title">REST API v1 (Desktop / Client Ready)</div>
                  <div class="card-sub">Build native Tauri, Electron, or TV clients directly against:</div>
                  <code class="api-code">{window.location.origin}/api/v1/</code>
                  <div class="api-endpoints">
                    <span>GET /api/v1/health</span>
                    <span>POST /api/v1/auth/pair</span>
                    <span>GET /api/v1/music/tracks</span>
                    <span>GET /api/v1/online/search</span>
                    <span>GET /api/v1/videos/folders</span>
                    <span>GET /api/v1/stream/video/:id</span>
                  </div>
                </div>
              </div>
            {/if}
          </div>
        {/key}
      </div>
    </main>

    <!-- Persistent Bottom Music Player -->
    {#if currentTrack}
      <footer class="player-bar">
        <button class="pb-track" onclick={() => (showNowPlaying = true)}>
          <div class="pb-art">
            <img src={artSrc(currentTrack.artUrl)} alt="" onerror={(e) => (e.currentTarget.style.display = 'none')} />
            <span>♪</span>
          </div>
          <div class="pb-info">
            <div class="pb-title">{currentTrack.title}</div>
            <div class="pb-artist">{currentTrack.artist}</div>
          </div>
        </button>

        <div class="pb-center">
          <div class="pb-buttons">
            <button class="icon-btn" class:lit={shuffle} onclick={() => (shuffle = !shuffle)} title="Shuffle">
              ⇄
            </button>
            <button class="icon-btn" onclick={prevTrack} title="Previous">⏮</button>
            <button class="play-circle" onclick={toggleAudioPlay} title="Play/Pause (Space)">
              {isPlaying ? '❚❚' : '▶'}
            </button>
            <button class="icon-btn" onclick={nextTrack} title="Next">⏭</button>
            <button class="icon-btn" class:lit={repeatMode !== 'off'} onclick={cycleRepeat} title="Repeat">
              {repeatMode === 'one' ? '↻1' : '↻'}
            </button>
          </div>
          <div class="pb-seek">
            <span class="tabular">{formatTime(currentTime, true)}</span>
            <input
              class="jk-slider"
              type="range"
              min="0"
              max={duration || 1}
              step="0.2"
              value={currentTime}
              style="--pct: {audioSeekPct}%; --fill: var(--music);"
              oninput={(e) => {
                const v = Number(e.target.value);
                if (audioEl) audioEl.currentTime = v;
                currentTime = v;
              }}
            />
            <span class="tabular">{formatTime(duration, true)}</span>
          </div>
        </div>

        <div class="pb-right">
          <button class="icon-btn" class:lit={showQueueDrawer} onclick={() => (showQueueDrawer = !showQueueDrawer)} title="Queue">
            ☰
          </button>
          <button
            class="icon-btn"
            onclick={() => {
              muted = !muted;
              if (audioEl) audioEl.muted = muted;
            }}
            title="Mute (M)"
          >
            {muted || volume === 0 ? '🔇' : '🔊'}
          </button>
          <input
            class="jk-slider pb-vol"
            type="range"
            min="0"
            max="1"
            step="0.02"
            value={muted ? 0 : volume}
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
        </div>
      </footer>
    {/if}

    <!-- Mobile Bottom Navigation -->
    <nav class="mobile-nav">
      <button class:active={activeTab === 'home'} onclick={() => (activeTab = 'home')}>Home</button>
      <button class:active={activeTab === 'music'} onclick={() => (activeTab = 'music')}>Music</button>
      <button class:active={activeTab === 'videos'} onclick={() => (activeTab = 'videos')}>Videos</button>
      <button class:active={activeTab === 'settings'} onclick={() => (activeTab = 'settings')}>Settings</button>
    </nav>

    <!-- Queue Drawer -->
    {#if showQueueDrawer}
      <div class="queue-drawer view-animate">
        <div class="qd-head">
          <h3>Up Next ({queue.length})</h3>
          <button onclick={() => (showQueueDrawer = false)}>✕</button>
        </div>
        <div class="qd-list">
          {#each queue as qtr, idx}
            <button
              class="qd-item"
              class:active={idx === currentIndex}
              onclick={() => {
                currentIndex = idx;
                startCurrentTrack();
              }}
            >
              <span class="qd-title">{qtr.title}</span>
              <span class="qd-sub">{qtr.artist}</span>
            </button>
          {/each}
        </div>
      </div>
    {/if}

    <!-- Full-Screen Now Playing Overlay -->
    {#if showNowPlaying && currentTrack}
      <div class="np-overlay view-animate">
        <div class="np-bg" style="background-image: url('{artSrc(currentTrack.artUrl)}')"></div>
        <button class="np-close" onclick={() => (showNowPlaying = false)}>✕</button>
        <div class="np-card">
          <div class="np-art">
            <img src={artSrc(currentTrack.artUrl)} alt={currentTrack.title} onerror={(e) => (e.currentTarget.style.display = 'none')} />
            <span>♪</span>
          </div>
          <h2>{currentTrack.title}</h2>
          <p class="np-artist">{currentTrack.artist} • {currentTrack.album}</p>
          <div class="np-seek">
            <input
              class="jk-slider"
              type="range"
              min="0"
              max={duration || 1}
              step="0.2"
              value={currentTime}
              style="--pct: {audioSeekPct}%; --fill: #f43f5e; --track-bg: rgba(255,255,255,0.22);"
              oninput={(e) => {
                const v = Number(e.target.value);
                if (audioEl) audioEl.currentTime = v;
                currentTime = v;
              }}
            />
            <div class="np-times tabular">
              <span>{formatTime(currentTime, true)}</span>
              <span>{formatTime(duration, true)}</span>
            </div>
          </div>
          <div class="np-ctrls">
            <button class="icon-btn" class:lit={shuffle} onclick={() => (shuffle = !shuffle)}>⇄</button>
            <button class="icon-btn big" onclick={prevTrack}>⏮</button>
            <button class="play-circle big" onclick={toggleAudioPlay}>{isPlaying ? '❚❚' : '▶'}</button>
            <button class="icon-btn big" onclick={nextTrack}>⏭</button>
            <button class="icon-btn" class:lit={repeatMode !== 'off'} onclick={cycleRepeat}>
              {repeatMode === 'one' ? '↻1' : '↻'}
            </button>
          </div>
        </div>
      </div>
    {/if}

    <!-- Cinema Video Player Modal -->
    {#if activeVideo}
      <VideoPlayerModal video={activeVideo} onClose={() => (activeVideo = null)} />
    {/if}
  </div>
{/if}

<style>
  .splash {
    height: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .spinner {
    width: 36px;
    height: 36px;
    border: 3px solid var(--video-soft);
    border-top-color: var(--video);
    border-radius: 50%;
    animation: spin 0.8s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }

  .music-txt { color: var(--music); }
  .video-txt { color: var(--video); }
  .music-bg { background: var(--music) !important; color: #fff !important; }

  .shell {
    position: relative;
    height: 100%;
    width: 100%;
    display: grid;
    grid-template-columns: 244px 1fr;
    overflow: hidden;
  }
  .ambient-bg {
    position: fixed;
    inset: -10%;
    background-size: cover;
    background-position: center;
    filter: blur(95px) saturate(1.35);
    opacity: 0.14;
    pointer-events: none;
    z-index: 0;
  }

  .sidebar {
    position: relative;
    z-index: 2;
    display: flex;
    flex-direction: column;
    padding: 20px 14px;
    background: var(--bg-sidebar);
    border-right: 1px solid var(--border);
    backdrop-filter: blur(20px);
  }
  .logo-row {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 4px 8px 22px;
  }
  .logo-title {
    font-size: 17px;
    font-weight: 700;
    letter-spacing: -0.02em;
  }
  .logo-sub {
    font-size: 11.5px;
    color: var(--text-dim);
  }
  .nav-list {
    display: flex;
    flex-direction: column;
    gap: 4px;
    flex: 1;
  }
  .nav-item {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 12px;
    border-radius: 12px;
    font-size: 14px;
    font-weight: 500;
    color: var(--text-muted);
    transition: background-color 0.14s ease, color 0.14s ease;
  }
  .nav-item:hover {
    background: var(--bg-row-hover);
    color: var(--text);
  }
  .nav-item.active {
    background: var(--video-soft);
    color: var(--video-bright);
    font-weight: 600;
  }
  .nav-item.music-nav.active {
    background: var(--music-soft);
    color: var(--music);
  }
  .nav-count {
    margin-left: auto;
    font-style: normal;
    font-size: 11.5px;
    color: var(--text-dim);
  }
  .sidebar-footer {
    border-top: 1px solid var(--border);
    padding-top: 14px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .session-pill {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    color: var(--text-muted);
    padding: 0 6px;
  }
  .live-dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--green);
    flex-shrink: 0;
  }
  .session-name {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .logout-btn {
    padding: 8px 12px;
    border-radius: 10px;
    background: var(--music-soft);
    color: var(--music);
    font-size: 12.5px;
    font-weight: 600;
    text-align: center;
    transition: opacity 0.14s ease;
  }
  .logout-btn:hover { opacity: 0.85; }

  .main {
    position: relative;
    z-index: 1;
    display: flex;
    flex-direction: column;
    min-width: 0;
    height: 100%;
    overflow: hidden;
  }
  .topbar {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 14px 26px;
    border-bottom: 1px solid var(--border);
    background: var(--bg-topbar);
    backdrop-filter: blur(18px);
  }
  .search-box {
    flex: 1;
    max-width: 520px;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 9px 14px;
    border-radius: 12px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    color: var(--text-muted);
    transition: border-color 0.15s ease;
  }
  .search-box:focus-within {
    border-color: var(--border-strong);
  }
  .search-box input {
    flex: 1;
    background: transparent;
    border: none;
    outline: none;
    font-size: 14px;
    color: var(--text);
  }
  .clear-btn { color: var(--text-dim); font-size: 13px; }
  .top-icon-btn,
  .refresh-btn {
    height: 38px;
    padding: 0 12px;
    border-radius: 11px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    font-size: 13px;
    font-weight: 600;
    color: var(--text-muted);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    transition: background-color 0.14s ease, color 0.14s ease;
  }
  .top-icon-btn:hover,
  .refresh-btn:hover {
    background: var(--bg-card-hover);
    color: var(--text);
  }

  .content {
    flex: 1;
    overflow-y: auto;
    padding: 24px 26px 124px;
  }
  .hero h1 {
    font-size: 28px;
    font-weight: 700;
    letter-spacing: -0.025em;
  }
  .hero-sub {
    color: var(--text-muted);
    font-size: 14px;
    margin-top: 4px;
  }
  .stat-row {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(145px, 1fr));
    gap: 12px;
    margin-top: 18px;
  }
  .stat-card {
    padding: 16px 18px;
    border-radius: var(--radius-md);
    background: var(--bg-card);
    border: 1px solid var(--border);
    box-shadow: var(--shadow-card);
    text-align: left;
    display: flex;
    flex-direction: column;
    gap: 4px;
    transition: background-color 0.16s ease, border-color 0.16s ease;
  }
  .stat-card:hover {
    background: var(--bg-card-hover);
    border-color: var(--border-strong);
  }
  .stat-val {
    font-size: 24px;
    font-weight: 700;
  }
  .stat-lbl {
    font-size: 12.5px;
    color: var(--text-muted);
  }

  .section { margin-top: 28px; }
  .sec-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 14px;
  }
  .sec-head h2,
  .section h2 {
    font-size: 18px;
    font-weight: 700;
    letter-spacing: -0.015em;
  }
  .link-btn {
    font-size: 13px;
    font-weight: 600;
  }

  /* Industry-standard cards: NO translateY lift, clean surface tint + subtle inner media zoom */
  .music-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(156px, 1fr));
    gap: 14px;
  }
  .music-card {
    padding: 12px;
    border-radius: var(--radius-md);
    background: var(--bg-card);
    border: 1px solid var(--border);
    box-shadow: var(--shadow-card);
    text-align: left;
    transition: background-color 0.16s ease, border-color 0.16s ease;
  }
  .music-card:hover {
    background: var(--bg-card-hover);
    border-color: var(--border-strong);
  }
  .music-card.playing {
    border-color: var(--music);
  }
  .art-wrap {
    position: relative;
    width: 100%;
    aspect-ratio: 1;
    border-radius: 10px;
    overflow: hidden;
    background: linear-gradient(135deg, var(--music-soft), var(--video-soft));
    margin-bottom: 10px;
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .art-wrap.round { border-radius: 50%; }
  .art-wrap img {
    position: relative;
    z-index: 1;
    width: 100%;
    height: 100%;
    object-fit: cover;
    transition: transform 0.3s cubic-bezier(0.22, 1, 0.36, 1);
  }
  .music-card:hover .art-wrap img {
    transform: scale(1.04);
  }
  .art-fallback {
    position: absolute;
    font-size: 32px;
    color: var(--text-dim);
  }
  .play-fab {
    position: absolute;
    right: 8px;
    bottom: 8px;
    z-index: 2;
    width: 36px;
    height: 36px;
    border-radius: 50%;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 13px;
    opacity: 0;
    box-shadow: 0 6px 18px rgba(0, 0, 0, 0.38);
    transition: opacity 0.16s ease;
  }
  .music-card:hover .play-fab { opacity: 1; }

  .card-title {
    font-size: 14px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .card-sub {
    font-size: 12px;
    color: var(--text-muted);
    margin-top: 3px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  /* Video Folder Grid (JK Videos style) */
  .folder-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
    gap: 16px;
  }
  .folder-card {
    border-radius: var(--radius-md);
    overflow: hidden;
    background: var(--bg-card);
    border: 1px solid var(--border);
    box-shadow: var(--shadow-card);
    text-align: left;
    transition: background-color 0.16s ease, border-color 0.16s ease;
  }
  .folder-card:hover {
    background: var(--bg-card-hover);
    border-color: var(--border-strong);
  }
  .folder-thumb {
    position: relative;
    width: 100%;
    aspect-ratio: 16 / 9;
    background: #141724;
    overflow: hidden;
  }
  .folder-thumb img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    transition: transform 0.3s cubic-bezier(0.22, 1, 0.36, 1);
  }
  .folder-card:hover .folder-thumb img { transform: scale(1.04); }
  .folder-scrim {
    position: absolute;
    inset: 0;
    background: linear-gradient(0deg, rgba(0, 0, 0, 0.65), transparent 55%);
  }
  .folder-count {
    position: absolute;
    right: 10px;
    bottom: 8px;
    padding: 3px 8px;
    border-radius: 7px;
    background: rgba(0, 0, 0, 0.72);
    color: #fff;
    font-size: 11.5px;
    font-weight: 600;
  }
  .folder-info { padding: 12px 14px; }
  .folder-name-row {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .breadcrumb {
    display: flex;
    align-items: center;
    gap: 8px;
    margin-bottom: 16px;
    font-size: 15px;
  }
  .breadcrumb button {
    color: var(--video);
    font-weight: 600;
  }
  .bc-count {
    font-size: 13px;
    color: var(--text-dim);
  }

  .video-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(242px, 1fr));
    gap: 16px;
  }
  .video-card {
    border-radius: var(--radius-md);
    overflow: hidden;
    background: var(--bg-card);
    border: 1px solid var(--border);
    box-shadow: var(--shadow-card);
    text-align: left;
    transition: background-color 0.16s ease, border-color 0.16s ease;
  }
  .video-card:hover {
    background: var(--bg-card-hover);
    border-color: var(--border-strong);
  }
  .thumb-wrap {
    position: relative;
    width: 100%;
    aspect-ratio: 16 / 9;
    background: #141724;
    overflow: hidden;
  }
  .thumb-wrap img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    transition: transform 0.3s cubic-bezier(0.22, 1, 0.36, 1);
  }
  .video-card:hover .thumb-wrap img { transform: scale(1.04); }
  .thumb-play {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    background: rgba(0, 0, 0, 0.32);
    color: #fff;
    font-size: 24px;
    opacity: 0;
    transition: opacity 0.18s ease;
  }
  .video-card:hover .thumb-play { opacity: 1; }
  .dur-pill {
    position: absolute;
    right: 8px;
    bottom: 8px;
    padding: 3px 7px;
    border-radius: 7px;
    background: rgba(0, 0, 0, 0.78);
    color: #fff;
    font-size: 11.5px;
    font-weight: 600;
  }
  .res-pill,
  .cc-pill {
    position: absolute;
    top: 8px;
    padding: 2px 7px;
    border-radius: 6px;
    font-size: 10.5px;
    font-weight: 700;
    color: #fff;
  }
  .res-pill { left: 8px; background: rgba(99, 102, 241, 0.88); }
  .cc-pill { right: 8px; background: rgba(15, 23, 42, 0.85); border: 1px solid rgba(255, 255, 255, 0.22); }
  .vid-info { padding: 12px 14px; }

  .view-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
    margin-bottom: 18px;
  }
  .seg-tabs {
    display: inline-flex;
    gap: 4px;
    padding: 4px;
    border-radius: 12px;
    background: var(--bg-input);
    border: 1px solid var(--border);
  }
  .seg-tabs button {
    padding: 7px 14px;
    border-radius: 9px;
    font-size: 13px;
    font-weight: 600;
    color: var(--text-muted);
    transition: background-color 0.14s ease, color 0.14s ease;
  }
  .seg-tabs button:hover { color: var(--text); }
  .seg-tabs button.active {
    background: var(--video);
    color: #fff;
  }
  .seg-tabs.music-seg button.active {
    background: var(--music);
    color: #fff;
  }
  .action-row { display: flex; gap: 8px; }
  .primary-btn {
    padding: 8px 16px;
    border-radius: 11px;
    background: var(--video);
    color: #fff;
    font-size: 13.5px;
    font-weight: 600;
    transition: opacity 0.14s ease;
  }
  .primary-btn:hover { opacity: 0.9; }
  .ghost-btn {
    padding: 8px 14px;
    border-radius: 11px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    font-size: 13px;
    font-weight: 600;
  }
  .filter-heading {
    font-size: 20px;
    font-weight: 700;
    margin-bottom: 14px;
  }

  /* Online Search Panel */
  .online-banner {
    margin-bottom: 18px;
    padding: 16px;
    border-radius: var(--radius-md);
    background: var(--bg-card);
    border: 1px solid var(--border);
  }
  .online-search-bar {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 14px;
    border-radius: 12px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    color: var(--text-muted);
  }
  .online-search-bar input {
    flex: 1;
    background: transparent;
    border: none;
    outline: none;
    font-size: 14.5px;
    color: var(--text);
  }
  .online-spin {
    width: 16px;
    height: 16px;
    border: 2px solid var(--music-soft);
    border-top-color: var(--music);
    border-radius: 50%;
    animation: spin 0.7s linear infinite;
  }
  .online-source-note {
    margin-top: 8px;
    font-size: 12px;
    color: var(--text-dim);
  }
  .online-pill {
    padding: 3px 9px;
    border-radius: 99px;
    background: var(--music-soft);
    color: var(--music);
    font-size: 11px;
    font-weight: 600;
  }

  /* Spotify / JK Music Track Rows */
  .track-list {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .track-row {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 12px;
    border-radius: 11px;
    cursor: pointer;
    transition: background-color 0.12s ease;
  }
  .track-row:hover { background: var(--bg-row-hover); }
  .track-row.active { background: var(--music-soft); }
  .tr-idx {
    width: 24px;
    text-align: center;
    font-size: 12.5px;
    color: var(--text-dim);
    flex-shrink: 0;
  }
  .idx-play { display: none; color: var(--music); font-size: 12px; }
  .track-row:hover .idx-num { display: none; }
  .track-row:hover .idx-play { display: inline; }
  .tr-thumb {
    position: relative;
    width: 42px;
    height: 42px;
    border-radius: 9px;
    overflow: hidden;
    background: var(--music-soft);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }
  .tr-thumb img {
    position: relative;
    z-index: 1;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .tr-thumb span { position: absolute; color: var(--text-dim); }
  .tr-meta { flex: 1.4; min-width: 0; }
  .tr-title {
    font-size: 14px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .track-row.active .tr-title { color: var(--music); }
  .tr-sub {
    font-size: 12px;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .tr-album {
    flex: 1;
    min-width: 0;
    font-size: 12.5px;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .tr-dur { font-size: 12.5px; color: var(--text-dim); min-width: 38px; text-align: right; }
  .tr-add {
    width: 30px;
    height: 30px;
    border-radius: 8px;
    font-size: 18px;
    color: var(--text-muted);
  }
  .tr-add:hover { background: var(--bg-input); color: var(--text); }

  /* Settings Page */
  .settings-wrap {
    max-width: 720px;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
  .settings-wrap h1 {
    font-size: 26px;
    font-weight: 700;
    letter-spacing: -0.02em;
  }
  .settings-card {
    padding: 18px 20px;
    border-radius: var(--radius-md);
    background: var(--bg-card);
    border: 1px solid var(--border);
    box-shadow: var(--shadow-card);
  }
  .sc-title {
    font-size: 12px;
    font-weight: 700;
    letter-spacing: 0.08em;
    text-transform: uppercase;
    color: var(--text-dim);
    margin-bottom: 14px;
  }
  .sc-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    flex-wrap: wrap;
  }
  .sc-divider {
    height: 1px;
    background: var(--border);
    margin: 14px 0;
  }
  .toggle-pill {
    width: 48px;
    height: 28px;
    border-radius: 99px;
    background: var(--track-bg);
    padding: 3px;
    display: flex;
    align-items: center;
    transition: background-color 0.2s ease;
  }
  .toggle-pill.on { background: var(--video); }
  .toggle-pill span {
    width: 22px;
    height: 22px;
    border-radius: 50%;
    background: #fff;
    transition: transform 0.2s cubic-bezier(0.22, 1, 0.36, 1);
  }
  .toggle-pill.on span { transform: translateX(20px); }
  .status-pill {
    padding: 4px 10px;
    border-radius: 99px;
    background: var(--bg-input);
    color: var(--text-muted);
    font-size: 11.5px;
    font-weight: 600;
  }
  .status-pill.active {
    background: rgba(34, 197, 94, 0.16);
    color: var(--green);
  }
  .device-list { display: flex; flex-direction: column; gap: 10px; }
  .device-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 10px 12px;
    border-radius: 10px;
    background: var(--bg-input);
  }
  .api-code {
    display: block;
    margin-top: 10px;
    padding: 10px 14px;
    border-radius: 10px;
    background: var(--bg-input);
    color: var(--video);
    font-size: 13px;
  }
  .api-endpoints {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 12px;
  }
  .api-endpoints span {
    padding: 4px 10px;
    border-radius: 8px;
    background: var(--bg-input);
    font-size: 12px;
    color: var(--text-muted);
  }
  .empty-msg { padding: 42px 0; text-align: center; color: var(--text-dim); }

  /* Persistent Bottom Player Bar */
  .player-bar {
    position: fixed;
    left: 244px;
    right: 0;
    bottom: 0;
    z-index: 30;
    height: 82px;
    padding: 0 22px;
    display: grid;
    grid-template-columns: 1fr 1.6fr 0.9fr;
    align-items: center;
    gap: 16px;
    background: var(--bg-player);
    border-top: 1px solid var(--border-strong);
    backdrop-filter: blur(24px);
  }
  .pb-track {
    display: flex;
    align-items: center;
    gap: 12px;
    min-width: 0;
    text-align: left;
  }
  .pb-art {
    position: relative;
    width: 50px;
    height: 50px;
    border-radius: 10px;
    overflow: hidden;
    background: var(--music-soft);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }
  .pb-art img { position: relative; z-index: 1; width: 100%; height: 100%; object-fit: cover; }
  .pb-art span { position: absolute; color: var(--text-dim); }
  .pb-info { min-width: 0; }
  .pb-title { font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .pb-artist { font-size: 12px; color: var(--text-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .pb-center { display: flex; flex-direction: column; align-items: center; gap: 6px; }
  .pb-buttons { display: flex; align-items: center; gap: 14px; }
  .pb-seek { width: 100%; display: flex; align-items: center; gap: 10px; font-size: 11.5px; color: var(--text-dim); }
  .pb-seek input { flex: 1; }
  .pb-right { display: flex; align-items: center; justify-content: flex-end; gap: 8px; }
  .pb-vol { width: 96px; }
  .icon-btn {
    padding: 6px 8px;
    border-radius: 8px;
    color: var(--text-muted);
    font-size: 15px;
    transition: color 0.14s ease, background-color 0.14s ease;
  }
  .icon-btn:hover { color: var(--text); background: var(--bg-row-hover); }
  .icon-btn.lit { color: var(--music); }
  .icon-btn.big { font-size: 22px; color: #fff; }
  .play-circle {
    width: 38px;
    height: 38px;
    border-radius: 50%;
    background: var(--music);
    color: #fff;
    font-size: 14px;
    font-weight: 700;
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
  .play-circle.big { width: 60px; height: 60px; font-size: 20px; }

  .queue-drawer {
    position: fixed;
    right: 16px;
    bottom: 94px;
    width: 330px;
    max-height: 62vh;
    z-index: 40;
    border-radius: 18px;
    background: var(--bg-player);
    border: 1px solid var(--border-strong);
    backdrop-filter: blur(22px);
    display: flex;
    flex-direction: column;
    overflow: hidden;
    box-shadow: 0 24px 60px rgba(0, 0, 0, 0.45);
  }
  .qd-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 14px 16px;
    border-bottom: 1px solid var(--border);
  }
  .qd-list { overflow-y: auto; padding: 8px; display: flex; flex-direction: column; gap: 2px; }
  .qd-item { padding: 9px 10px; border-radius: 10px; text-align: left; display: flex; flex-direction: column; }
  .qd-item:hover { background: var(--bg-row-hover); }
  .qd-item.active { background: var(--music-soft); color: var(--music); }
  .qd-title { font-size: 13.5px; font-weight: 600; }
  .qd-sub { font-size: 11.5px; color: var(--text-muted); }

  .np-overlay {
    position: fixed;
    inset: 0;
    z-index: 60;
    background: #08090d;
    color: #fff;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 24px;
  }
  .np-bg {
    position: absolute;
    inset: -15%;
    background-size: cover;
    background-position: center;
    filter: blur(80px) saturate(1.5);
    opacity: 0.28;
    pointer-events: none;
  }
  .np-close {
    position: absolute;
    top: 22px;
    right: 26px;
    width: 40px;
    height: 40px;
    border-radius: 50%;
    background: rgba(255, 255, 255, 0.12);
    color: #fff;
    font-size: 18px;
  }
  .np-card {
    position: relative;
    z-index: 1;
    width: 100%;
    max-width: 420px;
    text-align: center;
    display: flex;
    flex-direction: column;
    align-items: center;
  }
  .np-art {
    position: relative;
    width: 280px;
    height: 280px;
    border-radius: 24px;
    overflow: hidden;
    background: rgba(244, 63, 94, 0.2);
    box-shadow: 0 28px 80px rgba(0, 0, 0, 0.65);
    display: flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 24px;
  }
  .np-art img { position: relative; z-index: 1; width: 100%; height: 100%; object-fit: cover; }
  .np-art span { position: absolute; font-size: 64px; color: rgba(255, 255, 255, 0.35); }
  .np-card h2 { font-size: 22px; font-weight: 700; }
  .np-artist { color: #cbd5e1; font-size: 14px; margin-top: 6px; }
  .np-seek { width: 100%; margin-top: 24px; }
  .np-seek input { width: 100%; }
  .np-times { display: flex; justify-content: space-between; font-size: 12px; color: #94a3b8; margin-top: 6px; }
  .np-ctrls { display: flex; align-items: center; gap: 22px; margin-top: 22px; }

  .mobile-nav { display: none; }

  @media (max-width: 820px) {
    .shell { grid-template-columns: 1fr; }
    .sidebar { display: none; }
    .topbar { padding: 12px 14px; }
    .content { padding: 16px 14px 160px; }
    .tr-album, .tr-idx { display: none; }
    .player-bar {
      left: 0;
      bottom: 56px;
      height: 70px;
      grid-template-columns: 1fr auto;
      padding: 0 14px;
    }
    .pb-seek, .pb-right { display: none; }
    .mobile-nav {
      position: fixed;
      left: 0;
      right: 0;
      bottom: 0;
      height: 56px;
      z-index: 35;
      display: grid;
      grid-template-columns: repeat(4, 1fr);
      background: var(--bg-sidebar);
      border-top: 1px solid var(--border);
    }
    .mobile-nav button { font-size: 12.5px; font-weight: 600; color: var(--text-muted); }
    .mobile-nav button.active { color: var(--video); }
  }
</style>
