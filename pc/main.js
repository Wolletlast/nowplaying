'use strict';
// Окно-оверлей NowPlaying (Electron). Вся логика приёма данных - в server.js, интерфейс - в ui/index.html.
const { app, BrowserWindow, Tray, Menu, nativeImage, screen, dialog, shell, ipcMain, desktopCapturer } = require('electron');
const os = require('os');
const path = require('path');
const NPTheme = require('./theme');
const server = require('./server');
const pcmedia = require('./pcmedia');
const snap = require('./snap');

const BASE_W = 420;
const BASE_H = 150;
const MARGIN = 16;

let win = null;
let tray = null;
let settingsWin = null;
let themeWin = null;
let audioWin = null;
let applying = false;
let pinned = false;                       // показывать карточку независимо от того, играет ли музыка
let lastActive = 0;
const startedAt = Date.now();

const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => { pinned = true; updateVisibility(); });
  app.on('window-all-closed', (e) => e.preventDefault());   // окно только прячем, программа живёт в трее
  app.whenReady().then(init);
}

async function init() {
  server.setConfigDir(app.getPath('userData'));
  try {
    await server.start();
  } catch (e) {
    dialog.showErrorBox('NowPlaying', `Не удалось запустить сервер на порту ${server.PORT}: ${e.message}`);
    app.quit();
    return;
  }
  createWindow();
  createAudioWindow();
  createTray();
  server.bus.on('config', onConfig);
  server.bus.on('state', onState);
  server.bus.on('quit', () => app.quit());
  server.bus.on('open-settings', openSettings);
  server.bus.on('open-theme', openTheme);
  server.bus.on('theme', onTheme);
  app.on('before-quit', () => { stopGlass(); server.flushTheme(); });
  server.bus.on('open-external', (url) => { if (/^ms-settings:[a-z-]+$/.test(url)) shell.openExternal(url).catch(() => {}); });
  pcmedia.attach(server, app.getPath('userData'));
  setInterval(updateVisibility, 1500);
  applyAutostart();
  onTheme();
}

function createWindow() {
  win = new BrowserWindow({
    width: BASE_W, height: BASE_H, useContentSize: true,
    frame: false, transparent: true, backgroundColor: '#00000000', hasShadow: false,
    resizable: false, maximizable: false, minimizable: false, fullscreenable: false,
    skipTaskbar: true, alwaysOnTop: true, show: false,
    webPreferences: { backgroundThrottling: false, preload: path.join(__dirname, 'preload.js') },
  });
  win.setAlwaysOnTop(true, 'screen-saver');
  win.setMenuBarVisibility(false);
  win.loadURL(`http://127.0.0.1:${server.PORT}/`);
  win.webContents.on('did-finish-load', () => { applyLayout(); updateVisibility(); });
  ipcMain.on('np-drag', (e, phase) => {
    if (!win || win.isDestroyed() || e.sender !== win.webContents) return;
    if (phase === 'start') dragStart();
    else if (phase === 'end') dragEnd();
  });
}

// Невидимое окно-«динамик»: играет звук, который телефон присылает на ПК (ui/player.html).
function createAudioWindow() {
  audioWin = new BrowserWindow({
    show: false, width: 200, height: 100, skipTaskbar: true,
    webPreferences: { backgroundThrottling: false, autoplayPolicy: 'no-user-gesture-required' },
  });
  audioWin.loadURL(`http://127.0.0.1:${server.PORT}/player`);
  audioWin.on('closed', () => { audioWin = null; });
}

function createTray() {
  const icon = nativeImage.createFromPath(path.join(__dirname, 'tray.png'));
  tray = new Tray(icon);
  tray.setToolTip('NowPlaying');
  const rebuild = () => tray.setContextMenu(Menu.buildFromTemplate([
    { label: pinned ? 'Скрывать, когда ничего не играет' : 'Всегда показывать карточку',
      click: () => { pinned = !pinned; updateVisibility(); rebuild(); } },
    { label: 'Настройки…', click: () => { openSettings(); } },
    { label: 'Оформление…', click: () => { openTheme(); } },
    { type: 'separator' },
    { label: 'Выход', click: () => app.quit() },
  ]));
  rebuild();
  tray.on('click', () => { pinned = !pinned; updateVisibility(); rebuild(); });
}

