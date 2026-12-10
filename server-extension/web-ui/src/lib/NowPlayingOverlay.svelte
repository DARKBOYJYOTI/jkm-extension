<script>
  import { formatTime } from './api.js';
  import MediaImage from './MediaImage.svelte';
  import Icon from './Icon.svelte';

  let {
    track,
    queue = [],
    currentIndex = -1,
    isPlaying = false,
    isLoading = false,
    currentTime = 0,
    duration = 0,
    shuffle = false,
    repeatMode = 'off',
    liked = false,
    radioLoading = false,
    closing = false,
    artUrlResolver,
    onClose,
    onTogglePlay,
    onPrev,
    onNext,
    onSeek,
    onToggleShuffle,
    onCycleRepeat,
    onToggleLike,
    onSelectQueueIndex,
    onReorderQueue,
    onQueueContextMenu
  } = $props();

  let mobileQueueOpen = $state(false);
  let mobileQueueClosing = $state(false);
  let dragFromIdx = $state(-1);
  let dragOverIdx = $state(-1);

  const seekPct = $derived(
    duration > 0 ? Math.min(100, Math.max(0, (currentTime / duration) * 100)) : 0
  );
  const safeDur = $derived(
    Number.isFinite(duration) && duration > 0 ? duration : (track?.durationMs || 0) / 1000
  );

  function openMobileQueue() {
    mobileQueueClosing = false;
    mobileQueueOpen = true;
  }

  function closeMobileQueue() {
    if (!mobileQueueOpen || mobileQueueClosing) return;
    mobileQueueClosing = true;
    setTimeout(() => {
      mobileQueueOpen = false;
      mobileQueueClosing = false;
    }, 200);
  }

  function handleDragStart(idx, e) {
    dragFromIdx = idx;
    dragOverIdx = idx;
    if (e.dataTransfer) {
      e.dataTransfer.effectAllowed = 'move';
      try { e.dataTransfer.setData('text/plain', String(idx)); } catch {}
    }
  }

  function handleDragOver(idx, e) {
    e.preventDefault();
    if (dragFromIdx !== -1 && idx !== dragOverIdx) {
      dragOverIdx = idx;
    }
  }

  function handleDrop(idx, e) {
    e.preventDefault();
    if (dragFromIdx !== -1 && dragFromIdx !== idx) {
      onReorderQueue?.(dragFromIdx, idx);
    }
    dragFromIdx = -1;
    dragOverIdx = -1;
  }

  function handleDragEnd() {
    dragFromIdx = -1;
    dragOverIdx = -1;
  }
</script>

