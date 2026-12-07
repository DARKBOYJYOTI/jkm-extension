<script>
  let {
    viewMode = 'grid',
    sortBy = 'name',
    sortAsc = true,
    scopeLabel = 'Folders',
    applyToFolderOnly = true,
    onApply,
    onClose
  } = $props();

  let draftView = $state('grid');
  let draftSort = $state('name');
  let draftAsc = $state(true);
  let draftScopeOnly = $state(true);

  $effect(() => {
    draftView = viewMode;
    draftSort = sortBy;
    draftAsc = sortAsc;
    draftScopeOnly = applyToFolderOnly;
  });

  function handleApply() {
    onApply?.({
      viewMode: draftView,
      sortBy: draftSort,
      sortAsc: draftAsc,
      applyToFolderOnly: draftScopeOnly
    });
  }
</script>

<!-- svelte-ignore a11y_click_events_have_key_events -->
<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="vs-backdrop" onclick={onClose}>
  <div class="vs-card" onclick={(e) => e.stopPropagation()}>
    <div class="vs-head">
      <div class="vs-head-left">
        <span class="vs-icon">
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M4 6h16M7 12h10M10 18h4" stroke-linecap="round" />
          </svg>
        </span>
        <h3>View &amp; Sort</h3>
      </div>
      <button class="vs-close" onclick={onClose} aria-label="Close">✕</button>
    </div>

    <div class="vs-label">VIEW MODE</div>
    <div class="vs-seg">
      <button class:active={draftView === 'list'} onclick={() => (draftView = 'list')}>
        <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01" stroke-linecap="round" />
        </svg>
        <span>List</span>
      </button>
      <button class:active={draftView === 'grid'} onclick={() => (draftView = 'grid')}>
        <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2">
          <rect x="3" y="3" width="7" height="7" rx="1.5" />
          <rect x="14" y="3" width="7" height="7" rx="1.5" />
          <rect x="3" y="14" width="7" height="7" rx="1.5" />
          <rect x="14" y="14" width="7" height="7" rx="1.5" />
        </svg>
        <span>Grid</span>
      </button>
    </div>

    <div class="vs-label">SORT BY</div>
    <div class="vs-radios">
      <button class="vs-radio" class:selected={draftSort === 'name'} onclick={() => (draftSort = 'name')}>
        <span class="r-dot"></span>
        <span>Name (Title)</span>
      </button>
      <button class="vs-radio" class:selected={draftSort === 'date'} onclick={() => (draftSort = 'date')}>
        <span class="r-dot"></span>
        <span>Date (Modified)</span>
      </button>
      <button class="vs-radio" class:selected={draftSort === 'size'} onclick={() => (draftSort = 'size')}>
        <span class="r-dot"></span>
        <span>File Size</span>
      </button>
    </div>

    <div class="vs-label">ORDER</div>
    <div class="vs-order-row">
      <button class:active={draftAsc} onclick={() => (draftAsc = true)}>↑ A to Z (Ascending)</button>
      <button class:active={!draftAsc} onclick={() => (draftAsc = false)}>↓ Z to A (Descending)</button>
    </div>

    <button class="vs-scope" onclick={() => (draftScopeOnly = !draftScopeOnly)}>
      <span class="vs-check" class:checked={draftScopeOnly}>{draftScopeOnly ? '✓' : ''}</span>
      <div>
        <div class="vs-scope-title">Apply to "{scopeLabel}" only</div>
        <div class="vs-scope-sub">Other folders will retain their own view settings</div>
      </div>
    </button>

    <div class="vs-actions">
      <button class="vs-cancel" onclick={onClose}>Cancel</button>
      <button class="vs-apply" onclick={handleApply}>Apply</button>
    </div>
  </div>
</div>

<style>
  .vs-backdrop {
    position: fixed;
    inset: 0;
    z-index: 85;
    background: rgba(0, 0, 0, 0.58);
    backdrop-filter: blur(6px);
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 16px;
  }
  .vs-card {
    width: 100%;
    max-width: 400px;
    padding: 20px;
    border-radius: 22px;
    background: var(--bg-player);
    border: 1px solid var(--border-strong);
    box-shadow: 0 24px 70px rgba(0, 0, 0, 0.55);
  }
  .vs-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 18px;
  }
  .vs-head-left {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  .vs-icon {
    width: 36px;
    height: 36px;
    border-radius: 50%;
    background: var(--video-soft);
    color: var(--video-bright);
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
  .vs-head h3 {
    font-size: 18px;
    font-weight: 700;
  }
  .vs-close {
    width: 32px;
    height: 32px;
    border-radius: 50%;
    color: var(--text-muted);
    font-size: 15px;
  }
  .vs-close:hover { background: var(--bg-input); color: var(--text); }

  .vs-label {
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.08em;
    color: var(--video-bright);
    margin: 14px 0 8px;
  }
  .vs-seg {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 8px;
  }
  .vs-seg button {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 8px;
    padding: 11px;
    border-radius: 12px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    color: var(--text-muted);
    font-size: 13.5px;
    font-weight: 600;
  }
  .vs-seg button.active {
    background: var(--video);
    border-color: var(--video);
    color: #fff;
  }

  .vs-radios {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .vs-radio {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 10px;
    border-radius: 10px;
    font-size: 14px;
    font-weight: 500;
    color: var(--text);
    text-align: left;
  }
  .vs-radio:hover { background: var(--bg-row-hover); }
  .r-dot {
    width: 18px;
    height: 18px;
    border-radius: 50%;
    border: 2px solid var(--text-dim);
    position: relative;
    flex-shrink: 0;
  }
  .vs-radio.selected .r-dot {
    border-color: var(--video);
  }
  .vs-radio.selected .r-dot::after {
    content: '';
    position: absolute;
    inset: 3px;
    border-radius: 50%;
    background: var(--video);
  }

  .vs-order-row {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 8px;
  }
  .vs-order-row button {
    padding: 10px 8px;
    border-radius: 11px;
    background: var(--bg-input);
    border: 1px solid var(--border);
    color: var(--text-muted);
    font-size: 12.5px;
    font-weight: 600;
  }
  .vs-order-row button.active {
    background: var(--video-soft);
    border-color: var(--video);
    color: var(--video-bright);
  }

  .vs-scope {
    margin-top: 16px;
    width: 100%;
    display: flex;
    align-items: flex-start;
    gap: 11px;
    text-align: left;
    padding: 8px 4px;
  }
  .vs-check {
    width: 20px;
    height: 20px;
    border-radius: 6px;
    border: 2px solid var(--text-dim);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: 12px;
    font-weight: 800;
    color: #fff;
    flex-shrink: 0;
    margin-top: 1px;
  }
  .vs-check.checked {
    background: var(--video);
    border-color: var(--video);
  }
  .vs-scope-title { font-size: 13.5px; font-weight: 600; }
  .vs-scope-sub { font-size: 11.5px; color: var(--text-muted); margin-top: 2px; }

  .vs-actions {
    margin-top: 18px;
    display: flex;
    justify-content: flex-end;
    gap: 10px;
  }
  .vs-cancel {
    padding: 9px 16px;
    border-radius: 10px;
    font-size: 13.5px;
    font-weight: 600;
    color: var(--text-muted);
  }
  .vs-cancel:hover { background: var(--bg-input); color: var(--text); }
  .vs-apply {
    padding: 9px 22px;
    border-radius: 10px;
    background: var(--video);
    color: #fff;
    font-size: 13.5px;
    font-weight: 700;
  }
</style>
