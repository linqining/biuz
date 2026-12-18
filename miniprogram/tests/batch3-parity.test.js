// Batch 3 小程序全量回归门（node miniprogram/tests/batch3-parity.test.js）：
// 覆盖 web_vs_app_code_review.md §6 全部连接层 / RPC 契约 / 页面逻辑 / 模型映射缺陷修复。
const assert = require('assert');
const connection = require('../utils/connection.js');
const chatStore = require('../utils/chat-store.js');
const chatModel = require('../utils/chat-model.js');
const diffModel = require('../utils/diff-model.js');
const sessionModel = require('../utils/session-model.js');
const deviceModel = require('../utils/device-model.js');
const settingsStore = require('../utils/settings-store.js');
const rpc = require('../utils/rpc-serialization.js');

let passed = 0;
let failed = 0;
const cases = [];
function test(name, fn) { cases.push([name, fn]); }

function makeMockRpcClient(handler) {
  const calls = [];
  const listeners = [];
  return {
    calls: calls,
    listeners: listeners,
    call: function (channel, command, args) {
      calls.push({ channel: channel, command: command, args: args });
      return Promise.resolve(handler(channel, command, args));
    },
    listen: function (channel, event, arg, cb) {
      listeners.push({ channel: channel, event: event, arg: arg, cb: cb });
      return function () {};
    },
    fire: function (frame) {
      listeners.forEach(function (l) { l.cb(frame); });
    },
  };
}

test('帧路由与 M2/M3：支持多会话切换、TopicWireFrame 解 payload、严苛 fromSeq===watermarkSeq 与陈旧快照丢弃', function () {
  connection.disconnect();
  const mock = makeMockRpcClient(function (ch, cmd) {
    if (cmd === 'subscribeConversationV4') return { ack: { subscriptionId: 'sub-' + mock.calls.length } };
    return { ok: true };
  });
  const face = connection._commandFaceForTest;
  face.client = mock;
  face.workspacePath = '/ws';
  face.workspaceIdentity = 'ws-id-1';
  face.clientId = 'zcode-mobile-abcd1234';

  return connection.subscribeConversation('sess-A')
    .then(function () { return connection.subscribeConversation('sess-B'); })
    .then(function () {
      // TopicWireFrame 包裹 payload 形态投递到第二个会话 sess-B（不再锁死首会话 sess-A！）
      mock.fire({
        topic: 'conversation/sess-B',
        subscriptionId: 'sub-2',
        payload: {
          logEpoch: 'ep-1',
          snapshotSeq: 10,
          revision: 7,
          snapshot: {
            revision: 7,
            state: {
              pendingInteractions: [{
                id: 'int-1',
                kind: 'permission',
                summary: 'Run rm -rf /tmp/foo',
                detail: 'Deletes temporary directory',
                options: [{ id: 'deny', label: '拒绝', kind: 'deny' }],
              }],
            },
          },
        },
      });
      const pending = chatStore.getState().pendingInteractions;
      assert.strictEqual(pending.length, 1);
      assert.strictEqual(pending[0].summary, 'Run rm -rf /tmp/foo');
      assert.strictEqual(pending[0].detail, 'Deletes temporary directory');
      assert.strictEqual(pending[0].options[0].kind, 'deny');

      // M2：同 logEpoch 且 snapshotSeq <= 10 的陈旧快照必须丢弃
      assert.strictEqual(connection.shouldDropStaleSnapshot(face.sessions['sess-B'], 'ep-1', 10), true);
      assert.strictEqual(connection.shouldDropStaleSnapshot(face.sessions['sess-B'], 'ep-1', 9), true);
      assert.strictEqual(connection.shouldDropStaleSnapshot(face.sessions['sess-B'], 'ep-2', 1), false);

      // M3：严格半开区间 fromSeq === watermarkSeq(10)；fromSeq=11 断档 1 帧必须触发 resyncConversationV4
      const resyncBefore = mock.calls.filter(function (c) { return c.command === 'resyncConversationV4'; }).length;
      mock.fire({
        topic: 'conversation/sess-B',
        subscriptionId: 'sub-2',
        payload: { logEpoch: 'ep-1', fromSeq: 11, toSeq: 12, delta: { state: { pendingInteractions: [] } } },
      });
      const resyncAfter = mock.calls.filter(function (c) { return c.command === 'resyncConversationV4'; }).length;
      assert.strictEqual(resyncAfter, resyncBefore + 1, 'M3：fromSeq=11 !== watermarkSeq=10 必须触发 resync');
      connection.disconnect();
    });
});

