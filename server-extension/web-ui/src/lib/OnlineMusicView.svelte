<script>
  import { onMount } from 'svelte';
  import { apiFetch, formatTime } from './api.js';

  let {
    extensions = [],
    currentTrackId = '',
    isPlaying = false,
    searchQuery = '',
    onPlayTrack,
    onPlayList,
    onAddToQueue
  } = $props();

  let loadingHome = $state(false);
  let quickPicks = $state([]);
  let moodChips = $state([]);
  let trending = $state([]);
  let onlineAlbums = $state([]);

  let activeMood = $state(null); // { title, params }
  let moodTracks = $state([]);
  let loadingMood = $state(false);

  let activeAlbum = $state(null); // { id, title, artist, artworkUrl }
  let albumTracks = $state([]);
  let loadingAlbum = $state(false);

  let searchResults = $state([]);
  let searching = $state(false);
  let searchTimer = null;

  async function loadOnlineHome(nonce = 0) {
    loadingHome = true;
    try {
      const data = await apiFetch(`/api/v1/online/home?nonce=${nonce}`);
      quickPicks = data.quickPicks || [];
      moodChips = data.moodChips || [];
      trending = data.trending || [];
      onlineAlbums = data.albums || [];
    } catch {
    } finally {
      loadingHome = false;
    }
  }

  async function selectMood(chip) {
    if (activeMood?.params === chip.params) {
      activeMood = null;
      moodTracks = [];
      return;
    }
    activeMood = chip;
    activeAlbum = null;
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

  async function openAlbum(alb) {
    activeAlbum = alb;
    activeMood = null;
    loadingAlbum = true;
    try {
      const res = await apiFetch(`/api/v1/online/album?id=${encodeURIComponent(alb.id)}`);
      albumTracks = res.tracks || [];
    } catch {
      albumTracks = [];
    } finally {
      loadingAlbum = false;
    }
  }

  $effect(() => {
    const q = (searchQuery || '').trim();
    clearTimeout(searchTimer);
    if (!q) {
      searchResults = [];
      searching = false;
      return;
    }
    searching = true;
    searchTimer = setTimeout(async () => {
      try {
        const res = await apiFetch(`/api/v1/online/search?q=${encodeURIComponent(q)}`);
        searchResults = res.tracks || [];
      } catch {
        searchResults = [];
      } finally {
        searching = false;
      }
    }, 350);
  });

  onMount(() => {
    loadOnlineHome(0);
  });
</script>

<div class="ytm-wrap">
  {#if searchQuery.trim()}
    <div class="sec-head">
      <h2>Online Results for "{searchQuery.trim()}"</h2>
      {#if searching}<span class="mini-spin"></span>{/if}
    </div>
    {#if searchResults.length}
      <div class="ytm-list">
        {#each searchResults as tr, idx (tr.id)}
          <div
            class="ytm-row"
            class:active={currentTrackId === tr.id}
            role="button"
            tabindex="0"
            onclick={() => onPlayTrack?.(tr)}
            onkeydown={(e) => e.key === 'Enter' && onPlayTrack?.(tr)}
          >
            <div class="ytm-thumb">
              {#if tr.artUrl}<img src={tr.artUrl} alt="" loading="lazy" />{/if}
              <span>♪</span>
            </div>
            <div class="ytm-meta">
              <div class="ytm-title">{tr.title}</div>
              <div class="ytm-sub">{tr.artist} • {tr.album}</div>
            </div>
            {#if currentTrackId === tr.id && isPlaying}
              <div class="eq-bars"><span></span><span></span><span></span></div>
            {/if}
            <span class="ytm-dur tabular">{formatTime(tr.durationMs)}</span>
            <button
              class="ytm-add"
              title="Add to queue"
              aria-label="Add to queue"
              onclick={(e) => {
                e.stopPropagation();
                onAddToQueue?.(tr);
              }}
            >
              +
            </button>
          </div>
        {/each}
      </div>
    {:else if !searching}
      <div class="empty-msg">No online songs found.</div>
    {/if}

  {:else if activeAlbum}
    <div class="album-detail-head">
      <button class="back-chip" onclick={() => (activeAlbum = null)}>← Back to Discover</button>
      <div class="album-hero">
        <div class="album-cover">
          {#if activeAlbum.artworkUrl}<img src={activeAlbum.artworkUrl} alt={activeAlbum.title} />{/if}
        </div>
        <div class="album-hero-info">
          <div class="album-kicker">ALBUM</div>
          <h2>{activeAlbum.title}</h2>
          <p>{activeAlbum.artist}{activeAlbum.year ? ` • ${activeAlbum.year}` : ''}</p>
          {#if albumTracks.length}
            <button class="play-all-btn" onclick={() => onPlayList?.(albumTracks, 0)}>
              ▶ Play Album ({albumTracks.length})
            </button>
          {/if}
        </div>
      </div>
    </div>

    {#if loadingAlbum}
      <div class="empty-msg">Loading album tracks…</div>
    {:else}
      <div class="ytm-list">
        {#each albumTracks as tr, idx (tr.id)}
          <div
            class="ytm-row"
            class:active={currentTrackId === tr.id}
            role="button"
            tabindex="0"
            onclick={() => onPlayList?.(albumTracks, idx)}
            onkeydown={(e) => e.key === 'Enter' && onPlayList?.(albumTracks, idx)}
          >
            <span class="row-num tabular">{idx + 1}</span>
            <div class="ytm-thumb">
              {#if tr.artUrl}<img src={tr.artUrl} alt="" loading="lazy" />{/if}
              <span>♪</span>
            </div>
            <div class="ytm-meta">
              <div class="ytm-title">{tr.title}</div>
              <div class="ytm-sub">{tr.artist}</div>
            </div>
            {#if currentTrackId === tr.id && isPlaying}
              <div class="eq-bars"><span></span><span></span><span></span></div>
            {/if}
            <span class="ytm-dur tabular">{formatTime(tr.durationMs)}</span>
            <button
              class="ytm-add"
              title="Add to queue"
              aria-label="Add to queue"
              onclick={(e) => {
                e.stopPropagation();
                onAddToQueue?.(tr);
              }}
            >
              +
            </button>
          </div>
        {/each}
      </div>
    {/if}

  {:else}
    <!-- Mood Chips Bar (YouTube Music style) -->
    {#if moodChips.length}
      <div class="mood-bar">
        {#each moodChips as chip}
          <button
            class="mood-chip"
            class:active={activeMood?.params === chip.params}
            onclick={() => selectMood(chip)}
          >
            {chip.title}
          </button>
        {/each}
      </div>
    {/if}

    {#if activeMood}
      <section class="ytm-sec">
        <div class="sec-head">
          <h2>{activeMood.title} Mix</h2>
          <button class="back-chip" onclick={() => { activeMood = null; moodTracks = []; }}>Clear</button>
        </div>
        {#if loadingMood}
          <div class="empty-msg">Loading {activeMood.title} tracks…</div>
        {:else if moodTracks.length}
          <div class="ytm-list">
            {#each moodTracks as tr, idx (tr.id)}
              <div
                class="ytm-row"
                class:active={currentTrackId === tr.id}
                role="button"
                tabindex="0"
                onclick={() => onPlayList?.(moodTracks, idx)}
                onkeydown={(e) => e.key === 'Enter' && onPlayList?.(moodTracks, idx)}
              >
                <div class="ytm-thumb">
                  {#if tr.artUrl}<img src={tr.artUrl} alt="" loading="lazy" />{/if}
                  <span>♪</span>
                </div>
                <div class="ytm-meta">
                  <div class="ytm-title">{tr.title}</div>
                  <div class="ytm-sub">{tr.artist}</div>
                </div>
                {#if currentTrackId === tr.id && isPlaying}
                  <div class="eq-bars"><span></span><span></span><span></span></div>
                {/if}
                <span class="ytm-dur tabular">{formatTime(tr.durationMs)}</span>
                <button
                  class="ytm-add"
                  title="Add to queue"
                  aria-label="Add to queue"
                  onclick={(e) => {
                    e.stopPropagation();
                    onAddToQueue?.(tr);
                  }}
                >
                  +
                </button>
              </div>
            {/each}
          </div>
        {:else}
          <div class="empty-msg">No tracks returned for {activeMood.title}.</div>
        {/if}
      </section>
    {:else if loadingHome && !quickPicks.length}
      <div class="empty-msg">Loading Quick Picks, Albums &amp; Trending from {extensions.map((e) => e.name).join(', ')}…</div>
    {:else}
      <!-- Quick Picks (YouTube Music 2-column compact grid, clicking starts radio!) -->
      {#if quickPicks.length}
        <section class="ytm-sec">
          <div class="sec-head">
            <div>
              <div class="kicker">START RADIO FROM A SONG</div>
              <h2>Quick Picks</h2>
            </div>
            <div class="sec-actions">
              <button class="back-chip" onclick={() => loadOnlineHome(Math.floor(Math.random() * 999))}>Refresh</button>
              <button class="play-all-btn" onclick={() => onPlayList?.(quickPicks, 0)}>Play All</button>
            </div>
          </div>
          <div class="qp-grid">
            {#each quickPicks.slice(0, 12) as tr (tr.id)}
              <div
                class="ytm-row compact"
                class:active={currentTrackId === tr.id}
                role="button"
                tabindex="0"
                onclick={() => onPlayTrack?.(tr)}
                onkeydown={(e) => e.key === 'Enter' && onPlayTrack?.(tr)}
              >
                <div class="ytm-thumb">
                  {#if tr.artUrl}<img src={tr.artUrl} alt="" loading="lazy" />{/if}
                  <span>♪</span>
                </div>
                <div class="ytm-meta">
                  <div class="ytm-title">{tr.title}</div>
                  <div class="ytm-sub">{tr.artist}</div>
                </div>
                {#if currentTrackId === tr.id && isPlaying}
                  <div class="eq-bars"><span></span><span></span><span></span></div>
                {/if}
                <button
                  class="ytm-add"
                  title="Add to queue"
                  aria-label="Add to queue"
                  onclick={(e) => {
                    e.stopPropagation();
                    onAddToQueue?.(tr);
                  }}
                >
                  +
                </button>
              </div>
            {/each}
          </div>
        </section>
      {/if}

      <!-- Online Albums Shelf -->
      {#if onlineAlbums.length}
        <section class="ytm-sec">
          <div class="sec-head">
            <h2>Albums for you</h2>
          </div>
          <div class="alb-grid">
            {#each onlineAlbums as alb (alb.id)}
              <button class="alb-card" onclick={() => openAlbum(alb)}>
                <div class="alb-art">
                  {#if alb.artworkUrl}<img src={alb.artworkUrl} alt={alb.title} loading="lazy" />{/if}
                  <div class="alb-play">▶</div>
                </div>
                <div class="alb-title">{alb.title}</div>
                <div class="alb-sub">{alb.artist}{alb.year ? ` • ${alb.year}` : ''}</div>
              </button>
            {/each}
          </div>
        </section>
      {/if}

      <!-- Trending Shelf -->
      {#if trending.length}
        <section class="ytm-sec">
          <div class="sec-head">
            <h2>Trending Now</h2>
            <button class="back-chip" onclick={() => onPlayList?.(trending, 0)}>Play All</button>
          </div>
          <div class="qp-grid">
            {#each trending.slice(0, 12) as tr, idx (tr.id)}
              <div
                class="ytm-row compact"
                class:active={currentTrackId === tr.id}
                role="button"
                tabindex="0"
                onclick={() => onPlayTrack?.(tr)}
                onkeydown={(e) => e.key === 'Enter' && onPlayTrack?.(tr)}
              >
                <span class="row-num tabular">{idx + 1}</span>
                <div class="ytm-thumb">
                  {#if tr.artUrl}<img src={tr.artUrl} alt="" loading="lazy" />{/if}
                  <span>♪</span>
                </div>
                <div class="ytm-meta">
                  <div class="ytm-title">{tr.title}</div>
                  <div class="ytm-sub">{tr.artist}</div>
                </div>
                {#if currentTrackId === tr.id && isPlaying}
                  <div class="eq-bars"><span></span><span></span><span></span></div>
                {/if}
                <button
                  class="ytm-add"
                  title="Add to queue"
                  aria-label="Add to queue"
                  onclick={(e) => {
                    e.stopPropagation();
                    onAddToQueue?.(tr);
                  }}
                >
                  +
                </button>
              </div>
            {/each}
          </div>
        </section>
      {/if}
    {/if}
  {/if}
</div>

<style>
  .ytm-wrap { display: flex; flex-direction: column; gap: 22px; }
  .mood-bar {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
  }
  .mood-chip {
    padding: 8px 15px;
    border-radius: 10px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    font-size: 13px;
    font-weight: 600;
    color: var(--text-muted);
    transition: background-color 0.14s ease, color 0.14s ease, border-color 0.14s ease;
  }
  .mood-chip:hover { color: var(--text); border-color: var(--border-strong); }
  .mood-chip.active {
    background: var(--music);
    border-color: var(--music);
    color: #fff;
  }
  .ytm-sec { display: flex; flex-direction: column; gap: 12px; }
  .sec-head {
    display: flex;
    align-items: flex-end;
    justify-content: space-between;
    gap: 12px;
  }
  .sec-head h2 { font-size: 20px; font-weight: 700; letter-spacing: -0.02em; }
  .kicker {
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--text-dim);
    margin-bottom: 2px;
  }
  .sec-actions { display: flex; gap: 8px; }
  .back-chip {
    padding: 7px 13px;
    border-radius: 10px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    font-size: 12.5px;
    font-weight: 600;
    color: var(--text-muted);
  }
  .back-chip:hover { color: var(--text); }
  .play-all-btn {
    padding: 7px 14px;
    border-radius: 10px;
    background: var(--music);
    color: #fff;
    font-size: 12.5px;
    font-weight: 600;
  }
  .qp-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(290px, 1fr));
    gap: 6px 14px;
  }
  .ytm-list { display: flex; flex-direction: column; gap: 3px; }
  .ytm-row {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 10px;
    border-radius: 11px;
    cursor: pointer;
    transition: background-color 0.12s ease;
  }
  .ytm-row:hover { background: var(--bg-row-hover); }
  .ytm-row.active { background: var(--music-soft); }
  .row-num {
    width: 22px;
    text-align: center;
    font-size: 12.5px;
    font-weight: 600;
    color: var(--text-dim);
    flex-shrink: 0;
  }
  .ytm-thumb {
    position: relative;
    width: 46px;
    height: 46px;
    border-radius: 9px;
    overflow: hidden;
    background: var(--music-soft);
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }
  .ytm-thumb img { position: relative; z-index: 1; width: 100%; height: 100%; object-fit: cover; }
  .ytm-thumb span { position: absolute; color: var(--text-dim); }
  .ytm-meta { flex: 1; min-width: 0; }
  .ytm-title {
    font-size: 14px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .ytm-row.active .ytm-title { color: var(--music); }
  .ytm-sub {
    font-size: 12px;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .ytm-dur { font-size: 12px; color: var(--text-dim); }
  .ytm-add {
    width: 30px;
    height: 30px;
    border-radius: 8px;
    font-size: 18px;
    color: var(--text-muted);
  }
  .ytm-add:hover { background: var(--bg-input); color: var(--text); }

  .alb-grid {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(158px, 1fr));
    gap: 14px;
  }
  .alb-card {
    padding: 12px;
    border-radius: var(--radius-md);
    background: var(--bg-card);
    border: 1px solid var(--border);
    text-align: left;
    transition: background-color 0.16s ease, border-color 0.16s ease;
  }
  .alb-card:hover { background: var(--bg-card-hover); border-color: var(--border-strong); }
  .alb-art {
    position: relative;
    width: 100%;
    aspect-ratio: 1;
    border-radius: 10px;
    overflow: hidden;
    background: var(--music-soft);
    margin-bottom: 10px;
  }
  .alb-art img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    transition: transform 0.3s cubic-bezier(0.22, 1, 0.36, 1);
  }
  .alb-card:hover .alb-art img { transform: scale(1.04); }
  .alb-play {
    position: absolute;
    right: 8px;
    bottom: 8px;
    width: 34px;
    height: 34px;
    border-radius: 50%;
    background: var(--music);
    color: #fff;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 13px;
    opacity: 0;
    transition: opacity 0.16s ease;
  }
  .alb-card:hover .alb-play { opacity: 1; }
  .alb-title { font-size: 13.5px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .alb-sub { font-size: 12px; color: var(--text-muted); margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

  .album-detail-head { display: flex; flex-direction: column; gap: 16px; }
  .album-hero { display: flex; align-items: center; gap: 20px; flex-wrap: wrap; }
  .album-cover {
    width: 148px;
    height: 148px;
    border-radius: 16px;
    overflow: hidden;
    background: var(--music-soft);
    flex-shrink: 0;
  }
  .album-cover img { width: 100%; height: 100%; object-fit: cover; }
  .album-kicker { font-size: 11px; font-weight: 700; letter-spacing: 0.1em; color: var(--music); }
  .album-hero-info h2 { font-size: 24px; font-weight: 700; margin-top: 4px; }
  .album-hero-info p { color: var(--text-muted); font-size: 14px; margin: 6px 0 14px; }

  .mini-spin {
    width: 16px;
    height: 16px;
    border: 2px solid var(--music-soft);
    border-top-color: var(--music);
    border-radius: 50%;
    animation: spin 0.7s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }
  .empty-msg { padding: 38px 0; text-align: center; color: var(--text-dim); }
</style>
