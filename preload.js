'use strict';
// Мост для карточки: сообщает главному процессу, когда пользователь взял и отпустил карточку,
// и передаёт в окно кадры рабочего стола для Liquid Glass.
const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('npDrag', {
  start: () => ipcRenderer.send('np-drag', 'start'),
  end: () => ipcRenderer.send('np-drag', 'end'),
});
contextBridge.exposeInMainWorld('npGlass', {
  onFrame: (cb) => ipcRenderer.on('np-glass', (_e, frame) => cb(frame)),
});