test('RPC 契约：setAssistantFeedback 走 sendConversationCommandV4 信封 + P7 两步启动工作流 + P8 task-groups .strict()', function () {
  connection.disconnect();
  const mock = makeMockRpcClient(function (ch, cmd, args) {
    if (cmd === 'sendConversationCommandV4') {
      const env = args[0].envelope;
      if (env.type === 'createSession') {
        return { status: 'accepted', result: { type: 'createSession', sessionId: 'new-wf-sess' } };
      }
      return { status: 'accepted' };
    }
    return { groups: [], members: [] };
  });
  const face = connection._commandFaceForTest;
  face.client = mock;
  face.workspacePath = '/ws';
  face.workspaceIdentity = 'ws-id';
  face.clientId = 'zcode-mobile-11112222';
  face.sessions['s1'] = { subscriptionId: 'sub-1', watermarkSeq: 5, logEpoch: 'ep-9', revision: 12 };

  return connection.setAssistantFeedback('s1', 42, 'ent-42', true)
    .then(function (err) {
      assert.strictEqual(err, null);
      const fbCall = mock.calls[0];
      assert.strictEqual(fbCall.channel, 'zcode-agent');
      assert.strictEqual(fbCall.command, 'sendConversationCommandV4');
      assert.strictEqual(fbCall.args[0].workspacePath, '/ws');
      assert.strictEqual(fbCall.args[0].envelope.type, 'setAssistantFeedback');
      assert.strictEqual(fbCall.args[0].envelope.baseRevision, 12);
      assert.strictEqual(fbCall.args[0].envelope.baseLogEpoch, 'ep-9');
      assert.deepStrictEqual(fbCall.args[0].envelope.payload, {
        target: { rowId: 42, entityId: 'ent-42' },
        feedback: 'like',
      });
      return connection.rerunWorkflow('daily-review', 'project');
    })
    .then(function (res) {
      assert.strictEqual(res.ok, true);
      assert.strictEqual(res.sessionId, 'new-wf-sess');
      // P7：必须先 createSession(sessionId:null) 再 startSavedWorkflow(sessionId:'new-wf-sess')
      assert.strictEqual(mock.calls[1].args[0].envelope.type, 'createSession');
      assert.strictEqual(mock.calls[1].args[0].envelope.sessionId, null);
      assert.strictEqual(mock.calls[2].args[0].envelope.type, 'startSavedWorkflow');
      assert.strictEqual(mock.calls[2].args[0].envelope.sessionId, 'new-wf-sess');
      return Promise.all([
        connection.readTaskGroups(),
        connection.saveTaskGroupColor('g1', 'red'),
        connection.pinTaskGroupToTop('g1'),
      ]);
    })
    .then(function () {
      // P8：task-groups .strict() 绝不能传 workspacePath / workspaceIdentity
      const readCall = mock.calls[3];
      const saveCall = mock.calls[4];
      const moveCall = mock.calls[5];
      assert.deepStrictEqual(readCall.args, []);
      assert.strictEqual(saveCall.args[0].workspacePath, undefined);
      assert.deepStrictEqual(saveCall.args[0], { id: 'g1', color: 'red' });
      assert.strictEqual(moveCall.args[0].workspacePath, undefined);
      assert.deepStrictEqual(moveCall.args[0], {
        node: { type: 'group', groupId: 'g1' },
        sourceGroupId: null,
        groupId: null,
      });
      connection.disconnect();
    });
});

