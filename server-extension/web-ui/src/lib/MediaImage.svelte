<script>
  let { src = '', alt = '', fallback = '♪', round = false } = $props();

  let loaded = $state(false);
  let failed = $state(false);

  $effect(() => {
    src;
    loaded = false;
    failed = !src;
  });
</script>

<div class="mi-box" class:round>
  {#if !loaded && !failed}
    <div class="mi-skeleton"></div>
  {/if}
  {#if src && !failed}
    <img
      {src}
      {alt}
      loading="lazy"
      class:visible={loaded}
      onload={() => (loaded = true)}
      onerror={() => {
        failed = true;
        loaded = false;
      }}
    />
  {/if}
  {#if failed}
    <span class="mi-fallback">{fallback}</span>
  {/if}
</div>

<style>
  .mi-box {
    position: relative;
    width: 100%;
    height: 100%;
    overflow: hidden;
    background: var(--bg-input);
    display: flex;
    align-items: center;
    justify-content: center;
  }
  .mi-box.round {
    border-radius: 50%;
  }
  .mi-skeleton {
    position: absolute;
    inset: 0;
    background: linear-gradient(
      110deg,
      rgba(148, 163, 184, 0.08) 25%,
      rgba(148, 163, 184, 0.2) 50%,
      rgba(148, 163, 184, 0.08) 75%
    );
    background-size: 220% 100%;
    animation: miShimmer 1.3s ease-in-out infinite;
  }
  @keyframes miShimmer {
    0% { background-position: 100% 0; }
    100% { background-position: -100% 0; }
  }
  img {
    position: relative;
    z-index: 1;
    width: 100%;
    height: 100%;
    object-fit: cover;
    opacity: 0;
    transition: opacity 0.22s ease, transform 0.3s cubic-bezier(0.22, 1, 0.36, 1);
  }
  img.visible {
    opacity: 1;
  }
  .mi-fallback {
    position: relative;
    z-index: 1;
    font-size: 26px;
    color: var(--text-dim);
    user-select: none;
  }
</style>
