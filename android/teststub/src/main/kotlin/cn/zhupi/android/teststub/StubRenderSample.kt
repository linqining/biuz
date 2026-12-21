package cn.zhupi.android.teststub

/**
 * 渲染样张（主会话界面 Markdown 渲染组件的固定样本；替身会话 `sess-e2e-render` 的助手行正文，
 * 同时供解析单测断言）。两端同一份文本（iOS `RenderSample`）。
 */
object StubRenderSample {
    const val SESSION_ID = "sess-e2e-render"
    const val TITLE = "替身会话 · 渲染样张"
    const val USER_PROMPT = "请把所有 Markdown 渲染样张展示一遍"
    const val MARKDOWN = """# 一级标题：渲染样张
## 二级标题
### 三级标题
#### 四级标题

普通段落，含 **粗体**、*斜体*、~~删除线~~、`行内代码`、***粗斜体***，以及嵌套 **粗体里的 *斜体* 到此结束**。
转义：\*不是斜体\*；下划线 snake_case_name 不成斜体。
同一段落里的软换行：
第二行应另起一行，而不是被拼到上一行末尾。

[链接文字](https://example.com/docs) 与裸链接 https://github.com/zai-org/ZCode ，还有图片 ![示意图](https://example.com/seal.png)。

- 无序列表项一
- 无序列表项二，含 `代码` 与 **粗体**
  - 嵌套二级项
  - 嵌套二级项，带子段落

    子段落属于上一项（缩进四空格）
- 无序列表项三

1. 有序列表第一步
2. 有序列表第二步
   1. 嵌套有序项
   2. 嵌套有序项
3. 有序列表第三步

- [ ] 待办：未完成
- [x] 待办：已完成

> 引用块第一行
> 引用块第二行，含 **粗体**
> > 嵌套引用

---

| 接口 | 方法 | 用途 | 状态 |
|---|:---:|---|---:|
| model-selection | getView | 模型清单 | 可用 |
| 会话命令 | switchModelConfig | 切换当前会话的模型；这是一个很长的单元格，用来验证自动换行与列宽收敛 | 进行中 |
| 文件 | read\|Text | 管道符转义 a \| b | ✓ |

| 列一 | 列二 | 列三 | 列四 | 列五 | 列六 | 列七 |
|---|---|---|---|---|---|---|
| 1 | 2 | 3 | 4 | 5 | 6 | 7 |

```swift
struct Seal {
    let name: String   // 朱批
    func stamp() { print("盖章") }
}
```

结束段落。
"""
}