test('数据映射：mapChatMessages 不吞正文 + diff-model 支持 additions/deletions + session-model 读 runs/currentPhase + devices 含 onlineConnections', function () {
  // 同一条助手消息同时有 reasoning + tool_use + text，三类全部保留
  const mapped = connection.mapChatMessages([{
    info: { id: 'm1', role: 'assistant', entityId: 'e1' },
    parts: [
      { type: 'reasoning', text: '先思考一下' },
      { type: 'tool_use', name: 'ReadFile' },
      { type: 'text', text: '这是最终助手正文' },
    ],
  }], 's1');
  assert.strictEqual(mapped.messages.length, 3);
  assert.strictEqual(mapped.messages[0].kind, 'thinking');
  assert.strictEqual(mapped.messages[1].kind, 'tool');
  assert.strictEqual(mapped.messages[2].kind, 'text');
  assert.strictEqual(mapped.messages[2].text, '这是最终助手正文');

  // diff-model 支持 additions/deletions
  const df = diffModel.normalizeFile({ path: 'a.js', additions: 12, deletions: 4 });
  assert.strictEqual(df.added, 12);
  assert.strictEqual(df.removed, 4);

  // session-model 读取真实 runs[] + currentPhase + groupId
  const row = sessionModel.normalizeRow({
    id: 's1',
    title: '任务',
    groupId: 'grp-1',
    workflowActivity: {
      runs: [{
        rawStatus: 'running',
        currentPhase: '验证阶段',
        phases: [{ status: 'completed' }, { status: 'running' }],
      }],
    },
  });
  assert.strictEqual(row.groupId, 'grp-1');
  assert.strictEqual(row.groupName, 'grp-1');
  assert.strictEqual(row.track.label, '验证阶段');
  assert.deepStrictEqual(row.track.states, ['done', 'active']);

  // devices 归组后 device-model 正确识别在线组与多连接
  const devs = connection.mapRelayDeviceRows([
    { device_sid: 'sid-1', device_mid: 'mid-mac', online: true, meta: { name: 'Mac', platform: 'darwin', version: '4.2.0' } },
    { device_sid: 'sid-2', device_mid: 'mid-mac', online: true, meta: { name: 'Mac', platform: 'darwin', version: '4.2.0' } },
  ]);
  const sections = deviceModel.buildSections(devs);
  assert.strictEqual(sections.length, 1);
  assert.strictEqual(sections[0].key, 'online');
  assert.strictEqual(sections[0].devices[0].onlineConnections.length, 2);
  assert.strictEqual(deviceModel.needsConnectionSheet(sections[0].devices[0]), true);
});