function openSettings() {
  if (settingsWin && !settingsWin.isDestroyed()) {
    if (settingsWin.isMinimized()) settingsWin.restore();
    settingsWin.show();
    settingsWin.focus();
    return;
  }
  settingsWin = new BrowserWindow({
    width: 560, height: 740, minWidth: 420, minHeight: 480,
    title: 'NowPlaying — настройки', backgroundColor: '#0d0b1c', autoHideMenuBar: true,
    webPreferences: { backgroundThrottling: true },
  });
  settingsWin.setMenuBarVisibility(false);
  settingsWin.loadURL(`http://127.0.0.1:${server.PORT}/settings`);
  settingsWin.on('closed', () => { settingsWin = null; });
}

function openTheme() {
  if (themeWin && !themeWin.isDestroyed()) {
    if (themeWin.isMinimized()) themeWin.restore();
    themeWin.show();
    themeWin.focus();
    return;
  }
  themeWin = new BrowserWindow({
    width: 1000, height: 780, minWidth: 760, minHeight: 560,
    title: 'NowPlaying — оформление', backgroundColor: '#14131f', autoHideMenuBar: true,
    webPreferences: { backgroundThrottling: true },
  });
  themeWin.setMenuBarVisibility(false);
  themeWin.loadURL(`http://127.0.0.1:${server.PORT}/theme-editor`);
  themeWin.on('closed', () => { themeWin = null; updateVisibility(); });
  updateVisibility();   // пока конфигуратор открыт, карточка остаётся на экране
}

// ---------- Liquid Glass: кадры рабочего стола под карточкой ----------
// Карточка исключается из захвата экрана (setContentProtection), поэтому в кадре виден именно стол под ней.
// Кадр уменьшается, вырезается область карточки с запасом по краям и отправляется в окно, где он размывается.
// Работает на Windows 10 версии 2004 (сборка 19041) и новее, включая Windows 11.
const GLASS_PAD = 32;       // запас вокруг карточки, DIP (нужен, чтобы размытие не светлело на краях)
const GLASS_SCALE = 0.5;    // во сколько раз уменьшается снимок экрана
let glassOn = false;
let glassTimer = null;

const glassSupported = () => process.platform === 'win32' && parseInt(String(os.release()).split('.')[2], 10) >= 19041;

function glassStatus(state, text) { server.setGlassStatus({ state, text }); }

function onTheme() {
  if (!win || win.isDestroyed()) return;
  const want = NPTheme.resolve(server.getTheme()).el.card.glass === true;
  if (want && !glassOn) startGlass();
  else if (!want && glassOn) stopGlass();
  else if (!want) glassStatus('off', '');
}

function startGlass() {
  if (!glassSupported()) {
    glassStatus('unsupported', 'Стекло с рабочим столом работает на Windows 10 (2004) и новее. Сейчас вместо стола используется размытая обложка.');
    if (win && !win.isDestroyed()) win.webContents.send('np-glass', { ok: false });
    return;
  }
  glassOn = true;
  try { win.setContentProtection(true); } catch (_) { /* не критично */ }
  glassStatus('ok', 'Стекло размывает реальный рабочий стол. Карточка скрыта от записи экрана и скриншотов.');
  glassTick();
}

function stopGlass() {
  glassOn = false;
  clearTimeout(glassTimer);
  glassTimer = null;
  try { if (win && !win.isDestroyed()) win.setContentProtection(false); } catch (_) { /* окно закрыто */ }
  glassStatus('off', '');
}

