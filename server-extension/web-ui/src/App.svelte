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

  let checkingAuth = $state(true);
  let authenticated = $state(false);
  let sessionInfo = $state(null);

  let activeTab = $state('home'); // home | music | videos | devices
  let musicSubTab = $state('tracks'); // tracks | albums | artists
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
          apiFetch('/api/v1/music/artists').then((r) => (artists = r.artists || []))
        );
      } else {
        tracks = [];
        albums = [];
        artists = [];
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

  function playFromList(list, index) {
    if (!list || !list.length) return;
    queue = [...list];
    currentIndex = Math.max(0, Math.min(index, list.length - 1));
    startCurrentTrack();
  }

  function shufflePlayAll() {
    if (!filteredTracks.length) return;
    const copy = [...filteredTracks];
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
    // Pause any active video if audio starts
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
        artwork: [{ src: mediaUrl(tr.artUrl), sizes: '512x512', type: 'image/jpeg' }]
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
    checkSession();
    window.addEventListener('keydown', handleGlobalKey);
  });

  onDestroy(() => {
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
  <div class="shell" class:has-player={!!currentTrack}>
    <!-- Ambient album-art background glow -->
    {#if currentTrack}
      <div
        class="ambient-bg"
        style="background-image: url('{mediaUrl(currentTrack.artUrl)}')"
      ></div>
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
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M3 9.5L12 3l9 6.5V20a1 1 0 01-1 1h-5.5v-6.5h-5V21H4a1 1 0 01-1-1V9.5z" stroke-linejoin="round" />
          </svg>
          <span>Home</span>
        </button>

        {#if summary?.musicEnabled !== false}
          <button
            class="nav-item"
            class:active={activeTab === 'music'}
            onclick={() => {
              activeTab = 'music';
              selectedAlbum = '';
              selectedArtist = '';
            }}
          >
            <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M9 18V5l12-2v13" stroke-linecap="round" stroke-linejoin="round" />
              <circle cx="6" cy="18" r="3" />
              <circle cx="18" cy="16" r="3" />
            </svg>
            <span>Music</span>
            {#if summary}<em class="nav-count tabular">{summary.trackCount}</em>{/if}
          </button>
        {/if}

        {#if summary?.videoEnabled !== false}
          <button
            class="nav-item"
            class:active={activeTab === 'videos'}
            onclick={() => {
              activeTab = 'videos';
              selectedFolder = '';
            }}
          >
            <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
              <rect x="2" y="4" width="20" height="16" rx="3" />
              <path d="M10 9l5 3-5 3V9z" fill="currentColor" stroke="none" />
            </svg>
            <span>Videos</span>
            {#if summary}<em class="nav-count tabular">{summary.videoCount}</em>{/if}
          </button>
        {/if}

        <button class="nav-item" class:active={activeTab === 'devices'} onclick={() => (activeTab = 'devices')}>
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
            <rect x="2" y="3" width="20" height="14" rx="2" />
            <path d="M8 21h8M12 17v4" stroke-linecap="round" />
          </svg>
          <span>Devices &amp; API</span>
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
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2">
            <circle cx="11" cy="11" r="7" />
            <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
          </svg>
          <input
            type="text"
            placeholder="Search songs, albums, artists, videos…"
            bind:value={searchQuery}
            oninput={() => {
              if (searchQuery.trim() && activeTab === 'home') {
                activeTab = summary?.musicEnabled !== false ? 'music' : 'videos';
              }
            }}
          />
          {#if searchQuery}
            <button class="clear-btn" onclick={() => (searchQuery = '')}>✕</button>
          {/if}
        </div>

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
        {#if activeTab === 'home'}
          <section class="hero">
            <h1>{greeting}</h1>
            <p class="hero-sub">Streaming live from your phone over local Wi-Fi</p>
            {#if summary}
              <div class="stat-row">
                <button class="stat-card" onclick={() => (activeTab = 'music')}>
                  <span class="stat-val tabular">{summary.trackCount}</span>
                  <span class="stat-lbl">Songs</span>
                </button>
                <button class="stat-card" onclick={() => { activeTab = 'music'; musicSubTab = 'albums'; }}>
                  <span class="stat-val tabular">{summary.albumCount}</span>
                  <span class="stat-lbl">Albums</span>
                </button>
                <button class="stat-card" onclick={() => (activeTab = 'videos')}>
                  <span class="stat-val tabular">{summary.videoCount}</span>
                  <span class="stat-lbl">Videos</span>
                </button>
                <button class="stat-card" onclick={() => (activeTab = 'videos')}>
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
                <button class="link-btn" onclick={() => (activeTab = 'music')}>See all</button>
              </div>
              <div class="music-grid">
                {#each summary.recentTracks.slice(0, 12) as tr, idx}
                  <button
                    class="music-card"
                    class:playing={currentTrack?.id === tr.id}
                    onclick={() => playFromList(summary.recentTracks, idx)}
                  >
                    <div class="art-wrap">
                      <img src={mediaUrl(tr.artUrl)} alt={tr.title} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                      <div class="art-fallback">♪</div>
                      <div class="play-fab">▶</div>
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
                <button class="link-btn" onclick={() => (activeTab = 'videos')}>See all</button>
              </div>
              <div class="video-grid">
                {#each summary.recentVideos.slice(0, 8) as vid}
                  <button class="video-card" onclick={() => openVideo(vid)}>
                    <div class="thumb-wrap">
                      <img src={mediaUrl(vid.thumbUrl)} alt={vid.title} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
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
            <div class="seg-tabs">
              <button class:active={musicSubTab === 'tracks'} onclick={() => { musicSubTab = 'tracks'; selectedAlbum = ''; selectedArtist = ''; }}>
                All Songs ({tracks.length})
              </button>
              <button class:active={musicSubTab === 'albums'} onclick={() => { musicSubTab = 'albums'; selectedAlbum = ''; selectedArtist = ''; }}>
                Albums ({albums.length})
              </button>
              <button class:active={musicSubTab === 'artists'} onclick={() => { musicSubTab = 'artists'; selectedAlbum = ''; selectedArtist = ''; }}>
                Artists ({artists.length})
              </button>
            </div>
            <div class="action-row">
              {#if selectedAlbum || selectedArtist}
                <button class="ghost-btn" onclick={() => { selectedAlbum = ''; selectedArtist = ''; }}>
                  ← Back
                </button>
              {/if}
              <button class="primary-btn" onclick={shufflePlayAll}>Shuffle Play</button>
            </div>
          </div>

          {#if musicSubTab === 'albums' && !selectedAlbum}
            <div class="music-grid">
              {#each albums as alb}
                <button class="music-card" onclick={() => { selectedAlbum = alb.name; musicSubTab = 'tracks'; }}>
                  <div class="art-wrap">
                    <img src={mediaUrl(alb.artUrl)} alt={alb.name} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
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
                    <img src={mediaUrl(art.artUrl)} alt={art.name} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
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
                  <div class="tr-thumb">
                    <img src={mediaUrl(tr.artUrl)} alt="" loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
                    <span>♪</span>
                  </div>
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
          <div class="folder-chips">
            <button class="chip" class:active={!selectedFolder} onclick={() => (selectedFolder = '')}>
              All Videos ({videos.length})
            </button>
            {#each folders as f}
              <button class="chip" class:active={selectedFolder === f.name} onclick={() => (selectedFolder = f.name)}>
                {f.name} ({f.videoCount})
              </button>
            {/each}
          </div>

          <div class="video-grid">
            {#each filteredVideos as vid (vid.id)}
              <button class="video-card" onclick={() => openVideo(vid)}>
                <div class="thumb-wrap">
                  <img src={mediaUrl(vid.thumbUrl)} alt={vid.title} loading="lazy" onerror={(e) => (e.currentTarget.style.display = 'none')} />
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

        {:else if activeTab === 'devices'}
          <section class="section">
            <h2>Connected Devices</h2>
            <p class="hero-sub">Manage active sessions from JK Media Player on your phone anytime.</p>
            <div class="device-list">
              {#each devices as dev}
                <div class="device-card">
                  <div>
                    <div class="card-title">{dev.deviceName}</div>
                    <div class="card-sub tabular">{dev.ip} • ID: {dev.id}</div>
                  </div>
                  {#if dev.id === sessionInfo?.deviceId}
                    <span class="this-badge">This Device</span>
                  {/if}
                </div>
              {/each}
            </div>
          </section>

          <section class="section api-box">
            <h2>REST API v1 (Desktop / Client Ready)</h2>
            <p class="hero-sub">Build native Tauri, Electron, or TV clients directly against this endpoint:</p>
            <code>{window.location.origin}/api/v1/</code>
            <div class="api-endpoints">
              <span>GET /api/v1/health</span>
              <span>POST /api/v1/auth/pair</span>
              <span>GET /api/v1/music/tracks</span>
              <span>GET /api/v1/videos/list</span>
              <span>GET /api/v1/stream/audio/:id</span>
              <span>GET /api/v1/stream/video/:id</span>
            </div>
          </section>
        {/if}
      </div>
    </main>

    <!-- Persistent Bottom Music Player -->
    {#if currentTrack}
      <footer class="player-bar">
        <button class="pb-track" onclick={() => (showNowPlaying = true)}>
          <div class="pb-art">
            <img src={mediaUrl(currentTrack.artUrl)} alt="" onerror={(e) => (e.currentTarget.style.display = 'none')} />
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
          <input
            class="jk-slider pb-vol"
            type="range"
            min="0"
            max="1"
            step="0.02"
            value={muted ? 0 : volume}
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
      <button class:active={activeTab === 'devices'} onclick={() => (activeTab = 'devices')}>Devices</button>
    </nav>

    <!-- Queue Drawer -->
    {#if showQueueDrawer}
      <div class="queue-drawer">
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
      <div class="np-overlay">
        <div
          class="np-bg"
          style="background-image: url('{mediaUrl(currentTrack.artUrl)}')"
        ></div>
        <button class="np-close" onclick={() => (showNowPlaying = false)}>✕</button>
        <div class="np-card">
          <div class="np-art">
            <img src={mediaUrl(currentTrack.artUrl)} alt={currentTrack.title} onerror={(e) => (e.currentTarget.style.display = 'none')} />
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
    border: 3px solid rgba(99, 102, 241, 0.25);
    border-top-color: var(--indigo-bright);
    border-radius: 50%;
    animation: spin 0.8s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }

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
    filter: blur(90px) saturate(1.4);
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
    background: rgba(12, 14, 21, 0.84);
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
    padding: 11px 12px;
    border-radius: 12px;
    font-size: 14.5px;
    font-weight: 500;
    color: var(--text-muted);
    transition: background 0.14s, color 0.14s;
  }
  .nav-item:hover {
    background: rgba(255, 255, 255, 0.05);
    color: var(--text);
  }
  .nav-item.active {
    background: rgba(99, 102, 241, 0.18);
    color: #fff;
    font-weight: 600;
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
    background: rgba(244, 63, 94, 0.12);
    color: #fda4af;
    font-size: 12.5px;
    font-weight: 600;
    text-align: center;
  }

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
    gap: 12px;
    padding: 16px 26px;
    border-bottom: 1px solid var(--border);
    background: rgba(8, 9, 13, 0.65);
    backdrop-filter: blur(18px);
  }
  .search-box {
    flex: 1;
    max-width: 520px;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 14px;
    border-radius: 14px;
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid var(--border);
    color: var(--text-muted);
  }
  .search-box input {
    flex: 1;
    background: transparent;
    border: none;
    outline: none;
    font-size: 14px;
    color: var(--text);
  }
  .clear-btn {
    color: var(--text-dim);
    font-size: 13px;
  }
  .refresh-btn {
    padding: 9px 15px;
    border-radius: 12px;
    background: rgba(255, 255, 255, 0.06);
    border: 1px solid var(--border);
    font-size: 13px;
    font-weight: 600;
    color: var(--text-muted);
  }
  .refresh-btn:hover { color: #fff; }

  .content {
    flex: 1;
    overflow-y: auto;
    padding: 24px 26px 120px;
  }
  .hero h1 {
    font-size: 30px;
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
    grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
    gap: 12px;
    margin-top: 20px;
  }
  .stat-card {
    padding: 16px 18px;
    border-radius: var(--radius-md);
    background: var(--bg-card);
    border: 1px solid var(--border);
    text-align: left;
    display: flex;
    flex-direction: column;
    gap: 4px;
    transition: transform 0.14s, border-color 0.14s;
  }
  .stat-card:hover {
    transform: translateY(-2px);
    border-color: rgba(99, 102, 241, 0.45);
  }
  .stat-val {
    font-size: 24px;
    font-weight: 700;
    color: #fff;
  }
  .stat-lbl {
    font-size: 12.5px;
    color: var(--text-muted);
  }

  .section {
    margin-top: 30px;
  }
  .sec-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 14px;
  }
  .sec-head h2,
  .section h2 {
    font-size: 19px;
    font-weight: 700;
    letter-spacing: -0.015em;
  }
  .link-btn {
    font-size: 13px;
    font-weight: 600;
    color: var(--indigo-bright);
  }

  .music-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(156px, 1fr));
    gap: 16px;
  }
  .music-card {
    padding: 12px;
    border-radius: var(--radius-md);
    background: var(--bg-card);
    border: 1px solid var(--border);
    text-align: left;
    transition: background 0.15s, transform 0.14s;
  }
  .music-card:hover {
    background: var(--bg-card-hover);
    transform: translateY(-2px);
  }
  .music-card.playing {
    border-color: rgba(99, 102, 241, 0.65);
  }
  .art-wrap {
    position: relative;
    width: 100%;
    aspect-ratio: 1;
    border-radius: 12px;
    overflow: hidden;
    background: linear-gradient(135deg, rgba(99, 102, 241, 0.25), rgba(244, 63, 94, 0.22));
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
  }
  .art-fallback {
    position: absolute;
    font-size: 32px;
    color: rgba(255, 255, 255, 0.35);
  }
  .play-fab {
    position: absolute;
    right: 8px;
    bottom: 8px;
    z-index: 2;
    width: 34px;
    height: 34px;
    border-radius: 50%;
    background: var(--indigo);
    color: #fff;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 13px;
    opacity: 0;
    transform: translateY(4px);
    transition: opacity 0.16s, transform 0.16s;
  }
  .music-card:hover .play-fab {
    opacity: 1;
    transform: translateY(0);
  }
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

  .video-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
    gap: 16px;
  }
  .video-card {
    border-radius: var(--radius-md);
    overflow: hidden;
    background: var(--bg-card);
    border: 1px solid var(--border);
    text-align: left;
    transition: transform 0.15s, border-color 0.15s;
  }
  .video-card:hover {
    transform: translateY(-2px);
    border-color: rgba(99, 102, 241, 0.45);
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
  }
  .dur-pill {
    position: absolute;
    right: 8px;
    bottom: 8px;
    padding: 3px 7px;
    border-radius: 7px;
    background: rgba(0, 0, 0, 0.78);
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
  }
  .res-pill {
    left: 8px;
    background: rgba(99, 102, 241, 0.86);
  }
  .cc-pill {
    right: 8px;
    background: rgba(15, 23, 42, 0.85);
    border: 1px solid rgba(255, 255, 255, 0.2);
  }
  .vid-info {
    padding: 12px 14px;
  }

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
    gap: 6px;
    padding: 4px;
    border-radius: 14px;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid var(--border);
  }
  .seg-tabs button {
    padding: 8px 14px;
    border-radius: 10px;
    font-size: 13px;
    font-weight: 600;
    color: var(--text-muted);
  }
  .seg-tabs button.active {
    background: var(--indigo);
    color: #fff;
  }
  .action-row {
    display: flex;
    gap: 8px;
  }
  .primary-btn {
    padding: 9px 16px;
    border-radius: 12px;
    background: linear-gradient(135deg, #6366f1, #4f46e5);
    color: #fff;
    font-size: 13.5px;
    font-weight: 600;
  }
  .ghost-btn {
    padding: 9px 14px;
    border-radius: 12px;
    background: rgba(255, 255, 255, 0.07);
    font-size: 13px;
    font-weight: 600;
  }
  .filter-heading {
    font-size: 20px;
    font-weight: 700;
    margin-bottom: 14px;
  }

  .track-list {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .track-row {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 9px 12px;
    border-radius: 12px;
    cursor: pointer;
    transition: background 0.12s;
  }
  .track-row:hover { background: rgba(255, 255, 255, 0.05); }
  .track-row.active { background: rgba(99, 102, 241, 0.16); }
  .tr-thumb {
    position: relative;
    width: 44px;
    height: 44px;
    border-radius: 10px;
    overflow: hidden;
    background: rgba(99, 102, 241, 0.2);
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
  .tr-thumb span {
    position: absolute;
    color: rgba(255, 255, 255, 0.4);
  }
  .tr-meta {
    flex: 1;
    min-width: 0;
  }
  .tr-title {
    font-size: 14.5px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .tr-sub {
    font-size: 12.5px;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .tr-dur {
    font-size: 12.5px;
    color: var(--text-dim);
  }
  .tr-add {
    width: 30px;
    height: 30px;
    border-radius: 8px;
    font-size: 18px;
    color: var(--text-muted);
  }
  .tr-add:hover { background: rgba(255, 255, 255, 0.1); color: #fff; }

  .folder-chips {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
    margin-bottom: 18px;
  }
  .chip {
    padding: 8px 14px;
    border-radius: 99px;
    background: rgba(255, 255, 255, 0.05);
    border: 1px solid var(--border);
    font-size: 13px;
    font-weight: 500;
    color: var(--text-muted);
  }
  .chip.active {
    background: var(--indigo);
    border-color: var(--indigo-bright);
    color: #fff;
    font-weight: 600;
  }

  .device-list {
    display: flex;
    flex-direction: column;
    gap: 10px;
    margin-top: 14px;
    max-width: 640px;
  }
  .device-card {
    padding: 14px 18px;
    border-radius: 14px;
    background: var(--bg-card);
    border: 1px solid var(--border);
    display: flex;
    align-items: center;
    justify-content: space-between;
  }
  .this-badge {
    padding: 4px 10px;
    border-radius: 99px;
    background: rgba(34, 197, 94, 0.18);
    color: #86efac;
    font-size: 11.5px;
    font-weight: 600;
  }
  .api-box {
    max-width: 640px;
    padding: 18px 20px;
    border-radius: 18px;
    background: var(--bg-card);
    border: 1px solid var(--border);
  }
  .api-box code {
    display: block;
    margin-top: 12px;
    padding: 10px 14px;
    border-radius: 10px;
    background: rgba(0, 0, 0, 0.45);
    color: var(--indigo-bright);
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
    background: rgba(255, 255, 255, 0.05);
    font-size: 12px;
    color: var(--text-muted);
  }
  .empty-msg {
    padding: 40px 0;
    text-align: center;
    color: var(--text-dim);
  }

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
    grid-template-columns: 1fr 1.6fr 0.8fr;
    align-items: center;
    gap: 16px;
    background: rgba(13, 15, 24, 0.92);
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
    border-radius: 11px;
    overflow: hidden;
    background: rgba(99, 102, 241, 0.22);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }
  .pb-art img {
    position: relative;
    z-index: 1;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .pb-art span { position: absolute; color: rgba(255, 255, 255, 0.45); }
  .pb-info { min-width: 0; }
  .pb-title {
    font-size: 14px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .pb-artist {
    font-size: 12px;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .pb-center {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 4px;
  }
  .pb-buttons {
    display: flex;
    align-items: center;
    gap: 14px;
  }
  .pb-seek {
    width: 100%;
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 11.5px;
    color: var(--text-dim);
  }
  .pb-seek input { flex: 1; }
  .pb-right {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: 12px;
  }
  .pb-vol { width: 96px; }
  .icon-btn {
    padding: 6px 8px;
    border-radius: 8px;
    color: var(--text-muted);
    font-size: 15px;
  }
  .icon-btn:hover { color: #fff; }
  .icon-btn.lit { color: var(--indigo-bright); }
  .icon-btn.big { font-size: 22px; color: #fff; }
  .play-circle {
    width: 38px;
    height: 38px;
    border-radius: 50%;
    background: #fff;
    color: #08090d;
    font-size: 14px;
    font-weight: 700;
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
  .play-circle.big {
    width: 60px;
    height: 60px;
    font-size: 20px;
    background: var(--indigo);
    color: #fff;
  }

  .queue-drawer {
    position: fixed;
    right: 16px;
    bottom: 94px;
    width: 330px;
    max-height: 62vh;
    z-index: 40;
    border-radius: 20px;
    background: rgba(15, 17, 26, 0.96);
    border: 1px solid var(--border-strong);
    backdrop-filter: blur(22px);
    display: flex;
    flex-direction: column;
    overflow: hidden;
    box-shadow: 0 24px 60px rgba(0, 0, 0, 0.6);
  }
  .qd-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 14px 16px;
    border-bottom: 1px solid var(--border);
  }
  .qd-list {
    overflow-y: auto;
    padding: 8px;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .qd-item {
    padding: 9px 10px;
    border-radius: 10px;
    text-align: left;
    display: flex;
    flex-direction: column;
  }
  .qd-item:hover { background: rgba(255, 255, 255, 0.06); }
  .qd-item.active { background: rgba(99, 102, 241, 0.22); }
  .qd-title { font-size: 13.5px; font-weight: 600; }
  .qd-sub { font-size: 11.5px; color: var(--text-muted); }

  .np-overlay {
    position: fixed;
    inset: 0;
    z-index: 60;
    background: #08090d;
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
    background: rgba(255, 255, 255, 0.1);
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
    border-radius: 26px;
    overflow: hidden;
    background: rgba(99, 102, 241, 0.24);
    box-shadow: 0 28px 80px rgba(0, 0, 0, 0.65);
    display: flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 24px;
  }
  .np-art img {
    position: relative;
    z-index: 1;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .np-art span { position: absolute; font-size: 64px; color: rgba(255, 255, 255, 0.35); }
  .np-card h2 { font-size: 22px; font-weight: 700; }
  .np-artist { color: var(--text-muted); font-size: 14px; margin-top: 6px; }
  .np-seek { width: 100%; margin-top: 24px; }
  .np-seek input { width: 100%; }
  .np-times {
    display: flex;
    justify-content: space-between;
    font-size: 12px;
    color: var(--text-dim);
    margin-top: 4px;
  }
  .np-ctrls {
    display: flex;
    align-items: center;
    gap: 22px;
    margin-top: 22px;
  }

  .mobile-nav {
    display: none;
  }

  @media (max-width: 820px) {
    .shell {
      grid-template-columns: 1fr;
    }
    .sidebar {
      display: none;
    }
    .topbar {
      padding: 12px 14px;
    }
    .content {
      padding: 16px 14px 160px;
    }
    .player-bar {
      left: 0;
      bottom: 56px;
      height: 70px;
      grid-template-columns: 1fr auto;
      padding: 0 14px;
    }
    .pb-seek,
    .pb-right {
      display: none;
    }
    .mobile-nav {
      position: fixed;
      left: 0;
      right: 0;
      bottom: 0;
      height: 56px;
      z-index: 35;
      display: grid;
      grid-template-columns: repeat(4, 1fr);
      background: rgba(12, 14, 21, 0.96);
      border-top: 1px solid var(--border);
    }
    .mobile-nav button {
      font-size: 12.5px;
      font-weight: 600;
      color: var(--text-muted);
    }
    .mobile-nav button.active {
      color: var(--indigo-bright);
    }
  }
</style>