<div class="ytm-np" class:closing>
  {#if track?.artUrl}
    <div class="ytm-np-bg" style="background-image: url('{artUrlResolver(track.artUrl)}')"></div>
  {/if}

  <!-- Top Bar (Desktop + Mobile): Left-top minimize chevron -->
  <div class="ytm-np-top">
    <button
      class="np-chev"
      onclick={() => {
        if (mobileQueueOpen) closeMobileQueue();
        else onClose?.();
      }}
      aria-label="Minimize player"
      title={mobileQueueOpen ? 'Back to Player' : 'Minimize player'}
    >
      <svg viewBox="0 0 24 24" width="26" height="26" fill="none" stroke="currentColor" stroke-width="2.4">
        <path d="M6 9l6 6 6-6" stroke-linecap="round" stroke-linejoin="round" />
      </svg>
    </button>
    <span class="np-source-lbl">
      {#if track?.isOnline}<Icon name="globe" size={14} className="np-ic-inline" /> Online Mix{:else}JK Music{/if}
    </span>
    <button
      class="np-like-btn"
      class:liked
      onclick={() => onToggleLike?.(track)}
      aria-label="Like song"
    >
      <Icon name={liked ? 'heart-filled' : 'heart'} size={20} />
    </button>
  </div>

  <!-- Main Responsive Split Layout -->
  <div class="ytm-np-grid" class:mobile-queue-active={mobileQueueOpen}>
    <!-- Left / Main Large Artwork & Mobile Controls -->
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
            style="--pct: {seekPct}%; --fill: var(--music, #f43f5e);"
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
            {#if isLoading}
              <span class="np-spin"></span>
            {:else if isPlaying}
              <svg viewBox="0 0 24 24" width="28" height="28" fill="currentColor">
                <rect x="6" y="4" width="4.5" height="16" rx="1.5" />
                <rect x="13.5" y="4" width="4.5" height="16" rx="1.5" />
              </svg>
            {:else}
              <svg viewBox="0 0 24 24" width="28" height="28" fill="currentColor">
                <path d="M7 4.5v15l13-7.5z" />
              </svg>
            {/if}
          </button>
          <button class="np-t-btn lg" onclick={onNext} aria-label="Next">⏭</button>
          <button class="np-t-btn" class:lit={repeatMode !== 'off'} onclick={onCycleRepeat} aria-label="Repeat">
            {repeatMode === 'one' ? '↻1' : '↻'}
          </button>
        </div>

        <button class="np-upnext-toggle" onclick={openMobileQueue}>
          UP NEXT ({queue.length}) ▴
        </button>
      </div>
    </div>

    <!-- Right Panel: UP NEXT Queue with 3-line Drag Handle & Right-Click Menu -->
    <aside
      class="ytm-np-right"
      class:mobile-open={mobileQueueOpen}
      class:mobile-closing={mobileQueueClosing}
    >
      <div class="upnext-header">
        <div class="upnext-tab active">UP NEXT</div>
        <div class="upnext-meta">
          {#if radioLoading}
            <span class="radio-tag">Loading Radio…</span>
          {:else if track?.isOnline}
            <span class="radio-tag"><Icon name="globe" size={12} /> Auto Radio</span>
          {/if}
          <span class="tabular">{queue.length} tracks</span>
          <button class="mobile-q-close" onclick={closeMobileQueue}>Player ▾</button>
        </div>
      </div>

      <div class="upnext-list">
        {#each queue as item, idx (item.id + '_' + idx)}
          <!-- svelte-ignore a11y_no_static_element_interactions -->
          <div
            class="upnext-row"
            class:active={idx === currentIndex}
            class:dragging={idx === dragFromIdx}
            class:drag-over={idx === dragOverIdx && dragFromIdx !== -1 && dragFromIdx !== idx}
            draggable="true"
            ondragstart={(e) => handleDragStart(idx, e)}
            ondragover={(e) => handleDragOver(idx, e)}
            ondrop={(e) => handleDrop(idx, e)}
            ondragend={handleDragEnd}
            onclick={() => onSelectQueueIndex?.(idx)}
            onkeydown={(e) => e.key === 'Enter' && onSelectQueueIndex?.(idx)}
            oncontextmenu={(e) => {
              e.preventDefault();
              e.stopPropagation();
              onQueueContextMenu?.(e, item, idx);
            }}
            role="button"
            tabindex="0"
          >
            <div class="un-thumb">
              <MediaImage src={artUrlResolver(item.artUrl)} alt="" fallback="♪" />
            </div>
            <div class="un-meta">
              <div class="un-title">
                {#if item.isOnline}<span class="globe-mini"><Icon name="globe" size={12} /></span>{/if}
                {item.title}
              </div>
              <div class="un-sub">{item.artist}</div>
            </div>
            {#if idx === currentIndex && isPlaying}
              <div class="eq-bars"><span></span><span></span><span></span></div>
            {:else}
              <span class="un-dur tabular">{formatTime(item.durationMs)}</span>
            {/if}
            <!-- 3-line drag handle (also right-clickable for queue menu) -->
            <span class="drag-handle" title="Drag to reorder">
              <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M4 7h16M4 12h16M4 17h16" stroke-linecap="round" />
              </svg>
            </span>
          </div>
        {/each}
      </div>
    </aside>
  </div>
</div>

<style>
  .ytm-np {
    position: fixed;
    left: var(--sidebar-w, 236px);
    right: 0;
    top: 0;
    bottom: 82px;
    z-index: 45;
    background: var(--bg, #07080c);
    color: var(--text, #fff);
    display: flex;
    flex-direction: column;
    overflow: hidden;
    animation: npSlideUp 0.28s cubic-bezier(0.22, 1, 0.36, 1) both;
  }
  .ytm-np.closing {
    animation: npSlideDown 0.22s cubic-bezier(0.4, 0, 1, 1) forwards;
    pointer-events: none;
  }
  @keyframes npSlideUp {
    from { opacity: 0; transform: translateY(36px) scale(0.985); }
    to { opacity: 1; transform: translateY(0) scale(1); }
  }
  @keyframes npSlideDown {
    from { opacity: 1; transform: translateY(0) scale(1); }
    to { opacity: 0; transform: translateY(36px) scale(0.985); }
  }
  @keyframes qSlideUp {
    from { opacity: 0; transform: translateY(28px); }
    to { opacity: 1; transform: translateY(0); }
  }
  @keyframes qSlideDown {
    from { opacity: 1; transform: translateY(0); }
    to { opacity: 0; transform: translateY(28px); }
  }
  :global([data-animations='off']) .ytm-np,
  :global([data-animations='off']) .ytm-np-right {
    animation: none !important;
  }

  .ytm-np-bg {
    position: absolute;
    inset: -12%;
    background-size: cover;
    background-position: center;
    filter: blur(95px) saturate(1.45);
    opacity: 0.26;
    pointer-events: none;
  }
  :global(html[data-theme='light']) .ytm-np-bg {
    filter: blur(85px) saturate(1.25) brightness(1.15);
    opacity: 0.16;
  }
  .ytm-np-top {
    position: relative;
    z-index: 3;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 14px 22px 4px;
    flex-shrink: 0;
  }
  .np-chev,
  .np-like-btn {
    width: 42px;
    height: 42px;
    border-radius: 50%;
    color: var(--text, #fff);
    background: var(--bg-input, rgba(255, 255, 255, 0.08));
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: 21px;
    transition: background-color 0.14s ease;
  }
  .np-chev:hover,
  .np-like-btn:hover {
    background: var(--bg-card-hover, rgba(255, 255, 255, 0.16));
  }
  .np-like-btn.liked { color: var(--music, #f43f5e); }
  .np-source-lbl { font-size: 13px; font-weight: 600; color: var(--text-muted, rgba(255, 255, 255, 0.78)); }

  .ytm-np-grid {
    position: relative;
    z-index: 2;
    flex: 1;
    display: grid;
    grid-template-columns: minmax(0, 1.35fr) minmax(300px, 430px);
    gap: 36px;
    padding: 12px 44px 24px;
    min-height: 0;
    align-items: center;
  }
  .ytm-np-left {
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    height: 100%;
    min-height: 0;
  }
  .ytm-np-art {
    width: min(540px, 64vh, 100%);
    aspect-ratio: 1;
    border-radius: 14px;
    overflow: hidden;
    box-shadow: 0 28px 90px rgba(0, 0, 0, 0.65);
  }
  :global(html[data-theme='light']) .ytm-np-art {
    box-shadow: 0 22px 60px rgba(15, 23, 42, 0.22);
  }
  .ytm-np-mobile-controls {
    display: none;
    width: 100%;
    max-width: 400px;
    margin-top: 20px;
  }

  .ytm-np-right {
    display: flex;
    flex-direction: column;
    height: 100%;
    min-height: 0;
    border-left: 1px solid var(--border, rgba(255, 255, 255, 0.08));
    padding-left: 24px;
  }
  :global(html[data-theme='light']) .ytm-np-right {
    background: rgba(255, 255, 255, 0.84);
    backdrop-filter: blur(22px);
    -webkit-backdrop-filter: blur(22px);
    border: 1px solid rgba(15, 23, 42, 0.12);
    border-radius: 18px;
    padding: 16px 18px;
    box-shadow: 0 12px 36px rgba(15, 23, 42, 0.09);
  }
  :global(html[data-theme='light']) .ytm-np-right .upnext-header {
    border-bottom-color: rgba(15, 23, 42, 0.12);
  }
  :global(html[data-theme='light']) .ytm-np-right .upnext-tab {
    color: #0f172a;
    border-bottom-color: #0f172a;
  }
  :global(html[data-theme='light']) .ytm-np-right .upnext-meta,
  :global(html[data-theme='light']) .ytm-np-right .un-sub,
  :global(html[data-theme='light']) .ytm-np-right .un-dur,
  :global(html[data-theme='light']) .ytm-np-right .drag-handle {
    color: #475569;
  }
  :global(html[data-theme='light']) .ytm-np-right .un-title {
    color: #0f172a;
  }
  :global(html[data-theme='light']) .ytm-np-right .upnext-row:hover {
    background: rgba(15, 23, 42, 0.06);
  }
  :global(html[data-theme='light']) .ytm-np-right .upnext-row.active {
    background: rgba(244, 63, 94, 0.14);
    border-color: rgba(244, 63, 94, 0.25);
  }
  :global(html[data-theme='light']) .ytm-np-right .upnext-row.active .un-title {
    color: #e11d48;
  }
  :global(html[data-theme='light']) .np-source-lbl {
    color: #1e293b;
  }
  :global(html[data-theme='light']) .np-chev,
  :global(html[data-theme='light']) .np-like-btn {
    background: rgba(255, 255, 255, 0.78);
    border: 1px solid rgba(15, 23, 42, 0.10);
    color: #0f172a;
  }
  :global(html[data-theme='light']) .np-chev:hover,
  :global(html[data-theme='light']) .np-like-btn:hover {
    background: rgba(255, 255, 255, 0.96);
  }
  .radio-tag {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 3px 8px;
    border-radius: 99px;
    background: var(--music-soft, rgba(244, 63, 94, 0.2));
    color: var(--music, #fda4af);
    font-weight: 600;
    font-size: 11px;
  }
  .upnext-header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding-bottom: 12px;
    border-bottom: 1px solid var(--border, rgba(255, 255, 255, 0.1));
    margin-bottom: 10px;
    flex-shrink: 0;
  }
  .upnext-tab {
    font-size: 13px;
    font-weight: 700;
    letter-spacing: 0.08em;
    padding-bottom: 6px;
    border-bottom: 2px solid var(--text, #fff);
  }
  .upnext-meta {
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 12px;
    color: var(--text-muted, #bcc7d8);
  }
  .mobile-q-close {
    display: none;
    padding: 5px 10px;
    border-radius: 8px;
    background: var(--bg-input, rgba(255, 255, 255, 0.12));
    color: var(--text, #fff);
    font-size: 12px;
    font-weight: 600;
  }
  .radio-tag {
    padding: 3px 8px;
    border-radius: 99px;
    background: var(--music-soft, rgba(244, 63, 94, 0.2));
    color: var(--music, #fda4af);
    font-weight: 600;
    font-size: 11px;
  }
  .upnext-list {
    flex: 1;
    overflow-y: auto;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .upnext-row {
    display: flex;
    align-items: center;
    gap: 11px;
    padding: 8px 10px;
    border-radius: 10px;
    text-align: left;
    cursor: pointer;
    border: 1px solid transparent;
    transition: background-color 0.12s ease, border-color 0.12s ease;
  }
  .upnext-row:hover { background: var(--bg-row-hover, rgba(255, 255, 255, 0.07)); }
  .upnext-row.active { background: var(--music-soft, rgba(255, 255, 255, 0.12)); }
  .upnext-row.dragging { opacity: 0.45; }
  .upnext-row.drag-over { border-top: 2px solid var(--music, #f43f5e); background: var(--music-soft, rgba(244, 63, 94, 0.12)); }
  .un-thumb {
    width: 44px;
    height: 44px;
    border-radius: 7px;
    overflow: hidden;
    flex-shrink: 0;
  }
  .un-meta { flex: 1; min-width: 0; }
  .un-title {
    font-size: 13.5px;
    font-weight: 600;
    color: var(--text, #fff);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .upnext-row.active .un-title { color: var(--music, #fda4af); }
  .globe-mini { font-size: 11px; margin-right: 4px; }
  .un-sub {
    font-size: 12px;
    color: var(--text-muted, #bcc7d8);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .un-dur { font-size: 12px; color: var(--text-dim, #92a1b8); }
  .drag-handle {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    padding: 4px;
    color: var(--text-dim, #92a1b8);
    cursor: grab;
    flex-shrink: 0;
  }
  .drag-handle:hover { color: var(--text, #fff); }
  .drag-handle:active { cursor: grabbing; }

  .np-spin {
    width: 24px;
    height: 24px;
    border: 3px solid rgba(255, 255, 255, 0.3);
    border-top-color: currentColor;
    border-radius: 50%;
    animation: spin 0.75s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }

  @media (max-width: 1024px) {
    .ytm-np { left: var(--sidebar-w, 200px); }
    .ytm-np-grid {
      grid-template-columns: minmax(0, 1.15fr) minmax(260px, 340px);
      padding: 12px 24px 20px;
      gap: 22px;
    }
    .ytm-np-art { width: min(400px, 54vh, 100%); }
  }

  @media (max-width: 860px) {
    .ytm-np { left: 0; bottom: 0; z-index: 70; }
    .ytm-np-grid {
      display: flex;
      flex-direction: column;
      padding: 10px 22px 24px;
      gap: 0;
      overflow-y: auto;
      align-items: center;
    }
    .ytm-np-left {
      width: 100%;
      height: auto;
      flex: 1;
      justify-content: center;
    }
    .ytm-np-grid.mobile-queue-active .ytm-np-left {
      display: none;
    }
    .ytm-np-art { width: min(320px, 74vw, 42vh); }
    .ytm-np-mobile-controls {
      display: flex;
      flex-direction: column;
    }
    .np-m-title { font-size: 20px; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; color: var(--text, #fff); }
    .np-m-artist { font-size: 14px; color: var(--text-muted, #cbd5e1); margin-top: 4px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .np-m-seek { margin-top: 18px; }
    .np-m-seek input { width: 100%; }
    .np-m-times {
      display: flex;
      justify-content: space-between;
      font-size: 12px;
      color: var(--text-muted, #bcc7d8);
      margin-top: 6px;
    }
    .np-m-transport {
      display: flex;
      align-items: center;
      justify-content: space-between;
      margin-top: 18px;
    }
    .np-t-btn { font-size: 20px; color: var(--text-muted, #cbd5e1); padding: 8px; }
    .np-t-btn.lg { font-size: 26px; color: var(--text, #fff); }
    .np-t-btn.lit { color: var(--music, #f43f5e); }
    .np-play-big {
      width: 64px;
      height: 64px;
      border-radius: 50%;
      background: var(--text, #fff);
      color: var(--bg, #07080c);
      display: inline-flex;
      align-items: center;
      justify-content: center;
    }
    .np-upnext-toggle {
      margin-top: 20px;
      padding: 11px 14px;
      border-radius: 12px;
      background: var(--bg-input, rgba(255, 255, 255, 0.09));
      color: var(--text, #fff);
      font-size: 12.5px;
      font-weight: 700;
      letter-spacing: 0.06em;
    }
    .ytm-np-right {
      display: none;
      width: 100%;
      flex: 1;
      min-height: 0;
      border-left: none;
      padding-left: 0;
    }
    .ytm-np-right.mobile-open {
      display: flex;
      animation: qSlideUp 0.24s cubic-bezier(0.22, 1, 0.36, 1) both;
    }
    .ytm-np-right.mobile-closing {
      animation: qSlideDown 0.2s cubic-bezier(0.4, 0, 1, 1) forwards;
    }
    .mobile-q-close { display: inline-flex; }
  }
</style>