async function glassTick() {
  if (!glassOn) return;
  const t0 = Date.now();
  try {
    await captureGlassFrame();
  } catch (e) {
    glassStatus('error', 'Не удалось снять рабочий стол: ' + (e && e.message ? e.message : e) + '. Используется размытая обложка.');
    if (win && !win.isDestroyed()) win.webContents.send('np-glass', { ok: false });
  }
  if (!glassOn) return;
  const fps = NPTheme.resolve(server.getTheme()).glass.fps;
  glassTimer = setTimeout(glassTick, Math.max(40, 1000 / fps - (Date.now() - t0)));
}

async function captureGlassFrame() {
  if (!win || win.isDestroyed() || !win.isVisible() || drag) return;
  const b = win.getBounds();
  const d = screen.getDisplayMatching(b);
  const sf = d.scaleFactor || 1;
  const tw = Math.max(640, Math.round(d.bounds.width * sf * GLASS_SCALE));
  const th = Math.max(360, Math.round(d.bounds.height * sf * GLASS_SCALE));
  const sources = await desktopCapturer.getSources({ types: ['screen'], thumbnailSize: { width: tw, height: th }, fetchWindowIcons: false });
  const src = sources.find((x) => x.display_id === String(d.id)) || sources[0];
  if (!src || src.thumbnail.isEmpty()) throw new Error('экран недоступен');
  const size = src.thumbnail.getSize();
  const rx = size.width / d.bounds.width;
  const ry = size.height / d.bounds.height;

  // нужная область: окно с запасом, обрезанная по границам монитора
  const x0 = Math.max(b.x - GLASS_PAD, d.bounds.x);
  const y0 = Math.max(b.y - GLASS_PAD, d.bounds.y);
  const x1 = Math.min(b.x + b.width + GLASS_PAD, d.bounds.x + d.bounds.width);
  const y1 = Math.min(b.y + b.height + GLASS_PAD, d.bounds.y + d.bounds.height);
  if (x1 - x0 < 8 || y1 - y0 < 8) return;
  const rect = {
    x: Math.max(0, Math.round((x0 - d.bounds.x) * rx)), y: Math.max(0, Math.round((y0 - d.bounds.y) * ry)),
    width: Math.max(1, Math.round((x1 - x0) * rx)), height: Math.max(1, Math.round((y1 - y0) * ry)),
  };
  rect.width = Math.min(rect.width, size.width - rect.x);
  rect.height = Math.min(rect.height, size.height - rect.y);
  const jpeg = src.thumbnail.crop(rect).toJPEG(72);

  const k = BASE_W / b.width;     // пикселей интерфейса на один DIP (окно масштабируется через zoom)
  if (!win || win.isDestroyed()) return;
  win.webContents.send('np-glass', { ok: true, jpeg, ox: (x0 - b.x) * k, oy: (y0 - b.y) * k, cw: (x1 - x0) * k, ch: (y1 - y0) * k });
}

// ---------- расположение ----------
function applyLayout() {
  if (!win) return;
  stopFlight();
  const cfg = server.getConfig();
  const s = cfg.scale / 100;
  const w = Math.round(BASE_W * s);
  const h = Math.round(BASE_H * s);

  applying = true;
  win.webContents.setZoomFactor(s);
  win.setContentSize(w, h);

  let x;
  let y;
  if (cfg.corner === 'custom' && cfg.pos) {
    const wa = screen.getDisplayMatching({ x: cfg.pos.x, y: cfg.pos.y, width: w, height: h }).workArea;
    x = clamp(cfg.pos.x, wa.x, wa.x + wa.width - w);
    y = clamp(cfg.pos.y, wa.y, wa.y + wa.height - h);
  } else {
    const wa = screen.getPrimaryDisplay().workArea;
    x = cfg.corner.endsWith('l') ? wa.x + MARGIN : wa.x + wa.width - w - MARGIN;
    y = cfg.corner.startsWith('t') ? wa.y + MARGIN : wa.y + wa.height - h - MARGIN;
  }
  win.setPosition(Math.round(x), Math.round(y));
  setTimeout(() => { applying = false; }, 400);
}

