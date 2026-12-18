// 013-设置 —— 语言/外观真实持久化并即刻作用于页面主题类、导航栏配色与双语文案。
const layout = require('../../utils/layout.js');
const settings = require('../../utils/settings-store.js');
const connection = require('../../utils/connection.js');

const DEV_TAP_COUNT = 7;

Page({
  data: {
    statusBarHeight: 20,
    languageLabel: '',
    appearanceLabel: '',
    themeClass: '',
    copy: settings.copyFor('zh'),
    connected: false,
    remoteAddress: '',
    version: '1.0.0',
    showDeveloper: false,
  },

  onLoad(query) {
    this.acceptanceQuery = query || {};
    this.tapCount = 0;
    this.setData({ statusBarHeight: layout.statusBarHeight() });
    this.unsubscribeSettings = settings.subscribe(() => this.syncSettings());
    this.syncSettings();
  },

  onShow() {
    this.syncSettings();
  },

  onUnload() {
    if (this.unsubscribeSettings) this.unsubscribeSettings();
  },

  syncSettings() {
    const snap = settings.getSnapshot();
    const state = connection.getState();
    const connected = !!state;
    const remoteAddress = state
      ? (state.baseUrl || state.httpOrigin || (state.workspace && state.workspace.path) || state.deviceName || '')
      : '';
    settings.applyNavigationBarTheme();
    this.setData({
      languageLabel: settings.labelOf(settings.LANGUAGES, snap.language),
      appearanceLabel: settings.labelOf(settings.APPEARANCES, snap.appearance),
      themeClass: snap.themeClass,
      copy: snap.copy,
      connected: connected,
      remoteAddress: remoteAddress || snap.copy.unconnected,
    });
  },

  onBack() {
    wx.navigateBack({ delta: 1, fail: function () { wx.reLaunch({ url: '/pages/sessions/sessions' }); } });
  },

  onChooseLanguage() {
    wx.showActionSheet({
      itemList: settings.LANGUAGES.map(function (item) {
        return settings.labelOf(settings.LANGUAGES, item.key);
      }),
      success: (res) => {
        const picked = settings.LANGUAGES[res.tapIndex];
        if (!picked) return;
        settings.setLanguage(picked.key);
      },
    });
  },

  onChooseAppearance() {
    wx.showActionSheet({
      itemList: settings.APPEARANCES.map(function (item) {
        return settings.labelOf(settings.APPEARANCES, item.key);
      }),
      success: (res) => {
        const picked = settings.APPEARANCES[res.tapIndex];
        if (!picked) return;
        settings.setAppearance(picked.key);
      },
    });
  },

  onOpenUsage() {
    const state = connection.getState();
    const c = this.data.copy;
    wx.showToast({
      title: state ? c.connectedDesktop : c.needDesktop,
      icon: 'none',
    });
  },

  onOpenCapability(event) {
    const kind = (event.currentTarget && event.currentTarget.dataset.kind) || 'memory';
    wx.navigateTo({ url: '/pages/capability/capability?kind=' + kind });
  },

  onOpenAbout() {
    const c = this.data.copy;
    wx.showModal({
      title: c.brandName,
      content: c.version + ' ' + this.data.version + '\n' + c.brandMeta,
      showCancel: false,
    });
  },

  onBrandTap() {
    this.tapCount += 1;
    if (this.tapCount >= DEV_TAP_COUNT && !this.data.showDeveloper) {
      this.setData({ showDeveloper: true });
      wx.showToast({ title: '已开启开发者选项', icon: 'none' });
    }
  },
});
