<script>
  import { apiFetch, detectDeviceName, setStoredToken } from './api.js';

  let { onPaired } = $props();

  let password = $state('');
  let showPassword = $state(false);
  let deviceName = $state(detectDeviceName());
  let loading = $state(false);
  let errorMsg = $state('');
  let shaking = $state(false);

  function triggerShake(msg) {
    errorMsg = msg;
    shaking = false;
    requestAnimationFrame(() => {
      shaking = true;
      setTimeout(() => (shaking = false), 420);
    });
  }

  async function submitPassword(e) {
    e?.preventDefault();
    const cred = password.trim();
    if (loading || !cred) return;
    loading = true;
    errorMsg = '';
    try {
      const res = await apiFetch('/api/v1/auth/pair', {
        method: 'POST',
        body: JSON.stringify({ password: cred, deviceName })
      });
      if (res.ok && res.token) {
        setStoredToken(res.token);
        onPaired?.(res);
      } else {
        triggerShake(res.error || 'Invalid server password');
        password = '';
      }
    } catch (err) {
      triggerShake(err.message || 'Authentication failed');
      password = '';
    } finally {
      loading = false;
    }
  }
</script>

<div class="pair-wrap">
  <div class="pair-glow"></div>
  <div class="pair-card" class:shake={shaking}>
    <div class="brand-badge">
      <svg viewBox="0 0 64 64" width="44" height="44">
        <defs>
          <linearGradient id="jkGrad" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stop-color="#f43f5e" />
            <stop offset="100%" stop-color="#6366f1" />
          </linearGradient>
        </defs>
        <circle cx="32" cy="32" r="30" fill="url(#jkGrad)" />
        <path d="M25 20 L46 32 L25 44 Z" fill="#ffffff" />
      </svg>
    </div>

    <h1>JK Media Server</h1>
    <p class="subtitle">
      Enter your <strong>Server Password</strong> set in JK Media Player on your phone.
    </p>

    <form class="pass-form" onsubmit={submitPassword}>
      <div class="pass-box">
        <input
          type={showPassword ? 'text' : 'password'}
          placeholder="Enter server password"
          bind:value={password}
          disabled={loading}
          autocomplete="current-password"
        />
        <button
          type="button"
          class="eye-btn"
          onclick={() => (showPassword = !showPassword)}
          aria-label={showPassword ? 'Hide password' : 'Show password'}
        >
          {showPassword ? 'Hide' : 'Show'}
        </button>
      </div>

      {#if errorMsg}
        <div class="err-pill">{errorMsg}</div>
      {/if}

      <div class="device-row">
        <span class="dot"></span>
        <input
          class="device-input"
          type="text"
          bind:value={deviceName}
          maxlength="48"
          placeholder="Device name"
        />
      </div>

      <button class="pair-btn" type="submit" disabled={loading || !password.trim()}>
        {loading ? 'Unlocking…' : 'Unlock & Connect'}
      </button>
    </form>

    <p class="sec-note">
      Local Wi-Fi only (jkm.local:8080) • Rate-limited auth • Revocable anytime from your phone
    </p>
  </div>
</div>

<style>
  .pair-wrap {
    position: relative;
    height: 100%;
    width: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 20px;
    background: radial-gradient(circle at 20% 20%, rgba(244, 63, 94, 0.14), transparent 45%),
      radial-gradient(circle at 80% 80%, rgba(99, 102, 241, 0.18), transparent 48%),
      var(--bg);
  }
  .pair-glow {
    position: absolute;
    width: 420px;
    height: 420px;
    border-radius: 50%;
    background: radial-gradient(circle, rgba(99, 102, 241, 0.22), transparent 70%);
    filter: blur(50px);
    pointer-events: none;
  }
  .pair-card {
    position: relative;
    width: 100%;
    max-width: 420px;
    padding: 36px 30px 28px;
    border-radius: 28px;
    background: var(--bg-elev, rgba(17, 19, 27, 0.92));
    color: var(--text, #f8fafc);
    border: 1px solid var(--border-strong, rgba(255, 255, 255, 0.1));
    backdrop-filter: blur(24px);
    text-align: center;
    box-shadow: 0 28px 80px rgba(0, 0, 0, 0.55);
  }
  :global(html[data-theme='light']) .pair-card {
    background: rgba(255, 255, 255, 0.94);
    border: 1px solid rgba(15, 23, 42, 0.10);
    box-shadow: 0 24px 64px rgba(15, 23, 42, 0.12);
  }
  .brand-badge {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    width: 64px;
    height: 64px;
    border-radius: 20px;
    background: var(--bg-input, rgba(255, 255, 255, 0.04));
    border: 1px solid var(--border, rgba(255, 255, 255, 0.09));
    margin-bottom: 16px;
  }
  h1 {
    font-size: 24px;
    font-weight: 700;
    letter-spacing: -0.02em;
    margin-bottom: 8px;
    color: var(--text, #f8fafc);
  }
  .subtitle {
    color: var(--text-muted, #94a3b8);
    font-size: 14px;
    line-height: 1.5;
    margin-bottom: 24px;
  }
  .subtitle strong {
    color: var(--text, #f8fafc);
    font-weight: 600;
  }
  .pass-form {
    display: flex;
    flex-direction: column;
  }
  .pass-box {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 4px 12px 4px 16px;
    border-radius: 14px;
    border: 1.5px solid var(--border-strong, rgba(255, 255, 255, 0.14));
    background: var(--bg-input, rgba(255, 255, 255, 0.05));
    margin-bottom: 14px;
  }
  .pass-box:focus-within {
    border-color: #818cf8;
    background: rgba(99, 102, 241, 0.10);
  }
  .pass-box input {
    flex: 1;
    height: 44px;
    background: transparent;
    border: none;
    outline: none;
    color: var(--text, #fff);
    font-size: 15px;
  }
  .pass-box input::placeholder {
    color: var(--text-dim, #64748b);
  }
  .eye-btn {
    padding: 6px 10px;
    border-radius: 8px;
    font-size: 12px;
    font-weight: 600;
    color: var(--text-muted, #94a3b8);
  }
  .eye-btn:hover {
    color: var(--text, #fff);
    background: var(--bg-row-hover, rgba(255, 255, 255, 0.08));
  }
  .err-pill {
    margin-bottom: 14px;
    padding: 9px 14px;
    border-radius: 12px;
    background: rgba(244, 63, 94, 0.14);
    border: 1px solid rgba(244, 63, 94, 0.35);
    color: var(--music, #fda4af);
    font-size: 13px;
  }
  .device-row {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 14px;
    border-radius: 12px;
    background: var(--bg-input, rgba(255, 255, 255, 0.04));
    border: 1px solid var(--border, rgba(255, 255, 255, 0.08));
    margin-bottom: 18px;
  }
  .dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: #22c55e;
    flex-shrink: 0;
  }
  .device-input {
    width: 100%;
    background: transparent;
    border: none;
    outline: none;
    color: var(--text, #cbd5e1);
    font-size: 13.5px;
  }
  .pair-btn {
    width: 100%;
    height: 48px;
    border-radius: 14px;
    background: linear-gradient(135deg, #f43f5e, #6366f1);
    color: #fff;
    font-size: 15px;
    font-weight: 600;
    transition: opacity 0.15s ease;
  }
  .pair-btn:disabled {
    opacity: 0.48;
    cursor: not-allowed;
  }
  .sec-note {
    margin-top: 18px;
    font-size: 11.5px;
    color: var(--text-dim, #64748b);
    line-height: 1.5;
  }
  .shake {
    animation: shakeX 0.4s ease;
  }
  @keyframes shakeX {
    0%, 100% { transform: translateX(0); }
    20% { transform: translateX(-8px); }
    40% { transform: translateX(8px); }
    60% { transform: translateX(-6px); }
    80% { transform: translateX(6px); }
  }
</style>
