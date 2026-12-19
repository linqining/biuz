// P-06 + U-05 跨会话待批收件箱（奏折连批）：
// - 进入默认展开第 1 条待批，并后台静默预订阅前 2 条（最多并发 2 个预热订阅，防风暴）；
// - 盖章停驻 700ms 后自动将 expandedId 流转至下一条待批并滚入视口；
// - U-11 错误走 human-error 翻译并提供「同步并重试」一键自愈。
const layout = require('../../utils/layout.js');
const sessionModel = require('../../utils/session-model.js');
const chatModel = require('../../utils/chat-model.js');
const humanError = require('../../utils/human-error.js');
const store = require('../../utils/store.js');
const connection = require('../../utils/connection.js');
const nav = require('../../utils/nav.js');

Page({
  data: {
    statusBarHeight: 20,
    capsuleRightPad: 96,
    status: 'idle',
    items: [],
    pendingTotal: 0,
    expandedId: '',
    scrollIntoId: '',
    activeCard: null,
    countdownText: null,
    planDraft: '',
    hasPlanDraft: false,
    cardError: null,
    errorText: '',
    stampSessionId: '',
    stampApproved: true,
    quickPhrases: ['继续', '先给方案别改代码', '补上单测并验证', '只改当前文件'],
  },

  localResolvedSessions: {},

  onLoad() {
    this.setData({
      statusBarHeight: layout.statusBarHeight(),
      capsuleRightPad: layout.capsuleRightPadding(),
    });
    this.unsubStore = store.subscribe((st) => this.syncFromStore(st));
    this.unsubPending = connection.subscribePendingInteractions((sid) => {
      if (sid === this.data.expandedId) {
        this.refreshActiveCard(sid);
      }
    });
    this.syncFromStore(store.getState());
    this._tick = setInterval(() => this.updateCountdown(), 1000);
  },

  onShow() {
    store.refresh();
    this.syncFromStore(store.getState());
  },

  onUnload() {
    if (this.unsubStore) this.unsubStore();
    if (this.unsubPending) this.unsubPending();
    if (this._tick) clearInterval(this._tick);
  },

  syncFromStore(state) {
    const resolvedMap = this.localResolvedSessions || {};
    const rawPending = sessionModel.pendingRows(state.rows || []).filter(function (r) {
      return !resolvedMap[r.id];
    });
    const now = Date.now();
    const items = rawPending.map(function (r) {
      return Object.assign({}, r, {
        timeText: sessionModel.formatTime(r.updatedAt, now),
        badgeLabel: r.pendingInteractionKind === 'userInput' ? '提问' : '待批',
      });
    });
    const nextExpanded = sessionModel.computeNextExpandedId(items, this.data.expandedId, '');
    const translatedErr = state.error ? humanError.translateError(state.error).summary : '';
    this.setData({
      status: state.status,
      items: items,
      pendingTotal: sessionModel.totalPendingCount(rawPending),
      expandedId: nextExpanded,
      errorText: translatedErr,
    });
    this.prewarmTopTwo(items, nextExpanded);
    if (nextExpanded) {
      this.refreshActiveCard(nextExpanded);
    } else {
      this.setData({ activeCard: null, countdownText: null });
    }
  },

  /** U-05：仅预订阅当前展开项 + 紧邻下一项（上限 2 个会话）。 */
  prewarmTopTwo(items, expandedId) {
    const targets = [];
    if (expandedId) targets.push(expandedId);
    for (let i = 0; i < items.length && targets.length < 2; i += 1) {
      if (targets.indexOf(items[i].id) < 0) {
        targets.push(items[i].id);
      }
    }
    targets.forEach(function (sid) {
      connection.subscribeConversationSilent(sid);
    });
  },

  refreshActiveCard(sessionId) {
    const cached = connection.getCachedPendingInteractions(sessionId);
    const card = cached && cached.length ? cached[0] : null;
    this.setData({
      activeCard: card,
      countdownText: chatModel.formatAutoResolveCountdown(card),
    });
  },

  updateCountdown() {
    const card = this.data.activeCard;
    if (!card) return;
    const text = chatModel.formatAutoResolveCountdown(card);
    if (text !== this.data.countdownText) {
      this.setData({ countdownText: text });
    }
  },

  onToggleFold(event) {
    const id = event.currentTarget.dataset.id;
    if (!id) return;
    const next = this.data.expandedId === id ? '' : id;
    this.setData({
      expandedId: next,
      planDraft: '',
      hasPlanDraft: false,
      cardError: null,
    });
    if (next) {
      this.prewarmTopTwo(this.data.items, next);
      this.refreshActiveCard(next);
    }
  },

  onOpenChat(event) {
    const id = event.currentTarget.dataset.id;
    if (!id) return;
    nav.push('/pages/chat/chat?sessionId=' + encodeURIComponent(id));
  },

  onSnooze(event) {
    const sid = event.currentTarget.dataset.sid;
    const iid = event.currentTarget.dataset.iid;
    if (!sid || !iid) return;
    connection.snoozeInteractionAutoResolution(sid, iid).then((res) => {
      if (res && res.ok && this.data.activeCard) {
        const nextCard = Object.assign({}, this.data.activeCard, { autoResolveSnoozedAt: Date.now() });
        this.setData({ activeCard: nextCard, countdownText: null });
      }
    });
  },

  onPlanInput(event) {
    const val = event.detail.value || '';
    this.setData({ planDraft: val, hasPlanDraft: val.trim().length > 0 });
  },

  onPickPlanPhrase(event) {
    const phrase = event.currentTarget.dataset.phrase || '';
    if (!phrase) return;
    const cur = (this.data.planDraft || '').trim();
    const next = cur ? (cur + '；' + phrase) : phrase;
    this.setData({ planDraft: next, hasPlanDraft: true });
  },

  submitDecision(sessionId, answer, approved) {
    const card = this.data.activeCard;
    if (!card || this.data.stampSessionId) return;
    const self = this;
    this.setData({ cardError: null });
    connection.resolveInteraction(sessionId, card.id, answer).then(function (res) {
      if (!res || !res.ok) {
        const rawMsg = (res && res.failure && res.failure.text) || '提交失败';
        self.setData({ cardError: humanError.translateError(rawMsg) });
        return;
      }
      self.setData({ stampSessionId: sessionId, stampApproved: approved });
      if (wx.vibrateShort && !wx.__reduceMotionStub) {
        wx.vibrateShort({ type: 'medium' });
      }
      setTimeout(function () {
        self.localResolvedSessions[sessionId] = true;
        const currentItems = self.data.items;
        const nextId = sessionModel.computeNextExpandedId(currentItems, self.data.expandedId, sessionId);
        const remaining = currentItems.filter(function (r) { return r.id !== sessionId; });
        self.setData({
          stampSessionId: '',
          items: remaining,
          pendingTotal: sessionModel.totalPendingCount(remaining),
          expandedId: nextId,
          scrollIntoId: nextId ? ('fold-' + nextId) : '',
          planDraft: '',
          hasPlanDraft: false,
          cardError: null,
        });
        if (nextId) {
          self.prewarmTopTwo(remaining, nextId);
          self.refreshActiveCard(nextId);
        } else {
          self.setData({ activeCard: null, countdownText: null });
        }
        store.refresh();
      }, 700);
    });
  },

  onApprovePermission(event) {
    this.submitDecision(event.currentTarget.dataset.sid, { optionId: 'allowOnce' }, true);
  },

  onRejectPermission(event) {
    this.submitDecision(event.currentTarget.dataset.sid, { optionId: 'deny' }, false);
  },

  onAcceptPlan(event) {
    const sid = event.currentTarget.dataset.sid;
    const card = this.data.activeCard;
    const trimmed = (this.data.planDraft || '').trim();
    const promptKey = (card && card.questions && card.questions[0] && card.questions[0].question) || 'Review this implementation plan.';
    const answers = {};
    if (trimmed) {
      answers[promptKey] = trimmed;
      this.submitDecision(sid, { action: 'accept', content: { answers: answers, answer_0: trimmed, answer: trimmed } }, false);
    } else {
      answers[promptKey] = 'approve';
      this.submitDecision(sid, { action: 'accept', content: { answers: answers, answer_0: 'approve', answer: 'approve' } }, true);
    }
  },

  onDeclinePlan(event) {
    const sid = event.currentTarget.dataset.sid;
    const card = this.data.activeCard;
    const trimmed = (this.data.planDraft || '').trim();
    if (trimmed) {
      const promptKey = (card && card.questions && card.questions[0] && card.questions[0].question) || 'Review this implementation plan.';
      const answers = {};
      answers[promptKey] = trimmed;
      this.submitDecision(sid, { action: 'accept', content: { answers: answers, answer_0: trimmed, answer: trimmed } }, false);
    } else {
      this.submitDecision(sid, { action: 'decline' }, false);
    }
  },

  onPluginRespond(event) {
    const sid = event.currentTarget.dataset.sid;
    const opt = event.currentTarget.dataset.opt;
    this.submitDecision(sid, { optionId: opt }, opt === 'install');
  },

  onPickOption(event) {
    const sid = event.currentTarget.dataset.sid;
    const opt = event.currentTarget.dataset.opt;
    this.submitDecision(sid, { optionId: opt }, true);
  },

  onErrorAction(event) {
    const sid = event.currentTarget.dataset.sid;
    const action = event.currentTarget.dataset.action;
    if (action === 'resync' && sid) {
      connection.resyncSession(sid);
      this.setData({ cardError: null });
    } else if (action === 'connect') {
      nav.push('/pages/devices/devices');
    } else {
      store.refresh();
      if (sid) connection.subscribeConversationSilent(sid);
      this.setData({ cardError: null });
    }
  },

  onRetry() {
    store.refresh();
  },
});
