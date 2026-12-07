<script>
  import { onMount, onDestroy } from 'svelte';
  import { apiFetch, formatTime, fullStreamUrl, mediaUrl, resolutionBadge } from './api.js';

  let { video, onClose } = $props();

  let videoEl;
  let extAudioEl = $state(null);
  let containerEl;

  let isPlaying = $state(true);
  let currentTime = $state(0);
  let duration = $state(0);
  let volume = $state(1);
  let muted = $state(false);
  let speed = $state(1);
  let fitMode = $state('contain'); // 'contain' (Fit) | 'cover' (Fill)
  let showHud = $state(true);
  let isHoveringHud = $state(false);
  let isSeeking = $state(false);
  let closing = $state(false);

  // 0.5s debounced buffering spinner
  let isBuffering = $state(false);
  let bufferTimer = null;

  // Center play/pause & wheel volume feedback pills
  let centerIcon = $state(''); // '' | 'play' | 'pause'
  let centerIconKey = $state(0);
  let centerIconTimer = null;
  let volHudText = $state('');
  let volHudTimer = null;

  // Audio, Subtitle & Speed menus
  let audioTracks = $state([]);
  let subtitleTracks = $state([]);
  let activeAudioTrackIndex = $state(-1);
  let activeSubtitleId = $state('off');
  let activeMenu = $state(null); // null | 'audio' | 'sub' | 'speed'
  let useExternalAudio = $state(false);
  let isLiveAudioStream = $state(false);
  let extAudioBaseTime = $state(0);
  let extAudioUrl = $state('');
  let audioNotice = $state('');
  let loadingAudioTrack = $state(false);
  let liveReloadTimer = null;

  let copiedToast = $state(false);
  let playbackError = $state('');
  let hideTimer = null;

  const speeds = [0.5, 0.75, 1, 1.25, 1.5, 2];

  const seekPct = $derived(duration > 0 ? Math.min(100, Math.max(0, (currentTime / duration) * 100)) : 0);
  const volPct = $derived(muted ? 0 : Math.min(100, Math.max(0, volume * 100)));
  const fitLabel = $derived(fitMode === 'contain' ? 'Fit' : 'Fill');
  const resTag = $derived(resolutionBadge(video.width, video.height));
  const activeSubtitleTrack = $derived(
    subtitleTracks.find((s) => s.id === activeSubtitleId) || null
  );
  const activeAudioTrack = $derived(
    audioTracks.find((a) => a.index === activeAudioTrackIndex) || null
  );

  function triggerClose() {
    if (closing) return;
    closing = true;
    try {
      videoEl?.pause();
      extAudioEl?.pause();
    } catch {}
    setTimeout(() => onClose?.(), 150);
  }

  function flashCenterIcon(kind) {
    centerIcon = kind;
    centerIconKey += 1;
    if (centerIconTimer) clearTimeout(centerIconTimer);
    centerIconTimer = setTimeout(() => (centerIcon = ''), 520);
  }

  function flashVolumeHud(pct) {
    volHudText = muted || pct === 0 ? 'Muted' : `Volume ${Math.round(pct)}%`;
    if (volHudTimer) clearTimeout(volHudTimer);
    volHudTimer = setTimeout(() => (volHudText = ''), 950);
  }

  function startBufferDebounce() {
    if (bufferTimer) clearTimeout(bufferTimer);
    bufferTimer = setTimeout(() => {
      isBuffering = true;
    }, 500);
  }

  function clearBufferDebounce() {
    if (bufferTimer) {
      clearTimeout(bufferTimer);
      bufferTimer = null;
    }
    isBuffering = false;
  }

  function clearHideTimer() {
    if (hideTimer) {
      clearTimeout(hideTimer);
      hideTimer = null;
    }
  }

  function scheduleHideHud() {
    clearHideTimer();
    if (!isPlaying || isHoveringHud || isSeeking || activeMenu) {
      showHud = true;
      return;
    }
    hideTimer = setTimeout(() => {
      if (isPlaying && !isHoveringHud && !isSeeking && !activeMenu) {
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

  function handleWheel(e) {
    if (activeMenu) return;
    e.preventDefault();
    const delta = e.deltaY < 0 ? 0.05 : -0.05;
    const nextVol = Math.max(0, Math.min(1, (muted ? 0 : volume) + delta));
    volume = Number(nextVol.toFixed(2));
    muted = volume === 0;
    if (videoEl) {
      videoEl.volume = volume;
      videoEl.muted = useExternalAudio ? true : muted;
    }
    if (extAudioEl) {
      extAudioEl.volume = volume;
      extAudioEl.muted = muted;
    }
    flashVolumeHud(volume * 100);
    showHud = true;
    scheduleHideHud();
  }

  function reloadLiveAudioAt(startSec) {
    const tr = activeAudioTrack;
    if (!tr || !isLiveAudioStream) return;
    if (liveReloadTimer) clearTimeout(liveReloadTimer);
    liveReloadTimer = setTimeout(() => {
      const s = Math.max(0, Number(startSec) || 0);
      extAudioBaseTime = s;
      const sep = tr.streamUrl.includes('?') ? '&' : '?';
      extAudioUrl = mediaUrl(`${tr.streamUrl}${sep}start=${s.toFixed(2)}&_t=${Date.now()}`);
    }, 120);
  }

  function syncExtAudio(forceSeek = false) {
    if (!useExternalAudio || !extAudioEl || !videoEl) return;
    extAudioEl.volume = muted ? 0 : volume;
    extAudioEl.muted = muted;

    if (isLiveAudioStream) {
      if (forceSeek) {
        reloadLiveAudioAt(videoEl.currentTime || 0);
        return;
      }
      const videoPos = videoEl.currentTime || 0;
      const audioPos = extAudioBaseTime + (extAudioEl.currentTime || 0);
      const drift = videoPos - audioPos;
      if (Math.abs(drift) > 1.8) {
        reloadLiveAudioAt(videoPos);
        return;
      } else if (Math.abs(drift) > 0.22) {
        extAudioEl.playbackRate = Math.max(0.5, Math.min(2, speed * (drift > 0 ? 1.05 : 0.95)));
      } else {
        extAudioEl.playbackRate = speed;
      }
    } else {
      extAudioEl.playbackRate = speed;
      if (forceSeek || Math.abs((extAudioEl.currentTime || 0) - (videoEl.currentTime || 0)) > 0.28) {
        try {
          extAudioEl.currentTime = videoEl.currentTime || 0;
        } catch {}
      }
    }

    if (!videoEl.paused && extAudioEl.paused) {
      extAudioEl.play().catch(() => {});
    } else if (videoEl.paused && !extAudioEl.paused) {
      extAudioEl.pause();
    }
  }

  async function selectAudioTrack(track) {
    if (!track) return;
    activeAudioTrackIndex = track.index;
    activeMenu = null;
    audioNotice = '';

    if (track.order === 0 && track.browserSupported) {
      useExternalAudio = false;
      isLiveAudioStream = false;
      extAudioBaseTime = 0;
      extAudioUrl = '';
      if (extAudioEl) {
        extAudioEl.pause();
        extAudioEl.removeAttribute('src');
      }
      if (videoEl) {
        videoEl.muted = muted;
        videoEl.volume = volume;
      }
      return;
    }

    // Instant-start live FFmpeg streaming for E-AC3/AC3/DTS/Opus/FLAC (no full-file wait!)
    const startSec = Math.max(0, videoEl?.currentTime || 0);
    const liveStream = !track.browserSupported;
    isLiveAudioStream = liveStream;
    useExternalAudio = true;
    extAudioBaseTime = liveStream ? startSec : 0;
    loadingAudioTrack = false;
    if (videoEl) videoEl.muted = true;

    const sep = track.streamUrl.includes('?') ? '&' : '?';
    extAudioUrl = liveStream
      ? mediaUrl(`${track.streamUrl}${sep}start=${startSec.toFixed(2)}&_t=${Date.now()}`)
      : mediaUrl(track.streamUrl);

    setTimeout(() => {
      if (extAudioEl && videoEl && !videoEl.paused) {
        extAudioEl.volume = muted ? 0 : volume;
        extAudioEl.muted = muted;
        extAudioEl.playbackRate = speed;
        extAudioEl.play().catch(() => {});
      }
    }, 80);
  }

  function selectSubtitleTrack(subId) {
    activeSubtitleId = subId;
    activeMenu = null;
    setTimeout(() => {
      if (videoEl?.textTracks?.length) {
        for (let i = 0; i < videoEl.textTracks.length; i++) {
          videoEl.textTracks[i].mode = subId === 'off' ? 'disabled' : 'showing';
        }
      }
    }, 60);
    scheduleHideHud();
  }

  function selectSpeed(val) {
    speed = val;
    if (videoEl) videoEl.playbackRate = speed;
    if (extAudioEl) extAudioEl.playbackRate = speed;
    activeMenu = null;
    showHud = true;
    scheduleHideHud();
  }

  function handleVideoCanvasClick() {
    if (activeMenu) {
      activeMenu = null;
      scheduleHideHud();
      return;
    }
    togglePlay();
  }

  function togglePlay() {
    if (!videoEl) return;
    if (videoEl.paused) {
      videoEl.play().catch(() => {});
      if (useExternalAudio) extAudioEl?.play().catch(() => {});
      flashCenterIcon('play');
    } else {
      videoEl.pause();
      if (useExternalAudio) extAudioEl?.pause();
      flashCenterIcon('pause');
    }
    showHud = true;
    scheduleHideHud();
  }

  function seekBy(deltaSec) {
    if (!videoEl) return;
    startBufferDebounce();
    const next = Math.max(0, Math.min(duration || 0, (videoEl.currentTime || 0) + deltaSec));
    videoEl.currentTime = next;
    currentTime = next;
    syncExtAudio(true);
    showHud = true;
    scheduleHideHud();
  }

  function handleSeekInput(e) {
    const v = Number(e.target.value);
    if (videoEl) videoEl.currentTime = v;
    currentTime = v;
    syncExtAudio(true);
    showHud = true;
    clearHideTimer();
  }

  function handleVolumeInput(e) {
    const v = Number(e.target.value);
    volume = v;
    muted = v === 0;
    if (videoEl) {
      videoEl.volume = v;
      videoEl.muted = useExternalAudio ? true : muted;
    }
    if (extAudioEl) {
      extAudioEl.volume = v;
      extAudioEl.muted = muted;
    }
    showHud = true;
    clearHideTimer();
  }

  function toggleMute() {
    muted = !muted;
    if (videoEl) videoEl.muted = useExternalAudio ? true : muted;
    if (extAudioEl) extAudioEl.muted = muted;
    flashVolumeHud(muted ? 0 : volume * 100);
    showHud = true;
    scheduleHideHud();
  }

  function toggleFit() {
    fitMode = fitMode === 'contain' ? 'cover' : 'contain';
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

  function updateVideoMediaSession() {
    if (!('mediaSession' in navigator) || !video) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: video.title,
        artist: video.folder || 'JK Videos',
        album: 'JK Videos',
        artwork: video.thumbUrl
          ? [{ src: `${window.location.origin}${mediaUrl(video.thumbUrl)}`, sizes: '640x360', type: 'image/jpeg' }]
          : []
      });
      navigator.mediaSession.playbackState = isPlaying ? 'playing' : 'paused';
      navigator.mediaSession.setActionHandler('play', () => {
        videoEl?.play().catch(() => {});
        if (useExternalAudio) extAudioEl?.play().catch(() => {});
      });
      navigator.mediaSession.setActionHandler('pause', () => {
        videoEl?.pause();
        if (useExternalAudio) extAudioEl?.pause();
      });
      navigator.mediaSession.setActionHandler('seekbackward', () => seekBy(-10));
      navigator.mediaSession.setActionHandler('seekforward', () => seekBy(10));
      navigator.mediaSession.setActionHandler('previoustrack', null);
      navigator.mediaSession.setActionHandler('nexttrack', null);
    } catch {}
  }

  function onKeyDown(e) {
    if (e.target.tagName === 'INPUT') return;
    if (e.key === 'Escape') {
      if (activeMenu) activeMenu = null;
      else if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
      else triggerClose();
    } else if (e.key === ' ' || e.key.toLowerCase() === 'k') {
      e.preventDefault();
      togglePlay();
    } else if (e.key === 'ArrowLeft' || e.key.toLowerCase() === 'j') {
      e.preventDefault();
      seekBy(-10);
    } else if (e.key === 'ArrowRight' || e.key.toLowerCase() === 'l') {
      e.preventDefault();
      seekBy(10);
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      volume = Number(Math.min(1, (muted ? 0 : volume) + 0.05).toFixed(2));
      muted = false;
      if (videoEl) { videoEl.volume = volume; videoEl.muted = useExternalAudio; }
      if (extAudioEl) { extAudioEl.volume = volume; extAudioEl.muted = false; }
      flashVolumeHud(volume * 100);
    } else if (e.key === 'ArrowDown') {
      e.preventDefault();
      volume = Number(Math.max(0, volume - 0.05).toFixed(2));
      muted = volume === 0;
      if (videoEl) { videoEl.volume = volume; videoEl.muted = useExternalAudio || muted; }
      if (extAudioEl) { extAudioEl.volume = volume; extAudioEl.muted = muted; }
      flashVolumeHud(volume * 100);
    } else if (e.key.toLowerCase() === 'f') {
      toggleFullscreen();
    } else if (e.key.toLowerCase() === 'm') {
      toggleMute();
    }
  }

  onMount(async () => {
    window.addEventListener('keydown', onKeyDown);
    startBufferDebounce();
    scheduleHideHud();
    updateVideoMediaSession();

    try {
      const info = await apiFetch(`/api/v1/videos/${video.id}/tracks`);
      audioTracks = info.audioTracks || [];
      subtitleTracks = info.subtitleTracks || [];

      if (subtitleTracks.length > 0) {
        const extSub = subtitleTracks.find((s) => s.source === 'external');
        if (extSub) activeSubtitleId = extSub.id;
      }

      if (audioTracks.length > 0) {
        const primary = audioTracks[0];
        activeAudioTrackIndex = primary.index;
        if (!primary.browserSupported) {
          selectAudioTrack(primary);
        }
      }
    } catch {}
  });

  onDestroy(() => {
    clearHideTimer();
    clearBufferDebounce();
    if (centerIconTimer) clearTimeout(centerIconTimer);
    if (volHudTimer) clearTimeout(volHudTimer);
    window.removeEventListener('keydown', onKeyDown);
  });
</script>

<!-- Hidden synced external/converted audio track player -->
{#if useExternalAudio && extAudioUrl}
  <audio
    bind:this={extAudioEl}
    src={extAudioUrl}
    oncanplay={() => {
      if (extAudioEl && videoEl && !videoEl.paused) {
        extAudioEl.volume = muted ? 0 : volume;
        extAudioEl.muted = muted;
        extAudioEl.playbackRate = speed;
        extAudioEl.play().catch(() => {});
      }
      if (!isLiveAudioStream) syncExtAudio(true);
    }}
  ></audio>
{/if}

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="vp-backdrop"
  class:closing
  class:cursor-hidden={!showHud}
  bind:this={containerEl}
  onmousemove={handleCanvasMouseMove}
  ontouchstart={handleCanvasMouseMove}
  onwheel={handleWheel}
>
  <!-- svelte-ignore a11y_media_has_caption -->
  <video
    bind:this={videoEl}
    class="vp-video"
    style="object-fit: {fitMode};"
    src={mediaUrl(video.streamUrl)}
    autoplay
    playsinline
    muted={useExternalAudio ? true : muted}
    onclick={handleVideoCanvasClick}
    ondblclick={toggleFullscreen}
    onplay={() => {
      isPlaying = true;
      clearBufferDebounce();
      syncExtAudio(false);
      updateVideoMediaSession();
      scheduleHideHud();
    }}
    onpause={() => {
      isPlaying = false;
      clearBufferDebounce();
      if (useExternalAudio) extAudioEl?.pause();
      updateVideoMediaSession();
      showHud = true;
      clearHideTimer();
    }}
    onwaiting={startBufferDebounce}
    onseeking={startBufferDebounce}
    onplaying={() => {
      clearBufferDebounce();
      syncExtAudio(false);
    }}
    oncanplay={clearBufferDebounce}
    onloadedmetadata={() => {
      duration = videoEl?.duration || (video.durationMs || 0) / 1000;
      updateVideoMediaSession();
    }}
    ontimeupdate={() => {
      if (!isSeeking) currentTime = videoEl?.currentTime || 0;
      if (useExternalAudio) syncExtAudio(false);
    }}
    onerror={() => {
      clearBufferDebounce();
      playbackError =
        'Browser cannot decode this video codec natively. Use "Copy Stream URL" to open directly in VLC / MPV.';
    }}
  >
    {#if activeSubtitleTrack}
      {#key activeSubtitleTrack.id}
        <track
          kind="subtitles"
          label={activeSubtitleTrack.label}
          src={mediaUrl(activeSubtitleTrack.url)}
          default
        />
      {/key}
    {/if}
  </video>

  <!-- Center Play/Pause Visual Feedback Icon -->
  {#if centerIcon && !isBuffering && !playbackError}
    {#key centerIconKey}
      <div class="vp-center-pop">
        {#if centerIcon === 'play'}
          <svg viewBox="0 0 24 24" width="38" height="38" fill="currentColor">
            <path d="M7 4.5v15l13-7.5z" />
          </svg>
        {:else}
          <svg viewBox="0 0 24 24" width="38" height="38" fill="currentColor">
            <rect x="6" y="4" width="4.5" height="16" rx="1.5" />
            <rect x="13.5" y="4" width="4.5" height="16" rx="1.5" />
          </svg>
        {/if}
      </div>
    {/key}
  {/if}

  <!-- Wheel Volume HUD Pill -->
  {#if volHudText}
    <div class="vp-vol-pill">{volHudText}</div>
  {/if}

  {#if (isBuffering || loadingAudioTrack) && !playbackError}
    <div class="vp-loader">
      <div class="spinner"></div>
    </div>
  {/if}

  {#if audioNotice && !playbackError}
    <div class="vp-notice">
      <span>{audioNotice}</span>
      <button class="vp-notice-close" onclick={() => (audioNotice = '')}>✕</button>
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

  <!-- Top HUD (Stronger dark gradient for white scenes) -->
  <div
    class="vp-top"
    class:hidden={!showHud}
    onmouseenter={handleHudEnter}
    onmouseleave={handleHudLeave}
  >
    <div class="vp-top-left">
      <button class="vp-icon-btn" onclick={triggerClose} title="Close (Esc)" aria-label="Close video">
        <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="2.2">
          <path d="M19 12H5M12 19l-7-7 7-7" stroke-linecap="round" stroke-linejoin="round" />
        </svg>
      </button>
      <div class="vp-title-wrap">
        <div class="vp-title">{video.title}</div>
        <div class="vp-meta">
          <span>{video.folder}</span>
          {#if resTag}<span class="badge">{resTag}</span>{/if}
          {#if activeAudioTrack}<span class="badge">{activeAudioTrack.codec}</span>{/if}
          {#if activeSubtitleTrack}<span class="badge">CC</span>{/if}
        </div>
      </div>
    </div>

    <div class="vp-top-right">
      <button class="vp-pill-btn" onclick={copyStreamLink} title="Open in VLC / MPV">
        {copiedToast ? 'Copied!' : 'Copy Stream URL'}
      </button>
    </div>
  </div>

  <!-- Click-outside backdrop when any popover menu is open -->
  {#if activeMenu}
    <!-- svelte-ignore a11y_click_events_have_key_events -->
    <div class="vp-menu-scrim" onclick={() => { activeMenu = null; scheduleHideHud(); }}></div>
    <!-- svelte-ignore a11y_click_events_have_key_events -->
    <div
      class="vp-popover"
      onmouseenter={handleHudEnter}
      onmouseleave={handleHudLeave}
      onclick={(e) => e.stopPropagation()}
    >
      {#if activeMenu === 'audio'}
        <div class="vp-pop-title">Audio Language</div>
        {#if audioTracks.length}
          {#each audioTracks as tr (tr.index)}
            <button
              class="vp-pop-item"
              class:selected={activeAudioTrackIndex === tr.index}
              onclick={() => selectAudioTrack(tr)}
            >
              <span>{tr.label}</span>
              {#if activeAudioTrackIndex === tr.index}<em>✓</em>{/if}
            </button>
          {/each}
        {:else}
          <div class="vp-pop-empty">Default audio track</div>
        {/if}
      {:else if activeMenu === 'sub'}
        <div class="vp-pop-title">Subtitles</div>
        <button
          class="vp-pop-item"
          class:selected={activeSubtitleId === 'off'}
          onclick={() => selectSubtitleTrack('off')}
        >
          <span>Off</span>
          {#if activeSubtitleId === 'off'}<em>✓</em>{/if}
        </button>
        {#each subtitleTracks as sub (sub.id)}
          <button
            class="vp-pop-item"
            class:selected={activeSubtitleId === sub.id}
            onclick={() => selectSubtitleTrack(sub.id)}
          >
            <span>{sub.label}</span>
            {#if activeSubtitleId === sub.id}<em>✓</em>{/if}
          </button>
        {/each}
        {#if !subtitleTracks.length}
          <div class="vp-pop-empty">No external or embedded subtitles found</div>
        {/if}
      {:else if activeMenu === 'speed'}
        <div class="vp-pop-title">Playback Speed</div>
        {#each speeds as s}
          <button
            class="vp-pop-item"
            class:selected={speed === s}
            onclick={() => selectSpeed(s)}
          >
            <span>{s === 1 ? '1x (Normal)' : `${s}x`}</span>
            {#if speed === s}<em>✓</em>{/if}
          </button>
        {/each}
      {/if}
    </div>
  {/if}

  <!-- Bottom HUD (Stronger dark gradient for white scenes) -->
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
        style="--pct: {seekPct}%; --fill: #6366f1; --track-bg: rgba(255,255,255,0.28);"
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
            style="--pct: {volPct}%; --fill: #6366f1; --track-bg: rgba(255,255,255,0.28);"
            oninput={handleVolumeInput}
          />
        </div>
      </div>

      <div class="vp-ctrl-right">
        <button
          class="vp-chip"
          class:active={activeMenu === 'audio'}
          onclick={() => (activeMenu = activeMenu === 'audio' ? null : 'audio')}
          title="Audio Language"
        >
          Audio
        </button>
        <button
          class="vp-chip"
          class:active={activeSubtitleId !== 'off' || activeMenu === 'sub'}
          onclick={() => (activeMenu = activeMenu === 'sub' ? null : 'sub')}
          title="Subtitles"
        >
          CC
        </button>
        <button
          class="vp-chip"
          class:active={activeMenu === 'speed' || speed !== 1}
          onclick={() => (activeMenu = activeMenu === 'speed' ? null : 'speed')}
          title="Playback Speed"
        >
          {speed}x
        </button>
        <button class="vp-chip" onclick={toggleFit} title="Fit / Fill">{fitLabel}</button>
        <button class="vp-chip hide-sm" onclick={togglePip} title="Picture in Picture">PiP</button>
        <button class="vp-icon-btn" onclick={toggleFullscreen} title="Fullscreen (F)" aria-label="Fullscreen">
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
    animation: vpFadeIn 0.16s ease both;
  }
  .vp-backdrop.closing {
    animation: vpFadeOut 0.15s ease forwards;
    pointer-events: none;
  }
  @keyframes vpFadeIn { from { opacity: 0; } to { opacity: 1; } }
  @keyframes vpFadeOut { from { opacity: 1; } to { opacity: 0; } }

  .vp-backdrop.cursor-hidden {
    cursor: none;
  }
  .vp-video {
    width: 100%;
    height: 100%;
    background: #000;
  }

  .vp-center-pop {
    position: absolute;
    z-index: 6;
    width: 78px;
    height: 78px;
    border-radius: 50%;
    background: rgba(10, 12, 20, 0.72);
    border: 1.5px solid rgba(255, 255, 255, 0.22);
    display: flex;
    align-items: center;
    justify-content: center;
    color: #fff;
    pointer-events: none;
    animation: centerPop 0.52s cubic-bezier(0.22, 1, 0.36, 1) forwards;
  }
  @keyframes centerPop {
    0% { opacity: 0; transform: scale(0.72); }
    25% { opacity: 1; transform: scale(1.04); }
    70% { opacity: 1; transform: scale(1); }
    100% { opacity: 0; transform: scale(1.18); }
  }

  .vp-vol-pill {
    position: absolute;
    top: 84px;
    left: 50%;
    transform: translateX(-50%);
    z-index: 6;
    padding: 8px 16px;
    border-radius: 99px;
    background: rgba(10, 12, 20, 0.82);
    border: 1px solid rgba(255, 255, 255, 0.18);
    font-size: 13px;
    font-weight: 700;
    color: #fff;
    pointer-events: none;
  }

  .vp-loader {
    position: absolute;
    padding: 18px;
    border-radius: 20px;
    background: rgba(8, 9, 13, 0.74);
    border: 1.5px solid #6366f1;
    pointer-events: none;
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

  .vp-notice {
    position: absolute;
    top: 84px;
    left: 50%;
    transform: translateX(-50%);
    z-index: 5;
    max-width: 90%;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 16px;
    border-radius: 14px;
    background: rgba(15, 23, 42, 0.92);
    border: 1px solid rgba(129, 140, 248, 0.45);
    font-size: 13px;
    color: #e2e8f0;
  }
  .vp-notice-close {
    color: #94a3b8;
    font-size: 14px;
  }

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

  /* Stronger black gradients so HUD stays crisp even on bright/white videos */
  .vp-top,
  .vp-bottom {
    position: absolute;
    left: 0;
    right: 0;
    z-index: 7;
    transition: opacity 0.2s ease;
  }
  .vp-top {
    top: 0;
    padding: 20px 24px 44px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
    background: linear-gradient(180deg, rgba(0, 0, 0, 0.94) 0%, rgba(0, 0, 0, 0.62) 55%, transparent 100%);
  }
  .vp-bottom {
    bottom: 0;
    padding: 46px 24px 20px;
    background: linear-gradient(0deg, rgba(0, 0, 0, 0.96) 0%, rgba(0, 0, 0, 0.68) 58%, transparent 100%);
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
  .vp-title-wrap {
    min-width: 0;
  }
  .vp-title {
    font-size: 16px;
    font-weight: 700;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    text-shadow: 0 1px 4px rgba(0, 0, 0, 0.85);
  }
  .vp-meta {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 12px;
    color: #e2e8f0;
    margin-top: 2px;
    text-shadow: 0 1px 3px rgba(0, 0, 0, 0.85);
  }
  .badge {
    padding: 1px 6px;
    border-radius: 6px;
    background: rgba(99, 102, 241, 0.42);
    border: 1px solid rgba(129, 140, 248, 0.5);
    font-size: 10.5px;
    font-weight: 700;
  }
  .vp-pill-btn {
    padding: 8px 14px;
    border-radius: 12px;
    background: rgba(255, 255, 255, 0.14);
    border: 1px solid rgba(255, 255, 255, 0.18);
    color: #fff;
    font-size: 12.5px;
    font-weight: 600;
    white-space: nowrap;
  }
  .vp-pill-btn:hover { background: rgba(255, 255, 255, 0.22); }
  .vp-pill-btn.primary { background: #6366f1; border-color: #818cf8; }

  .vp-menu-scrim {
    position: absolute;
    inset: 0;
    z-index: 9;
    background: transparent;
  }
  .vp-popover {
    position: absolute;
    right: 24px;
    bottom: 98px;
    z-index: 10;
    width: min(290px, 86vw);
    max-height: 52vh;
    overflow-y: auto;
    padding: 10px;
    border-radius: 16px;
    background: rgba(15, 17, 26, 0.96);
    border: 1px solid rgba(255, 255, 255, 0.14);
    backdrop-filter: blur(20px);
    box-shadow: 0 20px 60px rgba(0, 0, 0, 0.65);
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .vp-pop-title {
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.08em;
    text-transform: uppercase;
    color: #94a3b8;
    padding: 4px 10px 6px;
  }
  .vp-pop-item {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    padding: 9px 11px;
    border-radius: 10px;
    font-size: 13px;
    color: #e2e8f0;
    text-align: left;
  }
  .vp-pop-item:hover { background: rgba(255, 255, 255, 0.08); }
  .vp-pop-item.selected { background: rgba(99, 102, 241, 0.28); color: #fff; font-weight: 600; }
  .vp-pop-item em { font-style: normal; color: #818cf8; font-weight: 700; }
  .vp-pop-empty { padding: 10px; font-size: 12.5px; color: #94a3b8; }

  .vp-seek-row {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-bottom: 12px;
  }
  .vp-seek { flex: 1; }
  .time-lbl { font-size: 12.5px; font-weight: 600; color: #f8fafc; min-width: 44px; text-align: center; text-shadow: 0 1px 3px rgba(0, 0, 0, 0.9); }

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
    gap: 8px;
  }
  .vp-icon-btn {
    padding: 8px 10px;
    border-radius: 10px;
    color: #fff;
    font-size: 13px;
    font-weight: 600;
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
  .vp-icon-btn:hover { background: rgba(255, 255, 255, 0.16); }
  .vp-play-btn {
    width: 44px;
    height: 44px;
    border-radius: 50%;
    background: #6366f1;
    color: #fff;
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
  .vp-vol {
    display: flex;
    align-items: center;
    gap: 6px;
  }
  .vol-slider { width: 88px; }
  .vp-chip {
    padding: 6px 11px;
    border-radius: 10px;
    background: rgba(255, 255, 255, 0.14);
    color: #f1f5f9;
    font-size: 12.5px;
    font-weight: 600;
  }
  .vp-chip:hover { background: rgba(255, 255, 255, 0.24); }
  .vp-chip.active { background: #6366f1; color: #fff; }

  @media (max-width: 680px) {
    .vp-top { padding: 14px 14px 36px; }
    .vp-bottom { padding: 36px 14px 14px; }
    .vp-vol, .hide-sm { display: none; }
    .vp-popover { right: 14px; bottom: 88px; }
  }
</style>
