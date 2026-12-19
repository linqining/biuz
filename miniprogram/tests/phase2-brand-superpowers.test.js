// Phase 2（品牌灵魂与移动超能力）小程序端单元测试：
// 覆盖 V-03/V-10/V-12（宋体令牌、5s lub-dub 朱砂心跳点、圆角曲率、废除八角停止牌 clip-path）、
// V-11/P-11/U-09（路径中间省略与弱化父目录、Diff 默认自动换行、文件名过滤与 +20 分页）、
// P-12（快捷朱批短语胶囊填入重拟意见与草稿）、P-14（能力页点击展开全文与技能一键发起对话）。
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const diffModel = require('../utils/diff-model.js');
const diffStore = require('../utils/diff-store.js');
const connection = require('../utils/connection.js');

const queue = [];
function test(name, fn) {
  queue.push({ name: name, fn: fn });
}

test('V-03 / V-10 / V-12 品牌设计令牌守卫：宋体变量、5s lub-dub 心跳动画、圆角升级且八角 polygon 已清退', function () {
  const appWxss = fs.readFileSync(path.join(__dirname, '../app.wxss'), 'utf8');
  const chatWxss = fs.readFileSync(path.join(__dirname, '../pages/chat/chat.wxss'), 'utf8');
  assert.ok(appWxss.indexOf('--font-serif:') >= 0, 'app.wxss 应定义 --font-serif 宋体令牌');
  assert.ok(appWxss.indexOf('zhupi-lub-dub') >= 0, 'app.wxss 应定义 5s lub-dub 朱砂双搏心跳动画');
  assert.ok(appWxss.indexOf('--radius-lg: 32rpx;') >= 0, 'app.wxss 应升级 --radius-lg 为 32rpx');
  assert.ok(chatWxss.indexOf('clip-path: polygon') < 0, 'chat.wxss 应已清退八角停止牌 clip-path: polygon');
  assert.ok(chatWxss.indexOf('card__title--rejected') >= 0, 'chat.wxss 应支持拒绝态标题删除线');
  assert.ok(chatWxss.indexOf('card--folding') >= 0, 'chat.wxss 应支持 180ms 折卡收起过渡');
});

test('V-11 + P-11 + U-09 Diff 审查：路径中间省略、弱化父目录、默认自动换行、文件名过滤与 +20 分页', function () {
  assert.strictEqual(diffModel.parentDirLabel('index.ts'), '');
  assert.strictEqual(diffModel.parentDirLabel('src/index.ts'), 'src');
  assert.strictEqual(diffModel.parentDirLabel('packages/ui/src/components/index.ts'), 'packages/…/components');
  assert.strictEqual(diffModel.middleTruncatePath('packages/ui/src/components/Button.tsx'), 'packages/…/components/Button.tsx');

  let capturedPage = null;
  global.Page = function (spec) { capturedPage = spec; };
  global.wx = {
    getSystemInfoSync: function () { return { statusBarHeight: 20 }; },
  };
  delete require.cache[require.resolve('../pages/git/git.js')];
  require('../pages/git/git.js');

  const gitPage = Object.assign({
    data: Object.assign({}, capturedPage.data),
    setData: function (patch) { Object.assign(this.data, patch); },
  }, capturedPage);

  // U-09 窄屏默认开启自动换行
  assert.strictEqual(gitPage.data.wrapLines, true);

  // 注入 25 个未暂存文件，验证首屏 20 条 + hasMore + 加载更多 (+20) + 过滤
  const mockFiles = [];
  for (let i = 1; i <= 25; i += 1) {
    mockFiles.push({
      id: 'f-' + i,
      path: 'packages/ui/src/file' + i + '.ts',
      added: 1,
      removed: 0,
      segment: 'unstaged',
      lines: [],
    });
  }
  gitPage.render({ status: 'connected', files: mockFiles, error: '' });
  assert.strictEqual(gitPage.data.sections[0].files.length, 20);
  assert.strictEqual(gitPage.data.sections[0].hasMore, true);
  assert.strictEqual(gitPage.data.sections[0].remainingCount, 5);
  assert.strictEqual(gitPage.data.sections[0].files[0].parentLabel, 'packages/…/src');

  // 点击加载更多 → 全部 25 个文件展现
  diffStore.setSource(function () { return Promise.resolve(mockFiles); });
  return diffStore.refresh().then(function () {
    gitPage.onLoadMore({ currentTarget: { dataset: { key: 'unstaged' } } });
    assert.strictEqual(gitPage.data.sections[0].files.length, 25);
    assert.strictEqual(gitPage.data.sections[0].hasMore, false);

    // 按文件名过滤
    gitPage.onFilterInput({ detail: { value: 'file25' } });
    assert.strictEqual(gitPage.data.sections[0].files.length, 1);
    assert.strictEqual(gitPage.data.sections[0].files[0].name, 'file25.ts');
  });
});

