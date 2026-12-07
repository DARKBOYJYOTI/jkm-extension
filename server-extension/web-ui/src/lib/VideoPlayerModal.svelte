<script>
  import { onMount, onDestroy } from 'svelte';
  import { formatTime, fullStreamUrl, mediaUrl, resolutionBadge } from './api.js';

  let { video, onClose } = $props();

  let videoEl;
  let containerEl;
  let isPlaying = $state(true);
  let currentTime = $state(0);
  let duration = $state(0);
  let volume = $state(1);
  let muted = $state(false);
  let speed = $state(1);
  let fitMode = $state('contain');
  let showSubtitles = $state(true);
  let showHud = $state(true);
  let isHoveringHud = $state(false);
  let isSeeking = $state(false);
  let isBuffering = $state(true);
  let copiedToast = $state(false);
  let playbackError = $state('');
  let hideTimer = null;

  const speeds = [0.5, 0.75, 1, 1.25, 1.5, 2];

  const seekPct = $derived(duration > 0 ? Math.min(100, Math.max(0, (currentTime / duration) * 100)) : 0);
  const volPct = $derived(muted ? 0 : Math.min(100, Math.max(0, volume * 100)));

  function clearHideTimer() {
    if (hideTimer) {
      clearTimeout(hideTimer);
      hideTimer = null;
    }
  }

  function scheduleHideHud() {
    clearHideTimer();
    if (!isPlaying || isHoveringHud || isSeeking) {
      showHud = true;
      return;
    }
    hideTimer = setTimeout(() => {
      if (isPlaying && !isHoveringHud && !isSeeking) {
        showHud = false;
      }
    }, 2800);
  }

  function handleCanvasMouseMove() {
    if (!showHud) showHud = true;
    scheduleHideHud();
  }

  function handleHudEnter() {
    isHoveringHud = true;
    showHud = true;
    clearHideTimer();
  }

  function handleHudLeave() {
    isHoveringHud = false;
    scheduleHideHud();
  }

  function togglePlay() {
    if (!videoEl) return;
    if (videoEl.paused) {
      videoEl.play().catch(() => {});
    } else {
      videoEl.pause();
    }
    showHud = true;
    scheduleHideHud();
  }

  function seekBy(deltaSec) {
    if (!videoEl) return;
    const next = Math.max(0, Math.min(duration || 0, (videoEl.currentTime || 0) + deltaSec));
    videoEl.currentTime = next;
    currentTime = next;
    showHud = true;
    scheduleHideHud();
  }

  function handleSeekInput(e) {
    const v = Number(e.target.value);
    if (videoEl) videoEl.currentTime = v;
    currentTime = v;
    showHud = true;
    clearHideTimer();
  }

  function handleVolumeInput(e) {
    const v = Number(e.target.value);
    volume = v;
    muted = v === 0;
    if (videoEl) {
      videoEl.volume = v;
      videoEl.muted = muted;
    }
    showHud = true;
    clearHideTimer();
  }

  function toggleMute() {
    muted = !muted;
    if (videoEl) videoEl.muted = muted;
    showHud = true;
    scheduleHideHud();
  }

  function cycleSpeed() {
    const idx = speeds.indexOf(speed);
    speed = speeds[(idx + 1) % speeds.length];
    if (videoEl) videoEl.playbackRate = speed;
    showHud = true;
    scheduleHideHud();
  }

  function cycleFit() {
    fitMode = fitMode === 'contain' ? 'cover' : fitMode === 'cover' ? 'fill' : 'contain';
    showHud = true;
    scheduleHideHud();
  }

  function toggleSubtitles() {
    showSubtitles = !showSubtitles;
    if (videoEl?.textTracks?.length) {
      for (let i = 0; i < videoEl.textTracks.length; i++) {
        videoEl.textTracks[i].mode = showSubtitles ? 'showing' : 'hidden';
      }
    }
    showHud = true;
    scheduleHideHud();
  }

  async function togglePip() {
    try {
      if (document.pictureInPictureElement) {
        await document.exitPictureInPicture();
      } else if (videoEl && document.pictureInPictureEnabled) {
        await videoEl.requestPictureInPicture();
      }
    } catch {}
  }

  async function toggleFullscreen() {
    try {
      if (document.fullscreenElement) {
        await document.exitFullscreen();
      } else if (containerEl) {
        await containerEl.requestFullscreen();
      }
    } catch {}
  }

  async function copyStreamLink() {
    try {
      await navigator.clipboard.writeText(fullStreamUrl(video.streamUrl));
      copiedToast = true;
      setTimeout(() => (copiedToast = false), 2200);
    } catch {}
  }

  function onKeyDown(e) {
    if (e.target.tagName === 'INPUT') return;
    if (e.key === 'Escape') {
      if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
      else onClose?.();
    } else if (e.key === ' ' || e.key.toLowerCase() === 'k') {
      e.preventDefault();
      togglePlay();
    } else if (e.key === 'ArrowLeft' || e.key.toLowerCase() === 'j') {
      e.preventDefault();
      seekBy(-10);
    } else if (e.key === 'ArrowRight' || e.key.toLowerCase() === 'l') {
      e.preventDefault();
      seekBy(10);
    } else if (e.key.toLowerCase() === 'f') {
      toggleFullscreen();
    } else if (e.key.toLowerCase() === 'm') {
      toggleMute();
    }
  }

  onMount(() => {
    window.addEventListener('keydown', onKeyDown);
    scheduleHideHud();
  });

  onDestroy(() => {
    clearHideTimer();
    window.removeEventListener('keydown', onKeyDown);
  });

  const fitLabel = $derived(fitMode === 'contain' ? 'Fit' : fitMode === 'cover' ? 'Fill' : 'Stretch');
  const resTag = $derived(resolutionBadge(video.width, video.height));
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="vp-backdrop"
  class:cursor-hidden={!showHud}
  bind:this={containerEl}
  onmousemove={handleCanvasMouseMove}
  ontouchstart={handleCanvasMouseMove}