// ---------- перетаскивание: бросок к углу ----------
// Пока карточка «взята», окно следует за курсором (опрос ~120 Гц). При отпускании по скорости
// и положению выбирается угол, окно летит к нему на пружине и встаёт с отступом MARGIN от краёв.
let drag = null;
let flight = null;

function stopFlight() {
  if (flight) { clearInterval(flight.timer); flight = null; }
}

function dragStart() {
  if (!win || win.isDestroyed()) return;
  stopFlight();
  if (drag) clearInterval(drag.timer);
  const b = win.getBounds();
  const c = screen.getCursorScreenPoint();
  drag = { offX: c.x - b.x, offY: c.y - b.y, w: b.width, h: b.height, x0: b.x, y0: b.y, samples: [], moved: false, timer: null };
  const tick = () => {
    if (!drag || win.isDestroyed()) return;
    const p = screen.getCursorScreenPoint();
    const x = p.x - drag.offX;
    const y = p.y - drag.offY;
    drag.samples.push({ t: performance.now(), x, y });
    if (drag.samples.length > 16) drag.samples.shift();
    if (!drag.moved && Math.hypot(x - drag.x0, y - drag.y0) > 4) drag.moved = true;   // меньше 4 px - это просто клик
    if (drag.moved) win.setBounds({ x, y, width: drag.w, height: drag.h });
  };
  drag.timer = setInterval(tick, 8);
  tick();
}

function dragEnd() {
  if (!drag) return;
  const d = drag;
  drag = null;
  clearInterval(d.timer);
  if (!win || win.isDestroyed() || !d.moved) return;

  const b = win.getBounds();
  const v = snap.velocity(d.samples, performance.now());
  const display = screen.getDisplayNearestPoint({ x: b.x + b.width / 2, y: b.y + b.height / 2 });
  const corner = snap.pickCorner(b, v, display.workArea);
  const to = snap.cornerPos(corner, b, display.workArea, MARGIN);
  const f = snap.makeFlight({ x: b.x, y: b.y }, to, v);
  const t0 = performance.now();
  flight = { timer: setInterval(() => {
    if (!win || win.isDestroyed()) { stopFlight(); return; }
    const s = snap.flightAt(f, (performance.now() - t0) / 1000);
    win.setBounds({ x: s.x, y: s.y, width: b.width, height: b.height });
    if (s.done) stopFlight();
  }, 8) };

  // на основном мониторе запоминаем угол, на другом - точную позицию
  const onPrimary = display.id === screen.getPrimaryDisplay().id;
  server.updateConfig(onPrimary ? { corner, pos: null } : { corner: 'custom', pos: { x: to.x, y: to.y } }, 'drag');
}

function onConfig(cfg, keys, source) {
  if (!win) return;
  if (!(source === 'drag')) applyLayout();
  if (keys.includes('autostart')) applyAutostart();
  updateVisibility();
}

function applyAutostart() {
  try {
    app.setLoginItemSettings({
      openAtLogin: !!server.getConfig().autostart,
      path: process.env.PORTABLE_EXECUTABLE_FILE || process.execPath,
      args: app.isPackaged ? [] : [app.getAppPath()],
    });
  } catch (_) { /* не критично */ }
}

// ---------- видимость ----------
function onState() { updateVisibility(); }

function updateVisibility() {
  if (!win || win.isDestroyed()) return;
  const cfg = server.getConfig();
  const s = server.getState();
  if (s.playing) lastActive = Date.now();

  const recentlyActive = s.title && (s.playing || Date.now() - lastActive < 12000);
  const editing = !!(themeWin && !themeWin.isDestroyed());
  const show = pinned || editing || !cfg.hideWhenIdle || recentlyActive || Date.now() - startedAt < 15000;

  if (show && !win.isVisible()) win.showInactive();
  else if (!show && win.isVisible()) win.hide();
}
