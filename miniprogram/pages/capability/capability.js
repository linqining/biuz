// 能力清单页（memory/skills/mcp/plugins 四合一参数化；iOS RemoteCapabilityListPage
// 同构）。数据：utils/capability-store.js + utils/capability.js 读面（只读，
// 启停/卸载/安装写面不接——越界即失守）。
// 入参：?kind=memory|skills|mcp|plugins
const layout = require('../../utils/layout.js');
const humanError = require('../../utils/human-error.js');
const store = require('../../utils/capability-store.js');

const TITLES = {
  memory: '记忆',
  skills: '技能',
  mcp: 'MCP',
  plugins: '插件',
};

Page({
  data: {
    kind: 'memory',
    title: '记忆',
    statusBarHeight: 0,
    capsuleRightPad: 96,
    status: 'idle',
    rows: [],
    expandedIds: {},
    error: '',
  },

  onLoad(query) {
    const kind = (query && query.kind) || 'memory';
    this.setData({
      kind: kind,
      title: TITLES[kind] || kind,
      statusBarHeight: layout.statusBarHeight(),
      capsuleRightPad: layout.capsuleRightPadding(),
    });
    this.unsubscribe = store.subscribe((state) => this.render(state));
    this.render(store.getState());
    store.refresh(kind);
  },

  onShow() {
    store.refresh(this.data.kind);
  },

  onUnload() {
    if (this.unsubscribe) this.unsubscribe();
  },

  render(state) {
    this.setData({
      status: state.status,
      rows: state.rows || [],
      error: state.error ? humanError.translateError(state.error).summary : '',
    });
  },

  /** P-14 点击条目展开/收起完整正文，告别单行截断死陈列馆。 */
  onToggleRow(event) {
    const id = event.currentTarget && event.currentTarget.dataset.id;
    if (!id) return;
    const next = Object.assign({}, this.data.expandedIds);
    if (next[id]) delete next[id];
    else next[id] = true;
    this.setData({ expandedIds: next });
  },

  /** P-14 技能条目一键发起对话（携带 $skillName 创建会话并直达聊天页）。 */
  onStartSkillChat(event) {
    const name = event.currentTarget && event.currentTarget.dataset.name;
    if (!name) return;
    const conn = require('../../utils/connection.js');
    conn.createSession('$' + name + ' ').then(function (res) {
      if (!res || !res.ok) {
        wx.showToast({ title: humanError.translateError((res && res.text) || '发起对话失败').summary, icon: 'none' });
        return;
      }
      wx.navigateTo({ url: '/pages/chat/chat?sessionId=' + encodeURIComponent(res.sessionId) });
    });
  },

  onRetry() {
    store.refresh(this.data.kind);
  },

  onBack() {
    wx.navigateBack({ delta: 1, fail: function () { wx.reLaunch({ url: '/pages/settings/settings' }); } });
  },
});
