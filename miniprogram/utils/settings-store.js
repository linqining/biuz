// 本地设置（语言/外观）：持久化 + 真实生效面（主题类 + 导航栏配色 + 双语 UI 文案 + 订阅通知）。
// 键名与 iOS UserDefaults / Android AppSettings 口径对齐：settings.language / settings.appearance。

const LANGUAGE_KEY = 'settings.language';
const APPEARANCE_KEY = 'settings.appearance';

const LANGUAGES = [
  { key: 'system', label: '跟随系统' },
  { key: 'zh', label: '简体中文' },
  { key: 'en', label: 'English' },
];

const APPEARANCES = [
  { key: 'system', label: '跟随系统' },
  { key: 'light', label: '浅色' },
  { key: 'dark', label: '深色' },
];

const listeners = new Set();

function read(key, fallback) {
  try {
    const value = wx.getStorageSync(key);
    return value || fallback;
  } catch (err) {
    return fallback;
  }
}

function write(key, value) {
  try {
    wx.setStorageSync(key, value);
  } catch (err) {
    console.error('[朱批] settings write failed', err);
  }
}

function notify() {
  const snapshot = getSnapshot();
  listeners.forEach(function (fn) {
    try { fn(snapshot); } catch (e) { /* 忽略单个页面回调异常 */ }
  });
}

function language() {
  return read(LANGUAGE_KEY, 'system');
}

function setLanguage(key) {
  write(LANGUAGE_KEY, key);
  notify();
}

function appearance() {
  return read(APPEARANCE_KEY, 'system');
}

function setAppearance(key) {
  write(APPEARANCE_KEY, key);
  applyNavigationBarTheme(key);
  notify();
}

/** 解析当前有效主题：light | dark | system。 */
function effectiveAppearance() {
  const raw = appearance();
  if (raw === 'light' || raw === 'dark') return raw;
  try {
    if (typeof wx !== 'undefined') {
      const info = wx.getAppBaseInfo ? wx.getAppBaseInfo() : (wx.getSystemInfoSync ? wx.getSystemInfoSync() : null);
      if (info && info.theme === 'dark') return 'dark';
    }
  } catch (e) { /* 降级 light */ }
  return 'light';
}

/** 供页面根容器绑定的主题样式类：theme-light | theme-dark | ''（system 走 @media）。 */
function themeClass() {
  const raw = appearance();
  if (raw === 'light') return 'theme-light';
  if (raw === 'dark') return 'theme-dark';
  return '';
}

function applyNavigationBarTheme(overrideKey) {
  try {
    if (typeof wx === 'undefined' || typeof wx.setNavigationBarColor !== 'function') return;
    const mode = overrideKey === 'light' || overrideKey === 'dark' ? overrideKey : effectiveAppearance();
    const isDark = mode === 'dark';
    wx.setNavigationBarColor({
      frontColor: isDark ? '#ffffff' : '#000000',
      backgroundColor: isDark ? '#17181a' : '#f7f3ec',
    });
  } catch (e) { /* 非微信运行时忽略 */ }
}

/** 解析当前有效语言：en | zh。 */
function effectiveLocale() {
  const raw = language();
  if (raw === 'en' || raw === 'zh') return raw;
  try {
    if (typeof wx !== 'undefined') {
      const info = wx.getAppBaseInfo ? wx.getAppBaseInfo() : (wx.getSystemInfoSync ? wx.getSystemInfoSync() : null);
      const sysLang = String((info && info.language) || '').toLowerCase();
      if (sysLang.indexOf('en') === 0) return 'en';
    }
  } catch (e) { /* 降级 zh */ }
  return 'zh';
}

const COPY_TABLE = {
  zh: {
    title: '设置',
    basicGroup: '基础设置',
    language: '语言',
    appearance: '外观',
    statsGroup: '数据与统计',
    usage: '用量统计',
    needDesktop: '需要连接桌面端',
    connectedDesktop: '已连接桌面端',
    capabilityGroup: 'Agent 能力',
    memory: '记忆',
    memoryHint: '桌面端项目记忆（只读）',
    skills: '技能',
    skillsHint: '桌面端技能目录（只读）',
    mcp: 'MCP',
    mcpHint: 'MCP 服务器状态（只读）',
    plugins: '插件',
    pluginsHint: '桌面端已装插件（只读）',
    aboutGroup: '关于',
    version: '版本',
    developerGroup: '开发者',
    remoteAddress: '远控地址',
    unconnected: '未连接',
    brandName: '朱批',
    brandMeta: 'ZCode 桌面端 · 移动遥控台',
    langSystem: '跟随系统',
    langZh: '简体中文',
    langEn: 'English',
    appSystem: '跟随系统',
    appLight: '浅色',
    appDark: '深色',
  },
  en: {
    title: 'Settings',
    basicGroup: 'General',
    language: 'Language',
    appearance: 'Appearance',
    statsGroup: 'Usage & Stats',
    usage: 'Usage Stats',
    needDesktop: 'Connect desktop first',
    connectedDesktop: 'Desktop connected',
    capabilityGroup: 'Agent Capabilities',
    memory: 'Memory',
    memoryHint: 'Project memory (read-only)',
    skills: 'Skills',
    skillsHint: 'Skills directory (read-only)',
    mcp: 'MCP',
    mcpHint: 'MCP server status (read-only)',
    plugins: 'Plugins',
    pluginsHint: 'Installed plugins (read-only)',
    aboutGroup: 'About',
    version: 'Version',
    developerGroup: 'Developer',
    remoteAddress: 'Remote endpoint',
    unconnected: 'Disconnected',
    brandName: 'Seal',
    brandMeta: 'ZCode Desktop · Mobile Remote',
    langSystem: 'System',
    langZh: '简体中文',
    langEn: 'English',
    appSystem: 'System',
    appLight: 'Light',
    appDark: 'Dark',
  },
};

function copyFor(locale) {
  return COPY_TABLE[locale === 'en' ? 'en' : 'zh'];
}

function labelOf(list, key) {
  const c = copyFor(effectiveLocale());
  if (list === LANGUAGES) {
    if (key === 'zh') return c.langZh;
    if (key === 'en') return c.langEn;
    return c.langSystem;
  }
  if (list === APPEARANCES) {
    if (key === 'light') return c.appLight;
    if (key === 'dark') return c.appDark;
    return c.appSystem;
  }
  const hit = list.filter(function (item) { return item.key === key; })[0];
  return hit ? hit.label : (list[0] && list[0].label) || '';
}

function getSnapshot() {
  const locale = effectiveLocale();
  return {
    language: language(),
    appearance: appearance(),
    effectiveLocale: locale,
    effectiveAppearance: effectiveAppearance(),
    themeClass: themeClass(),
    copy: copyFor(locale),
  };
}

function subscribe(fn) {
  listeners.add(fn);
  return function unsubscribe() { listeners.delete(fn); };
}

module.exports = {
  LANGUAGES: LANGUAGES,
  APPEARANCES: APPEARANCES,
  language: language,
  setLanguage: setLanguage,
  appearance: appearance,
  setAppearance: setAppearance,
  effectiveAppearance: effectiveAppearance,
  effectiveLocale: effectiveLocale,
  themeClass: themeClass,
  applyNavigationBarTheme: applyNavigationBarTheme,
  copyFor: copyFor,
  labelOf: labelOf,
  getSnapshot: getSnapshot,
  subscribe: subscribe,
};