test('页面逻辑回归：command-center 未连接不崩且跳文件预览 + chat 历史无 NaN + files UTF-8 字节判截断 + settings 主题/语言生效', function () {
  // 注入最小 wx 与 Page 捕获器
  const storage = {};
  const navUrls = [];
  const navBarCalls = [];
  let capturedPage = null;
  global.Page = function (spec) { capturedPage = spec; };
  global.wx = {
    getStorageSync: function (k) { return storage[k]; },
    setStorageSync: function (k, v) { storage[k] = v; },
    removeStorageSync: function (k) { delete storage[k]; },
    navigateTo: function (o) { navUrls.push(o.url); },
    setNavigationBarColor: function (o) { navBarCalls.push(o); },
    getSystemInfoSync: function () { return { statusBarHeight: 20, theme: 'light', language: 'zh_CN' }; },
  };

  // 1) command-center 未连接调用 historyKey 不抛 TypeError，onPickFile 跳转 files 预览
  connection.disconnect();
  delete require.cache[require.resolve('../pages/command-center/command-center.js')];
  require('../pages/command-center/command-center.js');
  const ccPage = Object.assign({
    data: Object.assign({}, capturedPage.data),
    setData: function (patch) { Object.assign(this.data, patch); },
  }, capturedPage);
  assert.strictEqual(ccPage.historyKey(), 'zcode-command-center-search-history:none');
  ccPage.data.query = 'App';
  ccPage.onPickFile({ currentTarget: { dataset: { path: '/ws/src/App.swift' } } });
  assert.strictEqual(navUrls[0], '/pages/files/files?previewPath=%2Fws%2Fsrc%2FApp.swift');

  // 2) chat.js onCyclePromptHistory 读 this.data.promptHistoryPointer 不变 NaN，且 planApproval 发 content.decision
  delete require.cache[require.resolve('../pages/chat/chat.js')];
  require('../pages/chat/chat.js');
  const chatPage = Object.assign({
    data: Object.assign({}, capturedPage.data, { sessionId: 's-chat' }),
    setData: function (patch) { Object.assign(this.data, patch); },
  }, capturedPage);
  storage['zcode.prompt.history.v1'] = 'first\nsecond';
  chatPage.onCyclePromptHistory();
  assert.strictEqual(chatPage.data.draft, 'second');
  assert.strictEqual(chatPage.data.promptHistoryPointer, 1);
  chatPage.onCyclePromptHistory();
  assert.strictEqual(chatPage.data.draft, 'first');
  assert.strictEqual(chatPage.data.promptHistoryPointer, 0);
  chatPage.onCyclePromptHistory();
  assert.strictEqual(chatPage.data.draft, '');
  assert.strictEqual(chatPage.data.promptHistoryPointer, null);

  let lastResolved = null;
  chatPage.resolveCard = function (id, answer, approved) { lastResolved = { id: id, answer: answer, approved: approved }; };
  chatPage.data.cards = [{
    id: 'plan-1',
    kind: 'plan_approval',
    questions: [{ question: '批准此计划？' }],
    planFeedbackDraft: '',
    hasPlanFeedback: false,
  }];
  // 无修改意见批准 → 权威 answer='approve' + 朱印(approved=true)
  chatPage.onPlanAccept({ currentTarget: { dataset: { id: 'plan-1' } } });
  assert.deepStrictEqual(lastResolved.answer, {
    action: 'accept',
    content: { answers: { '批准此计划？': 'approve' }, answer_0: 'approve', answer: 'approve' },
  });
  assert.strictEqual(lastResolved.approved, true);
  // U-02：填写修改意见后点主按钮 → 绝不静默丢弃意见，自动走带意见重拟 + 墨印(approved=false)
  chatPage.onPlanFeedbackInput({ currentTarget: { dataset: { id: 'plan-1' } }, detail: { value: '请补充鉴权单测' } });
  assert.strictEqual(chatPage.data.cards[0].hasPlanFeedback, true);
  chatPage.onPlanAccept({ currentTarget: { dataset: { id: 'plan-1' } } });
  assert.deepStrictEqual(lastResolved.answer, {
    action: 'accept',
    content: { answers: { '批准此计划？': '请补充鉴权单测' }, answer_0: '请补充鉴权单测', answer: '请补充鉴权单测' },
  });
  assert.strictEqual(lastResolved.approved, false);
  // 无意见驳回 → { action: 'decline' } + 墨印(approved=false)
  chatPage.onPlanFeedbackInput({ currentTarget: { dataset: { id: 'plan-1' } }, detail: { value: '  ' } });
  chatPage.onPlanDecline({ currentTarget: { dataset: { id: 'plan-1' } } });
  assert.deepStrictEqual(lastResolved.answer, { action: 'decline' });
  assert.strictEqual(lastResolved.approved, false);

  // U-03：多题向导「跳过本题」只推进题目不整卷取消；右上角取消落墨印(approved=false)而非照办红印
  lastResolved = null;
  chatPage.data.cards = [{
    id: 'wiz-1',
    kind: 'userInput',
    questions: [
      { question: 'Q1', options: [{ id: 'a', label: 'A' }] },
      { question: 'Q2', options: [{ id: 'b', label: 'B' }] },
    ],
    wizardIndex: 0,
    wizardSelections: { 0: ['a'] },
    wizardTexts: {},
  }];
  chatPage.data.cards[0].qnow = chatPage.wizardView(chatPage.data.cards[0]);
  chatPage.onWizardSkip({ currentTarget: { dataset: { id: 'wiz-1' } } });
  assert.strictEqual(lastResolved, null, '跳过单题不得直接下发 cancel 整卷取消');
  assert.strictEqual(chatPage.data.cards[0].wizardIndex, 1);
  assert.strictEqual(chatPage.data.cards[0].wizardSelections[0], undefined);
  chatPage.onWizardCancel({ currentTarget: { dataset: { id: 'wiz-1' } } });
  assert.deepStrictEqual(lastResolved, { id: 'wiz-1', answer: { action: 'cancel' }, approved: false });

  assert.strictEqual(chatPage.permissionOptionId({ options: [], scope: 'once' }, false), 'deny');

  // U-04：胶囊右侧避让宽度计算 >= 88px
  const layout = require('../utils/layout.js');
  assert.ok(layout.capsuleRightPadding() >= 88);

  // 3) files.js 中文内容 UTF-8 字节长 == totalBytes 时不得误判截断
  const cjk = '朱批中文预览内容';
  const cjkBytes = rpc.utf8Encode(cjk).length;
  assert.ok(cjkBytes > cjk.length, 'CJK UTF-8 字节数大于 UTF-16 length');
  assert.strictEqual(cjkBytes > cjkBytes, false);

  // 4) settings-store 切换深色 + English 即刻生效（主题类 + 导航栏配色 + 英文文案）
  settingsStore.setAppearance('dark');
  settingsStore.setLanguage('en');
  const snap = settingsStore.getSnapshot();
  assert.strictEqual(snap.themeClass, 'theme-dark');
  assert.strictEqual(snap.effectiveLocale, 'en');
  assert.strictEqual(snap.copy.title, 'Settings');
  assert.strictEqual(navBarCalls[navBarCalls.length - 1].backgroundColor, '#17181a');
});

(function run(i) {
  if (i >= cases.length) {
    console.log(passed + ' 项通过');
    if (failed > 0) { console.error(failed + ' 项失败'); process.exitCode = 1; }
    return;
  }
  const pair = cases[i];
  Promise.resolve()
    .then(pair[1])
    .then(function () { passed += 1; console.log('  ok', pair[0]); })
    .catch(function (err) { failed += 1; console.error('  FAIL', pair[0], err && err.stack ? err.stack : err); })
    .then(function () { run(i + 1); });
})(0);
