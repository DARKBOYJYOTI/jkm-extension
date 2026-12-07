<script>
  import { formatTime } from './api.js';
  import MediaImage from './MediaImage.svelte';

  let {
    track,
    queue = [],
    currentIndex = -1,
    isPlaying = false,
    currentTime = 0,
    duration = 0,
    shuffle = false,
    repeatMode = 'off',
    liked = false,
    radioLoading = false,
    artUrlResolver,
    onClose,
    onTogglePlay,
    onPrev,
    onNext,
    onSeek,
    onToggleShuffle,
    onCycleRepeat,
    onToggleLike,
    onSelectQueueIndex
  } = $props();

  let mobileQueueOpen = $state(false);

  const seekPct = $derived(
    duration > 0 ? Math.min(100, Math.max(0, (currentTime / duration) * 100)) : 0
  );
  const safeDur = $derived(Number.isFinite(duration) && duration > 0 ? duration : (track?.durationMs || 0) / 1000);
</script>

<div class="ytm-np view-animate">
  {#if track?.artUrl}
    <div class="ytm-np-bg" style="background-image: url('{artUrlResolver(track.artUrl)}')"></div>
  {/if}

  <!-- Top bar for mobile collapse -->
  <div class="ytm-np-mobile-top">
    <button class="np-chev" onclick={onClose} aria-label="Minimize player">
      <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" stroke-width="2.2">
        <path d="M6 9l6 6 6-6" stroke-linecap="round" stroke-linejoin="round" />
      </svg>
    </button>
    <span class="np-source-lbl">
      {#if track?.isOnline}🌐 Online Mix{:else}JK Music{/if}
    </span>
    <button
      class="np-like-btn"
      class:liked
      onclick={() => onToggleLike?.(track)}
      aria-label="Like song"
    >
      {liked ? '♥' : '♡'}
    </button>
  </div>

  <!-- Main Responsive Split Layout (YouTube Music Desktop + Mobile) -->
  <div class="ytm-np-grid">
    <!-- Left / Main Artwork & Mobile Controls -->
    <div class="ytm-np-left">
      <div class="ytm-np-art">
        <MediaImage src={artUrlResolver(track?.artUrl)} alt={track?.title || ''} fallback="♪" />
      </div>

      <!-- Mobile-only Title, Seek & Transport Controls -->
      <div class="ytm-np-mobile-controls">
        <div class="np-m-title">{track?.title}</div>
        <div class="np-m-artist">{track?.artist}</div>

        <div class="np-m-seek">
          <input
            class="jk-slider"
            type="range"
            min="0"
            max={safeDur || 1}
            step="0.2"
            value={currentTime}
            style="--pct: {seekPct}%; --fill: #f43f5e; --track-bg: rgba(255,255,255,0.22);"
            oninput={(e) => onSeek?.(Number(e.target.value))}
          />
          <div class="np-m-times tabular">
            <span>{formatTime(currentTime, true)}</span>
            <span>{formatTime(safeDur, true)}</span>
          </div>
        </div>

        <div class="np-m-transport">
          <button class="np-t-btn" class:lit={shuffle} onclick={onToggleShuffle} aria-label="Shuffle">⇄</button>
          <button class="np-t-btn lg" onclick={onPrev} aria-label="Previous">⏮</button>
          <button class="np-play-big" onclick={onTogglePlay} aria-label="Play or pause">
            {isPlaying ? '❚❚' : '▶'}
          </button>
          <button class="np-t-btn lg" onclick={onNext} aria-label="Next">⏭</button>
          <button class="np-t-btn" class:lit={repeatMode !== 'off'} onclick={onCycleRepeat} aria-label="Repeat">
            {repeatMode === 'one' ? '↻1' : '↻'}
          </button>
        </div>

        <button class="np-upnext-toggle" onclick={() => (mobileQueueOpen = !mobileQueueOpen)}>
          UP NEXT ({queue.length}) {mobileQueueOpen ? '▾' : '▴'}
        </button>
      </div>
    </div>

    <!-- Right Panel: UP NEXT Queue (Always visible on Desktop, toggleable on Mobile) -->
    <aside class="ytm-np-right" class:mobile-open={mobileQueueOpen}>
      <div class="upnext-header">
        <div class="upnext-tab active">UP NEXT</div>
        <div class="upnext-meta">
          {#if radioLoading}
            <span class="radio-tag">Loading Radio…</span>
          {:else if track?.isOnline}
            <span class="radio-tag">🌐 Auto Radio</span>
          {/if}
          <span class="tabular">{queue.length} tracks</span>
        </div>
      </div>

      <div class="upnext-list">
        {#each queue as item, idx (item.id + '_' + idx)}
          <button
            class="upnext-row"
            class:active={idx === currentIndex}
            onclick={() => onSelectQueueIndex?.(idx)}
          >
            <div class="un-thumb">
              <MediaImage src={artUrlResolver(item.artUrl)} alt="" fallback="♪" />
            </div>
            <div class="un-meta">
              <div class="un-title">
                {#if item.isOnline}<span class="globe-mini">🌐</span>{/if}
                {item.title}
              </div>
              <div class="un-sub">{item.artist}</div>
            </div>
            {#if idx === currentIndex && isPlaying}
              <div class="eq-bars"><span></span><span></span><span></span></div>
            {:else}
              <span class="un-dur tabular">{formatTime(item.durationMs)}</span>
            {/if}
          </button>
        {/each}
      </div>
    </aside>
  </div>
</div>

<style>
  .ytm-np {
    position: fixed;
    left: 0;
    right: 0;
    top: 0;
    bottom: 76px;
    z-index: 45;
    background: #07080c;
    color: #fff;
    display: flex;
    flex-direction: column;
    overflow: hidden;
  }
  .ytm-np-bg {
    position: absolute;
    inset: -12%;
    background-size: cover;
    background-position: center;
    filter: blur(95px) saturate(1.45);
    opacity: 0.24;
    pointer-events: none;
  }
  .ytm-np-mobile-top {
    position: relative;
    z-index: 2;
    display: none;
    align-items: center;
    justify-content: space-between;
    padding: 14px 18px 6px;
  }
  .np-chev,
  .np-like-btn {
    width: 40px;
    height: 40px;
    border-radius: 50%;
    color: #fff;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: 20px;
  }
  .np-like-btn.liked { color: #f43f5e; }
  .np-source-lbl { font-size: 13px; font-weight: 600; color: rgba(255, 255, 255, 0.72); }

  .ytm-np-grid {
    position: relative;
    z-index: 2;
    flex: 1;
    display: grid;
    grid-template-columns: minmax(0, 1.25fr) minmax(320px, 440px);
    gap: 36px;
    padding: 36px 56px 24px;
    min-height: 0;
  }
  .ytm-np-left {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    min-height: 0;
  }
  .ytm-np-art {
    width: min(460px, 56vh, 100%);
    aspect-ratio: 1;
    border-radius: 16px;
    overflow: hidden;
    box-shadow: 0 28px 90px rgba(0, 0, 0, 0.65);
  }
  .ytm-np-mobile-controls {
    display: none;
    width: 100%;
    max-width: 400px;
    margin-top: 22px;
  }

  .ytm-np-right {
    display: flex;
    flex-direction: column;
    min-height: 0;
    border-left: 1px solid rgba(255, 255, 255, 0.08);
    padding-left: 24px;
  }
  .upnext-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding-bottom: 12px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.1);
    margin-bottom: 10px;
  }
  .upnext-tab {
    font-size: 13px;
    font-weight: 700;
    letter-spacing: 0.08em;
    padding-bottom: 6px;
    border-bottom: 2px solid #fff;
  }
  .upnext-meta {
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 12px;
    color: #94a3b8;
  }
  .radio-tag {
    padding: 3px 8px;
    border-radius: 99px;
    background: rgba(244, 63, 94, 0.2);
    color: #fda4af;
    font-weight: 600;
    font-size: 11px;
  }
  .upnext-list {
    flex: 1;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .upnext-row {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 10px;
    border-radius: 10px;
    text-align: left;
    transition: background-color 0.12s ease;
  }
  .upnext-row:hover { background: rgba(255, 255, 255, 0.07); }
  .upnext-row.active { background: rgba(255, 255, 255, 0.12); }
  .un-thumb {
    width: 42px;
    height: 42px;
    border-radius: 7px;
    overflow: hidden;
    flex-shrink: 0;
  }
  .un-meta { flex: 1; min-width: 0; }
  .un-title {
    font-size: 13.5px;
    font-weight: 600;
    color: #fff;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .upnext-row.active .un-title { color: #fda4af; }
  .globe-mini { font-size: 11px; margin-right: 4px; }
  .un-sub {
    font-size: 12px;
    color: #94a3b8;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .un-dur { font-size: 12px; color: #64748b; }

  @media (max-width: 860px) {
    .ytm-np { bottom: 0; z-index: 70; }
    .ytm-np-mobile-top { display: flex; }
    .ytm-np-grid {
      grid-template-columns: 1fr;
      padding: 12px 22px 20px;
      gap: 0;
      overflow-y: auto;
    }
    .ytm-np-art {
      width: min(320px, 76vw);
    }
    .ytm-np-mobile-controls {
      display: flex;
      flex-direction: column;
    }
    .np-m-title { font-size: 20px; font-weight: 700; }
    .np-m-artist { font-size: 14px; color: #cbd5e1; margin-top: 4px; }
    .np-m-seek { margin-top: 20px; }
    .np-m-seek input { width: 100%; }
    .np-m-times {
      display: flex;
      justify-content: space-between;
      font-size: 12px;
      color: #94a3b8;
      margin-top: 6px;
    }
    .np-m-transport {
      display: flex;
      align-items: center;
      justify-content: space-between;
      margin-top: 20px;
    }
    .np-t-btn { font-size: 18px; color: #cbd5e1; padding: 8px; }
    .np-t-btn.lg { font-size: 24px; color: #fff; }
    .np-t-btn.lit { color: #f43f5e; }
    .np-play-big {
      width: 64px;
      height: 64px;
      border-radius: 50%;
      background: #fff;
      color: #07080c;
      font-size: 22px;
      font-weight: 700;
      display: inline-flex;
      align-items: center;
      justify-content: center;
    }
    .np-upnext-toggle {
      margin-top: 22px;
      padding: 10px 14px;
      border-radius: 12px;
      background: rgba(255, 255, 255, 0.08);
      color: #fff;
      font-size: 12.5px;
      font-weight: 700;
      letter-spacing: 0.06em;
    }
    .ytm-np-right {
      display: none;
      border-left: none;
      padding-left: 0;
      margin-top: 16px;
      max-height: 45vh;
    }
    .ytm-np-right.mobile-open { display: flex; }
  }
</style>
