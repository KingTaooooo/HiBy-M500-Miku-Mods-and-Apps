# B 站专栏发布操作手册（海贝 M500 项目用）

> 2027-01-01 实测沉淀。配套稿件：`B站专栏稿-海贝M500调教记录.md`；线上样例：`https://www.bilibili.com/opus/1288173258911252536`（cv54656985）。

## 一、硬规则（都是踩出来的）

1. **每篇只有 3 次修改额度**，点「提交文章/发布」算一次；进编辑器、整段替换、预览核对不消耗。额度用完 → 删旧稿重开新稿。
2. **外链双写**：`点击直达：` + 单独一段 `https://github.com/KingTaooooo/HiBy-M500-Miku-Mods-and-Apps`（渲染成可点的「网页链接」，href 走 `bilibili.com/york/link-middle-page` 中转）；紧跟 `点不开的话复制这行，粘到浏览器地址栏：` + 不带协议的 `github.com/KingTaooooo/HiBy-M500-Miku-Mods-and-Apps`（文字完整保留、可复制、也能点）。只写带协议的 → 可见文字被替换掉；只写无协议 → 看不出是链接。
3. **排版美化靠 HTML 富文本粘贴**，不碰工具栏：正文写成 `<h2>/<p>/<strong>/<hr>/<blockquote>`，用 `paste(html, {format:'html'})` 粘入 → 渲染成大标题、加粗、分割线、引用块，左侧「目录」按 `<h2>` 自动生成。
4. **配图走剪贴板**：`[System.Windows.Forms.Clipboard]::SetFileDropList()` 放 PNG（`Set-Clipboard -Path/-FilePath` 在 pwsh 7.6 不存在）→ 编辑器内 `ctrl+v` 自动上传。
5. **占位符一个字一个字删**：预留 `◻A`/`◻B`，把光标点进字符按 `Backspace` 删净再粘图。contenteditable 里 `drag`/三击/`Home`/`End`/`shift+End` 都不可靠，`selectText` 报 target text not found；拖选还会连带删掉刚插的图。
6. **编辑器工具栏图标在 AX 里无名**，按坐标点极易点错（曾点开「格式/清除格式」把正文搞乱）；`typeText` 会吞中文，正文一律 `paste`。
7. **删旧稿**：`member.bilibili.com/opus/management/opus` → 行尾「…」→「删除内容」→「确定」。不可恢复，旧稿浏览量/评论一起消失，务必先确认新稿发布成功。
8. 正文里带点的标识符（如 `vendor.audio.hiby.hw.sample_rate`）会被自动 linkify 变红，改写成描述性说法；URL 后紧跟中文会被吞进链接文字，地址必须单独成段。

## 二、发布流程

1. 先落本地 Markdown 稿（六节左右、每节 `##`、关键句加粗），再由它生成 HTML。
2. 打开 `https://member.bilibili.com/platform/upload/text/new-edit?type=3`（iframe `york/read-editor`）。**AX 索引每次刷新都变**，动手前 `getState({emit:false,disableDiffing:true})` 重取控件。
3. 标题 `setValue`；正文点一下 → `ctrl+a` → `paste(html,{format:'html'})`；核对字数统计与左栏目录是否成节。
4. 删占位符 → 粘图 → 回读 AX 确认出现 `image "[图片]"` 和「替换/删除」工具条。
5. 发布设置：`button "发布设置"` →
   - 可见范围「所有人可见」默认选中；
   - **自定义封面开关只能 `performSecondaryAction(索引,'toggle')`**（坐标点不动）→「添加封面」→ 本地上传 → 系统文件对话框对「打开(O)」用 `performSecondaryAction(索引,'invoke')`、文件名用 `setValue(edit, 绝对路径)` → 裁剪框「确定」→ 等缩略图出现、按钮变「重新上传」；
   - 勾「声明此文章为原创」；评论开关保持开。
6. 点 `button "发布"` →「你的专栏已提交成功」→「点击查看」。记下 opus id 与 cv 号。
7. **线上核验（必做）**：打开 `https://www.bilibili.com/opus/<id>` 看 ①目录成节 ②两处链接并存且 href 走 link-middle-page、无协议那行文字是原地址 ③正文配图渲染出来 ④文末「本文为我原创」。
8. 收尾：本地稿补「已发布」段；新踩的坑写回本手册。

## 三、核验清单

- [ ] 标题与本地稿一致，没有把副标题粘进正文
- [ ] 左栏目录六节齐全
- [ ] 加粗没有整段变粗、分隔线没有连成一片
- [ ] 两处链接都能点，无协议那行可复制
- [ ] 正文图片渲染正常，没有空段
- [ ] 封面是自定义图
- [ ] 原创声明已勾
- [ ] 旧稿（如有）已删，新稿已过审

## 四、命令片段

```powershell
# 图片进剪贴板，之后在编辑器内 ctrl+v
Add-Type -AssemblyName System.Windows.Forms
$c = New-Object System.Collections.Specialized.StringCollection
$c.Add('E:\M500\02_报告\酷安配图-自检全绿.png')
[System.Windows.Forms.Clipboard]::SetFileDropList($c)
```

```js
await edge.paste(bodyHtml, {format: 'html'});            // 粘富文本正文
await edge.performSecondaryAction(coverIdx, 'toggle');    // 封面开关
await edge.performSecondaryAction(originalIdx, 'toggle'); // 原创声明
await edge.setValue(fileEditIdx, 'E:\\M500\\02_报告\\B站封面-海贝M500调教记录.png');
await edge.performSecondaryAction(openBtnIdx, 'invoke');  // 文件对话框「打开」
```

## 五、平台限制速查

- 图片仅 .jpg/.png/.webp/.gif/.heif，静态 ≤20 MB；封面建议 ≥600×336
- 每日可发篇数受账号等级限制
- 预览用 `read/cv<aid>`，分享用 `opus/<id>`
- 话题搜「海贝」「数码」曾显示「暂无相关话题」，改用正文内 `#话题#` 写法
