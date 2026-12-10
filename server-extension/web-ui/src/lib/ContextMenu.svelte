<script>
  import { onMount, onDestroy } from 'svelte';
  import MediaImage from './MediaImage.svelte';
  import Icon from './Icon.svelte';

  let {
    x = 0,
    y = 0,
    title = '',
    subtitle = '',
    artUrl = '',
    items = [],
    onClose
  } = $props();

  let menuEl = $state(null);
  let posX = $state(0);
  let posY = $state(0);

  $effect(() => {
    const pad = 12;
    const estW = 246;
    const estH = 74 + items.length * 42;
    const maxW = typeof window !== 'undefined' ? window.innerWidth : 1280;
    const maxH = typeof window !== 'undefined' ? window.innerHeight : 720;
    posX = Math.max(pad, Math.min(x, maxW - estW - pad));
    posY = Math.max(pad, Math.min(y, maxH - estH - pad));
  });

  function onKey(e) {
    if (e.key === 'Escape') onClose?.();
  }

  onMount(() => window.addEventListener('keydown', onKey));
  onDestroy(() => window.removeEventListener('keydown', onKey));
</script>

<!-- svelte-ignore a11y_click_events_have_key_events -->
<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="cm-backdrop"
  onclick={onClose}
  oncontextmenu={(e) => {
    e.preventDefault();
    onClose?.();
  }}
>
  <div
    class="cm-menu"
    bind:this={menuEl}
    style="left: {posX}px; top: {posY}px;"
    onclick={(e) => e.stopPropagation()}
  >
    {#if title}
      <div class="cm-header">
        {#if artUrl}
          <div class="cm-thumb"><MediaImage src={artUrl} alt="" /></div>
        {/if}
        <div class="cm-head-text">
          <div class="cm-title">{title}</div>
          {#if subtitle}<div class="cm-sub">{subtitle}</div>{/if}
        </div>
      </div>
      <div class="cm-divider"></div>
    {/if}

    <div class="cm-list">
      {#each items as item}
        <button
          class="cm-item"
          class:danger={item.danger}
          onclick={() => {
            item.action?.();
            onClose?.();
          }}
        >
          <span class="cm-ic">
            {#if item.iconName}
              <Icon name={item.iconName} size={15} />
            {:else}
              {item.icon || '•'}
            {/if}
          </span>
          <span>{item.label}</span>
        </button>
      {/each}
    </div>
  </div>
</div>

<style>
  .cm-backdrop {
    position: fixed;
    inset: 0;
    z-index: 120;
    background: transparent;
  }
  .cm-menu {
    position: fixed;
    width: 244px;
    padding: 8px;
    border-radius: 16px;
    background: var(--bg-player);
    border: 1px solid var(--border-strong);
    box-shadow: 0 20px 60px rgba(0, 0, 0, 0.58);
    backdrop-filter: blur(22px);
    animation: cmPop 0.14s cubic-bezier(0.22, 1, 0.36, 1) both;
  }
  @keyframes cmPop {
    from { opacity: 0; transform: scale(0.95); }
    to { opacity: 1; transform: scale(1); }
  }
  .cm-header {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 6px 8px 8px;
  }
  .cm-thumb {
    width: 38px;
    height: 38px;
    border-radius: 8px;
    overflow: hidden;
    flex-shrink: 0;
  }
  .cm-head-text { min-width: 0; flex: 1; }
  .cm-title {
    font-size: 13px;
    font-weight: 700;
    color: var(--text);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .cm-sub {
    font-size: 11.5px;
    color: var(--text-muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    margin-top: 1px;
  }
  .cm-divider {
    height: 1px;
    background: var(--border);
    margin: 2px 6px 6px;
  }
  .cm-list {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .cm-item {
    display: flex;
    align-items: center;
    gap: 11px;
    width: 100%;
    padding: 9px 10px;
    border-radius: 10px;
    font-size: 13.5px;
    font-weight: 500;
    color: var(--text);
    text-align: left;
    transition: background-color 0.12s ease;
  }
  .cm-item:hover { background: var(--bg-row-hover); }
  .cm-item.danger { color: #f43f5e; }
  .cm-ic {
    width: 18px;
    text-align: center;
    font-size: 15px;
    color: var(--text-muted);
    flex-shrink: 0;
  }
  .cm-item.danger .cm-ic { color: #f43f5e; }
</style>
