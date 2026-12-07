<script>
  import { onMount, tick } from 'svelte';
  import { formatBytes, formatTime, mediaUrl, resolutionBadge } from './api.js';
  import { normalizeSearchText, searchScore, splitArtistNames, videoFuzzyMatch } from './searchUtils.js';
  import MediaImage from './MediaImage.svelte';

  let {
    mode = 'music', // 'music' | 'videos'
    query = '',
    onQueryChange,
    onClose,
    // Music props
    tracks = [],
    albums = [],
    artists = [],
    musicFolders = [],
    onlineAvailable = false,
    onlineSearchTracks = [],
    searchingOnline = false,
    currentTrack = null,
    isPlaying = false,
    artSrc,
    onPlayTrackList,
    onPlayOnlineTrack,
    onOpenAlbum,
    onOpenArtist,
    onOpenMusicFolder,
    onSongContextMenu,
    // Video props
    videos = [],
    videoFolders = [],
    onOpenVideo,
    onOpenVideoFolder,
    onVideoContextMenu,
    onVideoFolderContextMenu
  } = $props();

  let inputEl;
  let musicFilter = $state('All'); // All | Online | Songs | Albums | Artists | Folders
  let videoFilter = $state('All'); // All | Folders | Videos

  const musicFilters = $derived(
    onlineAvailable
      ? ['All', 'Online', 'Songs', 'Albums', 'Artists', 'Folders']
      : ['All', 'Songs', 'Albums', 'Artists', 'Folders']
  );

  // Normalized indexes built once per library change (exact Android SearchScreen.kt strategy)
  const trackIndex = $derived(
    tracks.map((track) => {
      const credits = splitArtistNames(track.artist)
        .map((a) => normalizeSearchText(a))
        .filter(Boolean);
      return {
        track,
        title: normalizeSearchText(track.title),
        artists: credits.length ? credits : [normalizeSearchText(track.artist)],
        album: normalizeSearchText(track.album)
      };
    })
  );

  const albumIndex = $derived(
    albums.map((album) => ({
      album,
      name: normalizeSearchText(album.name),
      artist: normalizeSearchText(album.artist)
    }))
  );

  const artistIndex = $derived(
    artists.map((artist) => ({
      artist,
      name: normalizeSearchText(artist.name)
    }))
  );

  const musicFolderIndex = $derived(
    musicFolders.map((folder) => ({
      folder,
      name: normalizeSearchText(folder.name)
    }))
  );

  const normQuery = $derived(normalizeSearchText(query));

  const matchedTracks = $derived.by(() => {
    if (mode !== 'music' || !normQuery) return [];
    const scored = [];
    for (const entry of trackIndex) {
      const titleScore = searchScore(normQuery, entry.title) * 100;
      let artistScore = 0;
      for (const a of entry.artists) {
        const s = searchScore(normQuery, a);
        if (s > artistScore) artistScore = s;
      }
      artistScore *= 85;
      const albumScore = searchScore(normQuery, entry.album) * 60;
      const best = Math.max(titleScore, artistScore, albumScore);
      if (best > 0) scored.push([best, entry.track]);
    }
    scored.sort((a, b) => b[0] - a[0] || a[1].title.localeCompare(b[1].title));
    return scored.slice(0, 150).map((x) => x[1]);
  });

  const matchedAlbums = $derived.by(() => {
    if (mode !== 'music' || !normQuery) return [];
    const scored = [];
    for (const entry of albumIndex) {
      const score = Math.max(
        searchScore(normQuery, entry.name) * 100,
        searchScore(normQuery, entry.artist) * 80
      );
      if (score > 0) scored.push([score, entry.album]);
    }
    scored.sort((a, b) => b[0] - a[0] || a[1].name.localeCompare(b[1].name));
    return scored.slice(0, 60).map((x) => x[1]);
  });

  const matchedArtists = $derived.by(() => {
    if (mode !== 'music' || !normQuery) return [];
    const scored = [];
    for (const entry of artistIndex) {
      const score = searchScore(normQuery, entry.name) * 100;
      if (score > 0) scored.push([score, entry.artist]);
    }
    scored.sort((a, b) => b[0] - a[0] || a[1].name.localeCompare(b[1].name));
    return scored.slice(0, 60).map((x) => x[1]);
  });

  const matchedMusicFolders = $derived.by(() => {
    if (mode !== 'music' || !normQuery) return [];
    const scored = [];
    for (const entry of musicFolderIndex) {
      const score = searchScore(normQuery, entry.name) * 100;
      if (score > 0) scored.push([score, entry.folder]);
    }
    scored.sort((a, b) => b[0] - a[0] || a[1].name.localeCompare(b[1].name));
    return scored.slice(0, 60).map((x) => x[1]);
  });

  // Video Search (exact VideoSearchScreen.kt logic)
  const matchedVideoFolders = $derived.by(() => {
    if (mode !== 'videos' || !query.trim()) return [];
    return videoFolders.filter((f) => videoFuzzyMatch(f.name, query));
  });

  const matchedVideos = $derived.by(() => {
    if (mode !== 'videos' || !query.trim()) return [];
    return videos.filter((v) => videoFuzzyMatch(v.title, query) || videoFuzzyMatch(v.folder, query));
  });

  const hasMusicResults = $derived(
    (onlineAvailable && onlineSearchTracks.length > 0) ||
      matchedTracks.length > 0 ||
      matchedAlbums.length > 0 ||
      matchedArtists.length > 0 ||
      matchedMusicFolders.length > 0
  );

  onMount(async () => {
    await tick();
    inputEl?.focus();
  });

  $effect(() => {
    // Re-focus when switching mode while open
    mode;
    tick().then(() => inputEl?.focus());
  });
