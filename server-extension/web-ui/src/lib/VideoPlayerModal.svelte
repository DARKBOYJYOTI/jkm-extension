<script>
  import { onMount, onDestroy } from 'svelte';
  import { apiFetch, formatTime, fullStreamUrl, mediaUrl, resolutionBadge } from './api.js';

  let { video, onClose, onProgress } = $props();

  let videoEl;
  let containerEl;

  let isPlaying = $state(true);
  let currentTime = $state(0);
  let duration = $state(0);
  let lastSavedPosMs = -1;
  let lastSaveAtMs = 0;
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

  // Audio, Subtitle & Speed menus + Single-Stream Live fMP4 Remux
  let audioTracks = $state([]);
  let subtitleTracks = $state([]);
  let activeAudioTrackIndex = $state(-1);
  let activeSubtitleId = $state('off');
  let activeMenu = $state(null); // null | 'audio' | 'sub' | 'speed'
  let isRemuxMode = $state(false);
  let remuxBaseTime = $state(0);
  let remuxUrl = $state('');
  let tracksReady = $state(false);
  let pendingDirectSeek = null;
  let remuxSeekTimer = null;
  let audioNotice = $state('');

  let copiedToast = $state(false);
  let playbackError = $state('');
  let hideTimer = null;

  const speeds = [0.5, 0.75, 1, 1.25, 1.5, 2];

  const effectiveVideoSrc = $derived(
    !tracksReady ? '' : (isRemuxMode && remuxUrl ? remuxUrl : mediaUrl(video.streamUrl))
  );
  const totalDuration = $derived(
    isRemuxMode
      ? ((video.durationMs || 0) / 1000 || duration || 0)
      : (duration || (video.durationMs || 0) / 1000)
  );
  const seekPct = $derived(
    totalDuration > 0 ? Math.min(100, Math.max(0, (currentTime / totalDuration) * 100)) : 0
  );
  const volPct = $derived(muted ? 0 : Math.min(100, Math.max(0, volume * 100)));
  const fitLabel = $derived(fitMode === 'contain' ? 'Fit' : 'Fill');
  const resTag = $derived(resolutionBadge(video.width, video.height));
  const activeSubtitleTrack = $derived(
    subtitleTracks.find((s) => s.id === activeSubtitleId) || null
  );
  const activeAudioTrack = $derived(
    audioTracks.find((a) => a.index === activeAudioTrackIndex) || null
  );

  function pushVideoProgress(force = false, overridePosMs = null) {
    if (!video?.id) return;
    const durMs = Math.round((totalDuration || 0) * 1000) || Number(video.durationMs || 0);
    let posMs = overridePosMs != null ? Math.max(0, Math.round(overridePosMs)) : Math.max(0, Math.round((currentTime || 0) * 1000));
    if (durMs > 0 && posMs >= durMs - 5000) {
      posMs = 0;
    }
    const now = Date.now();
    if (!force) {
      if (now - lastSaveAtMs < 5000) return;
      if (Math.abs(posMs - lastSavedPosMs) < 1500) return;
    } else if (posMs === lastSavedPosMs && overridePosMs == null) {
      return;
    }
    lastSaveAtMs = now;
    lastSavedPosMs = posMs;
    onProgress?.(video.id, posMs);
    apiFetch('/api/v1/sync/video-progress', {
      method: 'POST',
      body: JSON.stringify({
        videoId: Number(video.id),
        positionMs: posMs,
        durationMs: durMs
      })
    }).catch(() => {});
  }

  function triggerClose() {
    if (closing) return;
    closing = true;
    pushVideoProgress(true);
    try {
      videoEl?.pause();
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
      videoEl.muted = muted;
    }
    flashVolumeHud(volume * 100);
    showHud = true;
    scheduleHideHud();
  }

  function switchToRemux(audioIndex, startSec = 0) {
    if (remuxSeekTimer) {
      clearTimeout(remuxSeekTimer);
      remuxSeekTimer = null;
    }
    const maxDur = totalDuration > 0 ? totalDuration : Infinity;
    const s = Math.max(0, Math.min(maxDur, Number(startSec) || 0));
    isRemuxMode = true;
    remuxBaseTime = s;
    currentTime = s;
    playbackError = '';
    startBufferDebounce();
    remuxUrl = mediaUrl(
      `/api/v1/stream/video/${video.id}/remux?audio=${audioIndex}&start=${s.toFixed(2)}&_t=${Date.now()}`
    );
  }

  async function selectAudioTrack(track) {
    if (!track) return;
    const resumeAt = currentTime || 0;
    activeAudioTrackIndex = track.index;
    activeMenu = null;
    audioNotice = '';

    if (track.order === 0 && track.browserSupported) {
      if (isRemuxMode) {
        isRemuxMode = false;
        remuxBaseTime = 0;
        remuxUrl = '';
        pendingDirectSeek = resumeAt;
        startBufferDebounce();
      }
      if (videoEl) {
        videoEl.muted = muted;
        videoEl.volume = volume;
      }
      return;
    }

    // Single-stream live fragmented MP4 remux (-c:v copy -c:a aac)
    // Solves E-AC3/AC3/DTS/TrueHD & dual-audio with 100% lip-sync and zero autoplay blocking
    switchToRemux(track.index, resumeAt);
  }

  let subtitleCues = $state([]);
  let subtitleLoading = $state(false);
  let subFetchController = null;

  const activeSubtitleLines = $derived.by(() => {
    if (activeSubtitleId === 'off' || !subtitleCues.length) return [];
    const t = currentTime;
    const out = [];
    for (let i = 0; i < subtitleCues.length; i++) {
      const c = subtitleCues[i];
      if (t >= c.start && t <= c.end) out.push(c.text);
    }
    return out;
  });

  function parseVttTime(str) {
    const clean = str.trim().replace(',', '.');
    const parts = clean.split(':');
    if (parts.length === 3) {
      return Number(parts[0]) * 3600 + Number(parts[1]) * 60 + Number(parts[2]);
    }
    if (parts.length === 2) {
      return Number(parts[0]) * 60 + Number(parts[1]);
    }
    return NaN;
  }

  function parseWebVtt(raw) {
    if (!raw || typeof raw !== 'string') return [];
    const text = raw.replace(/\uFEFF/g, '').replace(/\r\n/g, '\n').replace(/\r/g, '\n');
    const blocks = text.split(/\n{2,}/);
    const cues = [];
    for (const block of blocks) {
      const lines = block.split('\n').map((l) => l.trimEnd()).filter((l) => l.length > 0);
      if (!lines.length) continue;
      if (lines[0].startsWith('WEBVTT') || lines[0].startsWith('NOTE') || lines[0].startsWith('STYLE')) continue;
      const arrowIdx = lines.findIndex((l) => l.includes('-->'));
      if (arrowIdx < 0) continue;
      const timing = lines[arrowIdx].split('-->');
      if (timing.length < 2) continue;
      const start = parseVttTime(timing[0]);
      const end = parseVttTime(timing[1].trim().split(/\s+/)[0]);
      if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) continue;
      const cueText = lines
        .slice(arrowIdx + 1)
        .join('\n')
        .replace(/<[^>]+>/g, '')
        .replace(/\{\\[^}]+\}/g, '')
        .trim();
      if (cueText) cues.push({ start, end, text: cueText });
    }
    return cues;
  }

  async function loadSubtitleCues(track) {
    if (subFetchController) {
      try { subFetchController.abort(); } catch {}
      subFetchController = null;
    }
    if (!track || !track.url) {
      subtitleCues = [];
      subtitleLoading = false;
      return;
    }
    const ctrl = new AbortController();
    subFetchController = ctrl;
    subtitleLoading = true;
    subtitleCues = [];
    try {
      const res = await fetch(mediaUrl(track.url), {
        credentials: 'same-origin',
        signal: ctrl.signal
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const raw = await res.text();
      if (subFetchController === ctrl) {
        subtitleCues = parseWebVtt(raw);
      }
    } catch (e) {
      if (e?.name !== 'AbortError' && subFetchController === ctrl) {
        subtitleCues = [];
      }
    } finally {
      if (subFetchController === ctrl) {
        subtitleLoading = false;
      }
    }
  }

  function selectSubtitleTrack(subId) {
    activeSubtitleId = subId;
    activeMenu = null;
    if (subId === 'off') {
      loadSubtitleCues(null);
    } else {
      const tr = subtitleTracks.find((s) => s.id === subId) || null;
      loadSubtitleCues(tr);
    }
    scheduleHideHud();
  }

  function selectSpeed(val) {
    speed = val;
    if (videoEl) videoEl.playbackRate = speed;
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
      flashCenterIcon('play');
    } else {
      videoEl.pause();
      flashCenterIcon('pause');
    }
    showHud = true;
    scheduleHideHud();
  }

  function seekBy(deltaSec) {
    if (!videoEl) return;
    const maxDur = totalDuration || 0;
    const next = Math.max(0, Math.min(maxDur, currentTime + deltaSec));
    currentTime = next;
    if (isRemuxMode) {
      switchToRemux(activeAudioTrackIndex, next);
    } else {
      startBufferDebounce();
      videoEl.currentTime = next;
    }
    showHud = true;
    scheduleHideHud();
  }

  function handleSeekInput(e) {
    const v = Number(e.target.value);
    currentTime = v;
    if (isRemuxMode) {
      if (remuxSeekTimer) clearTimeout(remuxSeekTimer);
      remuxSeekTimer = setTimeout(() => {
        switchToRemux(activeAudioTrackIndex, v);
      }, 180);
    } else if (videoEl) {
      videoEl.currentTime = v;
    }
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
      });
      navigator.mediaSession.setActionHandler('pause', () => {
        videoEl?.pause();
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
      if (videoEl) { videoEl.volume = volume; videoEl.muted = false; }
      flashVolumeHud(volume * 100);
    } else if (e.key === 'ArrowDown') {
      e.preventDefault();
      volume = Number(Math.max(0, volume - 0.05).toFixed(2));
      muted = volume === 0;
      if (videoEl) { videoEl.volume = volume; videoEl.muted = muted; }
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

    const savedMs = Number(video?.resumePositionMs || 0);
    const totalMs = Number(video?.durationMs || 0);
    const initialResumeSec =
      savedMs > 2000 && (totalMs <= 0 || savedMs < totalMs - 5000) ? savedMs / 1000 : 0;
    if (initialResumeSec > 0) {
      currentTime = initialResumeSec;
      lastSavedPosMs = Math.round(savedMs);
    }

    try {
      const info = await apiFetch(`/api/v1/videos/${video.id}/tracks`);
      audioTracks = info.audioTracks || [];
      subtitleTracks = info.subtitleTracks || [];

      if (subtitleTracks.length > 0) {
        const extSub = subtitleTracks.find((s) => s.source === 'external');
        if (extSub) {
          activeSubtitleId = extSub.id;
          loadSubtitleCues(extSub);
        }
      }

      if (audioTracks.length > 0) {
        const primary = audioTracks[0];
        activeAudioTrackIndex = primary.index;
        if (!primary.browserSupported) {
          switchToRemux(primary.index, initialResumeSec);
        } else if (initialResumeSec > 0) {
          pendingDirectSeek = initialResumeSec;
        }
      } else if (initialResumeSec > 0) {
        pendingDirectSeek = initialResumeSec;
      }
    } catch {
      // Fallback to direct stream
      if (initialResumeSec > 0) {
        pendingDirectSeek = initialResumeSec;
      }
    } finally {
      tracksReady = true;
    }
  });

  onDestroy(() => {
    pushVideoProgress(true);
    if (subFetchController) {
      try { subFetchController.abort(); } catch {}
      subFetchController = null;
    }
    clearHideTimer();
    clearBufferDebounce();
    if (remuxSeekTimer) clearTimeout(remuxSeekTimer);
    if (centerIconTimer) clearTimeout(centerIconTimer);
    if (volHudTimer) clearTimeout(volHudTimer);
    window.removeEventListener('keydown', onKeyDown);
  });
