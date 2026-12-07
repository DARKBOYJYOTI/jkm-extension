<script>
  import MediaImage from './MediaImage.svelte';

  let {
    title = 'Details',
    heading = '',
    subheading = '',
    artUrl = '',
    rows = [],
    onClose
  } = $props();
</script>

<!-- svelte-ignore a11y_click_events_have_key_events -->
<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="dt-backdrop" onclick={onClose}>
  <div class="dt-card" onclick={(e) => e.stopPropagation()}>
    <div class="dt-head">
      <h3>{title}</h3>
      <button class="dt-close" onclick={onClose} aria-label="Close">✕</button>
    </div>

    {#if heading}
      <div class="dt-hero">
        {#if artUrl}
          <div class="dt-art"><MediaImage src={artUrl} alt="" /></div>
        {/if}
        <div class="dt-hero-text">
          <div class="dt-heading">{heading}</div>
          {#if subheading}<div class="dt-sub">{subheading}</div>{/if}
        </div>
      </div>
    {/if}

    <div class="dt-rows">
      {#each rows as r}
        <div class="dt-row">
          <span class="dt-k">{r.label}</span>
          <span class="dt-v">{r.value}</span>
        </div>
      {/each}
    </div>

    <div class="dt-foot">
      <button class="dt-ok" onclick={onClose}>Close</button>
    </div>
  </div>
</div>

<style>
  .dt-backdrop {
    position: fixed;
    inset: 0;
    z-index: 125;
    background: rgba(0, 0, 0, 0.58);
    backdrop-filter: blur(6px);
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 16px;
  }
  .dt-card {
    width: 100%;
    max-width: 420px;
    padding: 20px;
    border-radius: 22px;
    background: var(--bg-player);
    border: 1px solid var(--border-strong);
    box-shadow: 0 24px 70px rgba(0, 0, 0, 0.6);
  }
  .dt-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 14px;
  }
  .dt-head h3 { font-size: 17px; font-weight: 700; }
  .dt-close {
    width: 32px; height: 32px; border-radius: 50%; color: var(--text-muted); font-size: 14px;
  }
  .dt-close:hover { background: var(--bg-input); color: var(--text); }
  .dt-hero {
    display: flex; align-items: center; gap: 12px;
    padding: 10px 12px; border-radius: 14px; background: var(--bg-input); margin-bottom: 14px;
  }
  .dt-art { width: 52px; height: 52px; border-radius: 10px; overflow: hidden; flex-shrink: 0; }
  .dt-hero-text { min-width: 0; flex: 1; }
  .dt-heading { font-size: 14.5px; font-weight: 700; word-break: break-word; }
  .dt-sub { font-size: 12.5px; color: var(--text-muted); margin-top: 2px; }
  .dt-rows { display: flex; flex-direction: column; gap: 8px; }
  .dt-row {
    display: flex; justify-content: space-between; gap: 14px;
    padding: 8px 4px; border-bottom: 1px solid var(--border); font-size: 13px;
  }
  .dt-row:last-child { border-bottom: none; }
  .dt-k { color: var(--text-muted); flex-shrink: 0; }
  .dt-v { color: var(--text); font-weight: 600; text-align: right; word-break: break-word; }
  .dt-foot { margin-top: 16px; display: flex; justify-content: flex-end; }
  .dt-ok {
    padding: 9px 20px; border-radius: 11px; background: var(--bg-input);
    border: 1px solid var(--border); font-size: 13px; font-weight: 600; color: var(--text);
  }
  .dt-ok:hover { background: var(--bg-card-hover); }
</style>
