// 013-设置 —— 语言/外观真实持久化并即刻作用于页面主题类、导航栏配色与双语文案。
const layout = require('../../utils/layout.js');
const settings = require('../../utils/settings-store.js');
const connection = require('../../utils/connection.js');
const store = require('../../utils/store.js');
const sessionModel = require('../../utils/session-model.js');

const DEV_TAP_COUNT = 7;

Page({
  data: {
    statusBarHeight: 20,
    capsuleRightPad: 96,
    isTabRoot: false,
    pendingTotal: 0,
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
    this.setData({
      statusBarHeight: layout.statusBarHeight(),
      capsuleRightPad: layout.capsuleRightPadding(),
      isTabRoot: !!(query && query.tab),
    });
    this.unsubscribeSettings = settings.subscribe(() => this.syncSettings());
    this.unsubscribeStore = store.subscribe((st) => {
      this.setData({ pendingTotal: sessionModel.totalPendingCount(st.rows || []) });
    });
    this.syncSettings();
  },

  onShow() {
    this.syncSettings();
  },

  onUnload() {
    if (this.unsubscribeSettings) this.unsubscribeSettings();
    if (this.unsubscribeStore) this.unsubscribeStore();
  },

  syncSettings() {
    const snap = settings.getSnapshot();
    const state = connection.getState();
    const connected = !!state;
    const remoteAddress = state
      ? (state.baseUrl || state.httpOrigin || (state.workspace && state.workspace.path) || state.deviceName || '')
      : '';
    const storeState = store.getState();
    settings.applyNavigationBarTheme();
    this.setData({
      languageLabel: settings.labelOf(settings.LANGUAGES, snap.language),
      appearanceLabel: settings.labelOf(settings.APPEARANCES, snap.appearance),
      themeClass: snap.themeClass,
      copy: snap.copy,
      connected: connected,
      remoteAddress: remoteAddress || snap.copy.unconnected,
      pendingTotal: sessionModel.totalPendingCount((storeState && storeState.rows) || []),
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