test('P-12 快捷朱批短语胶囊：计划卡一键填入并切换重拟态 + 输入栏一键追加并持久草稿', function () {
  const storage = {};
  let capturedPage = null;
  global.Page = function (spec) { capturedPage = spec; };
  global.wx = {
    getStorageSync: function (k) { return storage[k] || ''; },
    setStorageSync: function (k, v) { storage[k] = v; },
    removeStorageSync: function (k) { delete storage[k]; },
    getSystemInfoSync: function () { return { statusBarHeight: 20 }; },
  };
  delete require.cache[require.resolve('../pages/chat/chat.js')];
  require('../pages/chat/chat.js');

  const chatPage = Object.assign({}, capturedPage, {
    data: Object.assign({}, capturedPage.data, {
      sessionId: 'sess-p2',
      cards: [{ id: 'plan-p2', kind: 'plan_approval', planFeedbackDraft: '', hasPlanFeedback: false }],
    }),
    setData: function (patch) { Object.assign(this.data, patch); },
  });

  chatPage.onPickPlanPhrase({ currentTarget: { dataset: { id: 'plan-p2', phrase: '补上单测并验证' } } });
  assert.strictEqual(chatPage.data.cards[0].planFeedbackDraft, '补上单测并验证');
  assert.strictEqual(chatPage.data.cards[0].hasPlanFeedback, true);

  chatPage.onPickComposerPhrase({ currentTarget: { dataset: { phrase: '先给方案别改代码' } } });
  assert.strictEqual(chatPage.data.draft, '先给方案别改代码');
  assert.strictEqual(storage['zcode.composer.draft.v1.sess-p2'], '先给方案别改代码');
});

test('P-14 能力页：点击条目展开/收起全文 + 技能条目一键携带 $skillName 发起新会话', function () {
  const navUrls = [];
  let capturedPage = null;
  global.Page = function (spec) { capturedPage = spec; };
  global.wx = {
    navigateTo: function (o) { navUrls.push(o.url); },
    showToast: function () {},
    getSystemInfoSync: function () { return { statusBarHeight: 20 }; },
  };
  delete require.cache[require.resolve('../pages/capability/capability.js')];
  require('../pages/capability/capability.js');

  const capPage = Object.assign({}, capturedPage, {
    data: Object.assign({}, capturedPage.data, { kind: 'skills' }),
    setData: function (patch) { Object.assign(this.data, patch); },
  });

  capPage.onToggleRow({ currentTarget: { dataset: { id: 'sk-1' } } });
  assert.strictEqual(capPage.data.expandedIds['sk-1'], true);
  capPage.onToggleRow({ currentTarget: { dataset: { id: 'sk-1' } } });
  assert.strictEqual(capPage.data.expandedIds['sk-1'], undefined);

  let createdPrompt = null;
  const origCreate = connection.createSession;
  connection.createSession = function (text) {
    createdPrompt = text;
    return Promise.resolve({ ok: true, sessionId: 'new-skill-sess' });
  };
  return Promise.resolve()
    .then(function () {
      capPage.onStartSkillChat({ currentTarget: { dataset: { name: 'web-to-app' } } });
      return new Promise(function (resolve) { setTimeout(resolve, 10); });
    })
    .then(function () {
      assert.strictEqual(createdPrompt, '$web-to-app ');
      assert.strictEqual(navUrls[0], '/pages/chat/chat?sessionId=new-skill-sess');
      connection.createSession = origCreate;
    });
});

(async function run() {
  for (let i = 0; i < queue.length; i += 1) {
    await queue[i].fn();
    console.log('  ok ' + queue[i].name);
  }
  console.log(queue.length + ' 项通过');
})().catch(function (err) {
  console.error(err);
  process.exit(1);
});