</script>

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
    src={effectiveVideoSrc || undefined}
    autoplay
    playsinline
    muted={muted}
    onclick={handleVideoCanvasClick}
    ondblclick={toggleFullscreen}
    onplay={() => {
      isPlaying = true;
      clearBufferDebounce();
      updateVideoMediaSession();
      scheduleHideHud();
    }}
    onpause={() => {
      isPlaying = false;
      clearBufferDebounce();
      updateVideoMediaSession();
      pushVideoProgress(true);
      showHud = true;
      clearHideTimer();
    }}
    onended={() => {
      isPlaying = false;
      clearBufferDebounce();
      pushVideoProgress(true, 0);
      showHud = true;
      clearHideTimer();
    }}
    onwaiting={startBufferDebounce}
    onseeking={startBufferDebounce}
    onplaying={clearBufferDebounce}
    oncanplay={() => {
      clearBufferDebounce();
      if (isPlaying && videoEl?.paused) {
        videoEl.play().catch(() => {});
      }
    }}
    onloadedmetadata={() => {
      if (!isRemuxMode) {
        duration = videoEl?.duration || (video.durationMs || 0) / 1000;
        if (pendingDirectSeek != null && videoEl) {
          try {
            videoEl.currentTime = pendingDirectSeek;
          } catch {}
          pendingDirectSeek = null;
        }
      } else if (!duration && video.durationMs) {
        duration = video.durationMs / 1000;
      }
      if (videoEl) {
        videoEl.volume = volume;
        videoEl.muted = muted;
        videoEl.playbackRate = speed;
      }
      updateVideoMediaSession();
    }}
    ontimeupdate={() => {
      if (!isSeeking) {
        currentTime = isRemuxMode
          ? remuxBaseTime + (videoEl?.currentTime || 0)
          : (videoEl?.currentTime || 0);
        if (currentTime > 1) {
          pushVideoProgress(false);
        }
      }
    }}
    onerror={() => {
      clearBufferDebounce();
      playbackError =
        'Browser cannot decode this video codec natively. Use "Copy Stream URL" to open directly in VLC / MPV.';
    }}
  ></video>

  <!-- Custom Cinema Subtitle Overlay (works identically in Direct & Live fMP4 Remux modes!) -->
  {#if activeSubtitleId !== 'off' && activeSubtitleLines.length > 0}
    <div class="vp-sub-overlay" class:hud-open={showHud} aria-live="polite">
      {#each activeSubtitleLines as line, idx (idx)}
        <div class="vp-sub-line">{line}</div>
      {/each}
    </div>
  {/if}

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

  {#if isBuffering && !playbackError}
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
        max={totalDuration || 1}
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
      <span class="tabular time-lbl">{formatTime(totalDuration, true)}</span>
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

  .vp-sub-overlay {
    position: absolute;
    left: 50%;
    bottom: 34px;
    transform: translateX(-50%);
    z-index: 6;
    max-width: min(86vw, 860px);
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 4px;
    pointer-events: none;
    text-align: center;
    transition: bottom 0.2s ease;
  }
  .vp-sub-overlay.hud-open {
    bottom: 112px;
  }
  .vp-sub-line {
    padding: 5px 14px;
    border-radius: 7px;
    background: rgba(0, 0, 0, 0.74);
    color: #fff;
    font-size: clamp(15px, 2.2vw, 22px);
    font-weight: 600;
    line-height: 1.38;
    white-space: pre-line;
    text-shadow: 0 1px 4px rgba(0, 0, 0, 0.9);
  }

  @media (max-width: 680px) {
    .vp-top { padding: 14px 14px 36px; }
    .vp-bottom { padding: 36px 14px 14px; }
    .vp-vol, .hide-sm { display: none; }
    .vp-popover { right: 14px; bottom: 88px; }
    .vp-sub-overlay.hud-open { bottom: 96px; }
  }
</style>
