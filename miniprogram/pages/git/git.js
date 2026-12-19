// 029-Diff 审查
//
// web 权威源：`packages/ui/src/GitPane.tsx`；移动端对位 Android `FilesScreen` 的
// DiffReviewView 与 iOS `DiffReviewView`。分段「未暂存/已暂存/本次会话」，文件卡可展开逐行。
// 写面（stage/unstage）需连接层，未接入时如实提示。
const layout = require('../../utils/layout.js');
const model = require('../../utils/diff-model.js');
const humanError = require('../../utils/human-error.js');
const store = require('../../utils/diff-store.js');

const PAGE_STEP = 20;

Page({
  data: {
    statusBarHeight: 20,
    capsuleRightPad: 96,
    status: 'idle',
    sections: [],
    totals: { files: 0, add: 0, del: 0 },
    expanded: {},
    error: '',
    wrapLines: true, // U-09 窄屏默认开启自动软折行，化解横向边缘手势抢夺
    filterQuery: '',
    limits: {}, // segmentKey -> visibleLimit（默认 20，支持 +20 加载更多）
  },

  onLoad() {
    this.setData({
      statusBarHeight: layout.statusBarHeight(),
      capsuleRightPad: layout.capsuleRightPadding(),
    });
    this.unsubscribe = store.subscribe((state) => this.render(state));
    this.render(store.getState());
  },

  onShow() { store.refresh(); },
  onUnload() { if (this.unsubscribe) this.unsubscribe(); },

  render(state) {
    const expanded = this.data.expanded;
    const query = (this.data.filterQuery || '').trim().toLowerCase();
    const limits = this.data.limits || {};
    const sections = model.groupBySegment(state.files).map(function (section) {
      const filtered = query
        ? section.files.filter(function (f) { return String(f.path || '').toLowerCase().indexOf(query) >= 0; })
        : section.files;
      const cap = limits[section.key] || PAGE_STEP;
      const sliced = filtered.slice(0, cap);
      return Object.assign({}, section, {
        totalCount: filtered.length,
        hasMore: filtered.length > cap,
        remainingCount: Math.max(0, filtered.length - cap),
        files: sliced.map(function (file) {
          return Object.assign({}, file, {
            name: model.baseName(file.path),
            parentLabel: model.parentDirLabel(file.path),
            expanded: Boolean(expanded[file.id]),
            visibleLines: expanded[file.id] ? file.lines : [],
          });
        }),
      });
    }).filter(function (s) { return s.totalCount > 0; });
    this.setData({
      status: state.status,
      sections: sections,
      totals: model.totals(state.files),
      error: state.error ? humanError.translateError(state.error).summary : '',
    });
  },

  onToggleWrap() {
    this.setData({ wrapLines: !this.data.wrapLines });
  },

  onFilterInput(event) {
    this.setData({ filterQuery: event.detail.value || '' });
    this.render(store.getState());
  },

  onLoadMore(event) {
    const key = event.currentTarget.dataset.key;
    if (!key) return;
    const limits = Object.assign({}, this.data.limits);
    limits[key] = (limits[key] || PAGE_STEP) + PAGE_STEP;
    this.setData({ limits: limits });
    this.render(store.getState());
  },

  onToggleFile(event) {
    const id = event.currentTarget.dataset.id;
    const expanded = Object.assign({}, this.data.expanded);
    if (expanded[id]) delete expanded[id];
    else expanded[id] = true;
    this.setData({ expanded: expanded });
    this.render(store.getState());
  },

  onSegmentAction(event) {
    // stage/unstage 属写面：需要连接层，未接入如实提示（不做本地假成功）
    wx.showToast({ title: '需要连接桌面端', icon: 'none' });
  },

  onRetry() {
    store.refresh();
  },

  onBack() {
    wx.navigateBack({ delta: 1, fail: function () { wx.reLaunch({ url: '/pages/sessions/sessions' }); } });
  },
});
