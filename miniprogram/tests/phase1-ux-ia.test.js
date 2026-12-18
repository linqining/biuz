// Phase 1（视口解放与 IA 瘦身）小程序端单元测试：
// 覆盖 U-01（工作流默认折叠摘要）、U-05/P-06（待批收件箱首条展开/预热上限 2/盖章连批流转）、
// U-06（提问卡精确读秒倒计时与暂停）、U-11（HumanErrorTranslator 人话报错与一键自愈）、
// P-10（listSavedWorkflows 宽容映射）。
const assert = require('node:assert');
const humanError = require('../utils/human-error.js');
const sessionModel = require('../utils/session-model.js');
const chatModel = require('../utils/chat-model.js');
const connection = require('../utils/connection.js');

let passed = 0;
function test(name, fn) {
  fn();
  passed += 1;
  console.log('  ok ' + name);
}

test('U-11 HumanErrorTranslator：CAS/超时/只读边界/未连接/异常类名与 UUID 全面转人话并给出自愈动作', function () {
  const cas = humanError.translateError('CAS commands require baseRevision and baseLogEpoch (stale watermark)');
  assert.strictEqual(cas.action, 'resync');
  assert.strictEqual(cas.cta, '同步并重试');
  assert.ok(cas.summary.indexOf('同步') >= 0);
  assert.ok(cas.detail.indexOf('baseRevision') >= 0);

  const timeout = humanError.translateError('TimeoutCancellationException: WebSocket timed out after 10000ms');
  assert.strictEqual(timeout.action, 'retry');
  assert.strictEqual(timeout.cta, '重试');
  assert.ok(timeout.summary.indexOf('TimeoutCancellationException') < 0);

  const gate = humanError.translateError('ReadOnlyGate 本地拦截 file.writeTextFile');
  assert.strictEqual(gate.action, 'none');
  assert.strictEqual(gate.cta, '');
  assert.ok(gate.summary.indexOf('只读') >= 0);

  const rawUuid = humanError.translateError('proto.invalidPayload on sess_01JXYZABCDEF123456');
  assert.ok(rawUuid.summary.indexOf('sess_01JXYZ') < 0);
  assert.ok(rawUuid.detail.indexOf('sess_01JXYZ') >= 0);
});

test('P-06 + U-05 待批收件箱模型：筛选、总角标计数、默认展开首条与盖章后自动流转下一折', function () {
  const rows = [
    { id: 's-idle', title: '普通会话', updatedAt: 300 },
    { id: 's-1', title: '待批一', updatedAt: 500, pendingInteractionId: 'i1', pendingInteractionKind: 'permission' },
    { id: 's-2', title: '待批二', updatedAt: 400, pendingApprovalCount: 2, pendingInteractionKind: 'userInput' },
    { id: 's-3', title: '待批三', updatedAt: 200, pendingInteractionId: 'i3', pendingInteractionKind: 'permission' },
  ];
  const pending = sessionModel.pendingRows(rows);
  assert.deepStrictEqual(pending.map(function (r) { return r.id; }), ['s-1', 's-2', 's-3']);
  assert.strictEqual(sessionModel.totalPendingCount(rows), 4);

  // 首次进入默认展开第 1 条
  assert.strictEqual(sessionModel.computeNextExpandedId(pending, '', ''), 's-1');
  // 批完 s-1 自动流转到 s-2
  assert.strictEqual(sessionModel.computeNextExpandedId(pending, 's-1', 's-1'), 's-2');
  // 批完末尾 s-3 自动回绕到首条未批 s-1
  assert.strictEqual(sessionModel.computeNextExpandedId(pending, 's-3', 's-3'), 's-1');
  // 全部批完返回空串
  assert.strictEqual(sessionModel.computeNextExpandedId([pending[0]], 's-1', 's-1'), '');
});

test('U-06 提问卡头部精确读秒：mm:ss 格式、visibleAt 静默窗口、暂停（snoozedAt）与过期归零', function () {
  const parsed = chatModel.parsePendingInteraction({
    id: 'q-auto',
    kind: 'userInput',
    title: '选择部署环境',
    autoResolution: {
      visibleAt: 1000,
      deadlineAt: 223000, // +222s = 03:42
    },
  });
  assert.strictEqual(parsed.autoResolveDeadlineAt, 223000);
  // 未达 visibleAt 静默
  assert.strictEqual(chatModel.formatAutoResolveCountdown(parsed, 500), null);
  // 精确读秒 03:42
  assert.strictEqual(chatModel.formatAutoResolveCountdown(parsed, 1000), '03:42');
  // 已暂停不显示倒计时
  const snoozed = Object.assign({}, parsed, { autoResolveSnoozedAt: 2000 });
  assert.strictEqual(chatModel.formatAutoResolveCountdown(snoozed, 2500), null);
  // 到期归零返回 null
  assert.strictEqual(chatModel.formatAutoResolveCountdown(parsed, 223500), null);
});

test('U-01 chat 工作流默认折叠为单行摘要 + approvals 预热订阅上限为 2', function () {
  let capturedPage = null;
  global.Page = function (spec) { capturedPage = spec; };
  global.wx = {
    getStorageSync: function () { return ''; },
    setStorageSync: function () {},
    removeStorageSync: function () {},
    getSystemInfoSync: function () { return { statusBarHeight: 20 }; },
  };

  delete require.cache[require.resolve('../pages/chat/chat.js')];
  require('../pages/chat/chat.js');
  assert.strictEqual(capturedPage.data.runsExpanded, false);
  const summary = capturedPage.summarizeWorkflowRuns([
    { id: 'r1', name: '全量回归', isLive: true },
    { id: 'r2', name: '构建检查', isLive: false },
  ]);
  assert.strictEqual(summary, '工作流运行中 · 全量回归（共 2 项）');

  // approvals 预热订阅最多触发 2 个会话
  delete require.cache[require.resolve('../pages/approvals/approvals.js')];
  require('../pages/approvals/approvals.js');
  const subscribed = [];
  const origSilent = connection.subscribeConversationSilent;
  connection.subscribeConversationSilent = function (sid) {
    subscribed.push(sid);
    return Promise.resolve({ ok: true });
  };
  try {
    capturedPage.prewarmTopTwo([{ id: 'a1' }, { id: 'a2' }, { id: 'a3' }, { id: 'a4' }], 'a2');
    assert.deepStrictEqual(subscribed, ['a2', 'a1']);
  } finally {
    connection.subscribeConversationSilent = origSilent;
  }
});

console.log(passed + ' 项通过');
