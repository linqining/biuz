// P-06 三端统一三 Tab 底栏：会话 / 待批（朱批收件箱） / 设置
Component({
  properties: {
    current: {
      type: String,
      value: 'sessions', // sessions | approvals | settings
    },
    pendingCount: {
      type: Number,
      value: 0,
    },
    unreadCount: {
      type: Number,
      value: 0,
    },
  },
  methods: {
    onSwitch(event) {
      const tab = event.currentTarget.dataset.tab;
      if (!tab || tab === this.data.current) return;
      const routes = {
        sessions: '/pages/sessions/sessions',
        approvals: '/pages/approvals/approvals',
        settings: '/pages/settings/settings?tab=1',
      };
      const url = routes[tab];
      if (!url) return;
      wx.redirectTo({
        url: url,
        fail: function () {
          wx.reLaunch({ url: url });
        },
      });
    },
  },
});
