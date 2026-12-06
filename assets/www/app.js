(() => {
  const $ = (id) => document.getElementById(id);
  const THEME_KEY = 'soundpulse_theme_v1';
  const HAPTICS_KEY = 'soundpulse_haptics_v1';
  const UPDATE_URL = 'https://soundpulse-updates.vercel.app/version.json';

  let hapticsEnabled = localStorage.getItem(HAPTICS_KEY) !== 'false';
  function haptic(type = 'tap') {
    if (!hapticsEnabled) return;
    if (window.SoundBridge?.haptic) {
      window.SoundBridge.haptic(type);
    } else if (navigator.vibrate) {
      navigator.vibrate(type === 'tick' ? 8 : type === 'confirm' ? 18 : 12);
    }
  }
  const APP_VERSION_CODE = 10;
  const APP_VERSION_NAME = '1.2.7';

  const state = {
    deviceKey: 'speaker',
    deviceName: 'No Headphones Connected',
    isHeadphone: false,
    enabled: true,
    balanceDb: 0,      // -10.0 to +10.0 dB in 0.1 dB steps
    boostDb: 0,
    limiter: true,
    preset: 'balanced',
    theme: localStorage.getItem(THEME_KEY) || 'system'
  };

  let systemDark = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
  let dynamicPalette = null;

  function applyTheme(mode) {
    state.theme = mode || 'system';
    localStorage.setItem(THEME_KEY, state.theme);
    const resolved = state.theme === 'system' ? (systemDark ? 'dark' : 'light') : state.theme;
    document.documentElement.setAttribute('data-theme', resolved);

    if (dynamicPalette) {
      const isDarkLike = resolved === 'dark' || resolved === 'amoled';
      const r = document.documentElement.style;
      r.setProperty('--primary', isDarkLike ? dynamicPalette.darkPrimary : dynamicPalette.lightPrimary);
      r.setProperty('--on-primary', isDarkLike ? dynamicPalette.darkOnPrimary : dynamicPalette.lightOnPrimary);
      r.setProperty('--primary-container', isDarkLike ? dynamicPalette.darkPrimaryContainer : dynamicPalette.lightPrimaryContainer);
      r.setProperty('--on-primary-container', isDarkLike ? dynamicPalette.darkOnPrimaryContainer : dynamicPalette.lightOnPrimaryContainer);
    }

    const isDarkLike = resolved === 'dark' || resolved === 'amoled';
    window.SoundBridge?.setTheme?.(isDarkLike, resolved === 'amoled');
    syncThemeDropdown();
  }

  window.setSystemTheme = (isDark) => {
    systemDark = Boolean(isDark);
    if (state.theme === 'system') applyTheme('system');
  };

  window.applyDynamicColors = (p) => {
    dynamicPalette = p;
    applyTheme(state.theme);
  };

  function syncThemeDropdown() {
    const wrap = $('themeDropdown');
    if (!wrap) return;
    const labels = { system: 'System', light: 'Light', dark: 'Dark', amoled: 'AMOLED' };
    wrap.querySelector('.m3-select-label').textContent = labels[state.theme] || 'System';
    wrap.querySelectorAll('.m3-menu-item').forEach((item) => {
      item.classList.toggle('active', item.dataset.value === state.theme);
    });
  }

  // 3-Tab Navigation (Balance, Gain, Settings)
  const TABS = ['balance', 'gain', 'settings'];
  let activeTab = 'balance';

  function switchTab(tabName) {
    const idx = TABS.indexOf(tabName);
    if (idx === -1) return;
    if (activeTab !== tabName) haptic('tick');
    activeTab = tabName;
    $('pagesTrack').style.transform = `translate3d(${-idx * 33.333333}%, 0, 0)`;
    document.querySelectorAll('.nav-item').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.tab === tabName);
    });
    if (tabName === 'settings') renderProfilesList();
  }

  document.querySelectorAll('.nav-item').forEach((btn) => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });

  // Draggable Bottom Navbar (reliable touch + mouse finger scrubbing)
  const bottomNav = document.querySelector('.bottom-nav');
  if (bottomNav) {
    let navDragging = false;
    const pickTabAtX = (clientX) => {
      const rect = bottomNav.getBoundingClientRect();
      const rel = Math.max(0, Math.min(0.999, (clientX - rect.left) / rect.width));
      const idx = Math.floor(rel * TABS.length);
      if (TABS[idx] && TABS[idx] !== activeTab) switchTab(TABS[idx]);
    };
    bottomNav.addEventListener('touchstart', (e) => {
      if (e.touches.length !== 1) return;
      navDragging = true;
      pickTabAtX(e.touches[0].clientX);
    }, { passive: true });
    bottomNav.addEventListener('touchmove', (e) => {
      if (!navDragging || !e.touches.length) return;
      pickTabAtX(e.touches[0].clientX);
    }, { passive: true });
    bottomNav.addEventListener('touchend', () => { navDragging = false; }, { passive: true });
    bottomNav.addEventListener('touchcancel', () => { navDragging = false; }, { passive: true });
    bottomNav.addEventListener('pointerdown', (e) => { if (e.pointerType !== 'touch') { navDragging = true; pickTabAtX(e.clientX); } });
    window.addEventListener('pointermove', (e) => { if (navDragging && e.pointerType !== 'touch') pickTabAtX(e.clientX); });
    window.addEventListener('pointerup', () => { navDragging = false; });
  }

  // Horizontal Swipe-Across Between Tabs with Edge Spring Overscroll
  const appMainEl = $('appMain');
  const pagesTrackEl = $('pagesTrack');
  if (appMainEl && pagesTrackEl) {
    let swStartX = 0;
    let swStartY = 0;
    let swMode = null; // null | 'h' | 'v'
    let swDeltaX = 0;

    appMainEl.addEventListener('touchstart', (e) => {
      if (e.touches.length !== 1 || !state.enabled) return;
      if (e.target && e.target.closest && e.target.closest('input[type="range"], .chip-row')) return;
      swStartX = e.touches[0].clientX;
      swStartY = e.touches[0].clientY;
      swMode = null;
      swDeltaX = 0;
    }, { passive: true });

    appMainEl.addEventListener('touchmove', (e) => {
      if (!e.touches.length || !state.enabled) return;
      if (e.target && e.target.closest && e.target.closest('input[type="range"], .chip-row')) return;
      const dx = e.touches[0].clientX - swStartX;
      const dy = e.touches[0].clientY - swStartY;
      if (swMode === null) {
        if (Math.abs(dx) < 10 && Math.abs(dy) < 10) return;
        swMode = Math.abs(dx) > Math.abs(dy) * 1.15 ? 'h' : 'v';
        if (swMode === 'h') pagesTrackEl.classList.add('dragging');
      }
      if (swMode !== 'h') return;

      const idx = TABS.indexOf(activeTab);
      const w = appMainEl.clientWidth || 360;
      let effectiveDx = dx;
      // Rubber-band damping at outer edges (left of Balance, right of Settings)
      if ((idx === 0 && dx > 0) || (idx === TABS.length - 1 && dx < 0)) {
        effectiveDx = Math.sign(dx) * Math.round(Math.pow(Math.abs(dx), 0.68) * 0.9);
      }
      swDeltaX = effectiveDx;
      const basePx = -idx * w;
      pagesTrackEl.style.transform = `translate3d(${basePx + effectiveDx}px, 0, 0)`;
    }, { passive: true });

    const finishSwipe = () => {
      if (swMode !== 'h') { swMode = null; return; }
      pagesTrackEl.classList.remove('dragging');
      const idx = TABS.indexOf(activeTab);
      const w = appMainEl.clientWidth || 360;
      const threshold = Math.min(72, w * 0.18);
      if (swDeltaX < -threshold && idx < TABS.length - 1) {
        switchTab(TABS[idx + 1]);
      } else if (swDeltaX > threshold && idx > 0) {
        switchTab(TABS[idx - 1]);
      } else {
        switchTab(TABS[idx]);
      }
      swMode = null;
      swDeltaX = 0;
    };
    appMainEl.addEventListener('touchend', finishSwipe, { passive: true });
    appMainEl.addEventListener('touchcancel', finishSwipe, { passive: true });
  }

  // Whole-App Overscroll Spring Bounce
  document.querySelectorAll('.view').forEach((viewEl) => {
    const wrapper = document.createElement('div');
    wrapper.className = 'view-inner-bounce';
    while (viewEl.firstChild) wrapper.appendChild(viewEl.firstChild);
    viewEl.appendChild(wrapper);

    let osStartY = 0;
    let osActive = false;

    viewEl.addEventListener('touchstart', (e) => {
      if (e.touches.length !== 1) return;
      if (e.target && e.target.closest && e.target.closest('input[type="range"]')) return;
      osStartY = e.touches[0].clientY;
      osActive = false;
      wrapper.classList.add('os-bouncing');
    }, { passive: true });

    viewEl.addEventListener('touchmove', (e) => {
      if (!e.touches.length) return;
      if (e.target && e.target.closest && e.target.closest('input[type="range"]')) return;
      const dy = e.touches[0].clientY - osStartY;
      const st = viewEl.scrollTop;
      const atTop = st <= 0 && dy > 0;
      const atBottom = st + viewEl.clientHeight >= viewEl.scrollHeight - 1 && dy < 0;

      if (atTop || atBottom) {
        osActive = true;
        const dir = atTop ? 1 : -1;
        const damped = Math.round(Math.pow(Math.abs(dy), 0.65) * 0.5) * dir;
        const clamped = Math.max(-42, Math.min(42, damped));
        wrapper.style.transform = `translate3d(0, ${clamped}px, 0)`;
      } else if (osActive) {
        osActive = false;
        wrapper.classList.remove('os-bouncing');
        wrapper.style.transform = '';
      }
    }, { passive: true });

    const springBack = () => {
      osActive = false;
      wrapper.classList.remove('os-bouncing');
      wrapper.style.transform = '';
    };
    viewEl.addEventListener('touchend', springBack, { passive: true });
    viewEl.addEventListener('touchcancel', springBack, { passive: true });
  });

  // Theme Dropdown Open/Exit Animation
  function closeAllMenus() {
    document.querySelectorAll('.m3-select').forEach((el) => {
      el.classList.remove('open');
      const menu = el.querySelector('.m3-menu');
      const btn = el.querySelector('.m3-select-btn');
      btn?.setAttribute('aria-expanded', 'false');
      if (menu && !menu.classList.contains('hidden') && !menu.classList.contains('closing')) {
        menu.classList.add('closing');
        clearTimeout(menu.__ct);
        menu.__ct = setTimeout(() => {
          menu.classList.remove('closing');
          menu.classList.add('hidden');
        }, 155);
      }
    });
  }

  const themeWrap = $('themeDropdown');
  if (themeWrap) {
    const btn = themeWrap.querySelector('.m3-select-btn');
    const menu = themeWrap.querySelector('.m3-menu');
    btn.addEventListener('click', (e) => {
      e.stopPropagation();
      const wasOpen = themeWrap.classList.contains('open');
      closeAllMenus();
      if (!wasOpen) {
        clearTimeout(menu.__ct);
        menu.classList.remove('closing', 'hidden');
        themeWrap.classList.add('open');
        btn.setAttribute('aria-expanded', 'true');
      }
    });
    themeWrap.querySelectorAll('.m3-menu-item').forEach((item) => {
      item.addEventListener('click', (e) => {
        e.stopPropagation();
        applyTheme(item.dataset.value);
        closeAllMenus();
      });
    });
    document.addEventListener('click', closeAllMenus);
  }

  function clampBalance(v) {
    return Math.max(-10, Math.min(10, Math.round(Number(v) * 10) / 10));
  }

  function syncUI() {
    $('balanceSlider').value = state.balanceDb;
    $('boostSlider').value = state.boostDb;
    $('limiterToggle').checked = Boolean(state.limiter);

    if (Math.abs(state.balanceDb) < 0.05) {
      $('balanceLabel').textContent = '0.0 dB · Center';
    } else if (state.balanceDb < 0) {
      $('balanceLabel').textContent = `${state.balanceDb.toFixed(1)} dB · Left`;
    } else {
      $('balanceLabel').textContent = `+${state.balanceDb.toFixed(1)} dB · Right`;
    }

    $('boostDbVal').textContent = `+${state.boostDb} dB`;

    $('headerPowerBtn').classList.toggle('active', state.enabled);
    $('pagesTrack').classList.toggle('power-blurred', !state.enabled);
    $('powerOverlay').classList.toggle('hidden', state.enabled);

    document.querySelectorAll('#boostChips .chip').forEach((c) => {
      c.classList.toggle('active', Number(c.dataset.boost) === Number(state.boostDb));
    });
    document.querySelectorAll('#presetChips .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.preset === state.preset);
    });

    const banner = $('deviceBanner');
    const balWrap = $('balanceControlsWrap');
    const gainWrap = $('gainControlsWrap');

    if (state.isHeadphone) {
      banner.classList.add('connected');
      balWrap.classList.remove('bypassed');
      gainWrap.classList.remove('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = state.deviceName;
      $('deviceSub').textContent = 'Saved profile for this headphone only';
    } else {
      banner.classList.remove('connected');
      balWrap.classList.add('bypassed');
      gainWrap.classList.add('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = 'No Headphones Connected';
      $('deviceSub').textContent = 'Connect wired, USB, or Bluetooth headphones to adjust';
    }

    if (activeTab === 'settings') renderProfilesList();
  }

  window.onAudioDeviceChanged = () => {
    if (!window.SoundBridge?.getActiveDeviceAndProfile) {
      syncUI();
      return;
    }
    try {
      const data = JSON.parse(window.SoundBridge.getActiveDeviceAndProfile());
      state.deviceKey = data.deviceKey || 'speaker';
      state.deviceName = data.deviceName || 'No Headphones Connected';
      state.isHeadphone = Boolean(data.isHeadphone);
      const p = data.profile || {};
      state.enabled = p.enabled !== undefined ? Boolean(p.enabled) : true;
      state.balanceDb = clampBalance(p.balanceDb || 0);
      state.boostDb = Number(p.boostDb || 0);
      state.limiter = p.limiter !== undefined ? Boolean(p.limiter) : true;
      state.preset = p.preset !== undefined ? String(p.preset) : 'balanced';
      syncUI();
    } catch {}
  };

  function pushToNative() {
    syncUI();
    if (!state.isHeadphone || !window.SoundBridge?.applyDeviceSettings) return;
    window.SoundBridge.applyDeviceSettings(
      state.deviceKey,
      state.deviceName,
      Boolean(state.enabled),
      Number(state.balanceDb),
      Number(state.boostDb),
      Boolean(state.limiter),
      String(state.preset || '')
    );
  }

  let lastBalHaptic = 0;
  $('balanceSlider').addEventListener('input', (e) => {
    state.preset = '';
    const next = clampBalance(e.target.value);
    if (next !== state.balanceDb) {
      if (next === 0 && lastBalHaptic !== 0) haptic('confirm');
      else haptic('tick');
      lastBalHaptic = next;
    }
    state.balanceDb = next;
    pushToNative();
  });

  $('balMinusBtn').addEventListener('click', () => {
    state.preset = '';
    state.balanceDb = clampBalance(state.balanceDb - 0.1);
    haptic(state.balanceDb === 0 ? 'confirm' : 'tick');
    pushToNative();
  });

  $('balPlusBtn').addEventListener('click', () => {
    state.preset = '';
    state.balanceDb = clampBalance(state.balanceDb + 0.1);
    haptic(state.balanceDb === 0 ? 'confirm' : 'tick');
    pushToNative();
  });

  $('centerBtn').addEventListener('click', () => {
    state.balanceDb = 0;
    state.preset = 'balanced';
    haptic('confirm');
    pushToNative();
  });

  $('boostSlider').addEventListener('input', (e) => {
    state.preset = '';
    const next = Number(e.target.value);
    if (next !== state.boostDb) haptic('tick');
    state.boostDb = next;
    pushToNative();
  });

  $('limiterToggle').addEventListener('change', (e) => {
    state.limiter = e.target.checked;
    haptic(e.target.checked ? 'toggle_on' : 'toggle_off');
    pushToNative();
  });
  $('autoApplyToggle').addEventListener('change', (e) => {
    haptic(e.target.checked ? 'toggle_on' : 'toggle_off');
    window.SoundBridge?.setAutoApply?.(e.target.checked);
  });
  $('hapticsToggle')?.addEventListener('change', (e) => {
    hapticsEnabled = e.target.checked;
    localStorage.setItem(HAPTICS_KEY, String(hapticsEnabled));
    if (hapticsEnabled) haptic('toggle_on');
  });

  $('headerPowerBtn').addEventListener('click', () => {
    state.enabled = !state.enabled;
    haptic(state.enabled ? 'toggle_on' : 'toggle_off');
    pushToNative();
  });
  $('centerPowerBtn').addEventListener('click', () => {
    state.enabled = true;
    haptic('confirm');
    pushToNative();
  });

  document.querySelectorAll('#boostChips .chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      state.preset = '';
      state.boostDb = Number(chip.dataset.boost);
      pushToNative();
    });
  });

  document.querySelectorAll('#presetChips .chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      const p = chip.dataset.preset;
      state.preset = p;
      state.enabled = true;
      if (p === 'balanced') { state.balanceDb = 0; state.boostDb = 0; }
      else if (p === 'right-2') { state.balanceDb = 2.0; state.boostDb = 0; }
      else if (p === 'right-4') { state.balanceDb = 4.0; state.boostDb = 0; }
      else if (p === 'loud') { state.boostDb = 10; }
      pushToNative();
    });
  });

  let lastVolStep = -1;
  $('mediaVolSlider').addEventListener('input', (e) => {
    const pct = Number(e.target.value);
    const step = Math.round(pct / 5);
    if (step !== lastVolStep) { haptic('tick'); lastVolStep = step; }
    $('mediaVolVal').textContent = `${pct}%`;
    window.SoundBridge?.setMediaVolumePercent(pct);
  });

  function renderProfilesList() {
    const el = $('profilesList');
    if (!el) return;
    let list = [];
    try { list = JSON.parse(window.SoundBridge?.getAllProfiles?.() || '[]'); } catch {}
    if (!list.length) {
      el.innerHTML = '<p class="calib-desc">No saved headphones yet. Connect wired, USB, or Bluetooth headphones and adjust your balance to save its profile automatically.</p>';
      return;
    }
    el.innerHTML = list.map((p) => {
      const activeTag = p.deviceKey === state.deviceKey ? ' · Connected' : '';
      const bal = Number(p.balanceDb || 0).toFixed(1);
      const b = Math.round(Number(p.boostDb || 0));
      return `
        <div class="profile-item" data-key="${String(p.deviceKey || '').replace(/"/g, '&quot;')}">
          <div class="profile-item-info">
            <div class="profile-item-name">🎧 ${p.deviceName || p.deviceKey}${activeTag}</div>
            <div class="profile-item-meta">Bal ${bal} dB · Boost +${b} dB</div>
          </div>
          <div class="profile-item-actions">
            <button type="button" class="icon-btn-sm" data-rename="${String(p.deviceKey || '').replace(/"/g, '&quot;')}" title="Rename">✎</button>
            <button type="button" class="icon-btn-sm" data-del="${String(p.deviceKey || '').replace(/"/g, '&quot;')}" title="Delete">✕</button>
          </div>
        </div>
      `;
    }).join('');

    el.querySelectorAll('[data-rename]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const key = btn.dataset.rename;
        const next = prompt('Rename headphone profile:');
        if (next && next.trim()) {
          window.SoundBridge?.renameProfile?.(key, next.trim());
          renderProfilesList();
          window.onAudioDeviceChanged();
        }
      });
    });

    el.querySelectorAll('[data-del]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const key = btn.dataset.del;
        window.SoundBridge?.deleteProfile?.(key);
        renderProfilesList();
        window.onAudioDeviceChanged();
      });
    });
  }

  document.addEventListener('pointerdown', (e) => {
    const btn = e.target.closest('.btn, .chip, .nav-item, .header-power-btn, .center-power-btn, .icon-btn-sm, .m3-select-btn, .m3-menu-item');
    if (!btn) return;
    if (btn.classList.contains('chip') || btn.classList.contains('m3-select-btn') || btn.classList.contains('m3-menu-item') || btn.classList.contains('icon-btn-sm')) {
      haptic('tap');
    }
    btn.classList.add('is-pressed');
    clearTimeout(btn.__pt);
    btn.__pt = setTimeout(() => btn.classList.remove('is-pressed'), 140);
  }, { passive: true });

  if ($('hapticsToggle')) $('hapticsToggle').checked = hapticsEnabled;

  if (window.SoundBridge?.isSystemDark) {
    systemDark = Boolean(window.SoundBridge.isSystemDark());
  }
  applyTheme(state.theme);
  if (window.SoundBridge?.getAutoApply) {
    $('autoApplyToggle').checked = Boolean(window.SoundBridge.getAutoApply());
  }
  if (window.SoundBridge?.getMediaVolumePercent) {
    const v = window.SoundBridge.getMediaVolumePercent();
    $('mediaVolSlider').value = v;
    $('mediaVolVal').textContent = `${v}%`;
  }
  window.onAudioDeviceChanged();
  renderProfilesList();

  // OTA In-App Updater
  let pendingUpdateUrl = null;
  const updateSheet = $('updateSheetBackdrop');

  window.__onUpdateProgress = (pct) => {
    $('updateProgressWrap')?.classList.remove('hidden');
    if ($('updateProgressBar')) $('updateProgressBar').style.width = `${pct}%`;
    if ($('installUpdateBtn')) $('installUpdateBtn').textContent = `Downloading ${pct}%`;
  };
  window.__onUpdateReady = () => {
    if ($('installUpdateBtn')) { $('installUpdateBtn').disabled = false; $('installUpdateBtn').textContent = 'Install'; }
  };
  window.__onUpdateError = () => {
    if ($('installUpdateBtn')) { $('installUpdateBtn').disabled = false; $('installUpdateBtn').textContent = 'Retry'; }
    if ($('updateStatusText')) $('updateStatusText').textContent = 'Download failed. Check internet.';
  };

  async function checkForUpdate(manual = false) {
    const statusEl = $('updateStatusText');
    if (manual && statusEl) statusEl.textContent = 'Checking for updates…';
    try {
      const res = await fetch(`${UPDATE_URL}?t=${Date.now()}`, { cache: 'no-store' });
      if (!res.ok) throw new Error('HTTP ' + res.status);
      const data = await res.json();
      const currentCode = window.SoundBridge?.getAppVersionCode
        ? Number(window.SoundBridge.getAppVersionCode())
        : APP_VERSION_CODE;
      if (Number(data.versionCode) > currentCode) {
        pendingUpdateUrl = data.apkUrl?.startsWith('http')
          ? data.apkUrl
          : `https://soundpulse-updates.vercel.app${data.apkUrl || '/SoundPulse.apk'}`;
        if ($('updateVersionPill')) $('updateVersionPill').textContent = `v${data.versionName || 'New'}`;
        if ($('updateNotesText')) $('updateNotesText').textContent = data.notes || 'New update available.';
        $('updateProgressWrap')?.classList.add('hidden');
        if ($('installUpdateBtn')) { $('installUpdateBtn').disabled = false; $('installUpdateBtn').textContent = 'Update Now'; }
        updateSheet?.classList.remove('hidden');
        if (statusEl) statusEl.textContent = `Update available: v${data.versionName}`;
      } else if (statusEl) {
        statusEl.textContent = manual ? 'You are on the latest version' : `v${APP_VERSION_NAME} · Up to date`;
      }
    } catch {
      if (statusEl) statusEl.textContent = manual ? 'Could not reach update server' : `v${APP_VERSION_NAME}`;
    }
  }

  $('checkUpdateBtn')?.addEventListener('click', () => checkForUpdate(true));
  $('closeUpdateSheetBtn')?.addEventListener('click', () => updateSheet?.classList.add('hidden'));
  $('laterUpdateBtn')?.addEventListener('click', () => updateSheet?.classList.add('hidden'));
  updateSheet?.addEventListener('click', (e) => { if (e.target === updateSheet) updateSheet.classList.add('hidden'); });
  $('installUpdateBtn')?.addEventListener('click', () => {
    if (!pendingUpdateUrl) return;
    if (window.SoundBridge?.downloadAndInstallUpdate) {
      $('installUpdateBtn').disabled = true;
      $('installUpdateBtn').textContent = 'Starting…';
      window.SoundBridge.downloadAndInstallUpdate(pendingUpdateUrl);
    } else {
      window.open(pendingUpdateUrl, '_blank');
    }
  });

  if ($('appVersionLabel')) $('appVersionLabel').textContent = `SoundPulse v${APP_VERSION_NAME}`;
  setTimeout(() => checkForUpdate(false), 2500);
})();
