<script>
  import { onMount } from 'svelte';
  import { apiFetch, detectDeviceName, setStoredToken } from './api.js';

  let { onPaired } = $props();

  let authMode = $state('pin'); // 'password' | 'pin'
  let password = $state('');
  let showPassword = $state(false);
  let digits = $state(['', '', '', '', '', '']);
  let inputs = [];
  let deviceName = $state(detectDeviceName());
  let loading = $state(false);
  let errorMsg = $state('');
  let shaking = $state(false);

  onMount(async () => {
    try {
      const h = await apiFetch('/api/v1/health');
      if (h.authMode === 'password') authMode = 'password';
    } catch {}
  });

  function triggerShake(msg) {
    errorMsg = msg;
    shaking = false;
    requestAnimationFrame(() => {
      shaking = true;
      setTimeout(() => (shaking = false), 420);
    });
  }

  async function submitCredential(cred) {
    if (loading || !cred) return;
    loading = true;
    errorMsg = '';
    try {
      const payload =
        authMode === 'password'
          ? { password: cred, deviceName }
          : { pin: cred, deviceName };
      const res = await apiFetch('/api/v1/auth/pair', {
        method: 'POST',
        body: JSON.stringify(payload)
      });
      if (res.ok && res.token) {
        setStoredToken(res.token);
        onPaired?.(res);
      } else {
        triggerShake(res.error || 'Authentication failed');
        if (authMode === 'pin') {
          digits = ['', '', '', '', '', ''];
          inputs[0]?.focus();
        } else {
          password = '';
        }
      }
    } catch (e) {
      triggerShake(e.message || 'Authentication failed');
      if (authMode === 'pin') {
        digits = ['', '', '', '', '', ''];
        inputs[0]?.focus();
      } else {
        password = '';
      }
    } finally {
      loading = false;
    }
  }

  function handleInput(idx, e) {
    const raw = (e.target.value || '').replace(/\D/g, '');
    if (!raw) {
      digits[idx] = '';
      return;
    }
    if (raw.length > 1) {
      const chars = raw.slice(0, 6).split('');
      const next = ['', '', '', '', '', ''];
      chars.forEach((c, i) => (next[i] = c));
      digits = next;
      const focusIdx = Math.min(chars.length, 5);
      inputs[focusIdx]?.focus();
      if (chars.length === 6) submitCredential(next.join(''));
      return;
    }
    digits[idx] = raw;
    if (idx < 5) inputs[idx + 1]?.focus();
    const joined = digits.join('');
    if (joined.length === 6) submitCredential(joined);
  }

  function handleKeydown(idx, e) {
    if (e.key === 'Backspace' && !digits[idx] && idx > 0) {
      inputs[idx - 1]?.focus();
    } else if (e.key === 'Enter') {
      const joined = digits.join('');
      if (joined.length === 6) submitCredential(joined);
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
      {#if authMode === 'password'}
        Enter your <strong>Server Password</strong> configured in JK Media Player.
      {:else}
        Enter the <strong>6-digit Pairing PIN</strong> shown in JK Media Player on your phone.
      {/if}
    </p>

    {#if authMode === 'password'}
      <form
        class="pass-form"
        onsubmit={(e) => {
          e.preventDefault();
          submitCredential(password.trim());
        }}
      >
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
    {:else}
      <div class="otp-row">
        {#each digits as d, i}
          <input
            bind:this={inputs[i]}
            class="otp-box tabular"
            type="text"
            inputmode="numeric"
            autocomplete="one-time-code"
            maxlength="6"
            value={d}
            disabled={loading}
            oninput={(e) => handleInput(i, e)}
            onkeydown={(e) => handleKeydown(i, e)}
            aria-label={`PIN digit ${i + 1}`}
          />
        {/each}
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

      <button
        class="pair-btn"
        disabled={loading || digits.join('').length !== 6}
        onclick={() => submitCredential(digits.join(''))}
      >
        {loading ? 'Verifying…' : 'Connect Securely'}
      </button>
    {/if}

    <p class="sec-note">
      Local Wi-Fi only (jkmedia.local) • Rate-limited auth • Revocable anytime from your phone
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
    max-width: 430px;
    padding: 36px 30px 28px;
    border-radius: 28px;
    background: rgba(17, 19, 27, 0.9);
    color: #f8fafc;
    border: 1px solid rgba(255, 255, 255, 0.1);
    backdrop-filter: blur(24px);
    text-align: center;
    box-shadow: 0 28px 80px rgba(0, 0, 0, 0.55);
  }
  .brand-badge {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    width: 64px;
    height: 64px;
    border-radius: 20px;
    background: rgba(255, 255, 255, 0.04);
    border: 1px solid rgba(255, 255, 255, 0.09);
    margin-bottom: 16px;
  }
  h1 {
    font-size: 24px;
    font-weight: 700;
    letter-spacing: -0.02em;
    margin-bottom: 8px;
  }
  .subtitle {
    color: #94a3b8;
    font-size: 14px;
    line-height: 1.5;
    margin-bottom: 24px;
  }
  .subtitle strong {
    color: #f8fafc;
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
    border: 1.5px solid rgba(255, 255, 255, 0.14);
    background: rgba(255, 255, 255, 0.05);
    margin-bottom: 14px;
  }
  .pass-box:focus-within {
    border-color: #818cf8;
    background: rgba(99, 102, 241, 0.12);
  }
  .pass-box input {
    flex: 1;
    height: 44px;
    background: transparent;
    border: none;
    outline: none;
    font-size: 15px;
    color: #fff;
  }
  .eye-btn {
    padding: 6px 10px;
    border-radius: 8px;
    font-size: 12px;
    font-weight: 600;
    color: #94a3b8;
  }
  .eye-btn:hover { color: #fff; }
  .otp-row {
    display: grid;
    grid-template-columns: repeat(6, 1fr);
    gap: 10px;
    margin-bottom: 16px;
  }
  .otp-box {
    width: 100%;
    aspect-ratio: 1 / 1.15;
    border-radius: 14px;
    border: 1.5px solid rgba(255, 255, 255, 0.12);
    background: rgba(255, 255, 255, 0.04);
    text-align: center;
    font-size: 22px;
    font-weight: 700;
    color: #fff;
    outline: none;
  }
  .otp-box:focus {
    border-color: #818cf8;
    background: rgba(99, 102, 241, 0.14);
  }
  .err-pill {
    margin-bottom: 14px;
    padding: 9px 14px;
    border-radius: 12px;
    background: rgba(244, 63, 94, 0.16);
    border: 1px solid rgba(244, 63, 94, 0.36);
    color: #fda4af;
    font-size: 13px;
    font-weight: 500;
  }
  .device-row {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 14px;
    border-radius: 14px;
    background: rgba(255, 255, 255, 0.035);
    border: 1px solid rgba(255, 255, 255, 0.08);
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
    font-size: 13.5px;
    color: #94a3b8;
  }
  .pair-btn {
    width: 100%;
    padding: 13px 18px;
    border-radius: 14px;
    background: linear-gradient(135deg, #6366f1, #4f46e5);
    color: #fff;
    font-size: 15px;
    font-weight: 600;
  }
  .pair-btn:disabled {
    opacity: 0.45;
    cursor: not-allowed;
  }
  .sec-note {
    margin-top: 18px;
    font-size: 11.5px;
    color: #64748b;
    line-height: 1.4;
  }
</style>