</script>

<div class="sp-wrap">
  <!-- Dedicated Search Top Bar (Android-style Back + Auto-Focused Pill Input) -->
  <div class="sp-header">
    <button class="sp-back" onclick={() => onClose?.()} aria-label="Back">
      <svg viewBox="0 0 24 24" width="21" height="21" fill="none" stroke="currentColor" stroke-width="2.2">
        <path d="M19 12H5M12 19l-7-7 7-7" stroke-linecap="round" stroke-linejoin="round" />
      </svg>
    </button>

    <div class="sp-input-pill" class:video-mode={mode === 'videos'}>
      <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2">
        <circle cx="11" cy="11" r="7" />
        <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
      </svg>
      <input
        bind:this={inputEl}
        type="text"
        value={query}
        placeholder={mode === 'music' ? 'Search songs, albums, artists, folders…' : 'Search videos, folders…'}
        oninput={(e) => onQueryChange?.(e.currentTarget.value)}
        onkeydown={(e) => {
          if (e.key === 'Escape') onClose?.();
        }}
      />
      {#if mode === 'music' && searchingOnline}
        <span class="sp-spin"></span>
      {/if}
      {#if query}
        <button class="sp-clear" aria-label="Clear search" onclick={() => { onQueryChange?.(''); inputEl?.focus(); }}>✕</button>
      {/if}
    </div>
  </div>

  <!-- Filter Pills (Matching Android SearchScreen.kt & VideoSearchScreen.kt) -->
  {#if mode === 'music'}
    <div class="sp-pills">
      {#each musicFilters as f}
        <button
          class="sp-pill"
          class:active={musicFilter === f}
          onclick={() => (musicFilter = f)}
        >
          {f}
        </button>
      {/each}
    </div>
  {:else}
    <div class="sp-pills">
      {#each ['All', 'Folders', 'Videos'] as f}
        <button
          class="sp-pill video"
          class:active={videoFilter === f}
          onclick={() => (videoFilter = f)}
        >
          {f}
        </button>
      {/each}
    </div>
  {/if}

  <!-- Results Body -->
  <div class="sp-body">
    {#if mode === 'music'}
      {#if !query.trim()}
        <div class="sp-empty">
          <div class="sp-empty-ic music">
            <svg viewBox="0 0 24 24" width="32" height="32" fill="none" stroke="currentColor" stroke-width="2.2">
              <circle cx="11" cy="11" r="7" />
              <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
            </svg>
          </div>
          <h2>Find your music</h2>
          <p>Search by song name, artist, album, or folder</p>
        </div>
      {:else if !hasMusicResults && !searchingOnline}
        <div class="sp-empty">
          <h2>No results found</h2>
          <p>Try searching with a different song, artist, or album name</p>
        </div>
      {:else}
        <!-- Online Music Results -->
        {#if onlineAvailable && (musicFilter === 'All' || musicFilter === 'Online') && (onlineSearchTracks.length > 0 || searchingOnline)}
          <section class="sp-sec">
            <div class="sp-sec-head">
              <h3><span>🌐</span> Online ({onlineSearchTracks.length})</h3>
              {#if searchingOnline}<span class="sp-spin"></span>{/if}
            </div>
            {#if onlineSearchTracks.length}
              <div class="sp-list">
                {#each (musicFilter === 'All' ? onlineSearchTracks.slice(0, 8) : onlineSearchTracks) as tr (tr.id)}
                  <div
                    class="sp-row"
                    class:active={currentTrack?.id === tr.id}
                    role="button"
                    tabindex="0"
                    onclick={() => onPlayOnlineTrack?.(tr)}
                    onkeydown={(e) => e.key === 'Enter' && onPlayOnlineTrack?.(tr)}
                    oncontextmenu={(e) => onSongContextMenu?.(e, tr)}
                  >
                    <div class="sp-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                    <div class="sp-meta">
                      <div class="sp-title"><span class="g-dot">🌐</span>{tr.title}</div>
                      <div class="sp-sub">{tr.artist} • {formatTime(tr.durationMs)}</div>
                    </div>
                    {#if currentTrack?.id === tr.id && isPlaying}
                      <div class="eq-bars"><span></span><span></span><span></span></div>
                    {/if}
                    <button class="sp-more" aria-label="More options" onclick={(e) => onSongContextMenu?.(e, tr)}>⋮</button>
                  </div>
                {/each}
              </div>
            {/if}
          </section>
        {/if}

        <!-- Local Songs -->
        {#if (musicFilter === 'All' || musicFilter === 'Songs') && matchedTracks.length > 0}
          <section class="sp-sec">
            <div class="sp-sec-head">
              <h3>Songs ({matchedTracks.length})</h3>
              {#if musicFilter === 'All' && matchedTracks.length > 8}
                <button class="sp-see-all" onclick={() => (musicFilter = 'Songs')}>See all</button>
              {/if}
            </div>
            <div class="sp-list">
              {#each (musicFilter === 'All' ? matchedTracks.slice(0, 8) : matchedTracks) as tr, idx (tr.id)}
                <div
                  class="sp-row"
                  class:active={currentTrack?.id === tr.id}
                  role="button"
                  tabindex="0"
                  onclick={() => onPlayTrackList?.(matchedTracks, idx, 'Search')}
                  onkeydown={(e) => e.key === 'Enter' && onPlayTrackList?.(matchedTracks, idx, 'Search')}
                  oncontextmenu={(e) => onSongContextMenu?.(e, tr)}
                >
                  <div class="sp-thumb"><MediaImage src={artSrc(tr.artUrl)} alt="" /></div>
                  <div class="sp-meta">
                    <div class="sp-title">{tr.title}</div>
                    <div class="sp-sub">{tr.artist} • {formatTime(tr.durationMs)}</div>
                  </div>
                  {#if currentTrack?.id === tr.id && isPlaying}
                    <div class="eq-bars"><span></span><span></span><span></span></div>
                  {/if}
                  <button class="sp-more" aria-label="More options" onclick={(e) => onSongContextMenu?.(e, tr)}>⋮</button>
                </div>
              {/each}
            </div>
          </section>
        {/if}

        <!-- Albums -->
        {#if (musicFilter === 'All' || musicFilter === 'Albums') && matchedAlbums.length > 0}
          <section class="sp-sec">
            <div class="sp-sec-head">
              <h3>Albums ({matchedAlbums.length})</h3>
              {#if musicFilter === 'All' && matchedAlbums.length > 8}
                <button class="sp-see-all" onclick={() => (musicFilter = 'Albums')}>See all</button>
              {/if}
            </div>
            <div class="sp-card-grid">
              {#each (musicFilter === 'All' ? matchedAlbums.slice(0, 8) : matchedAlbums) as alb (alb.name)}
                <button class="sp-card" onclick={() => onOpenAlbum?.(alb)}>
                  <div class="sp-art"><MediaImage src={artSrc(alb.artUrl)} alt={alb.name} /></div>
                  <div class="sp-ctitle">{alb.name}</div>
                  <div class="sp-csub">{alb.artist} • {alb.trackCount} songs</div>
                </button>
              {/each}
            </div>
          </section>
        {/if}

        <!-- Artists -->
        {#if (musicFilter === 'All' || musicFilter === 'Artists') && matchedArtists.length > 0}
          <section class="sp-sec">
            <div class="sp-sec-head">
              <h3>Artists ({matchedArtists.length})</h3>
              {#if musicFilter === 'All' && matchedArtists.length > 8}
                <button class="sp-see-all" onclick={() => (musicFilter = 'Artists')}>See all</button>
              {/if}
            </div>
            <div class="sp-card-grid">
              {#each (musicFilter === 'All' ? matchedArtists.slice(0, 8) : matchedArtists) as art (art.name)}
                <button class="sp-card" onclick={() => onOpenArtist?.(art)}>
                  <div class="sp-art round"><MediaImage src={artSrc(art.artUrl)} alt={art.name} round={true} fallback="♫" /></div>
                  <div class="sp-ctitle">{art.name}</div>
                  <div class="sp-csub">{art.trackCount} songs</div>
                </button>
              {/each}
            </div>
          </section>
        {/if}

        <!-- Music Folders -->
        {#if (musicFilter === 'All' || musicFilter === 'Folders') && matchedMusicFolders.length > 0}
          <section class="sp-sec">
            <div class="sp-sec-head"><h3>Folders ({matchedMusicFolders.length})</h3></div>
            <div class="sp-folder-grid">
              {#each matchedMusicFolders as mf (mf.name)}
                <button class="sp-folder-card" onclick={() => onOpenMusicFolder?.(mf)}>
                  <div class="sp-fbadge music">
                    <svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor">
                      <path d="M10 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z" />
                    </svg>
                  </div>
                  <div class="sp-meta">
                    <div class="sp-title">{mf.name}</div>
                    <div class="sp-sub tabular">{mf.trackCount} songs</div>
                  </div>
                </button>
              {/each}
            </div>
          </section>
        {/if}
      {/if}

    {:else}
      <!-- VIDEO SEARCH (Exact VideoSearchScreen.kt layout: FOLDERS then VIDEOS) -->
      {#if !query.trim()}
        <div class="sp-empty">
          <div class="sp-empty-ic video">
            <svg viewBox="0 0 24 24" width="32" height="32" fill="none" stroke="currentColor" stroke-width="2.2">
              <circle cx="11" cy="11" r="7" />
              <path d="M21 21l-4.35-4.35" stroke-linecap="round" />
            </svg>
          </div>
          <h2>Search all your local videos</h2>
          <p>{videos.length} videos available across {videoFolders.length} folders</p>
        </div>
      {:else if !matchedVideoFolders.length && !matchedVideos.length}
        <div class="sp-empty">
          <h2>No matching videos or folders found</h2>
          <p>Try searching with a different title or keyword</p>
        </div>
      {:else}
        {#if (videoFilter === 'All' || videoFilter === 'Folders') && matchedVideoFolders.length > 0}
          <section class="sp-sec">
            <div class="sp-sec-head"><h3 class="vid-kicker">FOLDERS ({matchedVideoFolders.length})</h3></div>
            <div class="sp-folder-grid">
              {#each matchedVideoFolders as vf (vf.name)}
                <button
                  class="sp-folder-card"
                  onclick={() => onOpenVideoFolder?.(vf)}
                  oncontextmenu={(e) => onVideoFolderContextMenu?.(e, vf)}
                >
                  <div class="sp-fbadge video">
                    <svg viewBox="0 0 24 24" width="24" height="24" fill="currentColor">
                      <path d="M10 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z" />
                    </svg>
                  </div>
                  <div class="sp-meta">
                    <div class="sp-title">{vf.name}</div>
                    <div class="sp-sub tabular">{vf.videoCount} {vf.videoCount === 1 ? 'video' : 'videos'}</div>
                  </div>
                </button>
              {/each}
            </div>
          </section>
        {/if}

        {#if (videoFilter === 'All' || videoFilter === 'Videos') && matchedVideos.length > 0}
          <section class="sp-sec">
            <div class="sp-sec-head"><h3 class="vid-kicker">VIDEOS ({matchedVideos.length})</h3></div>
            <div class="sp-vid-list">
              {#each matchedVideos as vid (vid.id)}
                <button
                  class="sp-vid-row"
                  onclick={() => onOpenVideo?.(vid)}
                  oncontextmenu={(e) => onVideoContextMenu?.(e, vid)}
                >
                  <div class="sp-vthumb">
                    <MediaImage src={mediaUrl(vid.thumbUrl)} alt={vid.title} fallback="▶" />
                    <span class="sp-dur tabular">{formatTime(vid.durationMs)}</span>
                    {#if resolutionBadge(vid.width, vid.height)}
                      <span class="sp-res">{resolutionBadge(vid.width, vid.height)}</span>
                    {/if}
                  </div>
                  <div class="sp-meta">
                    <div class="sp-title">{vid.title}</div>
                    <div class="sp-sub">{vid.folder} • {formatBytes(vid.sizeBytes)}</div>
                  </div>
                </button>
              {/each}
            </div>
          </section>
        {/if}
      {/if}
    {/if}
  </div>
</div>

<style>
  .sp-wrap {
    max-width: 1180px;
    margin: 0 auto;
    display: flex;
    flex-direction: column;
    gap: 16px;
  }
  .sp-header {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .sp-back {
    width: 42px;
    height: 42px;
    border-radius: 50%;
    background: var(--bg-input);
    border: 1px solid var(--border);
    color: var(--text);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }
  .sp-back:hover { background: var(--bg-card-hover); }

  .sp-input-pill {
    flex: 1;
    display: flex;
    align-items: center;
    gap: 11px;
    padding: 11px 18px;
    border-radius: 99px;
    background: var(--bg-input);
    border: 1.5px solid var(--border-strong);
    color: var(--text-muted);
    transition: border-color 0.14s ease;
  }
  .sp-input-pill:focus-within { border-color: var(--music); }
  .sp-input-pill.video-mode:focus-within { border-color: var(--video); }
  .sp-input-pill input {
    flex: 1;
    background: transparent;
    border: none;
    outline: none;
    font-size: 15.5px;
    color: var(--text);
  }
  .sp-clear { color: var(--text-muted); font-size: 15px; padding: 2px 4px; }
  .sp-clear:hover { color: var(--text); }
  .sp-spin {
    width: 16px; height: 16px; border: 2px solid var(--music-soft);
    border-top-color: var(--music); border-radius: 50%; animation: spSpin 0.7s linear infinite;
  }
  @keyframes spSpin { to { transform: rotate(360deg); } }

  .sp-pills {
    display: flex;
    gap: 8px;
    overflow-x: auto;
    padding-bottom: 2px;
    scrollbar-width: none;
  }
  .sp-pills::-webkit-scrollbar { display: none; }
  .sp-pill {
    flex-shrink: 0;
    padding: 8px 18px;
    border-radius: 99px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    font-size: 13.5px;
    font-weight: 600;
    color: var(--text-muted);
    transition: background-color 0.14s ease, color 0.14s ease;
  }
  .sp-pill:hover { color: var(--text); border-color: var(--border-strong); }
  .sp-pill.active {
    background: var(--text);
    color: var(--bg);
    border-color: var(--text);
  }
  .sp-pill.video.active {
    background: var(--video);
    color: #fff;
    border-color: var(--video);
  }

  .sp-empty {
    min-height: 46vh;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    text-align: center;
    gap: 10px;
    padding: 32px 16px;
  }
  .sp-empty-ic {
    width: 78px;
    height: 78px;
    border-radius: 50%;
    display: flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 6px;
  }
  .sp-empty-ic.music { background: var(--music-soft); color: var(--music); }
  .sp-empty-ic.video { background: var(--video-soft); color: var(--video-bright); }
  .sp-empty h2 { font-size: 21px; font-weight: 700; }
  .sp-empty p { font-size: 14px; color: var(--text-muted); }

  .sp-sec { margin-top: 14px; }
  .sp-sec:first-child { margin-top: 4px; }
  .sp-sec-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 12px;
  }
  .sp-sec-head h3 { font-size: 17px; font-weight: 700; display: flex; align-items: center; gap: 6px; }
  .sp-sec-head h3.vid-kicker { font-size: 13px; letter-spacing: 0.08em; color: var(--video-bright); font-weight: 800; }
  .sp-see-all { font-size: 13px; font-weight: 600; color: var(--music); }

  .sp-list { display: flex; flex-direction: column; gap: 3px; }
  .sp-row {
    display: flex; align-items: center; gap: 12px; padding: 8px 10px; border-radius: 10px;
    cursor: pointer; transition: background-color 0.12s ease;
  }
  .sp-row:hover { background: var(--bg-row-hover); }
  .sp-row.active { background: var(--music-soft); }
  .sp-row.active .sp-title { color: var(--music); }
  .sp-thumb { width: 44px; height: 44px; border-radius: 8px; overflow: hidden; flex-shrink: 0; }
  .sp-meta { flex: 1; min-width: 0; text-align: left; }
  .sp-title { font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .sp-sub { font-size: 12px; color: var(--text-muted); margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .g-dot { font-size: 11px; margin-right: 4px; }
  .sp-more { width: 28px; height: 28px; border-radius: 8px; font-size: 18px; color: var(--text-muted); }
  .sp-more:hover { background: var(--bg-input); color: var(--text); }

  .sp-card-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(156px, 1fr));
    gap: 14px;
  }
  .sp-card {
    padding: 11px; border-radius: var(--radius-md); background: var(--bg-card);
    border: 1px solid var(--border); text-align: left;
  }
  .sp-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .sp-art { width: 100%; aspect-ratio: 1; border-radius: 10px; overflow: hidden; margin-bottom: 9px; }
  .sp-art.round { border-radius: 50%; }
  .sp-ctitle { font-size: 13.5px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .sp-csub { font-size: 12px; color: var(--text-muted); margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

  .sp-folder-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
    gap: 12px;
  }
  .sp-folder-card {
    display: flex; align-items: center; gap: 12px; padding: 12px 14px; border-radius: 13px;
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
  }
  .sp-folder-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .sp-fbadge {
    width: 44px; height: 44px; border-radius: 11px; display: inline-flex;
    align-items: center; justify-content: center; flex-shrink: 0;
  }
  .sp-fbadge.music { background: var(--music-soft); color: var(--music); }
  .sp-fbadge.video { background: var(--video-soft); color: var(--video-bright); }

  .sp-vid-list { display: flex; flex-direction: column; gap: 8px; }
  .sp-vid-row {
    display: flex; align-items: center; gap: 14px; padding: 10px 12px; border-radius: 13px;
    background: var(--bg-card); border: 1px solid var(--border); text-align: left;
  }
  .sp-vid-row:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .sp-vthumb {
    position: relative; width: 142px; aspect-ratio: 16 / 9; border-radius: 9px; overflow: hidden; flex-shrink: 0;
  }
  .sp-dur {
    position: absolute; right: 6px; bottom: 6px; padding: 2px 6px; border-radius: 5px;
    background: rgba(0, 0, 0, 0.82); color: #fff; font-size: 11px; font-weight: 600;
  }
  .sp-res {
    position: absolute; left: 6px; top: 6px; padding: 2px 6px; border-radius: 5px;
    background: rgba(99, 102, 241, 0.88); color: #fff; font-size: 10px; font-weight: 700;
  }
</style>
