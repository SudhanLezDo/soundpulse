(() => {
  const $ = (id) => document.getElementById(id);
  const THEME_KEY = 'soundpulse_theme_v1';
  const AMOLED_KEY = 'soundpulse_amoled_v1';
  const SLIDER_HAPTICS_KEY = 'soundpulse_slider_haptics_v1';
  const NAV_HAPTICS_KEY = 'soundpulse_nav_haptics_v1';
  const UPDATE_URL = 'https://soundpulse-updates.vercel.app/version.json';

  let sliderHapticsEnabled = localStorage.getItem(SLIDER_HAPTICS_KEY) !== 'false';
  let navHapticsEnabled = localStorage.getItem(NAV_HAPTICS_KEY) === 'true';
  let lastTickHapticTs = 0;
  function haptic(type = 'tap', group = 'nav') {
    if (group === 'slider' && !sliderHapticsEnabled) return;
    if (group === 'nav' && !navHapticsEnabled) return;
    if (type === 'tick') {
      const now = Date.now();
      if (now - lastTickHapticTs < 28) return;
      lastTickHapticTs = now;
    }
    if (window.SoundBridge?.haptic) {
      window.SoundBridge.haptic(type);
    } else if (navigator.vibrate) {
      navigator.vibrate(type === 'tick' ? 3 : 6);
    }
  }
  const APP_VERSION_CODE = 36;
  const APP_VERSION_NAME = '1.2.33';

  const state = {
    deviceKey: 'speaker',
    deviceName: 'No Headphones Connected',
    isHeadphone: false,
    enabled: true,
    balanceDb: 0,      // -10.0 to +10.0 dB in 0.1 dB steps
    boostDb: 0,
    limiter: true,
    preset: 'balanced',
    theme: (() => {
      const saved = localStorage.getItem(THEME_KEY) || 'system';
      if (saved === 'amoled') {
        localStorage.setItem(AMOLED_KEY, 'true');
        localStorage.setItem(THEME_KEY, 'dark');
        return 'dark';
      }
      return saved;
    })(),
    amoled: localStorage.getItem(AMOLED_KEY) === 'true'
  };

  let systemDark = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
  let dynamicPalette = null;

  function applyTheme(mode) {
    state.theme = (mode === 'amoled' ? 'dark' : mode) || 'system';
    localStorage.setItem(THEME_KEY, state.theme);
    const base = state.theme === 'system' ? (systemDark ? 'dark' : 'light') : state.theme;
    const resolved = (base === 'dark' && state.amoled) ? 'amoled' : base;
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

    const amoledRow = $('amoledRow');
    const amoledToggle = $('amoledToggle');
    const amoledDesc = $('amoledDesc');
    if (amoledToggle) {
      amoledToggle.checked = state.amoled;
      amoledToggle.disabled = base !== 'dark';
    }
    if (amoledRow) amoledRow.classList.toggle('is-disabled', base !== 'dark');
    if (amoledDesc) {
      amoledDesc.textContent = base === 'dark'
        ? 'True #000000 black background in Dark mode'
        : 'Switch to Dark mode to enable Pure AMOLED';
    }
  }

  window.setSystemTheme = (isDark) => {
    systemDark = Boolean(isDark);
    if (state.theme === 'system') applyTheme('system');
  };

  window.applyDynamicColors = (p) => {
    dynamicPalette = p;
    applyTheme(state.theme);
  requestAnimationFrame(() => updateEdgeBlur($(`view-${activeTab}`)));
  window.addEventListener('resize', () => updateEdgeBlur($(`view-${activeTab}`)));
  };

  function syncThemeDropdown() {
    const wrap = $('themeDropdown');
    if (!wrap) return;
    const labels = { system: 'System', light: 'Light', dark: 'Dark' };
    wrap.querySelector('.m3-select-label').textContent = labels[state.theme] || 'System';
    wrap.querySelectorAll('.m3-menu-item').forEach((item) => {
      item.classList.toggle('active', item.dataset.value === state.theme);
    });
  }

  // 3-Tab Navigation (Menu, Apps, Settings)
  const TABS = ['menu', 'apps', 'settings'];
  let activeTab = 'menu';

  function updateEdgeBlur(viewEl) {
    const topEl = $('edgeBlurTop');
    const botEl = $('edgeBlurBottom');
    if (!viewEl || !topEl || !botEl) return;
    topEl.classList.toggle('visible', viewEl.scrollTop > 4);
    const canScrollMore = viewEl.scrollTop + viewEl.clientHeight < viewEl.scrollHeight - 6;
    botEl.classList.toggle('visible', canScrollMore);
  }

  function switchTab(tabName) {
    const idx = TABS.indexOf(tabName);
    if (idx === -1) return;
    if (activeTab !== tabName) haptic('tick', 'nav');
    const prevTab = activeTab;
    activeTab = tabName;
    $('pagesTrack').style.transform = `translate3d(${-idx * (100 / TABS.length)}%, 0, 0)`;
    document.querySelectorAll('.nav-item').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.tab === tabName);
    });
    if (tabName === 'settings') { renderProfilesList(); renderAccessSetting(); }
    if (tabName === 'apps') refreshApps();
    if (prevTab === 'apps' && tabName !== 'apps') clearNewBadges();
    updateEdgeBlur($(`view-${tabName}`));
  }

  document.querySelectorAll('.nav-item').forEach((btn) => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });

  // Whole-App Vertical Overscroll Spring Bounce + Progressive Edge Blur (horizontal swipe disabled)
  document.querySelectorAll('.view').forEach((viewEl) => {
    viewEl.addEventListener('scroll', () => {
      if (viewEl.id === `view-${activeTab}`) updateEdgeBlur(viewEl);
    }, { passive: true });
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
    scheduleAppsRefresh();
  };

  function pushToNative() {
    syncUI();
    scheduleAppsRefresh();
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

  // Thumb-Grab-Only guard for ALL sliders (prevents accidental track taps while scrolling)
  function bindThumbOnlySlider(slider) {
    const host = slider.closest('.slider-group') || slider.parentElement;
    if (!host) return;
    let grabbed = false;

    const getThumbX = () => {
      const rect = slider.getBoundingClientRect();
      const min = Number(slider.min || 0);
      const max = Number(slider.max || 100);
      const val = Number(slider.value || 0);
      const ratio = Math.max(0, Math.min(1, (val - min) / (max - min || 1)));
      return { rect, min, max, thumbX: rect.left + 12 + ratio * Math.max(1, rect.width - 24) };
    };

    const isOnThumb = (clientX, clientY) => {
      const { rect, thumbX } = getThumbX();
      return Math.abs(clientX - thumbX) <= 26 && clientY >= rect.top - 14 && clientY <= rect.bottom + 14;
    };

    const setFromX = (clientX) => {
      const { rect, min, max } = getThumbX();
      const step = Number(slider.step || 1);
      const ratio = Math.max(0, Math.min(1, (clientX - (rect.left + 12)) / Math.max(1, rect.width - 24)));
      const raw = min + ratio * (max - min);
      const snapped = Math.round((raw - min) / step) * step + min;
      const decimals = (String(step).split('.')[1] || '').length;
      const next = Math.max(min, Math.min(max, Number(snapped.toFixed(decimals))));
      if (String(next) !== String(slider.value)) {
        slider.value = next;
        slider.dispatchEvent(new Event('input', { bubbles: true }));
      }
    };

    host.addEventListener('touchstart', (e) => {
      if (e.touches.length !== 1) return;
      const t = e.touches[0];
      if (!isOnThumb(t.clientX, t.clientY)) return;
      grabbed = true;
      slider.classList.add('is-grabbed');
      if (e.cancelable) e.preventDefault();
    }, { passive: false });

    host.addEventListener('touchmove', (e) => {
      if (!grabbed || !e.touches.length) return;
      if (e.cancelable) e.preventDefault();
      setFromX(e.touches[0].clientX);
    }, { passive: false });

    const releaseTouch = () => {
      if (!grabbed) return;
      grabbed = false;
      slider.classList.remove('is-grabbed');
    };
    host.addEventListener('touchend', releaseTouch, { passive: true });
    host.addEventListener('touchcancel', releaseTouch, { passive: true });

    host.addEventListener('pointerdown', (e) => {
      if (e.pointerType === 'touch') return;
      if (!isOnThumb(e.clientX, e.clientY)) return;
      grabbed = true;
      slider.classList.add('is-grabbed');
      host.setPointerCapture?.(e.pointerId);
      e.preventDefault();
    });
    host.addEventListener('pointermove', (e) => {
      if (!grabbed || e.pointerType === 'touch') return;
      setFromX(e.clientX);
    });
    host.addEventListener('pointerup', releaseTouch);
    host.addEventListener('pointercancel', releaseTouch);
  }
  document.querySelectorAll('.m3-slider').forEach(bindThumbOnlySlider);

  let lastBalHaptic = 0;
  $('balanceSlider').addEventListener('input', (e) => {
    state.preset = '';
    const next = clampBalance(e.target.value);
    if (next !== state.balanceDb) {
      if (next === 0 && lastBalHaptic !== 0) haptic('confirm', 'slider');
      else haptic('tick', 'slider');
      lastBalHaptic = next;
    }
    state.balanceDb = next;
    pushToNative();
  });

  $('balMinusBtn').addEventListener('click', () => {
    state.preset = '';
    state.balanceDb = clampBalance(state.balanceDb - 0.1);
    haptic(state.balanceDb === 0 ? 'confirm' : 'tick', 'slider');
    pushToNative();
  });

  $('balPlusBtn').addEventListener('click', () => {
    state.preset = '';
    state.balanceDb = clampBalance(state.balanceDb + 0.1);
    haptic(state.balanceDb === 0 ? 'confirm' : 'tick', 'slider');
    pushToNative();
  });

  $('centerBtn').addEventListener('click', () => {
    state.balanceDb = 0;
    state.preset = 'balanced';
    haptic('confirm', 'slider');
    pushToNative();
  });

  $('boostSlider').addEventListener('input', (e) => {
    state.preset = '';
    const next = Number(e.target.value);
    if (next !== state.boostDb) haptic('tick', 'slider');
    state.boostDb = next;
    pushToNative();
  });

  $('limiterToggle').addEventListener('change', (e) => {
    state.limiter = e.target.checked;
    haptic(e.target.checked ? 'toggle_on' : 'toggle_off', 'nav');
    pushToNative();
  });
  $('autoApplyToggle').addEventListener('change', (e) => {
    haptic(e.target.checked ? 'toggle_on' : 'toggle_off', 'nav');
    window.SoundBridge?.setAutoApply?.(e.target.checked);
  });
  $('amoledToggle')?.addEventListener('change', (e) => {
    state.amoled = e.target.checked;
    localStorage.setItem(AMOLED_KEY, String(state.amoled));
    haptic(state.amoled ? 'toggle_on' : 'toggle_off', 'nav');
    applyTheme(state.theme);
  });

  $('sliderHapticsToggle')?.addEventListener('change', (e) => {
    sliderHapticsEnabled = e.target.checked;
    localStorage.setItem(SLIDER_HAPTICS_KEY, String(sliderHapticsEnabled));
    if (sliderHapticsEnabled) haptic('toggle_on', 'slider');
  });
  $('navHapticsToggle')?.addEventListener('change', (e) => {
    navHapticsEnabled = e.target.checked;
    localStorage.setItem(NAV_HAPTICS_KEY, String(navHapticsEnabled));
    if (navHapticsEnabled) haptic('toggle_on', 'nav');
  });

  $('headerPowerBtn').addEventListener('click', () => {
    state.enabled = !state.enabled;
    haptic(state.enabled ? 'toggle_on' : 'toggle_off', 'nav');
    pushToNative();
  });
  $('centerPowerBtn').addEventListener('click', () => {
    state.enabled = true;
    haptic('confirm', 'nav');
    pushToNative();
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
  let lastSliderVolTs = 0;
  $('mediaVolSlider').addEventListener('input', (e) => {
    const pct = Number(e.target.value);
    lastSliderVolTs = Date.now();
    const step = Math.round(pct / 5);
    if (step !== lastVolStep) { haptic('tick', 'slider'); lastVolStep = step; }
    $('mediaVolVal').textContent = `${pct}%`;
    window.SoundBridge?.setMediaVolumePercent(pct);
  });
  window.onMediaVolumeChanged = (pct) => {
    if (Date.now() - lastSliderVolTs < 250) return;
    const clamped = Math.max(0, Math.min(100, Math.round(Number(pct))));
    $('mediaVolSlider').value = clamped;
    $('mediaVolVal').textContent = `${clamped}%`;
  };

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
      const rawBal = Number(p.balanceDb || 0);
      const bal = Math.abs(rawBal) < 0.05
        ? '0.0'
        : `${rawBal > 0 ? '+' : '−'}${Math.abs(rawBal).toFixed(1)}`;
      const b = Math.round(Number(p.boostDb || 0));
      return `
        <div class="profile-item" data-key="${String(p.deviceKey || '').replace(/"/g, '&quot;')}">
          <div class="profile-item-info">
            <div class="profile-item-name">🎧 ${p.deviceName || p.deviceKey}${activeTag}</div>
            <div class="profile-item-meta">Bal ${bal} dB · Boost +${b} dB</div>
          </div>
          <div class="profile-item-actions">
            <button type="button" class="icon-btn-sm" data-del="${String(p.deviceKey || '').replace(/"/g, '&quot;')}" data-name="${String(p.deviceName || p.deviceKey || 'this headphone').replace(/"/g, '&quot;')}" title="Delete">✕</button>
          </div>
        </div>
      `;
    }).join('');

    el.querySelectorAll('[data-del]').forEach((btn) => {
      btn.addEventListener('click', () => {
        pendingDeleteKey = btn.dataset.del;
        const name = btn.dataset.name || 'this headphone';
        if ($('deleteProfileMsg')) {
          $('deleteProfileMsg').textContent = `Deleting "${name}" will reset its channel balance and volume boost back to default next time you connect.`;
        }
        $('deleteProfileBackdrop')?.classList.remove('hidden');
      });
    });
  }

  let pendingDeleteKey = null;
  const closeDeleteModal = () => {
    pendingDeleteKey = null;
    $('deleteProfileBackdrop')?.classList.add('hidden');
  };
  $('closeDeleteProfileBtn')?.addEventListener('click', closeDeleteModal);
  $('cancelDeleteProfileBtn')?.addEventListener('click', closeDeleteModal);
  $('deleteProfileBackdrop')?.addEventListener('click', (e) => {
    if (e.target === $('deleteProfileBackdrop')) closeDeleteModal();
  });
  $('confirmDeleteProfileBtn')?.addEventListener('click', () => {
    if (pendingDeleteKey) {
      window.SoundBridge?.deleteProfile?.(pendingDeleteKey);
      renderProfilesList();
      window.onAudioDeviceChanged();
    }
    closeDeleteModal();
  });

  document.addEventListener('pointerdown', (e) => {
    const btn = e.target.closest('.btn, .chip, .nav-item, .header-power-btn, .center-power-btn, .icon-btn-sm, .m3-select-btn, .m3-menu-item, .app-row-main, .pick-item, .np-hint');
    if (!btn) return;
    if (btn.classList.contains('chip') || btn.classList.contains('m3-select-btn') || btn.classList.contains('m3-menu-item') || btn.classList.contains('icon-btn-sm')) {
      haptic('tap', 'nav');
    }
    btn.classList.add('is-pressed');
    clearTimeout(btn.__pt);
    btn.__pt = setTimeout(() => btn.classList.remove('is-pressed'), 140);
  }, { passive: true });

  if ($('sliderHapticsToggle')) $('sliderHapticsToggle').checked = sliderHapticsEnabled;
  if ($('navHapticsToggle')) $('navHapticsToggle').checked = navHapticsEnabled;

  if (window.SoundBridge?.isSystemDark) {
    systemDark = Boolean(window.SoundBridge.isSystemDark());
  }
  applyTheme(state.theme);
  requestAnimationFrame(() => updateEdgeBlur($(`view-${activeTab}`)));
  window.addEventListener('resize', () => updateEdgeBlur($(`view-${activeTab}`)));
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

  // ===================== APPS (per-app settings, per headphone) =====================
  const ACCESS_DISMISSED_KEY = 'soundpulse_access_dismissed_v1';
  const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => (
    { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]
  ));
  const iconCache = {};
  let appsData = { isHeadphone: false, apps: [], headphone: {}, nowPlaying: null, notifAccess: false };
  var appsRefreshTimer = null; // var: scheduled from onAudioDeviceChanged before this module runs

  function scheduleAppsRefresh(delay = 120) {
    clearTimeout(appsRefreshTimer);
    appsRefreshTimer = setTimeout(refreshApps, delay);
  }
  window.onAppsChanged = () => scheduleAppsRefresh(60);

  function iconUrl(pkg) {
    if (!(pkg in iconCache)) {
      try { iconCache[pkg] = window.SoundBridge?.getAppIcon?.(pkg) || ''; } catch { iconCache[pkg] = ''; }
    }
    return iconCache[pkg];
  }
  function letterHue(str) {
    let h = 0;
    for (let i = 0; i < str.length; i++) h = (h * 31 + str.charCodeAt(i)) % 360;
    return h;
  }
  function iconHtml(pkg, label) {
    const url = iconUrl(pkg);
    if (url) return `<img src="${url}" alt="" draggable="false" />`;
    const name = String(label || pkg || '?').trim();
    return `<span class="app-icon-letter" style="--hue:${letterHue(pkg || name)}">${esc(name.charAt(0).toUpperCase())}</span>`;
  }

  function fmtBal(v) {
    const n = Number(v) || 0;
    if (Math.abs(n) < 0.05) return 'Center';
    return `${n > 0 ? 'Right' : 'Left'} ${Math.abs(n).toFixed(1)} dB`;
  }
  function headVals() {
    const h = appsData.headphone || {};
    return { bal: Number(h.balanceDb || 0), boost: Math.round(Number(h.boostDb || 0)) };
  }
  function findApp(pkg) { return appsData.apps.find((a) => a.pkg === pkg) || null; }

  /** One-line description of what SoundPulse does for this app. */
  function describeApp(app, withValues = false) {
    if (!app) return { text: 'Follows headphone', kind: 'follow' };
    if (app.installed === false) return { text: 'Not installed', kind: 'off' };
    if (!app.enabled) return { text: 'Off · sound untouched', kind: 'off' };
    if (app.mode === 'custom') {
      return { text: `Custom · ${fmtBal(app.balanceDb)} · Boost +${Math.round(Number(app.boostDb || 0))} dB`, kind: 'custom' };
    }
    if (withValues) {
      const h = headVals();
      return { text: `Follows headphone · ${fmtBal(h.bal)} · Boost +${h.boost} dB`, kind: 'follow' };
    }
    return { text: 'Follows headphone', kind: 'follow' };
  }

  function refreshApps() {
    clearTimeout(appsRefreshTimer);
    try {
      const raw = window.SoundBridge?.getAppsState?.();
      if (raw) appsData = Object.assign({ apps: [] }, JSON.parse(raw));
    } catch {}
    if (!Array.isArray(appsData.apps)) appsData.apps = [];
    renderAppsTab();
    renderNowPlayingHint();
    renderNavBadge();
    if (sheetApp) syncSheetFromData();
    if (activeTab === 'settings') renderAccessSetting();
  }

  function renderNavBadge() {
    const n = appsData.isHeadphone ? appsData.apps.filter((a) => a.isNew).length : 0;
    const b = $('appsNavBadge');
    if (!b) return;
    b.textContent = n > 9 ? '9+' : String(n);
    b.classList.toggle('hidden', n === 0);
  }

  function clearNewBadges() {
    const fresh = appsData.apps.filter((a) => a.isNew);
    if (!fresh.length) return;
    fresh.forEach((a) => {
      a.isNew = false;
      saveRule(a, false);
    });
    renderNavBadge();
  }

  function saveRule(app, poke = true) {
    if (!window.SoundBridge?.saveAppRule) return;
    window.SoundBridge.saveAppRule(app.pkg, JSON.stringify({
      enabled: Boolean(app.enabled),
      mode: app.mode === 'custom' ? 'custom' : 'follow',
      balanceDb: Number(app.balanceDb || 0),
      boostDb: Number(app.boostDb || 0),
      isNew: Boolean(app.isNew),
      addedAt: app.addedAt,
      lastSeen: app.lastSeen
    }));
    if (poke) scheduleAppsRefresh(400);
  }

  function renderNowPlayingHint() {
    const hint = $('npHint');
    if (!hint) return;
    const pkg = appsData.nowPlaying;
    const app = pkg ? findApp(pkg) : null;
    const show = Boolean(appsData.isHeadphone && state.enabled && pkg && app && (app.mode === 'custom' || !app.enabled));
    hint.classList.toggle('hidden', !show);
    if (!show) return;
    const label = app.label || appsData.nowPlayingLabel || pkg;
    $('npHintIcon').innerHTML = iconHtml(pkg, label);
    $('npHintTitle').textContent = `${label} is playing`;
    $('npHintSub').textContent = app.enabled
      ? `Using its own settings · ${fmtBal(app.balanceDb)} · Boost +${Math.round(Number(app.boostDb || 0))} dB`
      : 'SoundPulse is off for this app';
    hint.classList.toggle('is-off', !app.enabled);
  }

  function renderAppsTab() {
    const isHp = Boolean(appsData.isHeadphone);
    $('appsContextTitle').textContent = isHp ? `Apps on ${appsData.deviceName || 'your headphones'}` : 'No Headphones Connected';
    $('appsContextSub').textContent = isHp
      ? 'Settings here apply only to this headphone'
      : 'Connect headphones to see and edit their app list';
    $('appsContext').classList.toggle('connected', isHp);
    $('addAppBtn').disabled = !isHp;

    // Now playing card
    const pkg = isHp ? appsData.nowPlaying : null;
    const npApp = pkg ? findApp(pkg) : null;
    $('npCard').classList.toggle('hidden', !pkg);
    if (pkg) {
      const label = npApp?.label || appsData.nowPlayingLabel || pkg;
      const iconEl = $('npCardIcon');
      if (iconEl.dataset.pkg !== pkg) {
        iconEl.innerHTML = iconHtml(pkg, label);
        iconEl.dataset.pkg = pkg;
      }
      $('npCardName').textContent = label;
      const d = describeApp(npApp);
      let metaText = 'SoundPulse is off';
      let valsText = '';
      if (state.enabled) {
        if (d.kind === 'off') {
          metaText = d.text;
        } else if (d.kind === 'custom') {
          metaText = 'Custom settings';
          valsText = `${fmtBal(npApp.balanceDb)} · Boost +${Math.round(Number(npApp.boostDb || 0))} dB`;
        } else {
          const h = headVals();
          metaText = 'Follows headphone';
          valsText = `${fmtBal(h.bal)} · Boost +${h.boost} dB`;
        }
      }
      $('npCardMeta').textContent = metaText;
      $('npCardVals').textContent = valsText;
      $('npCard').dataset.kind = state.enabled ? d.kind : 'off';
      $('npCardEdit').dataset.pkg = pkg;
    }

    // Notification access prompt
    const dismissed = localStorage.getItem(ACCESS_DISMISSED_KEY) === 'true';
    $('accessCard').classList.toggle('hidden', !isHp || appsData.notifAccess || dismissed);

    const count = isHp ? appsData.apps.length : 0;
    $('appsListLabel').textContent = count ? `Apps · ${count}` : 'Apps';
    renderAppsList();
  }

  function sortedApps() {
    const np = appsData.nowPlaying;
    return appsData.apps.slice().sort((a, b) => {
      if (a.pkg === np) return -1;
      if (b.pkg === np) return 1;
      return String(a.label || a.pkg).localeCompare(String(b.label || b.pkg), undefined, { sensitivity: 'base' });
    });
  }

  function buildAppRow(app) {
    const row = document.createElement('div');
    row.className = 'app-row';
    row.dataset.pkg = app.pkg;
    row.innerHTML = `
      <button type="button" class="app-row-main" aria-label="Edit ${esc(app.label || app.pkg)}">
        <span class="app-icon"></span>
        <span class="app-row-text">
          <span class="app-row-name"><span class="app-row-label"></span><span class="app-row-tags"></span></span>
          <span class="app-row-meta"></span>
        </span>
      </button>
      <label class="m3-switch" aria-label="Use SoundPulse for ${esc(app.label || app.pkg)}">
        <input type="checkbox" />
        <span class="m3-switch-track"></span>
      </label>`;
    row.querySelector('.app-icon').innerHTML = iconHtml(app.pkg, app.label);
    row.querySelector('.app-row-main').addEventListener('click', () => openAppSheet(row.dataset.pkg));
    row.querySelector('input').addEventListener('change', (e) => {
      const a = findApp(row.dataset.pkg);
      if (!a) return;
      a.enabled = e.target.checked;
      a.isNew = false;
      haptic(a.enabled ? 'toggle_on' : 'toggle_off', 'nav');
      patchAppRow(row, a);
      saveRule(a);
      renderNowPlayingHint();
      renderNavBadge();
    });
    return row;
  }

  function patchAppRow(row, app) {
    const playing = app.pkg === appsData.nowPlaying;
    const d = describeApp(app);
    row.classList.toggle('is-off', !app.enabled || app.installed === false);
    row.classList.toggle('is-playing', playing);
    row.querySelector('.app-row-label').textContent = app.label || app.pkg;
    const tags = [];
    if (playing) tags.push('<span class="tag tag-playing"><span class="eq-bars sm" aria-hidden="true"><i></i><i></i><i></i></span>Playing</span>');
    if (app.isNew) tags.push('<span class="tag tag-new">New</span>');
    const tagsEl = row.querySelector('.app-row-tags');
    const tagsHtml = tags.join('');
    if (tagsEl.innerHTML !== tagsHtml) tagsEl.innerHTML = tagsHtml;
    const meta = row.querySelector('.app-row-meta');
    meta.textContent = d.text;
    meta.dataset.kind = d.kind;
    const input = row.querySelector('input');
    if (input.checked !== Boolean(app.enabled)) input.checked = Boolean(app.enabled);
    input.disabled = app.installed === false;
  }

  function renderAppsList() {
    const el = $('appsList');
    if (!appsData.isHeadphone) {
      el.innerHTML = `
        <div class="apps-empty">
          <div class="apps-empty-icon">🎧</div>
          <div class="apps-empty-title">Connect your headphones</div>
          <div class="apps-empty-sub">Every headphone keeps its own list of apps and settings.</div>
        </div>`;
      return;
    }
    const apps = sortedApps();
    if (!apps.length) {
      el.innerHTML = `
        <div class="apps-empty">
          <div class="apps-empty-icon"><span class="eq-bars lg" aria-hidden="true"><i></i><i></i><i></i></span></div>
          <div class="apps-empty-title">No apps yet</div>
          <div class="apps-empty-sub">Play something in any music or video app and it will appear here automatically — or add one yourself.</div>
          <button type="button" class="btn btn-primary btn-sm" id="emptyAddAppBtn">Add app</button>
        </div>`;
      $('emptyAddAppBtn')?.addEventListener('click', openAddAppSheet);
      return;
    }
    el.querySelector('.apps-empty')?.remove();

    // Patch rows in place so switches keep their animation.
    const existing = new Map();
    el.querySelectorAll('.app-row').forEach((r) => existing.set(r.dataset.pkg, r));
    const wanted = new Set(apps.map((a) => a.pkg));
    existing.forEach((r, pkg) => { if (!wanted.has(pkg)) r.remove(); });

    apps.forEach((app, i) => {
      let row = existing.get(app.pkg);
      const isNewRow = !row;
      if (!row) row = buildAppRow(app);
      patchAppRow(row, app);
      const at = el.children[i];
      if (at !== row) el.insertBefore(row, at || null);
      if (isNewRow && el.dataset.ready === '1') {
        row.classList.add('row-enter');
        setTimeout(() => row.classList.remove('row-enter'), 450);
      }
    });
    el.dataset.ready = '1';
  }

  // ---------- Sheets (open / animated close) ----------
  function openSheet(backdrop) {
    clearTimeout(backdrop.__ct);
    backdrop.classList.remove('closing', 'hidden');
  }
  function closeSheet(backdrop, after) {
    if (!backdrop || backdrop.classList.contains('hidden')) { after?.(); return; }
    backdrop.classList.add('closing');
    clearTimeout(backdrop.__ct);
    backdrop.__ct = setTimeout(() => {
      backdrop.classList.remove('closing');
      backdrop.classList.add('hidden');
      after?.();
    }, 210);
  }

  // ---------- App settings sheet ----------
  let sheetApp = null;
  let sheetSaveTimer = null;
  let sheetLastSave = 0;

  function saveSheetApp(immediate = false) {
    if (!sheetApp) return;
    const doSave = () => {
      sheetLastSave = Date.now();
      const a = findApp(sheetApp.pkg);
      if (a) Object.assign(a, sheetApp);
      saveRule(sheetApp);
      renderNowPlayingHint();
      renderAppsList();
    };
    clearTimeout(sheetSaveTimer);
    if (immediate || Date.now() - sheetLastSave > 70) doSave();
    else sheetSaveTimer = setTimeout(doSave, 70);
  }

  function openAppSheet(pkg) {
    if (!appsData.isHeadphone || !pkg) return;
    let app = findApp(pkg);
    if (!app) {
      app = { pkg, label: appsData.nowPlayingLabel || pkg, enabled: true, mode: 'follow', balanceDb: 0, boostDb: 0, isNew: false };
      appsData.apps.push(app);
      saveRule(app);
    }
    sheetApp = { ...app, isNew: false };
    if (app.isNew) { app.isNew = false; saveRule(sheetApp, false); renderNavBadge(); renderAppsList(); }
    $('appSheetIcon').innerHTML = iconHtml(pkg, app.label);
    $('appSheetTitle').textContent = app.label || pkg;
    $('appSheetSub').textContent = `On ${appsData.deviceName || 'your headphones'}`;
    renderSheet();
    openSheet($('appSheetBackdrop'));
  }

  function syncSheetFromData() {
    // Keep follow-note values fresh if headphone settings changed elsewhere.
    if (!sheetApp) return;
    renderSheet(false);
  }

  function renderSheet(updateSliders = true) {
    const a = sheetApp;
    if (!a) return;
    $('appEnabledToggle').checked = Boolean(a.enabled);
    $('appEnableDesc').textContent = a.enabled ? 'Balance & boost are applied' : 'Off · this app’s sound is untouched';
    $('appModeWrap').classList.toggle('is-disabled', !a.enabled);
    document.querySelectorAll('#appModeWrap .seg-btn').forEach((b) => {
      const on = b.dataset.mode === (a.mode === 'custom' ? 'custom' : 'follow');
      b.classList.toggle('active', on);
      b.setAttribute('aria-checked', String(on));
    });
    const custom = a.mode === 'custom';
    $('appCustomWrap').classList.toggle('hidden', !custom);
    $('appFollowNote').classList.toggle('hidden', custom);
    const h = headVals();
    $('appFollowNote').innerHTML = `Uses <b>${esc(appsData.deviceName || 'headphone')}</b> settings from Menu<span class="follow-vals">${esc(fmtBal(h.bal))} · Boost +${h.boost} dB</span>`;

    const bal = clampBalance(a.balanceDb || 0);
    if (updateSliders) {
      $('appBalSlider').value = bal;
      $('appBoostSlider').value = Math.round(Number(a.boostDb || 0));
    }
    $('appBalLabel').textContent = Math.abs(bal) < 0.05
      ? '0.0 dB · Center'
      : (bal < 0 ? `${bal.toFixed(1)} dB · Left` : `+${bal.toFixed(1)} dB · Right`);
    $('appBoostVal').textContent = `+${Math.round(Number(a.boostDb || 0))} dB`;
  }

  function closeAppSheet() {
    if (sheetApp) saveSheetApp(true);
    closeSheet($('appSheetBackdrop'), () => { sheetApp = null; });
  }

  $('npCardEdit')?.addEventListener('click', (e) => openAppSheet(e.currentTarget.dataset.pkg));
  $('npHint')?.addEventListener('click', () => {
    const pkg = appsData.nowPlaying;
    haptic('tap', 'nav');
    switchTab('apps');
    setTimeout(() => openAppSheet(pkg), 260);
  });
  $('closeAppSheetBtn')?.addEventListener('click', closeAppSheet);
  $('appSheetBackdrop')?.addEventListener('click', (e) => { if (e.target === $('appSheetBackdrop')) closeAppSheet(); });

  $('appEnabledToggle')?.addEventListener('change', (e) => {
    if (!sheetApp) return;
    sheetApp.enabled = e.target.checked;
    haptic(sheetApp.enabled ? 'toggle_on' : 'toggle_off', 'nav');
    renderSheet(false);
    saveSheetApp(true);
  });

  document.querySelectorAll('#appModeWrap .seg-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      if (!sheetApp || !sheetApp.enabled) return;
      const mode = btn.dataset.mode;
      if (mode === sheetApp.mode) return;
      haptic('tick', 'nav');
      if (mode === 'custom' && Math.abs(Number(sheetApp.balanceDb || 0)) < 0.05 && !Number(sheetApp.boostDb || 0)) {
        // Start from what you hear now (the headphone settings).
        const h = headVals();
        sheetApp.balanceDb = clampBalance(h.bal);
        sheetApp.boostDb = h.boost;
      }
      sheetApp.mode = mode;
      renderSheet();
      saveSheetApp(true);
    });
  });

  let lastAppBal = null;
  $('appBalSlider')?.addEventListener('input', (e) => {
    if (!sheetApp) return;
    const next = clampBalance(e.target.value);
    if (next !== lastAppBal) haptic(next === 0 ? 'confirm' : 'tick', 'slider');
    lastAppBal = next;
    sheetApp.balanceDb = next;
    renderSheet(false);
    saveSheetApp();
  });
  const nudgeAppBal = (delta) => {
    if (!sheetApp) return;
    sheetApp.balanceDb = clampBalance(Number(sheetApp.balanceDb || 0) + delta);
    haptic(sheetApp.balanceDb === 0 ? 'confirm' : 'tick', 'slider');
    renderSheet();
    saveSheetApp(true);
  };
  $('appBalMinusBtn')?.addEventListener('click', () => nudgeAppBal(-0.1));
  $('appBalPlusBtn')?.addEventListener('click', () => nudgeAppBal(0.1));
  $('appBalCenterBtn')?.addEventListener('click', () => {
    if (!sheetApp) return;
    sheetApp.balanceDb = 0;
    haptic('confirm', 'slider');
    renderSheet();
    saveSheetApp(true);
  });
  $('appBoostSlider')?.addEventListener('input', (e) => {
    if (!sheetApp) return;
    const next = Number(e.target.value);
    if (next !== Number(sheetApp.boostDb)) haptic('tick', 'slider');
    sheetApp.boostDb = next;
    renderSheet(false);
    saveSheetApp();
  });

  $('removeAppBtn')?.addEventListener('click', () => {
    if (!sheetApp) return;
    const removed = { ...sheetApp };
    haptic('confirm', 'nav');
    clearTimeout(sheetSaveTimer);
    sheetApp = null;
    closeSheet($('appSheetBackdrop'));
    window.SoundBridge?.removeAppRule?.(removed.pkg);
    appsData.apps = appsData.apps.filter((a) => a.pkg !== removed.pkg);
    renderAppsTab();
    renderNowPlayingHint();
    renderNavBadge();
    showSnackbar(`${removed.label || removed.pkg} removed`, 'Undo', () => {
      appsData.apps.push(removed);
      saveRule(removed);
      renderAppsTab();
      renderNowPlayingHint();
    });
  });

  // ---------- Add app sheet ----------
  let installedApps = null;
  let iconObserver = null;

  function openAddAppSheet() {
    if (!appsData.isHeadphone) return;
    $('addAppSearch').value = '';
    $('pickList').innerHTML = '<div class="pick-loading"><span class="spinner"></span>Loading apps…</div>';
    openSheet($('addAppBackdrop'));
    // Let the sheet animate in before the (synchronous) bridge call.
    setTimeout(() => {
      if (!installedApps) {
        try { installedApps = JSON.parse(window.SoundBridge?.getInstalledApps?.() || '[]'); } catch { installedApps = []; }
      }
      renderPickList('');
    }, 220);
  }

  function renderPickList(query) {
    const list = $('pickList');
    const q = String(query || '').trim().toLowerCase();
    const added = new Set(appsData.apps.map((a) => a.pkg));
    const items = (installedApps || []).filter((a) => !q || a.label.toLowerCase().includes(q) || a.pkg.toLowerCase().includes(q));
    if (!items.length) {
      list.innerHTML = `<div class="pick-empty">No apps match “${esc(query)}”</div>`;
      return;
    }
    list.innerHTML = items.map((a) => `
      <button type="button" class="pick-item${added.has(a.pkg) ? ' is-added' : ''}" data-pkg="${esc(a.pkg)}">
        <span class="app-icon" data-icon="${esc(a.pkg)}" data-label="${esc(a.label)}"></span>
        <span class="pick-text">
          <span class="pick-name">${esc(a.label)}</span>
          <span class="pick-pkg">${esc(a.pkg)}</span>
        </span>
        <span class="pick-state">${added.has(a.pkg)
          ? '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"><path d="M5 12l5 5L20 7" /></svg>Added'
          : '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linecap="round"><path d="M12 5v14M5 12h14" /></svg>'}</span>
      </button>`).join('');

    // Lazy-load icons as rows scroll into view.
    iconObserver?.disconnect();
    iconObserver = new IntersectionObserver((entries) => {
      entries.forEach((en) => {
        if (!en.isIntersecting) return;
        const el = en.target;
        iconObserver.unobserve(el);
        el.innerHTML = iconHtml(el.dataset.icon, el.dataset.label);
      });
    }, { root: list.closest('.sheet-body'), rootMargin: '120px 0px' });
    list.querySelectorAll('[data-icon]').forEach((el) => iconObserver.observe(el));

    list.querySelectorAll('.pick-item').forEach((btn) => {
      btn.addEventListener('click', () => {
        const pkg = btn.dataset.pkg;
        haptic('confirm', 'nav');
        if (!added.has(pkg)) {
          const meta = (installedApps || []).find((a) => a.pkg === pkg);
          const app = { pkg, label: meta?.label || pkg, enabled: true, mode: 'follow', balanceDb: 0, boostDb: 0, isNew: false, installed: true };
          appsData.apps.push(app);
          saveRule(app);
          renderAppsTab();
        }
        closeSheet($('addAppBackdrop'), () => openAppSheet(pkg));
      });
    });
  }

  $('addAppBtn')?.addEventListener('click', openAddAppSheet);
  $('closeAddAppBtn')?.addEventListener('click', () => closeSheet($('addAppBackdrop')));
  $('addAppBackdrop')?.addEventListener('click', (e) => { if (e.target === $('addAppBackdrop')) closeSheet($('addAppBackdrop')); });
  let searchTimer = null;
  $('addAppSearch')?.addEventListener('input', (e) => {
    clearTimeout(searchTimer);
    const v = e.target.value;
    searchTimer = setTimeout(() => renderPickList(v), 90);
  });

  // ---------- Notification access ----------
  $('grantAccessBtn')?.addEventListener('click', () => {
    haptic('tap', 'nav');
    window.SoundBridge?.openNotificationAccess?.();
  });
  $('accessHelpBtn')?.addEventListener('click', () => {
    $('accessHelp').classList.toggle('hidden');
    updateEdgeBlur($(`view-${activeTab}`));
  });
  $('openAppInfoBtn')?.addEventListener('click', () => window.SoundBridge?.openAppInfo?.());
  $('dismissAccessBtn')?.addEventListener('click', () => {
    localStorage.setItem(ACCESS_DISMISSED_KEY, 'true');
    haptic('tap', 'nav');
    closeCardAnimated($('accessCard'));
  });
  $('accessSettingBtn')?.addEventListener('click', () => {
    haptic('tap', 'nav');
    window.SoundBridge?.openNotificationAccess?.();
  });

  function closeCardAnimated(el) {
    if (!el) return;
    el.classList.add('card-leave');
    setTimeout(() => {
      el.classList.remove('card-leave');
      el.classList.add('hidden');
      updateEdgeBlur($(`view-${activeTab}`));
    }, 220);
  }

  function renderAccessSetting() {
    const desc = $('accessSettingDesc');
    const btn = $('accessSettingBtn');
    if (!desc || !btn) return;
    const on = Boolean(appsData.notifAccess);
    desc.textContent = on
      ? 'On · VLC, YouTube & other video apps are recognised'
      : 'Off · only music apps are recognised';
    btn.textContent = on ? 'Manage' : 'Allow';
  }

  // ---------- Snackbar ----------
  let snackTimer = null;
  let snackAction = null;
  function showSnackbar(text, actionLabel, onAction) {
    const sb = $('snackbar');
    $('snackbarText').textContent = text;
    $('snackbarAction').textContent = actionLabel || '';
    $('snackbarAction').classList.toggle('hidden', !actionLabel);
    snackAction = onAction || null;
    sb.classList.remove('hidden', 'leaving');
    clearTimeout(snackTimer);
    snackTimer = setTimeout(hideSnackbar, 4500);
  }
  function hideSnackbar() {
    const sb = $('snackbar');
    if (sb.classList.contains('hidden')) return;
    sb.classList.add('leaving');
    clearTimeout(snackTimer);
    snackTimer = setTimeout(() => { sb.classList.add('hidden'); sb.classList.remove('leaving'); }, 200);
    snackAction = null;
  }
  $('snackbarAction')?.addEventListener('click', () => {
    const fn = snackAction;
    haptic('confirm', 'nav');
    hideSnackbar();
    fn?.();
  });

  refreshApps();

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
    if ($('updateStatusText')) {
      $('updateStatusText').textContent = 'Download failed. Check internet.';
      $('updateStatusText').classList.remove('hidden');
    }
  };

  async function checkForUpdate(manual = false) {
    const statusEl = $('updateStatusText');
    if (manual && statusEl) {
      statusEl.textContent = 'Checking for updates…';
      statusEl.classList.remove('hidden');
    }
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
        if (statusEl) {
          statusEl.textContent = `Update available: v${data.versionName}`;
          statusEl.classList.remove('hidden');
        }
      } else if (statusEl) {
        if (manual) {
          statusEl.textContent = 'You are on the latest version';
          statusEl.classList.remove('hidden');
        } else {
          statusEl.textContent = '';
          statusEl.classList.add('hidden');
        }
      }
    } catch {
      if (statusEl) {
        if (manual) {
          statusEl.textContent = 'Could not reach update server';
          statusEl.classList.remove('hidden');
        } else {
          statusEl.textContent = '';
          statusEl.classList.add('hidden');
        }
      }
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
