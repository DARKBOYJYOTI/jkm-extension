<script>
  import { onMount, onDestroy } from 'svelte';
  import {
    apiFetch,
    formatBytes,
    formatTime,
    fullStreamUrl,
    mediaUrl,
    resolutionBadge,
    setStoredToken
  } from './lib/api.js';
  import PairingScreen from './lib/PairingScreen.svelte';
  import VideoPlayerModal from './lib/VideoPlayerModal.svelte';
  import VideoViewSortModal from './lib/VideoViewSortModal.svelte';
  import MediaImage from './lib/MediaImage.svelte';
  import NowPlayingOverlay from './lib/NowPlayingOverlay.svelte';
  import ContextMenu from './lib/ContextMenu.svelte';
  import DetailsModal from './lib/DetailsModal.svelte';
  import SearchPage from './lib/SearchPage.svelte';
  import Icon from './lib/Icon.svelte';

  const THEME_KEY = 'jk_web_theme';
  const ANIM_KEY = 'jk_web_animations';
  const VS_PREFS_KEY = 'jk_web_video_view_sort';

  let checkingAuth = $state(true);
  let authenticated = $state(false);
  let sessionInfo = $state(null);

  // Preferences
  let themeMode = $state('dark');
  let resolvedTheme = $state('dark');
  let animationsEnabled = $state(true);

  // Navigation
  let activeTab = $state('music'); // music | videos | settings
  let musicCollectionView = $state(null);
  let musicBrowseAll = $state(null); // null | 'albums' | 'artists' | 'playlists' | 'folders'
  let videoSubTab = $state('folders'); // folders | all
  let selectedVideoFolder = $state('');
  let searchOpen = $state(false);
  let musicSearchQuery = $state('');
  let videoSearchQuery = $state('');

  // Responsive auto-fill container width (exact full rows with zero trailing empty gaps)
  let homeContainerEl = $state(null);
  let homeWidth = $state(1200);
  const qpCols = $derived(Math.max(1, Math.floor((homeWidth + 14) / 314)));
  const cardCols = $derived(Math.max(2, Math.floor((homeWidth + 14) / 170)));

  function fitFullRows(list, cols, maxRows = 2) {
    if (!list?.length) return [];
    const c = Math.max(1, cols);
    const capped = Math.min(list.length, c * maxRows);
    const fullRows = Math.floor(capped / c);
    return fullRows >= 1 ? list.slice(0, fullRows * c) : list.slice(0, capped);
  }

  // Video View & Sort Preferences
  let showViewSortModal = $state(false);
  let videoPrefsMap = $state({
    __global__: { viewMode: 'grid', sortBy: 'name', sortAsc: true }
  });

  // Custom Context Menu & Details Modal
  let ctxMenu = $state(null); // { x, y, title, subtitle, artUrl, items }
  let detailsModal = $state(null); // { title, heading, subheading, artUrl, rows }
  let barVolToast = $state('');
  let barVolTimer = null;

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

  // Device-Synced Collections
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

  // Music Online Search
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

  // YouTube Music Smart Progress Bar Hover State (GPU-composited, rAF-throttled)
  let progressHitEl = $state(null);
  let progressHovering = $state(false);
  let progressDragging = $state(false);
  let hoverPct = $state(0);
  let hoverTimeSec = $state(0);
  let hoverTipX = $state(28);
  let progressRect = null;
  let progressRafId = 0;
  let pendingClientX = 0;

  // Same-Page Topbar Search Input ref
  let searchInputEl = $state(null);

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

  // Mixed Quick Picks (interleaving Online 🌐 + Local tracks like JK Music Android app!)
  const mixedQuickPicks = $derived.by(() => {
    const out = [];
    const seen = new Set();
    const online = onlineQuickPicks.slice(0, 14);
    const localPool = [...recentlyPlayed.filter((t) => !t.isOnline), ...mostPlayed.filter((t) => !t.isOnline), ...tracks];
    const local = [];
    for (const t of localPool) {
      if (seen.has(String(t.id))) continue;
      seen.add(String(t.id));
      local.push(t);
      if (local.length >= 14) break;
    }
    const maxLen = Math.max(online.length, local.length);
    for (let i = 0; i < maxLen && out.length < 24; i++) {
      if (i < online.length) out.push(online[i]);
      if (out.length < 24 && i < local.length) out.push(local[i]);
    }
    return out;
  });

  // Snap Quick Picks item count to exact full rows for current screen width
  const visibleQuickPicks = $derived(fitFullRows(mixedQuickPicks, qpCols, qpCols >= 4 ? 3 : 4));

  $effect(() => {
    const el = homeContainerEl;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const updateW = () => {
      if (el.clientWidth > 0) homeWidth = el.clientWidth;
    };
    updateW();
    const ro = new ResizeObserver(updateW);
    ro.observe(el);
    return () => ro.disconnect();
  });

  // Recently Added Albums & Artists (by newest track dateAdded — pool of 24, snapped to full rows!)
  const recentlyAddedAlbums = $derived.by(() => {
    const map = new Map();
    for (const t of tracks) {
      if (!map.has(t.album)) {
        map.set(t.album, { name: t.album, artist: t.artist, artUrl: t.artUrl, trackCount: 0, latest: t.dateAdded || 0 });
      }
      const entry = map.get(t.album);
      entry.trackCount += 1;
      if ((t.dateAdded || 0) > entry.latest) entry.latest = t.dateAdded || 0;
    }
    return [...map.values()].sort((a, b) => b.latest - a.latest).slice(0, 24);
  });

  const recentlyAddedArtists = $derived.by(() => {
    const artistArtMap = new Map(artists.map((a) => [a.name, a.artUrl]));
    const map = new Map();
    for (const t of tracks) {
      if (!map.has(t.artist)) {
        map.set(t.artist, {
          name: t.artist,
          artUrl: artistArtMap.get(t.artist) || `/api/v1/art/artist?name=${encodeURIComponent(t.artist)}&fallback=${t.id}`,
          trackCount: 0,
          albums: new Set(),
          latest: t.dateAdded || 0
        });
      }
      const entry = map.get(t.artist);
      entry.trackCount += 1;
      entry.albums.add(t.album);
      if ((t.dateAdded || 0) > entry.latest) entry.latest = t.dateAdded || 0;
    }
    return [...map.values()]
      .sort((a, b) => b.latest - a.latest)
      .slice(0, 24)
      .map((x) => ({ name: x.name, artUrl: x.artUrl, trackCount: x.trackCount, albumCount: x.albums.size }));
  });

  const topAlbums = $derived(
    [...albums].sort((a, b) => (b.trackCount || 0) - (a.trackCount || 0)).slice(0, 24)
  );
  const topArtists = $derived(
    [...artists].sort((a, b) => (b.trackCount || 0) - (a.trackCount || 0)).slice(0, 24)
  );

  // Auto-fitted Home Grids (exact multiples of cardCols — 0 half-empty rows at any screen width!)
  const homeNewReleases = $derived(fitFullRows(onlineAlbums, cardCols, 2));
  const homeTrending = $derived(fitFullRows(onlineTrending, cardCols, 2));
  const homeRecAlbums = $derived(fitFullRows(recentlyAddedAlbums, cardCols, 2));
  const homeRecArtists = $derived(fitFullRows(recentlyAddedArtists, cardCols, 2));
  const homeTopArtists = $derived(fitFullRows(topArtists, cardCols, 2));
  const homeTopAlbums = $derived(fitFullRows(topAlbums, cardCols, 2));

  const currentVideoScopeKey = $derived(
    selectedVideoFolder ? `folder:${selectedVideoFolder}` : videoSubTab === 'all' ? 'all_videos' : 'folders'
  );
  const currentVideoScopeLabel = $derived(
    selectedVideoFolder || (videoSubTab === 'all' ? 'All Videos' : 'Folders')
  );
  const activeVideoPref = $derived(
    videoPrefsMap[currentVideoScopeKey] || videoPrefsMap.__global__ || { viewMode: 'grid', sortBy: 'name', sortAsc: true }
  );

  const showHeaderBack = $derived(
    searchOpen ||
      (activeTab === 'music' && (!!musicCollectionView || !!musicBrowseAll || !!activeMood)) ||
      (activeTab === 'videos' && !!selectedVideoFolder)
  );

  function closeSearchMode() {
    searchOpen = false;
    if (activeTab === 'music') musicSearchQuery = '';
    else videoSearchQuery = '';
    searchInputEl?.blur();
  }

  function handleHeaderBack() {
    if (searchOpen) {
      closeSearchMode();
      return;
    }
    if (activeTab === 'music') {
      if (musicCollectionView) musicCollectionView = null;
      else if (musicBrowseAll) musicBrowseAll = null;
      else if (activeMood) {
        activeMood = null;
        moodTracks = [];
      }
    } else if (activeTab === 'videos') {
      if (selectedVideoFolder) selectedVideoFolder = '';
    }
  }

  const localSearchTracks = $derived.by(() => {
    const q = musicSearchQuery.trim().toLowerCase();
    if (!q) return [];
    return tracks
      .filter(
        (t) =>
          t.title.toLowerCase().includes(q) ||
          t.artist.toLowerCase().includes(q) ||
          t.album.toLowerCase().includes(q)
      )
      .slice(0, 50);
  });

  const sortedVideoFolders = $derived.by(() => {
    const q = videoSearchQuery.trim().toLowerCase();
    let list = [...videoFolders];
    if (q) list = list.filter((f) => f.name.toLowerCase().includes(q));
    const { sortBy, sortAsc } = activeVideoPref;
    list.sort((a, b) => {
      let cmp = 0;
      if (sortBy === 'size') cmp = (a.videoCount || 0) - (b.videoCount || 0);
      else cmp = a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
      return sortAsc ? cmp : -cmp;
    });
    return list;
  });

  const filteredSortedVideos = $derived.by(() => {
    let list = [...videos];
    if (selectedVideoFolder) list = list.filter((v) => v.folder === selectedVideoFolder);
    const q = videoSearchQuery.trim().toLowerCase();
    if (q) {
      list = list.filter(
        (v) => v.title.toLowerCase().includes(q) || v.folder.toLowerCase().includes(q)
      );
    }
    const { sortBy, sortAsc } = activeVideoPref;
    list.sort((a, b) => {
      let cmp = 0;
      if (sortBy === 'date') cmp = (a.dateAdded || 0) - (b.dateAdded || 0);
      else if (sortBy === 'size') cmp = (a.sizeBytes || 0) - (b.sizeBytes || 0);
      else cmp = a.title.localeCompare(b.title, undefined, { sensitivity: 'base' });
      return sortAsc ? cmp : -cmp;
    });
    return list;
  });

  function applyVideoViewSort({ viewMode, sortBy, sortAsc, applyToFolderOnly }) {
    const next = { ...videoPrefsMap };
    const pref = { viewMode, sortBy, sortAsc };
    if (applyToFolderOnly) next[currentVideoScopeKey] = pref;
    else {
      next.__global__ = pref;
      next[currentVideoScopeKey] = pref;
    }
    videoPrefsMap = next;
    try { localStorage.setItem(VS_PREFS_KEY, JSON.stringify(next)); } catch {}
    showViewSortModal = false;
  }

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

  // Bottom Music Player Bar Mouse Wheel Volume
  function handlePlayerBarWheel(e) {
    e.preventDefault();
    const delta = e.deltaY < 0 ? 0.05 : -0.05;
    const next = Math.max(0, Math.min(1, (muted ? 0 : volume) + delta));
    volume = Number(next.toFixed(2));
    muted = volume === 0;
    if (audioEl) {
      audioEl.volume = volume;
      audioEl.muted = muted;
    }
    barVolToast = muted ? 'Muted' : `Volume ${Math.round(volume * 100)}%`;
    if (barVolTimer) clearTimeout(barVolTimer);
    barVolTimer = setTimeout(() => (barVolToast = ''), 900);
  }

  // YouTube Music Smart Progress Bar (zero-reflow cached rect + rAF throttle)
  function refreshProgressRect() {
    progressRect = progressHitEl ? progressHitEl.getBoundingClientRect() : null;
    return progressRect;
  }

  function computeProgressFromClientX(clientX) {
    const rect = progressRect || refreshProgressRect();
    if (!rect || rect.width <= 0) return { pct: 0, sec: 0, tipX: 28 };
    const localX = Math.max(0, Math.min(rect.width, clientX - rect.left));
    const ratio = localX / rect.width;
    const tipX = Math.max(28, Math.min(rect.width - 28, localX));
    return { pct: ratio * 100, sec: ratio * (safeDuration || 0), tipX };
  }

  function handleProgressEnter(e) {
    refreshProgressRect();
    progressHovering = true;
    const { pct, sec, tipX } = computeProgressFromClientX(e.clientX);
    hoverPct = pct;
    hoverTimeSec = sec;
    hoverTipX = tipX;
  }

  function handleProgressLeave() {
    if (!progressDragging) {
      progressHovering = false;
      progressRect = null;
    }
  }

  function handleProgressMove(e) {
    pendingClientX = e.clientX;
    if (progressRafId) return;
    progressRafId = requestAnimationFrame(() => {
      progressRafId = 0;
      const { pct, sec, tipX } = computeProgressFromClientX(pendingClientX);
      hoverPct = pct;
      hoverTimeSec = sec;
      hoverTipX = tipX;
      if (progressDragging) seekAudio(sec);
    });
  }

  function handleProgressDown(e) {
    refreshProgressRect();
    progressDragging = true;
    progressHovering = true;
    const { pct, sec, tipX } = computeProgressFromClientX(e.clientX);
    hoverPct = pct;
    hoverTimeSec = sec;
    hoverTipX = tipX;
    seekAudio(sec);
    e.currentTarget?.setPointerCapture?.(e.pointerId);
  }

  function handleProgressUp(e) {
    progressDragging = false;
    progressRect = null;
    e.currentTarget?.releasePointerCapture?.(e.pointerId);
  }

  // Queue Reorder / Move Up / Move Down / Remove
  function reorderQueue(fromIdx, toIdx) {
    if (fromIdx === toIdx || fromIdx < 0 || toIdx < 0 || fromIdx >= queue.length || toIdx >= queue.length) return;
    const next = [...queue];
    const [moved] = next.splice(fromIdx, 1);
    next.splice(toIdx, 0, moved);
    let nextCur = currentIndex;
    if (currentIndex === fromIdx) nextCur = toIdx;
    else if (fromIdx < currentIndex && toIdx >= currentIndex) nextCur = currentIndex - 1;
    else if (fromIdx > currentIndex && toIdx <= currentIndex) nextCur = currentIndex + 1;
    queue = next;
    currentIndex = nextCur;
    syncSessionToDevice();
  }

  function removeFromQueue(idx) {
    if (idx < 0 || idx >= queue.length) return;
    const next = [...queue];
    next.splice(idx, 1);
    if (next.length === 0) {
      queue = [];
      currentIndex = -1;
      audioEl?.pause();
      closeNowPlaying();
      return;
    }
    if (idx === currentIndex) {
      queue = next;
      currentIndex = Math.min(idx, next.length - 1);
      startCurrentTrack();
    } else {
      queue = next;
      if (idx < currentIndex) currentIndex -= 1;
      syncSessionToDevice();
    }
  }

  function playNextInQueue(track) {
    if (!track) return;
    if (currentIndex < 0 || !queue.length) {
      playFromList([track], 0, 'Queue');
      return;
    }
    const next = [...queue];
    next.splice(currentIndex + 1, 0, track);
    queue = next;
    syncSessionToDevice();
  }

  function goToArtist(artistName) {
    if (!artistName) return;
    const list = tracks.filter((t) => t.artist === artistName);
    if (!list.length) return;
    activeTab = 'music';
    closeNowPlaying();
    openLocalCollection(artistName, `${list.length} songs`, list, list[0]?.artUrl || '', 'ARTIST', true);
  }

  function goToAlbum(albumName) {
    if (!albumName) return;
    const list = tracks.filter((t) => t.album === albumName);
    if (!list.length) return;
    activeTab = 'music';
    closeNowPlaying();
    openLocalCollection(albumName, `${list[0]?.artist || ''} • ${list.length} songs`, list, list[0]?.artUrl || '', 'ALBUM', true);
  }

  // Details Modals
  function showSongDetails(tr) {
    if (!tr) return;
    const rows = [
      { label: 'Title', value: tr.title || 'Unknown' },
      { label: 'Artist', value: tr.artist || 'Unknown' },
      { label: 'Album', value: tr.album || 'Unknown' },
      { label: 'Duration', value: formatTime(tr.durationMs) },
      { label: 'Source', value: tr.isOnline ? 'Online Extension (🌐)' : 'Local Phone Storage' }
    ];
    if (!tr.isOnline) {
      if (tr.folder) rows.push({ label: 'Folder', value: tr.folder });
      if (tr.sizeBytes) rows.push({ label: 'File Size', value: formatBytes(tr.sizeBytes) });
      if (tr.mimeType) rows.push({ label: 'Format', value: tr.mimeType });
    }
    detailsModal = {
      title: 'Song Details',
      heading: tr.title,
      subheading: tr.artist,
      artUrl: artSrc(tr.artUrl),
      rows
    };
  }

  function showVideoDetails(vid) {
    if (!vid) return;
    const res = vid.width && vid.height ? `${vid.width} × ${vid.height}` : 'Unknown';
    detailsModal = {
      title: 'Video Details',
      heading: vid.title,
      subheading: vid.folder,
      artUrl: mediaUrl(vid.thumbUrl),
      rows: [
        { label: 'Folder', value: vid.folder || 'Videos' },
        { label: 'Duration', value: formatTime(vid.durationMs) },
        { label: 'Resolution', value: res },
        { label: 'File Size', value: formatBytes(vid.sizeBytes) },
        { label: 'Format', value: vid.mimeType || 'video/mp4' },
        { label: 'External Subtitles', value: vid.hasSubtitle ? 'Available' : 'None detected' }
      ]
    };
  }

  function showVideoFolderDetails(folder) {
    const vids = videos.filter((v) => v.folder === folder.name);
    const totalSize = vids.reduce((acc, v) => acc + (v.sizeBytes || 0), 0);
    const totalDur = vids.reduce((acc, v) => acc + (v.durationMs || 0), 0);
    detailsModal = {
      title: 'Folder Details',
      heading: folder.name,
      subheading: `${vids.length} ${vids.length === 1 ? 'video' : 'videos'}`,
      artUrl: '',
      rows: [
        { label: 'Folder Name', value: folder.name },
        { label: 'Videos', value: String(vids.length) },
        { label: 'Total Duration', value: formatTime(totalDur) },
        { label: 'Total Size', value: formatBytes(totalSize) }
      ]
    };
  }

  // Context Menu Openers
  function openSongContextMenu(e, tr) {
    e.preventDefault();
    e.stopPropagation();
    const isLiked = likedIds.has(String(tr.id));
    const items = [
      { iconName: 'play', label: 'Play Now', action: () => (tr.isOnline ? playOnlineTrackWithRadio(tr) : playFromList([tr], 0, tr.title)) },
      { iconName: 'queue', label: 'Play Next', action: () => playNextInQueue(tr) },
      { icon: '+', label: 'Add to Queue', action: () => addToQueue(tr) },
      { iconName: isLiked ? 'heart-filled' : 'heart', label: isLiked ? 'Remove from Liked' : 'Add to Liked', action: () => toggleLike(tr) }
    ];
    if (!tr.isOnline) {
      if (tr.artist) items.push({ iconName: 'user', label: 'Go to Artist', action: () => goToArtist(tr.artist) });
      if (tr.album) items.push({ iconName: 'disc', label: 'Go to Album', action: () => goToAlbum(tr.album) });
    }
    items.push({ iconName: 'info', label: 'Details', action: () => showSongDetails(tr) });
    ctxMenu = { x: e.clientX, y: e.clientY, title: tr.title, subtitle: tr.artist, artUrl: artSrc(tr.artUrl), items };
  }

  function openQueueContextMenu(e, tr, idx) {
    const items = [];
    if (idx > 0) items.push({ icon: '↑', label: 'Move Up in Queue', action: () => reorderQueue(idx, idx - 1) });
    if (idx < queue.length - 1) items.push({ icon: '↓', label: 'Move Down in Queue', action: () => reorderQueue(idx, idx + 1) });
    if (!tr.isOnline) {
      if (tr.artist) items.push({ iconName: 'user', label: 'Go to Artist', action: () => goToArtist(tr.artist) });
      if (tr.album) items.push({ iconName: 'disc', label: 'Go to Album', action: () => goToAlbum(tr.album) });
    }
    items.push({ iconName: 'info', label: 'Details', action: () => showSongDetails(tr) });
    items.push({ iconName: 'close', label: 'Remove from Queue', danger: true, action: () => removeFromQueue(idx) });
    ctxMenu = { x: e.clientX, y: e.clientY, title: tr.title, subtitle: tr.artist, artUrl: artSrc(tr.artUrl), items };
  }

  function openVideoContextMenu(e, vid) {
    e.preventDefault();
    e.stopPropagation();
    ctxMenu = {
      x: e.clientX,
      y: e.clientY,
      title: vid.title,
      subtitle: vid.folder,
      artUrl: mediaUrl(vid.thumbUrl),
      items: [
        { iconName: 'play', label: 'Play Video', action: () => openVideo(vid) },
        { icon: '⧉', label: 'Copy Stream URL', action: () => navigator.clipboard?.writeText(fullStreamUrl(vid.streamUrl)).catch(() => {}) },
        { iconName: 'info', label: 'Details', action: () => showVideoDetails(vid) }
      ]
    };
  }

  function openVideoFolderContextMenu(e, folder) {
    e.preventDefault();
    e.stopPropagation();
    const vids = videos.filter((v) => v.folder === folder.name);
    const items = [
      { iconName: 'folder', label: 'Open Folder', action: () => (selectedVideoFolder = folder.name) }
    ];
    if (vids.length) {
      items.push({ iconName: 'play', label: 'Play First Video', action: () => openVideo(vids[0]) });
    }
    items.push({ iconName: 'info', label: 'Folder Details', action: () => showVideoFolderDetails(folder) });
    ctxMenu = { x: e.clientX, y: e.clientY, title: folder.name, subtitle: `${folder.videoCount} videos`, artUrl: '', items };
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
    if (likedIds.has(key)) likedTracks = likedTracks.filter((t) => String(t.id) !== key);
    else likedTracks = [track, ...likedTracks.filter((t) => String(t.id) !== key)].slice(0, 300);
    try {
      await apiFetch('/api/v1/sync/like', { method: 'POST', body: JSON.stringify(trackSyncPayload(track)) });
    } catch {}
  }

  async function syncPlayToDevice(track) {
    if (!track) return;
    const key = String(track.id);
    recentlyPlayed = [track, ...recentlyPlayed.filter((t) => String(t.id) !== key)].slice(0, 100);
    try {
      await apiFetch('/api/v1/sync/play', { method: 'POST', body: JSON.stringify(trackSyncPayload(track)) });
    } catch {}
  }

  let lastWebSessionPushAt = 0;
  let lastSyncedSessionKey = '';
  let lastPosSyncAt = 0;
  let pendingAudioResumeSec = 0;
  let audioLoadTimer = null;

  function scheduleAudioLoading(delayMs = 220) {
    if (audioLoadTimer) clearTimeout(audioLoadTimer);
    audioLoadTimer = setTimeout(() => {
      audioLoadTimer = null;
      audioLoading = true;
    }, delayMs);
  }

  function clearAudioLoading() {
    if (audioLoadTimer) {
      clearTimeout(audioLoadTimer);
      audioLoadTimer = null;
    }
    audioLoading = false;
  }

  async function syncSessionToDevice(explicitPosSec = null) {
    const active = queue[currentIndex];
    if (!active) return;
    lastWebSessionPushAt = Date.now();
    lastPosSyncAt = lastWebSessionPushAt;
    const rawSec =
      explicitPosSec != null
        ? Number(explicitPosSec)
        : Number(audioEl?.currentTime || currentTime || 0);
    const durSec = Number(safeDuration || (active.durationMs || 0) / 1000 || 0);
    const posMs =
      durSec > 0 && rawSec >= durSec - 5
        ? 0
        : Math.max(0, Math.floor((Number.isFinite(rawSec) ? rawSec : 0) * 1000));
    const queueSlice = queue.slice(0, 120);
    const remoteTracks = queueSlice.filter((t) => t.isOnline).slice(0, 80).map(trackSyncPayload);
    const queueItems = queueSlice.map(trackSyncPayload);
    try {
      await apiFetch('/api/v1/sync/session', {
        method: 'POST',
        body: JSON.stringify({
          trackId: Number(active.id) || 0,
          activeTrack: trackSyncPayload(active),
          playlistIds: queueSlice.map((t) => Number(t.id) || 0).filter((n) => n !== 0),
          queueItems,
          index: currentIndex,
          source: currentSource || 'Web Server',
          positionMs: posMs,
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

  function filterByOnlineAccess(list) {
    if (!Array.isArray(list)) return [];
    return onlineAvailable ? list : list.filter((t) => !t?.isOnline);
  }

  async function loadSyncState(forceRefresh = false) {
    try {
      const qs = forceRefresh ? '?refresh=1' : '';
      const s = await apiFetch(`/api/v1/sync/state${qs}`);
      deviceSynced = !!s.synced;
      likedTracks = filterByOnlineAccess(s.likedTracks || []);
      recentlyPlayed = filterByOnlineAccess(s.recentlyPlayed || []);
      mostPlayed = filterByOnlineAccess(s.mostPlayed || []);
      lastAdded = filterByOnlineAccess(s.lastAdded || []);
      devicePlaylists = (s.playlists || []).map((pl) => ({
        ...pl,
        tracks: filterByOnlineAccess(pl.tracks || [])
      }));

      if (s.videoProgress && typeof s.videoProgress === 'object' && videos.length) {
        const vp = s.videoProgress;
        let changed = false;
        const nextVideos = videos.map((v) => {
          if (activeVideo && String(activeVideo.id) === String(v.id)) return v;
          const pos = Number(vp[String(v.id)] || 0);
          if ((v.resumePositionMs || 0) !== pos) {
            changed = true;
            return { ...v, resumePositionMs: pos };
          }
          return v;
        });
        if (changed) videos = nextVideos;
      }

      const restoredQueue = filterByOnlineAccess(s.lastPlayed?.queue || []);
      if (restoredQueue.length) {
        const remoteUpdatedAt = Number(s.lastPlayed?.updatedAt || 0);
        const remoteTrackId = String(s.lastPlayed?.trackId || restoredQueue[0]?.id || '');
        const remotePosSec = Math.max(0, Number(s.lastPlayed?.positionMs || 0) / 1000);
        const sessionKey = `${remoteTrackId}_${remoteUpdatedAt}_${Math.floor(remotePosSec)}`;
        const isInitialRestore = !sessionRestoredOnce && !currentTrack;
        const isNewerFromPhone =
          remoteUpdatedAt > lastWebSessionPushAt + 1500 &&
          sessionKey !== lastSyncedSessionKey &&
          !isPlaying;

        if (isInitialRestore || isNewerFromPhone) {
          sessionRestoredOnce = true;
          lastSyncedSessionKey = sessionKey;
          const sameTrack = String(currentTrack?.id || '') === remoteTrackId;
          queue = restoredQueue;
          currentIndex = Math.max(0, Math.min(s.lastPlayed.index || 0, queue.length - 1));
          currentSource = s.lastPlayed.source || 'Last Played';
          const tr = queue[currentIndex];
          if (tr && audioEl) {
            const trDur = (tr.durationMs || 0) / 1000;
            const safeResume = trDur > 0 && remotePosSec >= trDur - 5 ? 0 : remotePosSec;
            duration = trDur;
            currentTime = safeResume;
            pendingAudioResumeSec = safeResume;
            if (!sameTrack || !audioEl.src) {
              audioEl.src = mediaUrl(tr.streamUrl);
              audioEl.volume = muted ? 0 : volume;
            } else if (audioEl.readyState >= 1 && Math.abs((audioEl.currentTime || 0) - safeResume) > 1.5) {
              try {
                audioEl.currentTime = safeResume;
                pendingAudioResumeSec = 0;
              } catch {}
            }
          }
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
        // Resolve online extension status first so sync state cleanly filters online tracks when unavailable
        try {
          const st = await apiFetch('/api/v1/online/status');
          onlineAvailable = !!st.available;
          onlineExtensions = st.extensions || [];
        } catch {
          onlineAvailable = false;
          onlineExtensions = [];
        }
        if (!onlineAvailable) {
          onlineQuickPicks = [];
          onlineMoodChips = [];
          onlineTrending = [];
          onlineAlbums = [];
          activeMood = null;
          moodTracks = [];
        }
        calls.push(
          apiFetch('/api/v1/music/tracks').then((r) => (tracks = r.tracks || [])),
          apiFetch('/api/v1/music/albums').then((r) => (albums = r.albums || [])),
          apiFetch('/api/v1/music/artists').then((r) => (artists = r.artists || [])),
          apiFetch('/api/v1/music/folders').then((r) => (musicFolders = r.folders || [])),
          loadSyncState(forceRefresh)
        );
        if (onlineAvailable && (!onlineQuickPicks.length || forceRefresh)) {
          calls.push(loadOnlineHome(forceRefresh ? Math.floor(Math.random() * 999) : 0));
        }
      }
      if (sum.videoEnabled) {
        calls.push(
          apiFetch('/api/v1/videos/list').then((r) => (videos = r.videos || [])),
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
      kind: 'NEW RELEASE',
      showArt: true,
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

  function openLocalCollection(title, subtitle, list, artUrl = '', kind = 'PLAYLIST', showArt = false) {
    musicCollectionView = { title, subtitle, artUrl, isOnline: false, kind, showArt, tracks: list };
  }

  $effect(() => {
    const q = musicSearchQuery.trim();
    clearTimeout(searchTimer);
    if (!q || !onlineAvailable || !authenticated || activeTab !== 'music') {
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
    clearAudioLoading();
    audioLoading = true;
    pendingAudioResumeSec = 0;
    currentTime = 0;
    duration = (tr.durationMs || 0) / 1000;
    audioEl.src = mediaUrl(tr.streamUrl);
    audioEl.volume = muted ? 0 : volume;
    audioEl.play().catch(() => {
      clearAudioLoading();
    });
    syncPlayToDevice(tr);
    syncSessionToDevice(0);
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
      navigator.mediaSession.setActionHandler('seekbackward', null);
      navigator.mediaSession.setActionHandler('seekforward', null);
    } catch {}
  }

  function toggleAudioPlay() {
    if (!audioEl || !currentTrack) return;
    if (audioEl.paused) {
      if (!audioEl.src) {
        startCurrentTrack();
        return;
      }
      if (pendingAudioResumeSec > 0 && audioEl.readyState >= 1) {
        try {
          audioEl.currentTime = pendingAudioResumeSec;
          pendingAudioResumeSec = 0;
        } catch {}
      }
      if (audioEl.readyState < 3) scheduleAudioLoading(180);
      audioEl.play().catch(() => clearAudioLoading());
    } else {
      audioEl.pause();
    }
  }

  function seekAudio(sec) {
    pendingAudioResumeSec = 0;
    if (audioEl) {
      if (audioEl.readyState >= 1) {
        audioEl.currentTime = sec;
      } else {
        pendingAudioResumeSec = sec;
      }
    }
    currentTime = sec;
    if (currentTrack) syncSessionToDevice(sec);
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

  function closeVideo() {
    activeVideo = null;
    if (currentTrack) updateMediaSession(currentTrack);
  }

  function videoProgressPct(vid) {
    const pos = Number(vid?.resumePositionMs || 0);
    const dur = Number(vid?.durationMs || 0);
    if (pos <= 0 || dur <= 0) return 0;
    return Math.min(100, Math.max(2, (pos / dur) * 100));
  }

  function updateLocalVideoProgress(videoId, posMs) {
    const idStr = String(videoId);
    const cleanPos = Math.max(0, Math.floor(Number(posMs) || 0));
    videos = videos.map((v) =>
      String(v.id) === idStr ? { ...v, resumePositionMs: cleanPos } : v
    );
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
      e.preventDefault();
      seekAudio(Math.min(safeDuration || 0, currentTime + 10));
    } else if (e.key === 'ArrowLeft' && currentTrack) {
      e.preventDefault();
      seekAudio(Math.max(0, currentTime - 10));
    } else if (e.key.toLowerCase() === 'm' && currentTrack && audioEl) {
      muted = !muted;
      audioEl.muted = muted;
    } else if (e.key === 'Escape') {
      if (ctxMenu) ctxMenu = null;
      else if (detailsModal) detailsModal = null;
      else if (showViewSortModal) showViewSortModal = false;
      else closeNowPlaying();
    }
  }

  function handleContextMenu(e) {
    e.preventDefault();
  }

  let liveSyncTimer = null;

  onMount(() => {
    try {
      applyTheme(localStorage.getItem(THEME_KEY) || 'dark');
      applyAnimations(localStorage.getItem(ANIM_KEY) !== 'off');
      const savedVs = JSON.parse(localStorage.getItem(VS_PREFS_KEY) || 'null');
      if (savedVs && typeof savedVs === 'object') videoPrefsMap = savedVs;
    } catch {
      applyTheme('dark');
      applyAnimations(true);
    }
    checkSession();
    liveSyncTimer = setInterval(() => {
      if (authenticated && !document.hidden && summary?.musicEnabled) {
        loadSyncState(true);
      }
    }, 5000);
    window.addEventListener('keydown', handleGlobalKey);
    window.addEventListener('contextmenu', handleContextMenu);
  });

  onDestroy(() => {
    clearTimeout(searchTimer);
    clearAudioLoading();
    if (liveSyncTimer) clearInterval(liveSyncTimer);
    if (barVolTimer) clearTimeout(barVolTimer);
    if (progressRafId) cancelAnimationFrame(progressRafId);
    window.removeEventListener('keydown', handleGlobalKey);
    window.removeEventListener('contextmenu', handleContextMenu);
  });
</script>

<!-- Hidden persistent HTML5 Audio element -->
<audio
  bind:this={audioEl}
  onloadstart={() => { if (currentTrack && !audioEl?.paused) scheduleAudioLoading(180); }}
  onwaiting={() => { if (currentTrack) scheduleAudioLoading(220); }}
  oncanplay={clearAudioLoading}
  onseeked={() => {
    if (audioEl && audioEl.readyState >= 3) clearAudioLoading();
  }}
  onplaying={() => {
    isPlaying = true;
    clearAudioLoading();
  }}
  onplay={() => (isPlaying = true)}
  onpause={() => {
    isPlaying = false;
    clearAudioLoading();
    if (currentTrack && audioEl && !audioEl.ended) {
      syncSessionToDevice(audioEl.currentTime || currentTime || 0);
    }
  }}
  onerror={() => {
    isPlaying = false;
    clearAudioLoading();
  }}
  ontimeupdate={() => {
    const t = audioEl?.currentTime || 0;
    currentTime = t;
    if (isPlaying && currentTrack && t > 1 && Date.now() - lastPosSyncAt >= 5000) {
      syncSessionToDevice(t);
    }
  }}
  onloadedmetadata={() => {
    const d = audioEl?.duration;
    if (Number.isFinite(d) && d > 0) duration = d;
    if (pendingAudioResumeSec > 0 && audioEl) {
      try {
        audioEl.currentTime = pendingAudioResumeSec;
        currentTime = pendingAudioResumeSec;
      } catch {}
      pendingAudioResumeSec = 0;
    }
  }}
  onended={nextTrack}
></audio>

{#if checkingAuth}
  <div class="splash"><div class="spinner"></div></div>
{:else if !authenticated}
  <PairingScreen onPaired={handlePaired} />
{:else}
  <div class="shell">
    <!-- Fixed Ambient Glow per Section: JK Music Crimson Red vs JK Videos Indigo (Dynamic color ONLY in Big & Mini Player!) -->
    {#if resolvedTheme === 'dark' && activeTab === 'music'}
      <div class="ambient-music-bg"></div>
    {:else if resolvedTheme === 'dark' && activeTab === 'videos'}
      <div class="ambient-video-bg"></div>
    {/if}

    <!-- Clean Desktop / Tablet Sidebar -->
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
              searchOpen = false;
              musicCollectionView = null;
              musicBrowseAll = null;
              activeMood = null;
              musicSearchQuery = '';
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
              searchOpen = false;
              selectedVideoFolder = '';
              videoSearchQuery = '';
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
            searchOpen = false;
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
      <!-- 3-Column Header: Left Back | Centered Live Search Box | Right Sync -->
      <header class="topbar">
        <div class="topbar-left">
          {#if showHeaderBack}
            <button class="header-back-btn" onclick={handleHeaderBack} aria-label="Go back">
              <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2.2">
                <path d="M19 12H5M12 19l-7-7 7-7" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
              <span>Back</span>
            </button>
          {/if}
        </div>

        <div class="topbar-center">
          {#if activeTab === 'music' || activeTab === 'videos'}
            <div class="search-box-wrap" class:active={searchOpen} class:video-mode={activeTab === 'videos'}>
              <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="2">
                <circle cx="11" cy="11" r="7" />
                <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
              </svg>
              <input
                bind:this={searchInputEl}
                type="text"
                value={activeTab === 'music' ? musicSearchQuery : videoSearchQuery}
                placeholder={activeTab === 'music'
                  ? onlineAvailable
                    ? 'Search local & online music…'
                    : 'Search songs, albums, artists, folders…'
                  : 'Search videos & folders…'}
                onfocus={() => {
                  searchOpen = true;
                  closeNowPlaying();
                }}
                oninput={(e) => {
                  searchOpen = true;
                  closeNowPlaying();
                  const val = e.currentTarget.value;
                  if (activeTab === 'music') musicSearchQuery = val;
                  else videoSearchQuery = val;
                }}
                onkeydown={(e) => {
                  if (e.key === 'Escape') closeSearchMode();
                }}
              />
              {#if activeTab === 'music' && searchingOnline && searchOpen}
                <span class="search-inline-spin"></span>
              {/if}
              {#if (activeTab === 'music' ? musicSearchQuery : videoSearchQuery) || searchOpen}
                <button
                  class="search-clear-btn"
                  aria-label="Clear or close search"
                  onclick={() => {
                    const hasQ = activeTab === 'music' ? !!musicSearchQuery : !!videoSearchQuery;
                    if (hasQ) {
                      if (activeTab === 'music') musicSearchQuery = '';
                      else videoSearchQuery = '';
                      searchInputEl?.focus();
                    } else {
                      closeSearchMode();
                    }
                  }}
                >
                  ✕
                </button>
              {/if}
            </div>
          {/if}
        </div>

        <div class="topbar-right">
          <button class="refresh-btn" onclick={() => loadAllLibrary(true)} disabled={loadingData}>
            {loadingData ? 'Syncing…' : 'Sync'}
          </button>
        </div>
      </header>

      <div class="content">
        {#if searchOpen && (activeTab === 'music' || activeTab === 'videos')}
          <SearchPage
            mode={activeTab}
            query={activeTab === 'music' ? musicSearchQuery : videoSearchQuery}
            {tracks}
            {albums}
            {artists}
            {musicFolders}
            {onlineAvailable}
            {onlineSearchTracks}
            {searchingOnline}
            {currentTrack}
            {isPlaying}
            {artSrc}
            onPlayTrackList={(list, idx, src) => playFromList(list, idx, src)}
            onPlayOnlineTrack={(tr) => playOnlineTrackWithRadio(tr)}
            onOpenAlbum={(alb) => {
              searchOpen = false;
              openLocalCollection(
                alb.name,
                `${alb.artist} • ${alb.trackCount} songs`,
                tracks.filter((t) => t.album === alb.name),
                alb.artUrl,
                'ALBUM',
                true
              );
            }}
            onOpenArtist={(art) => {
              searchOpen = false;
              openLocalCollection(
                art.name,
                `${art.trackCount} songs • ${art.albumCount} albums`,
                tracks.filter((t) => t.artist === art.name),
                art.artUrl,
                'ARTIST',
                true
              );
            }}
            onOpenMusicFolder={(mf) => {
              searchOpen = false;
              openLocalCollection(
                mf.name,
                `${mf.trackCount} songs in folder`,
                tracks.filter((t) => t.folder === mf.name),
                '',
                'FOLDER',
                false
              );
            }}
            onSongContextMenu={openSongContextMenu}
            {videos}
            {videoFolders}
            onOpenVideo={(vid) => openVideo(vid)}
            onOpenVideoFolder={(vf) => {
              searchOpen = false;
              videoSearchQuery = '';
              videoSubTab = 'folders';
              selectedVideoFolder = vf.name;
            }}
            onVideoContextMenu={openVideoContextMenu}
            onVideoFolderContextMenu={openVideoFolderContextMenu}
          />
        {:else if activeTab === 'music'}
          {#if musicCollectionView}
            <!-- Collection Detail View (Play All & Shuffle aligned to Right Side!) -->
            <div class="col-header">
              <div class="col-hero-row">
                <div class="col-hero-left">
                  {#if musicCollectionView.showArt && musicCollectionView.artUrl}
                    <div class="col-cover">
                      <MediaImage src={artSrc(musicCollectionView.artUrl)} alt={musicCollectionView.title} />
                    </div>
                  {/if}
                  <div>
                    <div class="kicker">
                      {#if musicCollectionView.isOnline}<Icon name="globe" size={12} /> {/if}{musicCollectionView.kind || 'PLAYLIST'}
                    </div>
                    <h1>{musicCollectionView.title}</h1>
                    <p class="hero-sub">{musicCollectionView.subtitle}</p>
                  </div>
                </div>
                {#if musicCollectionView.tracks.length}
                  <div class="action-row">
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
                    oncontextmenu={(e) => openSongContextMenu(e, tr)}
                  >
                    <span class="tr-idx tabular">{idx + 1}</span>
                    <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                    <div class="tr-meta">
                      <div class="tr-title">
                        {#if tr.isOnline}<span class="globe-mini"><Icon name="globe" size={12} /></span>{/if}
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
                      class="tr-more"
                      aria-label="More options"
                      onclick={(e) => openSongContextMenu(e, tr)}
                    >⋮</button>
                  </div>
                {/each}
              </div>
            {:else}
              <div class="empty-msg">No songs in this collection yet.</div>
            {/if}

          {:else if musicBrowseAll === 'albums'}
            <section class="section first">
              <div class="sec-head"><h2>All Albums ({albums.length})</h2></div>
              <div class="music-grid">
                {#each albums as alb (alb.name)}
                  <button
                    class="music-card"
                    onclick={() =>
                      openLocalCollection(
                        alb.name,
                        `${alb.artist} • ${alb.trackCount} songs`,
                        tracks.filter((t) => t.album === alb.name),
                        alb.artUrl,
                        'ALBUM',
                        true
                      )}
                  >
                    <div class="art-wrap"><MediaImage src={artSrc(alb.artUrl)} alt={alb.name} /></div>
                    <div class="card-title">{alb.name}</div>
                    <div class="card-sub">{alb.artist} • {alb.trackCount} songs</div>
                  </button>
                {/each}
              </div>
            </section>

          {:else if musicBrowseAll === 'artists'}
            <section class="section first">
              <div class="sec-head"><h2>All Artists ({artists.length})</h2></div>
              <div class="music-grid">
                {#each artists as art (art.name)}
                  <button
                    class="music-card"
                    onclick={() =>
                      openLocalCollection(
                        art.name,
                        `${art.trackCount} songs • ${art.albumCount} albums`,
                        tracks.filter((t) => t.artist === art.name),
                        art.artUrl,
                        'ARTIST',
                        true
                      )}
                  >
                    <div class="art-wrap round"><MediaImage src={artSrc(art.artUrl)} alt={art.name} round={true} fallback="♫" /></div>
                    <div class="card-title">{art.name}</div>
                    <div class="card-sub">{art.trackCount} songs</div>
                  </button>
                {/each}
              </div>
            </section>

          {:else if musicBrowseAll === 'playlists'}
            <section class="section first">
              <div class="sec-head"><h2>All Playlists ({devicePlaylists.length})</h2></div>
              {#if devicePlaylists.length}
                <div class="music-grid">
                  {#each devicePlaylists as pl (pl.id)}
                    <button
                      class="music-card"
                      onclick={() =>
                        openLocalCollection(pl.name, `${pl.trackCount} songs`, pl.tracks || [], '', 'PLAYLIST', false)}
                    >
                      <div class="pl-icon-box">♫</div>
                      <div class="card-title">{pl.name}</div>
                      <div class="card-sub tabular">{pl.trackCount} songs</div>
                    </button>
                  {/each}
                </div>
              {:else}
                <div class="empty-msg">No custom playlists created on your phone yet.</div>
              {/if}
            </section>

          {:else if musicBrowseAll === 'folders'}
            <section class="section first">
              <div class="sec-head"><h2>Music Folders ({musicFolders.length})</h2></div>
              <div class="music-folder-grid">
                {#each musicFolders as mf (mf.name)}
                  <button
                    class="mf-card"
                    onclick={() =>
                      openLocalCollection(
                        mf.name,
                        `${mf.trackCount} songs in folder`,
                        tracks.filter((t) => t.folder === mf.name),
                        '',
                        'FOLDER',
                        false
                      )}
                  >
                    <div class="clean-folder-badge music">
                      <svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor">
                        <path d="M10 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z" />
                      </svg>
                    </div>
                    <div class="mf-meta">
                      <div class="card-title">{mf.name}</div>
                      <div class="card-sub tabular">{mf.trackCount} songs</div>
                    </div>
                  </button>
                {/each}
              </div>
            </section>

          {:else}
            <!-- UNIFIED FULL-WIDTH JK MUSIC HOME -->
            <div class="music-home-full" bind:this={homeContainerEl}>
                <!-- 1. Mood Chips Bar (Single Clean Row) -->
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
                      <h2><span class="globe-badge"><Icon name="globe" size={17} /></span> {activeMood.title} Mix</h2>
                      {#if moodTracks.length}
                        <div class="action-row">
                          <button class="primary-btn music-bg" onclick={() => playFromList(moodTracks, 0, activeMood.title)}>▶ Play All</button>
                          <button class="ghost-btn" onclick={() => shufflePlayList(moodTracks, activeMood.title)}>⇄ Shuffle</button>
                        </div>
                      {/if}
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
                            oncontextmenu={(e) => openSongContextMenu(e, tr)}
                          >
                            <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                            <div class="tr-meta">
                              <div class="tr-title"><span class="globe-mini"><Icon name="globe" size={12} /></span>{tr.title}</div>
                              <div class="tr-sub">{tr.artist}</div>
                            </div>
                            {#if currentTrack?.id === tr.id && isPlaying}
                              <div class="eq-bars"><span></span><span></span><span></span></div>
                            {/if}
                            <button class="tr-more" aria-label="More options" onclick={(e) => openSongContextMenu(e, tr)}>⋮</button>
                          </div>
                        {/each}
                      </div>
                    {:else}
                      <div class="empty-msg">No tracks returned for {activeMood.title}.</div>
                    {/if}
                  </section>
                {:else}
                  <!-- 2. Quick Picks (Mixed Local + Online, Auto-Fit Columns!) -->
                  {#if visibleQuickPicks.length || loadingOnlineHome}
                    <section class="section first">
                      <div class="sec-head">
                        <h2>Quick Picks</h2>
                        <div class="action-row">
                          {#if onlineAvailable}
                            <button class="ghost-btn" onclick={() => loadOnlineHome(Math.floor(Math.random() * 999))}>Refresh</button>
                          {/if}
                          {#if mixedQuickPicks.length}
                            <button class="primary-btn music-bg" onclick={() => playFromList(mixedQuickPicks, 0, 'Quick Picks')}>▶ Play All</button>
                            <button class="ghost-btn" onclick={() => shufflePlayList(mixedQuickPicks, 'Quick Picks')}>⇄ Shuffle</button>
                          {/if}
                        </div>
                      </div>
                      {#if loadingOnlineHome && !visibleQuickPicks.length}
                        <div class="qp-grid">
                          {#each [1, 2, 3, 4, 5, 6] as _}<div class="sk-row"></div>{/each}
                        </div>
                      {:else}
                        <div class="qp-grid">
                          {#each visibleQuickPicks as tr, idx (tr.id)}
                            <div
                              class="track-row"
                              class:active={currentTrack?.id === tr.id}
                              role="button"
                              tabindex="0"
                              onclick={() => (tr.isOnline ? playOnlineTrackWithRadio(tr) : playFromList(mixedQuickPicks, idx, 'Quick Picks'))}
                              onkeydown={(e) => e.key === 'Enter' && (tr.isOnline ? playOnlineTrackWithRadio(tr) : playFromList(mixedQuickPicks, idx, 'Quick Picks'))}
                              oncontextmenu={(e) => openSongContextMenu(e, tr)}
                            >
                              <div class="tr-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                              <div class="tr-meta">
                                <div class="tr-title">{tr.title}</div>
                                <div class="tr-sub">
                                  {#if tr.isOnline}<span class="globe-mini"><Icon name="globe" size={12} /></span>{/if}{tr.artist}
                                </div>
                              </div>
                              {#if currentTrack?.id === tr.id && isPlaying}
                                <div class="eq-bars"><span></span><span></span><span></span></div>
                              {/if}
                              <button class="tr-more" aria-label="More options" onclick={(e) => openSongContextMenu(e, tr)}>⋮</button>
                            </div>
                          {/each}
                        </div>
                      {/if}
                    </section>
                  {/if}

                  <!-- 3. Library Section (Right Before Quick Playlists!) -->
                  <section class="section">
                    <div class="sec-head"><h2>Library</h2></div>
                    <div class="lib-card-row">
                      <button
                        class="quick-pl-card all-grad"
                        onclick={() => openLocalCollection('All Songs', `${tracks.length} songs`, tracks, '', 'LIBRARY', false)}
                      >
                        <span class="qpl-icon"><Icon name="music" size={19} /></span>
                        <div>
                          <div class="qpl-title">All Songs</div>
                          <div class="qpl-sub tabular">{tracks.length} songs</div>
                        </div>
                      </button>
                      <button class="quick-pl-card lib-alb-grad" onclick={() => (musicBrowseAll = 'albums')}>
                        <span class="qpl-icon"><Icon name="disc" size={20} /></span>
                        <div>
                          <div class="qpl-title">All Albums</div>
                          <div class="qpl-sub tabular">{albums.length} albums</div>
                        </div>
                      </button>
                      <button class="quick-pl-card lib-art-grad" onclick={() => (musicBrowseAll = 'artists')}>
                        <span class="qpl-icon"><Icon name="user" size={20} /></span>
                        <div>
                          <div class="qpl-title">All Artists</div>
                          <div class="qpl-sub tabular">{artists.length} artists</div>
                        </div>
                      </button>
                      <button class="quick-pl-card lib-pl-grad" onclick={() => (musicBrowseAll = 'playlists')}>
                        <span class="qpl-icon"><Icon name="playlist" size={20} /></span>
                        <div>
                          <div class="qpl-title">All Playlists</div>
                          <div class="qpl-sub tabular">{devicePlaylists.length} playlists</div>
                        </div>
                      </button>
                      <button class="quick-pl-card lib-fld-grad" onclick={() => (musicBrowseAll = 'folders')}>
                        <span class="qpl-icon"><Icon name="folder" size={20} /></span>
                        <div>
                          <div class="qpl-title">Music Folders</div>
                          <div class="qpl-sub tabular">{musicFolders.length} folders</div>
                        </div>
                      </button>
                    </div>
                  </section>

                  <!-- 4. Quick Playlists -->
                  <section class="section">
                    <div class="sec-head"><h2>Quick Playlists</h2></div>
                    <div class="qp-playlist-row">
                      <button
                        class="quick-pl-card liked-grad"
                        onclick={() => openLocalCollection('Liked Music', `${likedTracks.length} songs`, likedTracks, '', 'QUICK PLAYLIST', false)}
                      >
                        <span class="qpl-icon"><Icon name="heart-filled" size={19} /></span>
                        <div>
                          <div class="qpl-title">Liked Music</div>
                          <div class="qpl-sub tabular">{likedTracks.length} songs</div>
                        </div>
                      </button>
                      <button
                        class="quick-pl-card recent-grad"
                        onclick={() => openLocalCollection('Recently Played', `${recentlyPlayed.length} songs`, recentlyPlayed, '', 'QUICK PLAYLIST', false)}
                      >
                        <span class="qpl-icon">↺</span>
                        <div>
                          <div class="qpl-title">Recently Played</div>
                          <div class="qpl-sub tabular">{recentlyPlayed.length} songs</div>
                        </div>
                      </button>
                      <button
                        class="quick-pl-card added-grad"
                        onclick={() => openLocalCollection('Last Added', `${(lastAdded.length ? lastAdded : tracks.slice(0, 60)).length} songs`, lastAdded.length ? lastAdded : tracks.slice(0, 60), '', 'QUICK PLAYLIST', false)}
                      >
                        <span class="qpl-icon"><Icon name="sparkle" size={19} /></span>
                        <div>
                          <div class="qpl-title">Last Added</div>
                          <div class="qpl-sub tabular">{(lastAdded.length ? lastAdded : tracks.slice(0, 60)).length} songs</div>
                        </div>
                      </button>
                      <button
                        class="quick-pl-card most-grad"
                        onclick={() => openLocalCollection('Most Played', `${mostPlayed.length} songs`, mostPlayed, '', 'QUICK PLAYLIST', false)}
                      >
                        <span class="qpl-icon"><Icon name="star" size={19} /></span>
                        <div>
                          <div class="qpl-title">Most Played</div>
                          <div class="qpl-sub tabular">{mostPlayed.length} songs</div>
                        </div>
                      </button>
                    </div>
                  </section>

                  <!-- 5. New Releases (Online Albums — Exact Full Responsive Grid!) -->
                  {#if onlineAvailable && (homeNewReleases.length || loadingOnlineHome)}
                    <section class="section">
                      <div class="sec-head">
                        <h2><span class="globe-badge"><Icon name="globe" size={17} /></span> New Releases</h2>
                      </div>
                      {#if loadingOnlineHome && !homeNewReleases.length}
                        <div class="music-grid">
                          {#each Array(cardCols) as _}<div class="sk-card"></div>{/each}
                        </div>
                      {:else}
                        <div class="music-grid">
                          {#each homeNewReleases as alb (alb.id)}
                            <button class="music-card" onclick={() => openOnlineAlbum(alb)}>
                              <div class="art-wrap">
                                <MediaImage src={alb.artworkUrl} alt={alb.title} />
                                <span class="globe-corner"><Icon name="globe" size={12} /></span>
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

                  <!-- 6. Trending Now (Online Trending — Exact Full Responsive Grid!) -->
                  {#if onlineAvailable && (homeTrending.length || loadingOnlineHome)}
                    <section class="section">
                      <div class="sec-head">
                        <h2><span class="globe-badge"><Icon name="globe" size={17} /></span> Trending Now</h2>
                        {#if onlineTrending.length}
                          <div class="action-row">
                            <button class="ghost-btn" onclick={() => playFromList(onlineTrending, 0, 'Trending Now')}>▶ Play All</button>
                            <button class="ghost-btn" onclick={() => shufflePlayList(onlineTrending, 'Trending Now')}>⇄ Shuffle</button>
                          </div>
                        {/if}
                      </div>
                      {#if loadingOnlineHome && !homeTrending.length}
                        <div class="music-grid">
                          {#each Array(cardCols) as _}<div class="sk-card"></div>{/each}
                        </div>
                      {:else}
                        <div class="music-grid">
                          {#each homeTrending as tr (tr.id)}
                            <button
                              class="music-card"
                              class:playing={currentTrack?.id === tr.id}
                              onclick={() => playOnlineTrackWithRadio(tr)}
                              oncontextmenu={(e) => openSongContextMenu(e, tr)}
                            >
                              <div class="art-wrap">
                                <MediaImage src={artSrc(tr.artUrl)} alt={tr.title} />
                                <span class="globe-corner"><Icon name="globe" size={12} /></span>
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

                  <!-- 7. Recently Added Albums -->
                  {#if homeRecAlbums.length}
                    <section class="section">
                      <div class="sec-head">
                        <h2>Recently Added Albums</h2>
                        <button class="link-btn music-txt" onclick={() => (musicBrowseAll = 'albums')}>See all ({albums.length})</button>
                      </div>
                      <div class="music-grid">
                        {#each homeRecAlbums as alb (alb.name)}
                          <button
                            class="music-card"
                            onclick={() =>
                              openLocalCollection(
                                alb.name,
                                `${alb.artist} • ${alb.trackCount} songs`,
                                tracks.filter((t) => t.album === alb.name),
                                alb.artUrl,
                                'ALBUM',
                                true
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

                  <!-- 8. Recently Added Artists (Web-Fetched Artist Photos!) -->
                  {#if homeRecArtists.length}
                    <section class="section">
                      <div class="sec-head">
                        <h2>Recently Added Artists</h2>
                        <button class="link-btn music-txt" onclick={() => (musicBrowseAll = 'artists')}>See all ({artists.length})</button>
                      </div>
                      <div class="music-grid">
                        {#each homeRecArtists as art (art.name)}
                          <button
                            class="music-card"
                            onclick={() =>
                              openLocalCollection(
                                art.name,
                                `${art.trackCount} songs • ${art.albumCount} albums`,
                                tracks.filter((t) => t.artist === art.name),
                                art.artUrl,
                                'ARTIST',
                                true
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

                  <!-- 9. Top Artists (Web-Fetched Artist Photos!) -->
                  {#if homeTopArtists.length}
                    <section class="section">
                      <div class="sec-head">
                        <h2>Top Artists</h2>
                        <button class="link-btn music-txt" onclick={() => (musicBrowseAll = 'artists')}>See all ({artists.length})</button>
                      </div>
                      <div class="music-grid">
                        {#each homeTopArtists as art (art.name)}
                          <button
                            class="music-card"
                            onclick={() =>
                              openLocalCollection(
                                art.name,
                                `${art.trackCount} songs • ${art.albumCount} albums`,
                                tracks.filter((t) => t.artist === art.name),
                                art.artUrl,
                                'ARTIST',
                                true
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

                  <!-- 10. Top Albums -->
                  {#if homeTopAlbums.length}
                    <section class="section">
                      <div class="sec-head">
                        <h2>Top Albums</h2>
                        <button class="link-btn music-txt" onclick={() => (musicBrowseAll = 'albums')}>See all ({albums.length})</button>
                      </div>
                      <div class="music-grid">
                        {#each homeTopAlbums as alb (alb.name)}
                          <button
                            class="music-card"
                            onclick={() =>
                              openLocalCollection(
                                alb.name,
                                `${alb.artist} • ${alb.trackCount} songs`,
                                tracks.filter((t) => t.album === alb.name),
                                alb.artUrl,
                                'ALBUM',
                                true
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

                  <!-- 11. Music Folders -->
                  {#if musicFolders.length}
                    <section class="section">
                      <div class="sec-head">
                        <h2>Music Folders</h2>
                        <button class="link-btn music-txt" onclick={() => (musicBrowseAll = 'folders')}>See all ({musicFolders.length})</button>
                      </div>
                      <div class="music-folder-grid">
                        {#each musicFolders.slice(0, 12) as mf (mf.name)}
                          <button
                            class="mf-card"
                            onclick={() =>
                              openLocalCollection(
                                mf.name,
                                `${mf.trackCount} songs in folder`,
                                tracks.filter((t) => t.folder === mf.name),
                                '',
                                'FOLDER',
                                false
                              )}
                          >
                            <div class="clean-folder-badge music">
                              <svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor">
                                <path d="M10 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z" />
                              </svg>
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

                  <!-- 12. Your Playlists -->
                  {#if devicePlaylists.length}
                    <section class="section">
                      <div class="sec-head">
                        <h2>Your Playlists</h2>
                        <button class="link-btn music-txt" onclick={() => (musicBrowseAll = 'playlists')}>See all ({devicePlaylists.length})</button>
                      </div>
                      <div class="music-grid">
                        {#each fitFullRows(devicePlaylists, cardCols, 2) as pl (pl.id)}
                          <button
                            class="music-card"
                            onclick={() =>
                              openLocalCollection(pl.name, `${pl.trackCount} songs`, pl.tracks || [], '', 'PLAYLIST', false)}
                          >
                            <div class="pl-icon-box">♫</div>
                            <div class="card-title">{pl.name}</div>
                            <div class="card-sub tabular">{pl.trackCount} songs</div>
                          </button>
                        {/each}
                      </div>
                    </section>
                  {/if}
                {/if}
            </div>
          {/if}

        {:else if activeTab === 'videos'}
          <!-- JK VIDEOS -->
          <div>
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

              <button class="ghost-btn vs-trigger" onclick={() => (showViewSortModal = true)}>
                <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2">
                  <path d="M4 6h16M7 12h10M10 18h4" stroke-linecap="round" />
                </svg>
                <span>View &amp; Sort</span>
              </button>
            </div>

            {#if videoSearchQuery.trim()}
              <div class="sec-head"><h2>Videos ({filteredSortedVideos.length})</h2></div>
              {#if filteredSortedVideos.length}
                <div class={activeVideoPref.viewMode === 'list' ? 'video-list' : 'video-grid'}>
                  {#each filteredSortedVideos as vid (vid.id)}
                    <button
                      class={activeVideoPref.viewMode === 'list' ? 'video-list-row' : 'video-card'}
                      onclick={() => openVideo(vid)}
                      oncontextmenu={(e) => openVideoContextMenu(e, vid)}
                    >
                      <div class={activeVideoPref.viewMode === 'list' ? 'vl-thumb' : 'thumb-wrap'}>
                        <MediaImage src={mediaUrl(vid.thumbUrl)} alt={vid.title} fallback="▶" />
                        <div class="vid-badge-play">
                          <svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor">
                            <path d="M8 5v14l11-7z" />
                          </svg>
                        </div>
                        <span class="dur-pill tabular">{formatTime(vid.durationMs)}</span>
                        {#if resolutionBadge(vid.width, vid.height)}
                          <span class="res-pill">{resolutionBadge(vid.width, vid.height)}</span>
                        {/if}
                        {#if videoProgressPct(vid) > 0}
                          <div class="vid-progress-track">
                            <div class="vid-progress-fill" style="width: {videoProgressPct(vid)}%"></div>
                          </div>
                        {/if}
                      </div>
                      <div class="vid-info">
                        <div class="card-title">{vid.title}</div>
                        <div class="card-sub">{vid.folder} • {formatBytes(vid.sizeBytes)}</div>
                      </div>
                    </button>
                  {/each}
                </div>
              {:else}
                <div class="empty-msg">No videos matched "{videoSearchQuery.trim()}".</div>
              {/if}

            {:else if videoSubTab === 'folders' && !selectedVideoFolder}
              <div class={activeVideoPref.viewMode === 'list' ? 'folder-list' : 'folder-icon-grid'}>
                {#each sortedVideoFolders as f (f.name)}
                  <button
                    class={activeVideoPref.viewMode === 'list' ? 'folder-list-row' : 'folder-icon-card'}
                    onclick={() => (selectedVideoFolder = f.name)}
                    oncontextmenu={(e) => openVideoFolderContextMenu(e, f)}
                  >
                    <div class="clean-folder-badge video">
                      <svg viewBox="0 0 24 24" width="28" height="28" fill="currentColor">
                        <path d="M10 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z" />
                      </svg>
                    </div>
                    <div class="folder-text">
                      <div class="card-title">{f.name}</div>
                      <div class="card-sub tabular">{f.videoCount} {f.videoCount === 1 ? 'video' : 'videos'}</div>
                    </div>
                  </button>
                {/each}
              </div>

            {:else}
              {#if selectedVideoFolder}
                <div class="breadcrumb">
                  <strong>{selectedVideoFolder}</strong>
                  <span class="bc-count tabular">({filteredSortedVideos.length})</span>
                </div>
              {/if}
              <div class={activeVideoPref.viewMode === 'list' ? 'video-list' : 'video-grid'}>
                {#each filteredSortedVideos as vid (vid.id)}
                  <button
                    class={activeVideoPref.viewMode === 'list' ? 'video-list-row' : 'video-card'}
                    onclick={() => openVideo(vid)}
                    oncontextmenu={(e) => openVideoContextMenu(e, vid)}
                  >
                    <div class={activeVideoPref.viewMode === 'list' ? 'vl-thumb' : 'thumb-wrap'}>
                      <MediaImage src={mediaUrl(vid.thumbUrl)} alt={vid.title} fallback="▶" />
                      <div class="vid-badge-play">
                        <svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor">
                          <path d="M8 5v14l11-7z" />
                        </svg>
                      </div>
                      <span class="dur-pill tabular">{formatTime(vid.durationMs)}</span>
                      {#if resolutionBadge(vid.width, vid.height)}
                        <span class="res-pill">{resolutionBadge(vid.width, vid.height)}</span>
                      {/if}
                      {#if vid.hasSubtitle}<span class="cc-pill">CC</span>{/if}
                      {#if videoProgressPct(vid) > 0}
                        <div class="vid-progress-track">
                          <div class="vid-progress-fill" style="width: {videoProgressPct(vid)}%"></div>
                        </div>
                      {/if}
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
          <!-- Clean Landscape Settings Page -->
          <div class="settings-wrap">
            <div class="settings-head">
              <h1>Settings</h1>
              <p class="hero-sub">Customize your desktop, tablet &amp; mobile experience</p>
            </div>

            <div class="settings-grid">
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
                <div class="sc-title">Session &amp; Extensions</div>
                <div class="sc-row">
                  <div>
                    <div class="card-title">{sessionInfo?.deviceName || 'Connected Browser'}</div>
                    <div class="card-sub">
                      {deviceSynced ? 'Two-way sync active with JK Media Player' : 'Connected on local Wi-Fi'}
                    </div>
                  </div>
                  <button class="logout-btn" onclick={logout}>Sign out</button>
                </div>
                <div class="sc-divider"></div>
                <div class="sc-row">
                  <div>
                    <div class="card-title">JKM Extension (Online Music)</div>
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
        onReorderQueue={reorderQueue}
        onQueueContextMenu={openQueueContextMenu}
      />
    {/if}

    <!-- YouTube Music-Style Bottom Player Bar (Subtle Dynamic Album Tint + Wheel Volume + Smart Progress Bar) -->
    {#if currentTrack}
      <footer
        class="ytm-bar"
        class:is-loading={audioLoading}
        onwheel={handlePlayerBarWheel}
      >
        {#if resolvedTheme === 'dark' && currentTrack.artUrl}
          <div class="ytm-bar-art-wrap" aria-hidden="true">
            <div class="ytm-bar-art-bg" style="background-image: url('{artSrc(currentTrack.artUrl)}')"></div>
          </div>
        {/if}

        {#if barVolToast}
          <div class="bar-vol-toast">{barVolToast}</div>
        {/if}

        <!-- Smart 22px hover/click hit zone + floating time tooltip (zero-reflow GPU composited) -->
        <!-- svelte-ignore a11y_no_static_element_interactions -->
        <div
          class="ytm-progress-hit"
          class:active={progressHovering || progressDragging}
          bind:this={progressHitEl}
          onpointerenter={handleProgressEnter}
          onpointerleave={handleProgressLeave}
          onpointermove={handleProgressMove}
          onpointerdown={handleProgressDown}
          onpointerup={handleProgressUp}
        >
          {#if progressHovering || progressDragging}
            <div class="ytm-hover-tip tabular" style="transform: translate3d({hoverTipX}px, 0, 0) translateX(-50%);">
              {formatTime(hoverTimeSec, true)}
            </div>
          {/if}
          <div class="ytm-progress-track">
            <div
              class="ytm-progress-ghost"
              style="transform: scaleX({progressHovering || progressDragging ? hoverPct / 100 : 0}); opacity: {progressHovering || progressDragging ? 1 : 0};"
            ></div>
            <div
              class="ytm-progress-fill"
              style="transform: scaleX({audioSeekPct / 100}); background: {audioLoading ? '#64748b' : 'var(--music)'};"
            ></div>
          </div>
          <span
            class="ytm-progress-knob"
            style="left: {audioSeekPct}%;"
          ></span>
        </div>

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

        <button
          class="ytm-bar-center"
          onclick={toggleNowPlaying}
          oncontextmenu={(e) => openSongContextMenu(e, currentTrack)}
        >
          <div class="pb-art"><MediaImage src={artSrc(currentTrack.artUrl)} alt="" /></div>
          <div class="pb-info">
            <div class="pb-title">
              {#if currentTrack.isOnline}<span class="globe-mini"><Icon name="globe" size={12} /></span>{/if}
              {currentTrack.title}
            </div>
            <div class="pb-artist">
              {#if audioLoading}Loading…{:else}{currentTrack.artist} • {currentTrack.album}{/if}
            </div>
          </div>
        </button>

        <div class="ytm-bar-right">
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
      <button class:active={activeTab === 'music'} onclick={() => { activeTab = 'music'; searchOpen = false; closeNowPlaying(); }}>JK Music</button>
      <button class:active={activeTab === 'videos'} onclick={() => { activeTab = 'videos'; searchOpen = false; closeNowPlaying(); }}>JK Videos</button>
      <button class:active={activeTab === 'settings'} onclick={() => { activeTab = 'settings'; searchOpen = false; closeNowPlaying(); }}>Settings</button>
    </nav>

    <!-- Custom Right-Click Context Menu -->
    {#if ctxMenu}
      <ContextMenu
        x={ctxMenu.x}
        y={ctxMenu.y}
        title={ctxMenu.title}
        subtitle={ctxMenu.subtitle}
        artUrl={ctxMenu.artUrl}
        items={ctxMenu.items}
        onClose={() => (ctxMenu = null)}
      />
    {/if}

    <!-- App-Style Details Modal -->
    {#if detailsModal}
      <DetailsModal
        title={detailsModal.title}
        heading={detailsModal.heading}
        subheading={detailsModal.subheading}
        artUrl={detailsModal.artUrl}
        rows={detailsModal.rows}
        onClose={() => (detailsModal = null)}
      />
    {/if}

    <!-- Video View & Sort Modal -->
    {#if showViewSortModal}
      <VideoViewSortModal
        viewMode={activeVideoPref.viewMode}
        sortBy={activeVideoPref.sortBy}
        sortAsc={activeVideoPref.sortAsc}
        scopeLabel={currentVideoScopeLabel}
        onApply={applyVideoViewSort}
        onClose={() => (showViewSortModal = false)}
      />
    {/if}

    <!-- Cinema Video Player Modal -->
    {#if activeVideo}
      <VideoPlayerModal video={activeVideo} onClose={closeVideo} onProgress={updateLocalVideoProgress} />
    {/if}
  </div>
{/if}

<style>
  .splash { height: 100%; display: flex; align-items: center; justify-content: center; }
  .spinner {
    width: 36px; height: 36px; border: 3px solid var(--video-soft);
    border-top-color: var(--video); border-radius: 50%; animation: spin 0.8s linear infinite;
  }
  .play-spin {
    width: 20px; height: 20px; border: 2.5px solid rgba(255, 255, 255, 0.3);
    border-top-color: #fff; border-radius: 50%; animation: spin 0.75s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }

  .music-txt { color: var(--music); }
  .music-bg { background: var(--music) !important; color: #fff !important; }

  .shell {
    --sidebar-w: 236px;
    position: relative;
    height: 100%;
    width: 100%;
    display: grid;
    grid-template-columns: var(--sidebar-w) 1fr;
    overflow: hidden;
  }
  /* Fixed JK Music Crimson Red Ambient Gradient (Matches Android JK Music app) */
  .ambient-music-bg {
    position: fixed; inset: 0; pointer-events: none; z-index: 0;
    background: radial-gradient(circle at 22% 10%, rgba(244, 63, 94, 0.17), transparent 46%),
      radial-gradient(circle at 82% 72%, rgba(190, 18, 60, 0.11), transparent 52%);
  }
  /* Dedicated Indigo Video Ambient Glow (Never red music gradient!) */
  .ambient-video-bg {
    position: fixed; inset: 0; pointer-events: none; z-index: 0;
    background: radial-gradient(circle at 25% 15%, rgba(99, 102, 241, 0.13), transparent 46%),
      radial-gradient(circle at 80% 75%, rgba(79, 70, 229, 0.1), transparent 50%);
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
    display: grid;
    grid-template-columns: 1fr minmax(220px, 540px) 1fr;
    align-items: center;
    gap: 12px;
    padding: 12px 24px;
    border-bottom: 1px solid var(--border);
    background: var(--bg-topbar);
    backdrop-filter: blur(18px);
    min-height: 62px;
  }
  .topbar-left { display: flex; align-items: center; justify-content: flex-start; }
  .topbar-center { display: flex; align-items: center; justify-content: center; width: 100%; }
  .topbar-right { display: flex; align-items: center; justify-content: flex-end; }
  .header-back-btn {
    display: inline-flex; align-items: center; gap: 6px; padding: 8px 13px; border-radius: 11px;
    background: var(--bg-input); border: 1px solid var(--border); font-size: 13px; font-weight: 600; color: var(--text);
  }
  .header-back-btn:hover { background: var(--bg-card-hover); }
  .search-box-wrap {
    width: 100%; display: flex; align-items: center; gap: 10px;
    padding: 0 14px; height: 40px; border-radius: 12px;
    background: var(--bg-input); border: 1px solid var(--border);
    color: var(--text-muted); font-size: 14px;
    transition: border-color 0.14s ease, background-color 0.14s ease;
  }
  .search-box-wrap:hover { border-color: var(--border-strong); background: var(--bg-card-hover); }
  .search-box-wrap.active,
  .search-box-wrap:focus-within { border-color: var(--music); background: var(--bg-card); color: var(--text); }
  .search-box-wrap.video-mode.active,
  .search-box-wrap.video-mode:focus-within { border-color: var(--video); }
  .search-box-wrap input {
    flex: 1; min-width: 0; height: 100%; background: transparent; border: none; outline: none;
    font-size: 14px; color: var(--text);
  }
  .search-box-wrap input::placeholder { color: var(--text-muted); }
  .search-inline-spin {
    width: 14px; height: 14px; border: 2px solid var(--music-soft);
    border-top-color: var(--music); border-radius: 50%; animation: spin 0.7s linear infinite; flex-shrink: 0;
  }
  .search-clear-btn {
    width: 24px; height: 24px; border-radius: 7px; font-size: 13px;
    color: var(--text-muted); display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0;
  }
  .search-clear-btn:hover { background: var(--bg-row-hover); color: var(--text); }
  .refresh-btn {
    height: 38px; padding: 0 15px; border-radius: 11px; background: var(--bg-input); border: 1px solid var(--border);
    font-size: 13px; font-weight: 600; color: var(--text-muted); display: inline-flex; align-items: center; justify-content: center;
  }
  .refresh-btn:hover { background: var(--bg-card-hover); color: var(--text); }

  .content { flex: 1; overflow-y: auto; padding: 20px 26px 124px; }

  /* Full-Width JK Music Home */
  .music-home-full { width: 100%; min-width: 0; }

  .section { margin-top: 28px; }
  .section.first { margin-top: 14px; }
  .sec-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 14px; flex-wrap: wrap; }
  .sec-head h2 { font-size: 19px; font-weight: 700; letter-spacing: -0.02em; display: flex; align-items: center; gap: 7px; }
  .kicker { font-size: 10.5px; font-weight: 700; letter-spacing: 0.08em; color: var(--text-dim); margin-bottom: 2px; }
  .globe-badge { font-size: 16px; }
  .globe-mini { font-size: 11.5px; margin-right: 4px; }
  .link-btn { font-size: 13px; font-weight: 600; }
  .action-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-left: auto; }
  .primary-btn { padding: 8px 16px; border-radius: 10px; background: var(--video); color: #fff; font-size: 13px; font-weight: 600; }
  .ghost-btn {
    padding: 8px 14px; border-radius: 10px; background: var(--bg-input); border: 1px solid var(--border);
    font-size: 13px; font-weight: 600; color: var(--text-muted); display: inline-flex; align-items: center; gap: 7px;
  }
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

  /* Library & Quick Playlists Full-Width Auto-Fit Rows */
  .lib-card-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(185px, 1fr)); gap: 12px; }
  .qp-playlist-row { display: grid; grid-template-columns: repeat(auto-fit, minmax(175px, 1fr)); gap: 12px; }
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
  .lib-alb-grad .qpl-icon { background: linear-gradient(135deg, #ec4899, #9d174d); }
  .lib-art-grad .qpl-icon { background: linear-gradient(135deg, #8b5cf6, #5b21b6); }
  .lib-pl-grad .qpl-icon { background: linear-gradient(135deg, #06b6d4, #0e7490); }
  .lib-fld-grad .qpl-icon { background: linear-gradient(135deg, #f97316, #c2410c); }
  .liked-grad .qpl-icon { background: linear-gradient(135deg, #f43f5e, #be123c); }
  .recent-grad .qpl-icon { background: linear-gradient(135deg, #6366f1, #4338ca); }
  .added-grad .qpl-icon { background: linear-gradient(135deg, #0ea5e9, #0369a1); }
  .most-grad .qpl-icon { background: linear-gradient(135deg, #f59e0b, #b45309); }
  .all-grad .qpl-icon { background: linear-gradient(135deg, #10b981, #047857); }
  .qpl-title { font-size: 14px; font-weight: 600; }
  .qpl-sub { font-size: 12px; color: var(--text-muted); margin-top: 2px; }

  .qp-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 4px 14px; }

  .sk-chip, .sk-row, .sk-card {
    background: linear-gradient(110deg, rgba(148, 163, 184, 0.08) 25%, rgba(148, 163, 184, 0.18) 50%, rgba(148, 163, 184, 0.08) 75%);
    background-size: 220% 100%; animation: skWave 1.3s ease-in-out infinite;
  }
  .sk-chip { width: 82px; height: 34px; border-radius: 10px; flex-shrink: 0; }
  .sk-row { height: 58px; border-radius: 11px; }
  .sk-card { aspect-ratio: 1 / 1.28; border-radius: var(--radius-md); }
  .skeleton-rows { display: flex; flex-direction: column; gap: 8px; }
  @keyframes skWave { 0% { background-position: 100% 0; } 100% { background-position: -100% 0; } }

  /* Music Cards (Exact 156px + 14px gap = 170px per col, matching cardCols math!) */
  .music-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(156px, 1fr)); gap: 14px; }
  .music-card {
    min-width: 0; width: 100%; padding: 11px; border-radius: var(--radius-md); background: var(--bg-card); border: 1px solid var(--border);
    box-shadow: var(--shadow-card); text-align: left; transition: background-color 0.15s ease, border-color 0.15s ease;
  }
  .music-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .music-card.playing { border-color: var(--music); }
  .art-wrap { position: relative; width: 100%; aspect-ratio: 1; border-radius: 10px; overflow: hidden; margin-bottom: 10px; }
  .art-wrap.round { border-radius: 50%; }
  .pl-icon-box {
    width: 100%; aspect-ratio: 1; border-radius: 10px; margin-bottom: 10px;
    background: var(--music-soft); color: var(--music); font-size: 38px;
    display: flex; align-items: center; justify-content: center;
  }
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

  .music-folder-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 12px; }
  .mf-card {
    display: flex; align-items: center; gap: 12px; padding: 12px 14px; border-radius: 13px;
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
  }
  .mf-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .clean-folder-badge {
    width: 46px; height: 46px; border-radius: 12px; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0;
  }
  .clean-folder-badge.music { background: var(--music-soft); color: var(--music); }
  .clean-folder-badge.video { width: 52px; height: 52px; background: var(--video-soft); color: var(--video-bright); }
  .mf-meta { min-width: 0; }

  /* Collection Detail Header (Play All & Shuffle on Right Side) */
  .col-header { margin-bottom: 20px; }
  .col-hero-row { display: flex; align-items: flex-end; justify-content: space-between; gap: 18px; flex-wrap: wrap; }
  .col-hero-left { display: flex; align-items: center; gap: 20px; flex-wrap: wrap; }
  .col-cover { width: 144px; height: 144px; border-radius: 16px; overflow: hidden; flex-shrink: 0; }
  .col-hero-left h1 { font-size: 26px; font-weight: 700; }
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
  .tr-more { width: 28px; height: 28px; border-radius: 8px; font-size: 18px; color: var(--text-muted); }
  .tr-more:hover { background: var(--bg-input); color: var(--text); }

  /* Videos */
  .view-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 18px; }
  .seg-tabs { display: inline-flex; gap: 4px; padding: 4px; border-radius: 12px; background: var(--bg-input); border: 1px solid var(--border); }
  .seg-tabs button { padding: 7px 14px; border-radius: 9px; font-size: 13px; font-weight: 600; color: var(--text-muted); }
  .seg-tabs button.active { background: var(--video); color: #fff; }

  .folder-icon-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 14px; }
  .folder-icon-card {
    display: flex; align-items: center; gap: 14px; padding: 15px 16px; border-radius: var(--radius-md);
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
    transition: background-color 0.15s ease, border-color 0.15s ease;
  }
  .folder-icon-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .folder-list { display: flex; flex-direction: column; gap: 8px; }
  .folder-list-row {
    display: flex; align-items: center; gap: 14px; padding: 12px 16px; border-radius: 13px;
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
  }
  .folder-list-row:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .folder-text { min-width: 0; }

  .breadcrumb { display: flex; align-items: center; gap: 8px; margin-bottom: 16px; font-size: 17px; }
  .bc-count { font-size: 13.5px; color: var(--text-dim); }

  .video-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(242px, 1fr)); gap: 16px; }
  .video-card { border-radius: var(--radius-md); overflow: hidden; background: var(--bg-card); border: 1px solid var(--border); text-align: left; }
  .video-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .thumb-wrap { position: relative; width: 100%; aspect-ratio: 16 / 9; overflow: hidden; }

  .video-list { display: flex; flex-direction: column; gap: 8px; }
  .video-list-row {
    display: flex; align-items: center; gap: 14px; padding: 10px 12px; border-radius: 13px;
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
  }
  .video-list-row:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .vl-thumb { position: relative; width: 148px; aspect-ratio: 16 / 9; border-radius: 9px; overflow: hidden; flex-shrink: 0; }

  .vid-badge-play {
    position: absolute; left: 50%; top: 50%; transform: translate(-50%, -50%); z-index: 2;
    width: 40px; height: 40px; border-radius: 50%; background: rgba(15, 23, 42, 0.72);
    border: 1.5px solid rgba(255, 255, 255, 0.3); color: #fff;
    display: flex; align-items: center; justify-content: center;
    transition: background-color 0.15s ease, transform 0.15s ease;
  }
  .video-card:hover .vid-badge-play,
  .video-list-row:hover .vid-badge-play {
    background: var(--video);
    transform: translate(-50%, -50%) scale(1.08);
  }
  .dur-pill { position: absolute; right: 8px; bottom: 8px; z-index: 3; padding: 3px 7px; border-radius: 7px; background: rgba(0, 0, 0, 0.8); color: #fff; font-size: 11.5px; font-weight: 600; }
  .vid-progress-track {
    position: absolute; left: 0; right: 0; bottom: 0; height: 4px; z-index: 4;
    background: rgba(255, 255, 255, 0.24); pointer-events: none;
  }
  .vid-progress-fill {
    height: 100%; background: var(--video); border-radius: 0 2px 2px 0;
    transition: width 0.25s ease;
  }
  .res-pill, .cc-pill { position: absolute; top: 8px; z-index: 3; padding: 2px 7px; border-radius: 6px; font-size: 10.5px; font-weight: 700; color: #fff; }
  .res-pill { left: 8px; background: rgba(99, 102, 241, 0.88); }
  .cc-pill { right: 8px; background: rgba(15, 23, 42, 0.85); }
  .vid-info { padding: 12px 14px; min-width: 0; flex: 1; }
  .video-list-row .vid-info { padding: 0; }

  /* Landscape Settings Layout */
  .settings-wrap { max-width: 1120px; display: flex; flex-direction: column; gap: 20px; }
  .settings-head h1 { font-size: 26px; font-weight: 700; }
  .settings-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; align-items: start; }
  .settings-card { padding: 20px 22px; border-radius: var(--radius-md); background: var(--bg-card); border: 1px solid var(--border); }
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
  .api-code { display: block; margin-top: 8px; padding: 10px 14px; border-radius: 10px; background: var(--bg-input); color: var(--video); font-size: 13px; word-break: break-all; }
  .api-endpoints { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
  .api-endpoints span { padding: 4px 10px; border-radius: 8px; background: var(--bg-input); font-size: 12px; color: var(--text-muted); }
  .empty-msg { padding: 42px 0; text-align: center; color: var(--text-dim); }

  /* Bottom Player Bar + Wheel Volume Toast + Smart Expanded Progress Bar */
  .ytm-bar {
    position: fixed; left: 0; right: 0; bottom: 0; z-index: 55; height: 82px;
    padding: 0 22px; display: grid; grid-template-columns: auto 1fr auto; align-items: center; gap: 20px;
    background: var(--bg-player); border-top: 1px solid var(--border); backdrop-filter: blur(24px);
  }
  .ytm-bar-art-wrap {
    position: absolute; inset: 0; overflow: hidden; pointer-events: none; z-index: -1;
  }
  .ytm-bar-art-bg {
    position: absolute; inset: -30%; background-size: cover; background-position: center;
    filter: blur(44px) saturate(1.55); opacity: 0.22;
  }
  .ytm-bar-left, .ytm-bar-center, .ytm-bar-right {
    transition: opacity 0.18s ease, filter 0.18s ease;
  }
  .ytm-bar.is-loading .ytm-bar-left,
  .ytm-bar.is-loading .ytm-bar-center,
  .ytm-bar.is-loading .ytm-bar-right {
    filter: grayscale(0.85);
    opacity: 0.56;
  }
  .ytm-bar.is-loading .ytm-bar-art-bg {
    filter: blur(44px) grayscale(0.9);
    opacity: 0.12;
  }
  .bar-vol-toast {
    position: absolute; right: 26px; bottom: 92px; padding: 6px 13px; border-radius: 99px;
    background: #181a24; border: 1px solid rgba(255, 255, 255, 0.14); color: #fff;
    font-size: 12px; font-weight: 700; pointer-events: none; box-shadow: 0 6px 20px rgba(0, 0, 0, 0.45);
  }

  .ytm-progress-hit {
    position: absolute; left: 0; right: 0; top: -11px; height: 22px;
    display: flex; align-items: center; cursor: pointer; z-index: 60; touch-action: none;
  }
  .ytm-progress-track {
    position: relative; width: 100%; height: 3px; background: var(--track-bg);
    pointer-events: none; transition: transform 0.14s ease; transform-origin: center;
  }
  .ytm-progress-hit.active .ytm-progress-track { transform: scaleY(1.65); }
  .ytm-progress-ghost {
    position: absolute; inset: 0; background: var(--border-strong, rgba(255, 255, 255, 0.28));
    transform-origin: left center; will-change: transform, opacity;
    pointer-events: none; transition: opacity 0.12s ease;
  }
  .ytm-progress-fill {
    position: absolute; inset: 0; transform-origin: left center; will-change: transform;
    pointer-events: none;
  }
  .ytm-progress-knob {
    position: absolute; top: 50%; transform: translate(-50%, -50%) scale(0);
    width: 14px; height: 14px; border-radius: 50%; background: var(--music); border: 2px solid #fff;
    box-shadow: 0 1px 6px rgba(0, 0, 0, 0.45); pointer-events: none;
    transition: transform 0.14s cubic-bezier(0.2, 0.8, 0.2, 1);
  }
  .ytm-progress-hit.active .ytm-progress-knob { transform: translate(-50%, -50%) scale(1); }
  .ytm-hover-tip {
    position: absolute; left: 0; bottom: 18px; padding: 4px 9px; border-radius: 6px;
    background: #181a24; border: 1px solid rgba(255, 255, 255, 0.14); color: #fff;
    font-size: 12px; font-weight: 700; box-shadow: 0 4px 14px rgba(0, 0, 0, 0.5);
    pointer-events: none; white-space: nowrap; will-change: transform;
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
    width: 46px; height: 46px; border-radius: 50%; background: rgba(255, 255, 255, 0.14); color: var(--text);
    border: 1px solid var(--border);
    display: inline-flex; align-items: center; justify-content: center; transition: background-color 0.14s ease, color 0.14s ease, border-color 0.14s ease;
  }
  :global(html[data-theme='light']) .play-circle {
    background: #111216;
    color: #ffffff;
    border-color: #111216;
    box-shadow: 0 4px 12px rgba(15, 23, 42, 0.18);
  }
  .play-circle:hover { background: var(--music); color: #fff; border-color: var(--music); }
  .mobile-only-play { display: none; width: 40px; height: 40px; background: var(--music); color: #fff; }

  .mobile-nav { display: none; }

  @media (max-width: 1024px) {
    .shell { --sidebar-w: 200px; }
    .content { padding: 18px 18px 124px; }
    .pb-vol { width: 68px; }
    .settings-grid { grid-template-columns: 1fr; }
  }

  /* Mobile */
  @media (max-width: 860px) {
    .shell { grid-template-columns: 1fr; }
    .sidebar { display: none; }
    .topbar { grid-template-columns: auto 1fr auto; padding: 10px 12px; gap: 8px; }
    .header-back-btn span { display: none; }
    .content { padding: 14px 12px 156px; }
    .tr-album, .tr-idx, .ytm-time, .vol-hide { display: none; }
    .ytm-bar { bottom: 56px; height: 68px; padding: 0 12px; grid-template-columns: 1fr auto; gap: 10px; }
    .ytm-bar-left { display: none; }
    .ytm-bar-center { margin: 0; justify-content: flex-start; max-width: none; }
    .mobile-only-play { display: inline-flex; }
    .music-grid { grid-template-columns: repeat(auto-fill, minmax(136px, 1fr)); gap: 10px; }
    .folder-icon-grid { grid-template-columns: 1fr; gap: 10px; }
    .video-grid { grid-template-columns: repeat(auto-fill, minmax(170px, 1fr)); gap: 12px; }
    .vl-thumb { width: 118px; }
    .mobile-nav {
      position: fixed; left: 0; right: 0; bottom: 0; height: 56px; z-index: 40;
      display: grid; grid-template-columns: repeat(3, 1fr); background: var(--bg-sidebar); border-top: 1px solid var(--border);
    }
    .mobile-nav button { font-size: 13px; font-weight: 600; color: var(--text-muted); }
    .mobile-nav button.active { color: var(--music); }
  }
</style>
