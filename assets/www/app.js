(() => {
  const $ = (id) => document.getElementById(id);
  const THEME_KEY = 'soundpulse_theme_v1';
  const UPDATE_URL = 'https://soundpulse-updates.vercel.app/version.json';
  const APP_VERSION_CODE = 3;
  const APP_VERSION_NAME = '1.2.0';

  const state = {
    deviceKey: 'speaker',
    deviceName: 'No Headphones Connected',
    isHeadphone: false,
    enabled: true,
    leftDb: 0,
    rightDb: 0,
    boostDb: 0,
    leftClarityDb: 0,
    rightClarityDb: 0,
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

  // Draggable Bottom Navbar (finger scrub switches tabs smoothly)
  const bottomNav = document.querySelector('.bottom-nav');
  if (bottomNav) {
    let navDragging = false;
    const pickTabAtX = (clientX) => {
      const rect = bottomNav.getBoundingClientRect();
      const rel = Math.max(0, Math.min(0.999, (clientX - rect.left) / rect.width));
      const idx = Math.floor(rel * TABS.length);
      if (TABS[idx] && TABS[idx] !== activeTab) {
        switchTab(TABS[idx]);
      }
    };
    bottomNav.addEventListener('pointerdown', (e) => {
      navDragging = true;
      pickTabAtX(e.clientX);
    }, { passive: true });
    bottomNav.addEventListener('pointermove', (e) => {
      if (!navDragging) return;
      pickTabAtX(e.clientX);
    }, { passive: true });
    const stopNavDrag = () => { navDragging = false; };
    bottomNav.addEventListener('pointerup', stopNavDrag, { passive: true });
    bottomNav.addEventListener('pointercancel', stopNavDrag, { passive: true });
  }

  // Whole-App Overscroll Spring Bounce (top & bottom on every tab)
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
        const damped = Math.round(Math.pow(Math.abs(dy), 0.72) * 0.65) * dir;
        const clamped = Math.max(-60, Math.min(60, damped));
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

  function syncUI(statusObj) {
    $('boostSlider').value = state.boostDb;
    $('leftClaritySlider').value = state.leftClarityDb;
    $('rightClaritySlider').value = state.rightClarityDb;
    $('limiterToggle').checked = Boolean(state.limiter);

    const diff = state.rightDb - state.leftDb;
    $('balanceSlider').value = Math.max(-100, Math.min(100, Math.round((diff / 24) * 100)));

    $('boostDbVal').textContent = `+${state.boostDb} dB`;
    $('leftClarityDbVal').textContent = `+${state.leftClarityDb.toFixed(1)} dB`;
    $('rightClarityDbVal').textContent = `+${state.rightClarityDb.toFixed(1)} dB`;

    $('calibLeftVal').textContent = `${state.leftDb >= 0 ? '+' : ''}${state.leftDb.toFixed(1)} dB`;
    $('calibRightVal').textContent = `${state.rightDb >= 0 ? '+' : ''}${state.rightDb.toFixed(1)} dB`;
    $('calibClarityVal').textContent = `L+${state.leftClarityDb.toFixed(1)} / R+${state.rightClarityDb.toFixed(1)}`;
    const pctPos = Math.max(8, Math.min(92, 50 + (diff / 24) * 42));
    $('calibCenterDot').style.left = `${pctPos}%`;

    if (Math.abs(diff) < 0.25) {
      $('balanceLabel').textContent = 'Balanced · Center';
    } else if (diff < 0) {
      $('balanceLabel').textContent = `Shifted Left (+${Math.abs(diff).toFixed(1)} dB)`;
    } else {
      $('balanceLabel').textContent = `Shifted Right (+${diff.toFixed(1)} dB)`;
    }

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
    const pill = $('engineStatusPill');

    if (state.isHeadphone) {
      banner.classList.add('connected');
      balWrap.classList.remove('bypassed');
      gainWrap.classList.remove('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = state.deviceName;
      $('deviceSub').textContent = 'Saved profile for this headphone only';
      pill.classList.remove('hidden');

      if (!state.enabled) {
        pill.textContent = 'Paused';
        pill.classList.remove('live');
      } else if (statusObj && (statusObj.dpAttached || statusObj.leAttached)) {
        pill.textContent = statusObj.dpAttached ? 'Active · Headphone' : 'Active · Boost';
        pill.classList.add('live');
      } else if (statusObj && statusObj.error) {
        pill.textContent = 'Device Restricted';
        pill.classList.remove('live');
        $('deviceNote').textContent = `Audio effect note: ${statusObj.error}`;
      } else {
        pill.textContent = 'Active · Headphone';
        pill.classList.add('live');
      }
    } else {
      banner.classList.remove('connected');
      balWrap.classList.add('bypassed');
      gainWrap.classList.add('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = 'No Headphones Connected';
      $('deviceSub').textContent = 'Connect wired, USB, or Bluetooth headphones to adjust';
      pill.classList.add('hidden');
      pill.classList.remove('live');
    }

    if (activeTab === 'settings') renderProfilesList();
  }

  window.onAudioDeviceChanged = () => {
    if (!window.SoundBridge?.getActiveDeviceAndProfile) {
      syncUI(null);
      return;
    }
    try {
      const data = JSON.parse(window.SoundBridge.getActiveDeviceAndProfile());
      state.deviceKey = data.deviceKey || 'speaker';
      state.deviceName = data.deviceName || 'No Headphones Connected';
      state.isHeadphone = Boolean(data.isHeadphone);
      const p = data.profile || {};
      state.enabled = p.enabled !== undefined ? Boolean(p.enabled) : true;
      state.leftDb = Number(p.leftDb || 0);
      state.rightDb = Number(p.rightDb || 0);
      state.boostDb = Number(p.boostDb || 0);
      state.leftClarityDb = Number(p.leftClarityDb ?? p.clarityDb ?? 0);
      state.rightClarityDb = Number(p.rightClarityDb || 0);
      state.limiter = p.limiter !== undefined ? Boolean(p.limiter) : true;
      state.preset = p.preset !== undefined ? String(p.preset) : 'balanced';
      syncUI(data);
    } catch {}
  };

  function pushToNative() {
    syncUI(null);
    if (!state.isHeadphone || !window.SoundBridge?.applyDeviceSettings) return;
    window.SoundBridge.applyDeviceSettings(
      state.deviceKey,
      state.deviceName,
      Boolean(state.enabled),
      Number(state.leftDb),
      Number(state.rightDb),
      Number(state.boostDb),
      Number(state.leftClarityDb),
      Number(state.rightClarityDb),
      Boolean(state.limiter),
      String(state.preset || '')
    );
    setTimeout(() => {
      if (window.SoundBridge?.getActiveDeviceAndProfile) {
        try {
          syncUI(JSON.parse(window.SoundBridge.getActiveDeviceAndProfile()));
        } catch {}
      }
    }, 160);
  }

  $('balanceSlider').addEventListener('input', (e) => {
    const v = Number(e.target.value);
    state.preset = '';
    if (v <= 0) {
      state.leftDb = 0;
      state.rightDb = Number(((v / 100) * 24).toFixed(1));
    } else {
      state.rightDb = 0;
      state.leftDb = Number(((-v / 100) * 24).toFixed(1));
    }
    pushToNative();
  });

  $('leftClaritySlider').addEventListener('input', (e) => { state.preset = ''; state.leftClarityDb = Number(e.target.value); pushToNative(); });
  $('rightClaritySlider').addEventListener('input', (e) => { state.preset = ''; state.rightClarityDb = Number(e.target.value); pushToNative(); });
  $('boostSlider').addEventListener('input', (e) => { state.preset = ''; state.boostDb = Number(e.target.value); pushToNative(); });
  $('limiterToggle').addEventListener('change', (e) => { state.limiter = e.target.checked; pushToNative(); });
  $('autoApplyToggle').addEventListener('change', (e) => { window.SoundBridge?.setAutoApply?.(e.target.checked); });

  $('centerBtn').addEventListener('click', () => {
    state.leftDb = 0;
    state.rightDb = 0;
    state.preset = 'balanced';
    pushToNative();
  });

  $('resetAllBtn').addEventListener('click', () => {
    if (!state.isHeadphone) return;
    state.enabled = true;
    state.leftDb = 0;
    state.rightDb = 0;
    state.boostDb = 0;
    state.leftClarityDb = 0;
    state.rightClarityDb = 0;
    state.limiter = true;
    state.preset = 'balanced';
    pushToNative();
  });

  $('headerPowerBtn').addEventListener('click', () => {
    state.enabled = !state.enabled;
    pushToNative();
  });

  $('centerPowerBtn').addEventListener('click', () => {
    state.enabled = true;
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
      if (p === 'balanced') { state.leftDb = 0; state.rightDb = 0; state.boostDb = 0; state.leftClarityDb = 0; state.rightClarityDb = 0; }
      else if (p === 'right-trim') { state.leftDb = 0; state.rightDb = -3; state.boostDb = 0; state.leftClarityDb = 0; state.rightClarityDb = 0; }
      else if (p === 'left-clarity') { state.leftDb = 0; state.rightDb = -2.5; state.boostDb = 0; state.leftClarityDb = 3.5; state.rightClarityDb = 0; }
      else if (p === 'loud') { state.leftDb = 0; state.rightDb = 0; state.boostDb = 10; }
      else if (p === 'max') { state.leftDb = 0; state.rightDb = 0; state.boostDb = 15; }
      pushToNative();
    });
  });

  $('testLeftBtn').addEventListener('click', () => window.SoundBridge?.playTestTone('left'));
  $('testStereoBtn').addEventListener('click', () => window.SoundBridge?.playTestTone('stereo'));
  $('testRightBtn').addEventListener('click', () => window.SoundBridge?.playTestTone('right'));

  $('mediaVolSlider').addEventListener('input', (e) => {
    const pct = Number(e.target.value);
    $('mediaVolVal').textContent = `${pct}%`;
    window.SoundBridge?.setMediaVolumePercent(pct);
  });

  // Guided 2-Step Center-Lock Calibration
  const calibSheet = $('calibSheetBackdrop');
  function closeCalib() {
    calibSheet.classList.add('hidden');
    window.SoundBridge?.stopCalibrationTone?.();
  }

  $('openCalibBtn').addEventListener('click', () => {
    if (!state.isHeadphone) return;
    state.enabled = true;
    $('calibStepLabel').textContent = 'Step 1 of 2 · Voice Center Lock';
    $('calibDesc').textContent =
      'Listen to the warm tone playing in both ears. Tap "Pulls Right" if you hear it more on the right until it sits dead-center.';
    $('calibStep1Actions').classList.remove('hidden');
    $('calibStep2Actions').classList.add('hidden');
    calibSheet.classList.remove('hidden');
    pushToNative();
    window.SoundBridge?.startCalibrationTone?.('voice');
  });

  $('closeCalibBtn').addEventListener('click', closeCalib);
  calibSheet.addEventListener('click', (e) => { if (e.target === calibSheet) closeCalib(); });

  $('calibRightBtn').addEventListener('click', () => {
    state.preset = '';
    if (state.leftDb > 0) state.leftDb = Math.max(0, Number((state.leftDb - 0.5).toFixed(1)));
    else state.rightDb = Math.max(-24, Number((state.rightDb - 0.5).toFixed(1)));
    pushToNative();
  });

  $('calibLeftBtn').addEventListener('click', () => {
    state.preset = '';
    if (state.rightDb < 0) state.rightDb = Math.min(0, Number((state.rightDb + 0.5).toFixed(1)));
    else state.leftDb = Math.max(-24, Number((state.leftDb - 0.5).toFixed(1)));
    pushToNative();
  });

  $('calibCenterDoneBtn').addEventListener('click', () => {
    $('calibStepLabel').textContent = 'Step 2 of 2 · Speech Clarity Check';
    $('calibDesc').textContent =
      'Now listen to the high clarity tone. Boost whichever ear feels slightly less sharp until clarity is balanced.';
    $('calibStep1Actions').classList.add('hidden');
    $('calibStep2Actions').classList.remove('hidden');
    window.SoundBridge?.startCalibrationTone?.('clarity');
  });

  $('calibLeftClarityBtn').addEventListener('click', () => { state.leftClarityDb = Math.min(6, Number((state.leftClarityDb + 0.5).toFixed(1))); pushToNative(); });
  $('calibRightClarityBtn').addEventListener('click', () => { state.rightClarityDb = Math.min(6, Number((state.rightClarityDb + 0.5).toFixed(1))); pushToNative(); });
  $('calibFinishBtn').addEventListener('click', () => { pushToNative(); closeCalib(); });

  // Saved Headphone Profiles (in Settings tab)
  function renderProfilesList() {
    const el = $('profilesList');
    if (!el) return;
    let list = [];
    try {
      list = JSON.parse(window.SoundBridge?.getAllProfiles?.() || '[]');
    } catch {}
    if (!list.length) {
      el.innerHTML = '<p class="calib-desc">No saved headphones yet. Connect wired, USB, or Bluetooth headphones and adjust your balance to save its profile automatically.</p>';
      return;
    }
    el.innerHTML = list.map((p) => {
      const activeTag = p.deviceKey === state.deviceKey ? ' · Connected' : '';
      const l = Number(p.leftDb || 0).toFixed(1);
      const r = Number(p.rightDb || 0).toFixed(1);
      const b = Math.round(Number(p.boostDb || 0));
      const lc = Number(p.leftClarityDb ?? p.clarityDb ?? 0).toFixed(1);
      const rc = Number(p.rightClarityDb || 0).toFixed(1);
      return `
        <div class="profile-item" data-key="${String(p.deviceKey || '').replace(/"/g, '&quot;')}">
          <div class="profile-item-info">
            <div class="profile-item-name">🎧 ${p.deviceName || p.deviceKey}${activeTag}</div>
            <div class="profile-item-meta">L ${l} / R ${r} dB · Clarity L+${lc}/R+${rc} · Boost +${b} dB</div>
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
    const btn = e.target.closest('.btn, .chip, .nav-item, .header-power-btn, .center-power-btn, .calib-hero-btn, .icon-btn-sm, .m3-select-btn');
    if (!btn) return;
    btn.classList.add('is-pressed');
    clearTimeout(btn.__pt);
    btn.__pt = setTimeout(() => btn.classList.remove('is-pressed'), 140);
  }, { passive: true });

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

  // OTA In-App Updater (Vercel static endpoint: https://soundpulse-updates.vercel.app)
  let pendingUpdateUrl = null;
  const updateSheet = $('updateSheetBackdrop');

  window.__onUpdateProgress = (pct) => {
    $('updateProgressWrap')?.classList.remove('hidden');
    if ($('updateProgressBar')) $('updateProgressBar').style.width = `${pct}%`;
    if ($('installUpdateBtn')) $('installUpdateBtn').textContent = `Downloading ${pct}%`;
  };
  window.__onUpdateReady = () => {
    if ($('installUpdateBtn')) {
      $('installUpdateBtn').disabled = false;
      $('installUpdateBtn').textContent = 'Install';
    }
  };
  window.__onUpdateError = () => {
    if ($('installUpdateBtn')) {
      $('installUpdateBtn').disabled = false;
      $('installUpdateBtn').textContent = 'Retry';
    }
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
        if ($('installUpdateBtn')) {
          $('installUpdateBtn').disabled = false;
          $('installUpdateBtn').textContent = 'Update Now';
        }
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
