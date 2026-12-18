// U-11 人话错误翻译器（不静默吞错 ≠ 向普通用户裸甩协议字段/异常栈/UUID）。
//
// 纯函数模块，零 wx 依赖，供 chat / sessions / approvals / files / git 共用并直跑 Node 单测：
// - summary：面向普通用户的一句话人话说明
// - action：'resync' | 'retry' | 'connect' | 'none'（驱动一键自愈 CTA）
// - cta：按钮文案（无自愈动作时为空串）
// - detail：原始技术详情（供开发者模式或「查看详情」折叠层按需呈现，遵守 AGENTS.md §5-12）

function translateError(rawError) {
  const raw = rawError == null
    ? ''
    : (typeof rawError === 'string'
      ? rawError
      : (rawError.message || rawError.reasonCode || String(rawError)));
  const trimmed = String(raw || '').trim();
  if (!trimmed) {
    return { summary: '', action: 'none', cta: '', detail: '' };
  }
  const lower = trimmed.toLowerCase();

  // 1. 未连接 / 会话源缺席
  if (trimmed.indexOf('未连接') >= 0 || lower.indexOf('disconnected') >= 0 || lower.indexOf('not connected') >= 0) {
    return {
      summary: '尚未连接电脑端，请先完成连接后再试',
      action: 'connect',
      cta: '去连接',
      detail: trimmed,
    };
  }

  // 2. ReadOnlyGate 只读边界拦截
  if (lower.indexOf('readonlygate') >= 0 || trimmed.indexOf('本地拦截') >= 0 || trimmed.indexOf('只读边界') >= 0) {
    return {
      summary: '手机端为安全只读遥控模式，该写操作需在对话中让桌面 Agent 代为执行',
      action: 'none',
      cta: '',
      detail: trimmed,
    };
  }

  // 3. CAS / 水位 / 版本过期（stale / baseRevision / baseLogEpoch / watermark）
  if (
    lower.indexOf('baserevision') >= 0 ||
    lower.indexOf('baselogepoch') >= 0 ||
    lower.indexOf('stale') >= 0 ||
    lower.indexOf('cas ') >= 0 ||
    lower.indexOf('revision') >= 0 ||
    lower.indexOf('watermark') >= 0
  ) {
    return {
      summary: '电脑端会话状态刚刚发生了更新，请同步最新状态后重试',
      action: 'resync',
      cta: '同步并重试',
      detail: trimmed,
    };
  }

  // 4. 网络波动 / 超时 / Socket 关闭 / 未送达
  if (
    lower.indexOf('timeout') >= 0 ||
    lower.indexOf('timed out') >= 0 ||
    lower.indexOf('socket') >= 0 ||
    lower.indexOf('websocket') >= 0 ||
    trimmed.indexOf('未送达') >= 0 ||
    trimmed.indexOf('超时') >= 0 ||
    trimmed.indexOf('中断') >= 0 ||
    trimmed.indexOf('网络错误') >= 0
  ) {
    return {
      summary: '连接出现波动或响应超时，请稍后重试',
      action: 'retry',
      cta: '重试',
      detail: trimmed,
    };
  }

  // 5. 权限或登录过期
  if (lower.indexOf('401') >= 0 || lower.indexOf('403') >= 0 || lower.indexOf('unauthorized') >= 0) {
    return {
      summary: '连接凭证已过期或无访问权限，请重新配对或登录',
      action: 'connect',
      cta: '重新连接',
      detail: trimmed,
    };
  }

  // 6. 兜底：若原文已是简短中文且不含异常类名/协议内脏，保留原文；否则收敛为人话摘要并附详情
  const looksTechnical = /[A-Za-z]+Exception|proto\.|zod|TypeError|SyntaxError|sess_[0-9a-zA-Z_-]{8,}/.test(trimmed);
  if (!looksTechnical && trimmed.length <= 64) {
    return {
      summary: trimmed,
      action: 'retry',
      cta: '重试',
      detail: trimmed,
    };
  }
  return {
    summary: '操作未能完成，请重试或同步状态',
    action: 'retry',
    cta: '重试',
    detail: trimmed,
  };
}

module.exports = {
  translateError: translateError,
};
