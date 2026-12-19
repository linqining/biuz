// 029-Diff 审查纯逻辑层 —— 分段归组 / 行统计 / 行样式。
//
// 数据形状与 Android `protocol/Models.kt:605-627` / iOS DiffFile 同源：
//   file = { id, path, language, added, removed, lines:[{id, kind, text}], segment? }
//   kind ∈ hunk | add | del | ctx
// web 权威源：`packages/ui/src/GitPane.tsx`；分段标签沿用三端口径「未暂存 / 已暂存 / 本次会话」。

const SEGMENTS = [
  { key: 'unstaged', label: '未暂存' },
  { key: 'staged', label: '已暂存' },
  { key: 'session', label: '本次会话' },
];

/** 归一化一个文件条目（缺字段给安全默认）。 */
function normalizeFile(raw) {
  const lines = (raw.lines || []).map(function (line, index) {
    const kind = line.kind === 'add' || line.kind === 'del' || line.kind === 'hunk' ? line.kind : 'ctx';
    return {
      id: String(line.id || index),
      kind: kind,
      text: line.text || '',
    };
  });
  const counted = countOf(lines);
  const added = typeof raw.added === 'number'
    ? raw.added
    : (typeof raw.additions === 'number' ? raw.additions : counted.add);
  const removed = typeof raw.removed === 'number'
    ? raw.removed
    : (typeof raw.deletions === 'number' ? raw.deletions : counted.del);
  return {
    id: String(raw.id || raw.path || ''),
    path: raw.path || '',
    language: raw.language || '',
    added: added,
    removed: removed,
    lines: lines,
    segment: raw.segment === 'staged' || raw.segment === 'session' ? raw.segment : 'unstaged',
  };
}

/** 行统计（add/del）。 */
function countOf(lines) {
  let add = 0;
  let del = 0;
  (lines || []).forEach(function (line) {
    if (line.kind === 'add') add += 1;
    if (line.kind === 'del') del += 1;
  });
  return { add: add, del: del };
}

/**
 * 按分段归组：`[{ key, label, files:[{...file, expanded 由页面持有}] }]`
 * 空分段不渲染（与 Android/iOS 分段空态一致）。
 */
function groupBySegment(files) {
  const list = (files || []).map(normalizeFile);
  return SEGMENTS
    .map(function (segment) {
      const items = list.filter(function (file) { return file.segment === segment.key; });
      return { key: segment.key, label: segment.label, files: items };
    })
    .filter(function (section) { return section.files.length > 0; });
}

/** 总改动统计（页头「N 个文件 · +A -D」）。 */
function totals(files) {
  return (files || []).map(normalizeFile).reduce(function (acc, file) {
    acc.files += 1;
    acc.add += file.added;
    acc.del += file.removed;
    return acc;
  }, { files: 0, add: 0, del: 0 });
}

/** 路径末段（文件卡标题）。 */
function baseName(path) {
  const parts = String(path || '').split('/').filter(Boolean);
  return parts.length ? parts[parts.length - 1] : String(path || '');
}

/** P-11 弱化父目录（区分多个同名 index.ts）。 */
function parentDirLabel(path) {
  const parts = String(path || '').split('/').filter(Boolean);
  if (parts.length <= 1) return '';
  if (parts.length === 2) return parts[0];
  return parts[0] + '/…/' + parts[parts.length - 2];
}

/** V-11 路径中间省略（保留首段 + 末两段，杜绝尾部盲截吞掉文件名）。 */
function middleTruncatePath(path, maxSegments) {
  const limit = maxSegments || 3;
  const parts = String(path || '').split('/').filter(Boolean);
  if (parts.length <= limit) return parts.join('/');
  return parts[0] + '/…/' + parts.slice(-2).join('/');
}

module.exports = {
  SEGMENTS: SEGMENTS,
  normalizeFile: normalizeFile,
  countOf: countOf,
  groupBySegment: groupBySegment,
  totals: totals,
  baseName: baseName,
  parentDirLabel: parentDirLabel,
  middleTruncatePath: middleTruncatePath,
};