>
  <!-- svelte-ignore a11y_media_has_caption -->
  <video
    bind:this={videoEl}
    class="vp-video"
    style="object-fit: {fitMode};"
    src={mediaUrl(video.streamUrl)}
    autoplay
    playsinline
    onclick={togglePlay}
    ondblclick={toggleFullscreen}
    onplay={() => {
      isPlaying = true;
      isBuffering = false;
      scheduleHideHud();
    }}
    onpause={() => {
      isPlaying = false;
      showHud = true;
      clearHideTimer();
    }}
    onwaiting={() => (isBuffering = true)}
    onplaying={() => (isBuffering = false)}
    onloadedmetadata={() => {
      duration = videoEl?.duration || (video.durationMs || 0) / 1000;
      if (videoEl?.textTracks?.length) {
        videoEl.textTracks[0].mode = showSubtitles ? 'showing' : 'hidden';
      }
    }}
    ontimeupdate={() => {
      if (!isSeeking) currentTime = videoEl?.currentTime || 0;
    }}
    onerror={() => {
      isBuffering = false;
      playbackError =
        'Browser cannot decode this codec natively. Use "Copy Stream URL" to open directly in VLC / MPV.';
    }}
  >
    {#if video.hasSubtitle && video.subtitleUrl}
      <track kind="subtitles" label="Subtitles" src={mediaUrl(video.subtitleUrl)} default />
    {/if}
  </video>

  {#if isBuffering && !playbackError}
    <div class="vp-loader">
      <div class="spinner"></div>
    </div>
  {/if}

  {#if playbackError}
    <div class="vp-error">
      <p>{playbackError}</p>
      <button class="vp-pill-btn primary" onclick={copyStreamLink}>
        {copiedToast ? 'Copied URL!' : 'Copy Stream URL for VLC / MPV'}
      </button>
    </div>
  {/if}

  <!-- Top HUD -->
  <div
    class="vp-top"
    class:hidden={!showHud}
    onmouseenter={handleHudEnter}
    onmouseleave={handleHudLeave}
  >
    <div class="vp-top-left">
      <button class="vp-icon-btn" onclick={onClose} title="Close (Esc)">
        <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="2.2">
          <path d="M19 12H5M12 19l-7-7 7-7" stroke-linecap="round" stroke-linejoin="round" />
        </svg>
      </button>
      <div class="vp-title-wrap">
        <div class="vp-title">{video.title}</div>
        <div class="vp-meta">
          <span>{video.folder}</span>
          {#if resTag}<span class="badge">{resTag}</span>{/if}
          {#if video.hasSubtitle}<span class="badge">CC</span>{/if}
        </div>
      </div>
    </div>

    <div class="vp-top-right">
      <button class="vp-pill-btn" onclick={copyStreamLink} title="Open in VLC / MPV">
        {copiedToast ? 'Copied!' : 'Copy Stream URL'}
      </button>
    </div>
  </div>

  <!-- Bottom HUD -->
  <div
    class="vp-bottom"
    class:hidden={!showHud}
    onmouseenter={handleHudEnter}
    onmouseleave={handleHudLeave}
  >
    <div class="vp-seek-row">
      <span class="tabular time-lbl">{formatTime(currentTime, true)}</span>
      <input
        class="jk-slider vp-seek"
        type="range"
        min="0"
        max={duration || 1}
        step="0.25"
        value={currentTime}
        style="--pct: {seekPct}%; --fill: #6366f1; --track-bg: rgba(255,255,255,0.24);"
        onpointerdown={() => {
          isSeeking = true;
          clearHideTimer();
        }}
        onpointerup={() => {
          isSeeking = false;
          scheduleHideHud();
        }}
        oninput={handleSeekInput}
      />
      <span class="tabular time-lbl">{formatTime(duration, true)}</span>
    </div>

    <div class="vp-ctrl-row">
      <div class="vp-ctrl-left">
        <button class="vp-icon-btn" onclick={() => seekBy(-10)} title="-10s (J)">-10s</button>
        <button class="vp-play-btn" onclick={togglePlay} title="Play/Pause (Space)">
          {#if isPlaying}
            <svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor">
              <rect x="6" y="4" width="4" height="16" rx="1.5" />
              <rect x="14" y="4" width="4" height="16" rx="1.5" />
            </svg>
          {:else}
            <svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor">
              <path d="M7 4.5v15l13-7.5z" />
            </svg>
          {/if}
        </button>
        <button class="vp-icon-btn" onclick={() => seekBy(10)} title="+10s (L)">+10s</button>

        <div class="vp-vol">
          <button class="vp-icon-btn" onclick={toggleMute} title="Mute (M)">
            {#if muted || volume === 0}
              <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M11 5L6 9H2v6h4l5 4V5zM23 9l-6 6M17 9l6 6" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
            {:else}
              <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M11 5L6 9H2v6h4l5 4V5zM15.5 8.5a5 5 0 010 7M19 5a10 10 0 010 14" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
            {/if}
          </button>
          <input
            class="jk-slider vol-slider"
            type="range"
            min="0"
            max="1"
            step="0.02"
            value={muted ? 0 : volume}
            style="--pct: {volPct}%; --fill: #6366f1; --track-bg: rgba(255,255,255,0.24);"
            oninput={handleVolumeInput}
          />
        </div>
      </div>

      <div class="vp-ctrl-right">
        <button class="vp-chip" onclick={cycleSpeed} title="Playback Speed">{speed}x</button>
        <button class="vp-chip" onclick={cycleFit} title="Aspect Ratio">{fitLabel}</button>
        {#if video.hasSubtitle}
          <button class="vp-chip" class:active={showSubtitles} onclick={toggleSubtitles} title="Subtitles">
            CC
          </button>
        {/if}
        <button class="vp-chip" onclick={togglePip} title="Picture in Picture">PiP</button>
        <button class="vp-icon-btn" onclick={toggleFullscreen} title="Fullscreen (F)">
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M8 3H5a2 2 0 00-2 2v3m18 0V5a2 2 0 00-2-2h-3m0 18h3a2 2 0 002-2v-3M3 16v3a2 2 0 002 2h3" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
        </button>
      </div>
    </div>
  </div>
</div>

<style>
  .vp-backdrop {
    position: fixed;
    inset: 0;
    z-index: 90;
    background: #000;
    color: #fff;
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .vp-backdrop.cursor-hidden {
    cursor: none;
  }
  .vp-video {
    width: 100%;
    height: 100%;
    background: #000;
  }
  .vp-loader {
    position: absolute;
    padding: 18px;
    border-radius: 20px;
    background: rgba(8, 9, 13, 0.74);
    border: 1.5px solid #6366f1;
  }
  .spinner {
    width: 34px;
    height: 34px;
    border: 3px solid rgba(99, 102, 241, 0.25);
    border-top-color: #818cf8;
    border-radius: 50%;
    animation: spin 0.8s linear infinite;
  }
  @keyframes spin { to { transform: rotate(360deg); } }

  .vp-error {
    position: absolute;
    max-width: 420px;
    padding: 24px;
    border-radius: 20px;
    background: rgba(17, 19, 27, 0.94);
    border: 1px solid rgba(244, 63, 94, 0.45);
    text-align: center;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }
  .vp-error p {
    font-size: 14px;
    color: #cbd5e1;
    line-height: 1.5;
  }
  .vp-top,
  .vp-bottom {
    position: absolute;
    left: 0;
    right: 0;
    padding: 18px 24px;
    transition: opacity 0.2s ease;
  }
  .vp-top {
    top: 0;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    background: linear-gradient(180deg, rgba(0, 0, 0, 0.82), rgba(0, 0, 0, 0.3), transparent);
  }
  .vp-bottom {
    bottom: 0;
    background: linear-gradient(0deg, rgba(0, 0, 0, 0.88), rgba(0, 0, 0, 0.42), transparent);
    display: flex;
    flex-direction: column;
    gap: 12px;
  }
  .hidden {
    opacity: 0;
    pointer-events: none;
  }
  .vp-top-left {
    display: flex;
    align-items: center;
    gap: 12px;
    min-width: 0;
  }
  .vp-title-wrap { min-width: 0; }
  .vp-title {
    font-size: 16px;
    font-weight: 600;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .vp-meta {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    color: #cbd5e1;
    margin-top: 2px;
  }
  .badge {
    padding: 1px 7px;
    border-radius: 6px;
    background: rgba(99, 102, 241, 0.3);
    color: #c7d2fe;
    font-size: 11px;
    font-weight: 600;
  }
  .vp-seek-row {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .vp-seek { flex: 1; }
  .time-lbl {
    font-size: 12.5px;
    color: rgba(255, 255, 255, 0.9);
    min-width: 46px;
  }
  .vp-ctrl-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
  }
  .vp-ctrl-left,
  .vp-ctrl-right {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .vp-play-btn {
    width: 44px;
    height: 44px;
    border-radius: 50%;
    background: #6366f1;
    color: #fff;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    transition: background-color 0.15s ease;
  }
  .vp-play-btn:hover { background: #4f46e5; }
  .vp-icon-btn {
    padding: 8px 10px;
    border-radius: 10px;
    color: #fff;
    font-size: 13px;
    font-weight: 600;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    transition: background-color 0.14s ease;
  }
  .vp-icon-btn:hover { background: rgba(255, 255, 255, 0.14); }
  .vp-vol {
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .vol-slider { width: 92px; }
  .vp-chip,
  .vp-pill-btn {
    padding: 6px 12px;
    border-radius: 10px;
    background: rgba(255, 255, 255, 0.12);
    border: 1px solid rgba(255, 255, 255, 0.14);
    font-size: 12.5px;
    font-weight: 600;
    color: #fff;
    transition: background-color 0.14s ease;
  }
  .vp-chip:hover,
  .vp-pill-btn:hover { background: rgba(255, 255, 255, 0.2); }
  .vp-chip.active,
  .vp-pill-btn.primary {
    background: #6366f1;
    border-color: #818cf8;
  }
  @media (max-width: 640px) {
    .vp-vol { display: none; }
    .vp-top, .vp-bottom { padding: 12px 14px; }
  }
</style>
