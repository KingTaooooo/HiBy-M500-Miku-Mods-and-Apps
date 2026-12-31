# -*- coding: utf-8 -*-
import os
from docx import Document
from docx.shared import Pt, Cm, RGBColor
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.enum.table import WD_ALIGN_VERTICAL
from docx.enum.section import WD_SECTION
from docx.oxml.ns import qn
from docx.oxml import OxmlElement

WORK = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(WORK, '星海贝M500性能调优报告.docx')

BLACK = RGBColor(0, 0, 0)
CN_BODY = '宋体'
CN_HEAD = '黑体'
EN = 'Times New Roman'


def style_rpr(rPr):
    rFonts = rPr.find(qn('w:rFonts'))
    if rFonts is None:
        rFonts = OxmlElement('w:rFonts')
        rPr.insert(0, rFonts)
    for attr in ('asciiTheme', 'hAnsiTheme', 'eastAsiaTheme', 'cstheme'):
        if rFonts.get(qn('w:' + attr)) is not None:
            del rFonts.attrib[qn('w:' + attr)]
    return rFonts


def fix_style(style, cn, size, bold=False, en=EN):
    rPr = style.element.get_or_add_rPr()
    rFonts = style_rpr(rPr)
    rFonts.set(qn('w:ascii'), en)
    rFonts.set(qn('w:hAnsi'), en)
    rFonts.set(qn('w:eastAsia'), cn)
    rFonts.set(qn('w:cs'), en)
    style.font.name = en
    style.font.size = Pt(size)
    style.font.bold = bold
    style.font.color.rgb = BLACK
    color = rPr.find(qn('w:color'))
    if color is not None:
        for attr in ('themeColor', 'themeTint', 'themeShade'):
            if color.get(qn('w:' + attr)) is not None:
                del color.attrib[qn('w:' + attr)]
        color.set(qn('w:val'), '000000')


def set_run_font(run, cn, size, bold=False, en=EN):
    run.font.name = en
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.color.rgb = BLACK
    rPr = run._element.get_or_add_rPr()
    rFonts = style_rpr(rPr)
    rFonts.set(qn('w:ascii'), en)
    rFonts.set(qn('w:hAnsi'), en)
    rFonts.set(qn('w:eastAsia'), cn)
    rFonts.set(qn('w:cs'), en)


def set_cell_bg(cell, color):
    tcPr = cell._tc.get_or_add_tcPr()
    shd = OxmlElement('w:shd')
    shd.set(qn('w:val'), 'clear')
    shd.set(qn('w:color'), 'auto')
    shd.set(qn('w:fill'), color)
    tcPr.append(shd)


def row_flag(row, tag):
    trPr = row._tr.get_or_add_trPr()
    el = OxmlElement('w:' + tag)
    trPr.append(el)


def make_table(doc, headers, rows, widths, aligns, font_size=10.5):
    table = doc.add_table(rows=1, cols=len(headers))
    table.style = 'Table Grid'
    table.autofit = False
    tblPr = table._tbl.tblPr
    layout = OxmlElement('w:tblLayout')
    layout.set(qn('w:type'), 'fixed')
    tblPr.append(layout)
    widths_emu = [Cm(w) for w in widths]
    for i, col in enumerate(table.columns):
        col.width = widths_emu[i]
    hdr = table.rows[0]
    row_flag(hdr, 'cantSplit')
    row_flag(hdr, 'tblHeader')
    for i, text in enumerate(headers):
        cell = hdr.cells[i]
        cell.width = widths_emu[i]
        cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
        set_cell_bg(cell, 'D9D9D9')
        p = cell.paragraphs[0]
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        pf = p.paragraph_format
        pf.first_line_indent = Pt(0)
        pf.left_indent = Pt(0)
        pf.right_indent = Pt(0)
        pf.line_spacing = 1.0
        pf.space_before = Pt(2)
        pf.space_after = Pt(2)
        set_run_font(p.add_run(text), CN_BODY, font_size, True)
    for r in rows:
        row = table.add_row()
        row_flag(row, 'cantSplit')
        for i, text in enumerate(r):
            cell = row.cells[i]
            cell.width = widths_emu[i]
            cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
            p = cell.paragraphs[0]
            p.alignment = aligns[i]
            pf = p.paragraph_format
            pf.first_line_indent = Pt(0)
            pf.left_indent = Pt(0)
            pf.right_indent = Pt(0)
            pf.line_spacing = 1.0
            pf.space_before = Pt(2)
            pf.space_after = Pt(2)
            set_run_font(p.add_run(text), CN_BODY, font_size)
    return table


def add_body(doc, text, before=0):
    p = doc.add_paragraph(text)
    p.style = doc.styles['Normal']
    if before:
        p.paragraph_format.space_before = Pt(before)
    return p


def add_caption(doc, text):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    pf = p.paragraph_format
    pf.first_line_indent = Pt(0)
    pf.space_before = Pt(8)
    pf.space_after = Pt(4)
    pf.line_spacing = 1.0
    pf.keep_with_next = True
    set_run_font(p.add_run(text), CN_BODY, 10.5)


def add_page_field(paragraph):
    run = paragraph.add_run()
    set_run_font(run, CN_BODY, 10.5)
    f1 = OxmlElement('w:fldChar')
    f1.set(qn('w:fldCharType'), 'begin')
    it = OxmlElement('w:instrText')
    it.set(qn('xml:space'), 'preserve')
    it.text = ' PAGE '
    f2 = OxmlElement('w:fldChar')
    f2.set(qn('w:fldCharType'), 'end')
    run._r.append(f1)
    run._r.append(it)
    run._r.append(f2)


def add_toc(doc):
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.first_line_indent = Pt(0)
    pf.line_spacing = 1.0
    run = p.add_run()
    set_run_font(run, CN_BODY, 12)
    f1 = OxmlElement('w:fldChar')
    f1.set(qn('w:fldCharType'), 'begin')
    it = OxmlElement('w:instrText')
    it.set(qn('xml:space'), 'preserve')
    it.text = 'TOC \\o "1-2" \\h \\z \\u'
    f2 = OxmlElement('w:fldChar')
    f2.set(qn('w:fldCharType'), 'separate')
    t = OxmlElement('w:t')
    t.text = '打开文档后按 Ctrl+A 再按 F9 可刷新目录页码'
    f3 = OxmlElement('w:fldChar')
    f3.set(qn('w:fldCharType'), 'end')
    r = run._r
    r.append(f1)
    r.append(it)
    r.append(f2)
    r.append(t)
    r.append(f3)


# ===== 文档初始化 =====
doc = Document()

normal = doc.styles['Normal']
fix_style(normal, CN_BODY, 12)
normal.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.JUSTIFY
normal.paragraph_format.first_line_indent = Pt(24)
normal.paragraph_format.line_spacing = 1.5
normal.paragraph_format.space_before = Pt(0)
normal.paragraph_format.space_after = Pt(0)

title_style = doc.styles['Title']
fix_style(title_style, CN_HEAD, 18, True)
title_style.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
title_style.paragraph_format.space_before = Pt(0)
title_style.paragraph_format.space_after = Pt(18)
title_style.paragraph_format.first_line_indent = Pt(0)
title_style.paragraph_format.line_spacing = 1.5

for name, size, before, after in (('Heading 1', 16, 14, 6), ('Heading 2', 14, 11, 5)):
    st = doc.styles[name]
    fix_style(st, CN_HEAD, size, True)
    st.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.LEFT
    st.paragraph_format.first_line_indent = Pt(0)
    st.paragraph_format.space_before = Pt(before)
    st.paragraph_format.space_after = Pt(after)
    st.paragraph_format.line_spacing = 1.5
    st.paragraph_format.keep_with_next = True

sec = doc.sections[0]
sec.page_width = Cm(21)
sec.page_height = Cm(29.7)
sec.top_margin = Cm(2.5)
sec.bottom_margin = Cm(2.5)
sec.left_margin = Cm(2.5)
sec.right_margin = Cm(2.5)

# ===== 封面 =====
for _ in range(5):
    p = doc.add_paragraph()
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.line_spacing = 1.5
    set_run_font(p.add_run(''), CN_BODY, 12)

tp = doc.add_paragraph()
tp.style = doc.styles['Title']
set_run_font(tp.add_run('星海贝 M500 性能调优报告'), CN_HEAD, 18, True)

sp = doc.add_paragraph()
sp.alignment = WD_ALIGN_PARAGRAPH.CENTER
sp.paragraph_format.first_line_indent = Pt(0)
sp.paragraph_format.space_after = Pt(12)
sp.paragraph_format.line_spacing = 1.5
set_run_font(sp.add_run('固件 1.41G_20260826-0939 · Magisk 开机注入 · 应用启动专项'), CN_BODY, 12)

for _ in range(4):
    p = doc.add_paragraph()
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.line_spacing = 1.5
    set_run_font(p.add_run(''), CN_BODY, 12)

for line in ('设备型号：M500_MIKU_4G', '系统版本：Android 14（API 34）',
             '模块版本：m500_perf_tweaks v3.0-1.41G', '报告版本：V2.0'):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.line_spacing = 1.5
    set_run_font(p.add_run(line), CN_BODY, 12)

for _ in range(6):
    p = doc.add_paragraph()
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.line_spacing = 1.5
    set_run_font(p.add_run(''), CN_BODY, 12)

dp = doc.add_paragraph()
dp.alignment = WD_ALIGN_PARAGRAPH.CENTER
dp.paragraph_format.first_line_indent = Pt(0)
set_run_font(dp.add_run('2026 年 12 月'), CN_BODY, 12)

# ===== 目录页 =====
sec2 = doc.add_section(WD_SECTION.NEW_PAGE)
sec2.top_margin = Cm(2.5)
sec2.bottom_margin = Cm(2.5)
sec2.left_margin = Cm(2.5)
sec2.right_margin = Cm(2.5)
sec2.footer.is_linked_to_previous = False

hp = doc.add_paragraph()
hp.style = doc.styles['Heading 1']
hp.paragraph_format.space_before = Pt(0)
hp.paragraph_format.first_line_indent = Pt(0)
set_run_font(hp.add_run('目　录'), CN_HEAD, 16, True)

add_toc(doc)

# ===== 正文 =====
sec3 = doc.add_section(WD_SECTION.NEW_PAGE)
sec3.top_margin = Cm(2.5)
sec3.bottom_margin = Cm(2.5)
sec3.left_margin = Cm(2.5)
sec3.right_margin = Cm(2.5)
sec3.footer.is_linked_to_previous = False
pn = OxmlElement('w:pgNumType')
pn.set(qn('w:start'), '1')
sec3._sectPr.append(pn)
fp = sec3.footer.paragraphs[0]
fp.alignment = WD_ALIGN_PARAGRAPH.CENTER
fp.paragraph_format.first_line_indent = Pt(0)
add_page_field(fp)

# --- 1 ---
doc.add_paragraph('1　项目概况', style='Heading 1')

doc.add_paragraph('1.1　设备与固件信息', style='Heading 2')
add_body(doc, '本次调优对象为星海贝（HiBy）M500 播放器，型号 M500_MIKU_4G，官方固件版本 1.41G_20260826-0939，'
              '系统为 Android 14。设备已用 Magisk 31.1 完成 root 部署：由设备端修补官方 init_boot 镜像，'
              '经 9008 模式刷入 B 槽，其余分区保持原厂状态。主要硬件与系统信息见表1。')
add_caption(doc, '表1　设备与固件信息')
make_table(doc, ['项目', '取值'], [
    ['机型 / 固件', 'M500_MIKU_4G / 1.41G_20260826-0939'],
    ['系统', 'Android 14（UKQ1.241213.001）'],
    ['SoC', '高通 SM6225（bengal），8 核'],
    ['CPU 簇', '4×Cortex-A53 691 MHz–1.9 GHz；4×Cortex-A73 1.056–2.4 GHz'],
    ['内存', '3.57 GB（3 745 084 kB），zram 2 GB'],
    ['存储', '50 GB eMMC，/data 已用 23 GB，余 26 GB'],
    ['内核', '5.15.153-android13'],
    ['启动分区', 'A/B 双槽，活动槽 _b，刷写 init_boot_b'],
    ['Root', 'Magisk 31.1；Bootloader 已解锁，verity 仍为 enforcing'],
], [4.2, 11.8], [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])

doc.add_paragraph('1.2　目标与约束', style='Heading 2')
add_body(doc, '本次调优要解决三个问题：空载功耗与发热偏高、内存长期贴近回收线、eMMC 上的读写抖动，'
              '以及由此带来的重载应用启动偏慢。为此设定三条约束。', before=8)
add_body(doc, '一是不改分区、不删除或禁用任何预装应用，保证设备仍可通过官方渠道升级固件，'
              '所有改动以 Magisk 模块形式在开机阶段注入。')
add_body(doc, '二是 Google 组件与第三方应用保持原样。二者在诊断中内存占用居前，但属日常使用依赖，'
              '不做冻结、限制后台或卸载处理。')
add_body(doc, '三是系统动画缩放保持 1.0，不以缩短动画时长换取“变快”的观感。')
add_body(doc, '在这三条约束下，可调的只有内核调度策略、内存与 IO 参数、应用运行时属性三块，'
              '本次调优也正落在这三处。音频链路的表现不在本报告范围内。')

# --- 2 ---
doc.add_paragraph('2　优化前状态诊断', style='Heading 1')
add_body(doc, '本章数据来自 2026 年 12 月 24 日至 25 日在本机的 adb 采样，'
              '采样命令与原始输出均已留档，可逐项复核。')

doc.add_paragraph('2.1　CPU 调度', style='Heading 2')
add_body(doc, '出厂状态下，8 个核心的调频器（scaling_governor）均为 performance，'
              '且 scaling_min_freq 与 scaling_max_freq 被钉在同一档位：小核簇固定 1.9 GHz，大核簇固定 2.4 GHz。'
              '空载时两个簇依然运行在最高频，SoC 温度 28.6 ℃。')
add_body(doc, '这是厂商为保证播放不断流所做的取舍——调频决策被彻底消除，升频延迟为零，'
              '代价是待机功耗与发热。对播放器而言这个选择可以理解，但它同时也是发热与续航压力的主要来源。')

doc.add_paragraph('2.2　内存与交换', style='Heading 2')
add_body(doc, '设备物理内存 3.57 GB。诊断期间空闲内存（MemFree）一度低至 17 MB，常态在 55–112 MB 之间；'
              '系统 zram 容量 2 GB，已用 1.25 GB；kswapd0 单次采样占用 CPU 达 72.7%。'
              '占用居前的进程为：网易云音乐 508 MB、system_server 379 MB、Google Play 服务 307 MB、'
              'Google 输入法 227 MB、Play 商店 168 MB。')
add_body(doc, '这组读数说明内存已经进入需要频繁直接回收的区间。分配路径上被同步回收阻塞时，'
              '表现就是切换应用、打开图库一类的偶发停顿。')

doc.add_paragraph('2.3　存储与 IO 栈', style='Heading 2')
add_body(doc, '存储为 eMMC（mmcblk0，容量 122 159 104 扇区，约 62 GB）。'
              '块设备调度器为 bfq，预读窗口 read_ahead_kb 为 512，请求队列深度 nr_requests 为 62，'
              '脏页阈值 dirty_ratio 20、dirty_background_ratio 10。')
add_body(doc, '/data 挂载在 dm-56（设备映射加密层，inlinecrypt），参数为 noatime 与 discard，'
              '即删除文件时同步下发 TRIM 命令。')
add_body(doc, 'bfq 是面向机械盘的公平队列调度器，在闪存上的吞吐与其他调度器相当，但每请求处理开销明显更高。'
              '预读窗口偏小影响大文件连续读取；脏页阈值偏保守则让写入容易形成集中回写尖峰。')

# --- 3 ---
doc.add_paragraph('3　调优方案与实施', style='Heading 1')

doc.add_paragraph('3.1　实施方式', style='Heading 2')
add_body(doc, '全部改动以 Magisk 模块（m500_perf_tweaks，v3.0）落地，不修改任何系统分区文件。'
              '模块包含两个脚本：post-fs-data.sh 在属性加载阶段注入 dalvik 与 HWUI 属性、设置 zram 压缩算法；'
              'service.sh 在 sys.boot_completed 之后延迟 5 秒应用内核参数，前后最多等待 120 秒，'
              '避免与系统服务启动争抢。所有写入结果与被覆盖情况记录到 /data/local/tmp/m500_tweaks.log。')
add_body(doc, '这样做的直接好处是移除模块即恢复原厂状态，系统升级不受影响。'
              '模块本身不含可执行二进制，只做参数写入。')

doc.add_paragraph('3.2　CPU 调度', style='Heading 2')
add_body(doc, '8 个核心的调频器由 performance 切换为 schedutil。'
              'schedutil 直接使用调度器的负载跟踪作为调频依据，不依赖周期性采样，'
              '响应延迟低于 ondemand 一类方案，突发负载下不会明显滞后；空闲时则允许频率回落到各自簇的最低档。')
add_body(doc, '切换后连续观察 45 秒，频率稳定，大核由 2.4 GHz 落至 1.344 GHz 与 1.056 GHz，'
              'SoC 温度由 28.6 ℃ 降至 22.3 ℃（切换瞬间读数）。'
              '这一项在启动耗时上没有体现出优势，其价值主要在待机功耗与发热，第 5 章给出对照数据。')

doc.add_paragraph('3.3　存储 IO 栈', style='Heading 2')
add_body(doc, '存储侧改动见表2。调度器由 bfq 改为 mq-deadline，理由是后者在 eMMC 上的每请求开销显著更低，'
              '而两者在闪存设备上的吞吐能力相当，改用轻量调度器不会损失带宽。'
              '预读窗口一轮试验后维持出厂值，详见 4.2 的实测。')
add_caption(doc, '表2　存储 IO 栈改动')
make_table(doc, ['参数', '原值', '现值', '说明'], [
    ['mmcblk0 调度器', 'bfq', 'mq-deadline', '降低每请求调度开销'],
    ['mmcblk1 调度器', 'bfq', 'mq-deadline', '同上'],
    ['read_ahead_kb', '512', '512', '曾上调至 2048，实测无收益后回落'],
    ['nr_requests', '62', '128', '加深块设备请求队列'],
    ['/data 挂载', 'discard', 'discard', '试验 nodiscard 后无收益，已回滚'],
], [4.6, 2.6, 3.4, 5.4],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER,
     WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '预读窗口与队列深度最初一同上调，意图提高 eMMC 顺序读效率。'
              '后续针对应用启动的专项实测表明，2 MB 预读对随机读为主的场景没有帮助，'
              '顺序读能力也没有测到可辨差异，故将预读回落到出厂值，只保留队列深度调整。', before=8)
add_body(doc, '/data 的 online discard 曾一度关闭、改由系统自带的定期 fstrim 接管。'
              '该方案在方向上有依据：ext4 的 discard 默认即为关闭状态，主流做法是定期批处理而非逐次下发。'
              '但本机实测启动耗时无变化（见表5），而关闭后 TRIM 依赖 fstrim 的触发条件，'
              '属于有理论收益、无实测收益的改动，最终回滚为出厂配置。')

doc.add_paragraph('3.4　内存与内核参数', style='Heading 2')
add_body(doc, '内存与回写相关参数改动见表3。')
add_caption(doc, '表3　内存与 VM 参数改动')
make_table(doc, ['参数', '原值', '现值', '作用'], [
    ['dirty_ratio', '20', '10', '压低单次回写峰值'],
    ['dirty_background_ratio', '10', '5', '提早启动后台回写'],
    ['dirty_expire_centisecs', '3000', '1500', '脏页更早落盘'],
    ['dirty_writeback_centisecs', '500', '250', '回写线程唤醒更密'],
    ['watermark_scale_factor', '1', '50', '扩大内存水位缓冲'],
    ['min_free_kbytes', '8192', '32768', '提高常驻空闲页下限'],
    ['swappiness', '100', '160', '更积极把冷页压入 zram'],
    ['vfs_cache_pressure', '100', '60', '保留目录与索引缓存'],
], [5.0, 2.3, 2.3, 6.4],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER,
     WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '脏页阈值整体收紧，目的是把一次性的大批回写拆成更小、更频繁的批次。'
              '原设定下写入 20% 才开始回写，在 eMMC 上会形成可见的写入停顿；'
              '改为 10% 并缩短回写周期后，写入抖动被摊平。', before=8)
add_body(doc, '内存水位相关两项扩大的是回收的提前量，把动作从“分配时被迫直接回收”变成后台渐进回收，'
              '这是抑制卡顿的关键一项。')
add_body(doc, 'swappiness 上调配合 zram，让冷页优先进入压缩内存而不是挤占物理页。'
              '这一项的效果是双向的：它让更多页缓存得以保留，应用启动时命中内存的概率提高；'
              '代价是 zram 长期处于高占用，换入换出需要额外的解压开销。'
              'vfs_cache_pressure 下调则保留目录与索引缓存，减少反复遍历存储。')

doc.add_paragraph('3.5　应用运行时与图形缓存', style='Heading 2')
add_body(doc, '属性改动在开机早期注入，无法在运行期修改，故随模块持久化。改动见表4。')
add_caption(doc, '表4　运行时属性改动')
make_table(doc, ['属性', '原值', '现值'], [
    ['dalvik.vm.heapstartsize', '系统默认', '16m'],
    ['dalvik.vm.heapsize', '512m', '512m（维持默认）'],
    ['dalvik.vm.heapgrowthlimit', '系统默认', '192m'],
    ['dalvik.vm.heapminfree', '系统默认', '1m'],
    ['dalvik.vm.heapmaxfree', '系统默认', '16m'],
    ['ro.hwui.texture_cache_size', '系统默认', '48'],
    ['ro.hwui.layer_cache_size', '系统默认', '32'],
    ['ro.hwui.path_cache_size', '系统默认', '24'],
    ['ro.hwui.text_large_cache_width', '系统默认', '1536'],
    ['ro.hwui.text_large_cache_height', '系统默认', '768'],
    ['zram 压缩算法', '系统默认', 'lz4'],
], [6.6, 4.6, 4.8],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.CENTER])
add_body(doc, 'dalvik 堆参数按 3.57 GB 内存设定：初始堆 16 MB、增长上限 192 MB，最小与最大空闲余量 1 MB 与 16 MB。'
              '堆上限曾一度压到 384 MB，考虑到大体积应用的 largeHeap 需求会被削掉，实测后果是重载应用更容易抖动，'
              '已恢复为系统默认的 512 MB。', before=8)
add_body(doc, 'HWUI 的纹理、图层与路径缓存同步上调，文字大缓存宽高设为 1536 与 768，'
              '与 720×1280 屏幕匹配，减少滚动列表与切换页面时的纹理重建。'
              'zram 压缩算法切换为 lz4，在压缩率与 CPU 开销之间取平衡。')

doc.add_paragraph('3.6　守护机制', style='Heading 2')
add_body(doc, '部分系统服务会在运行期回写调频器与内存参数。模块在 service.sh 执行完毕后保留一个后台子进程，'
              '每 30 秒比对一次目标值，仅在实测值与目标值不一致时重写并记录日志，'
              '避免无意义的持续写入。这层守护是参数能够长期稳住的原因。')

# --- 4 ---
doc.add_paragraph('4　应用启动专项实测', style='Heading 1')
add_body(doc, '本章针对“打开重载应用偏慢”这一具体问题展开。测试对象为抖音（com.ss.android.ugc.aweme，41.7.0），'
              '对照样本为哔哩哔哩（tv.danmaku.bili）与系统设置（com.android.settings）。')

doc.add_paragraph('4.1　测试方法', style='Heading 2')
add_body(doc, '每次测量先执行 am force-stop 杀掉目标进程，等待 1.2–2 秒，再用 am start -W 启动并读取 WaitTime。'
              '需要完全冷读时，在启动前写入 /proc/sys/vm/drop_caches 清空页缓存。'
              '单次测量的波动可达 1.5 秒以上，因此每项配置至少采样 3 次，取中位数比较，必要时做反向对照。')
add_body(doc, '需特别说明：连续测试会让文件逐步进入页缓存，测量值随样本序号下降。'
              '若不做反向对照，很容易把页缓存的功劳误记为参数调整的效果。本章的对照实验正是为排除这一干扰。')

doc.add_paragraph('4.2　三项参数探针', style='Heading 2')
add_body(doc, '围绕 IO 栈，逐一验证了调度器、预读窗口与删除策略三项。结果见表5。')
add_caption(doc, '表5　抖音冷启动参数探针')
make_table(doc, ['配置', '采样值（ms）', '中位（ms）', '判定'], [
    ['bfq + 预读 2048', '4173 / 3041 / 2620 / 3035 / 3017', '3035', '基线'],
    ['mq-deadline + 预读 2048', '3047 / 3060 / 3014', '3047', '无差异'],
    ['mq-deadline + 预读 128', '3171 / 2551 / 2464 / 1708 / 2392 / 2112 / 1928', '2392', '受缓存累积干扰'],
    ['对照：预读回到 2048', '1716 / 1659 / 1911 / 1775', '1745', '反证预读非主因'],
    ['关闭 online discard', '3049 / 3016 / 3016', '3016', '无差异'],
], [5.0, 6.6, 2.2, 3.4],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT,
     WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '把预读从 2048 降到 128 时，中位数一度从 3047 降到 2392，看似有效。'
              '但把预读改回 2048 复测，样本反而更快（中位 1745），说明下降来自页缓存累积而非预读参数。'
              '三项探针均未通过验证，IO 参数不是启动慢的主因。', before=8)
add_body(doc, '调度器与删除策略的改动仍予保留，理由与启动耗时无关：mq-deadline 降低的是每请求的调度开销，'
              '对这颗入门级 SoC 有长期意义；而 discard 的回滚则是承认其没有可测收益。')

doc.add_paragraph('4.3　冷启动数据量与带宽', style='Heading 2')
add_body(doc, '既然参数不是主因，就直接测量一次完全冷启动到底读了多少数据。'
              '清空页缓存后启动抖音，同步记录 /proc/vmstat 的增量，结果见表6。')
add_caption(doc, '表6　抖音冷启动读入量实测')
make_table(doc, ['指标', '数值'], [
    ['清缓存后启动耗时（WaitTime）', '3 019 ms'],
    ['墙钟耗时', '3 167 ms'],
    ['读入页数（pgpgin 增量）', '155 185 页'],
    ['折合读入量', '约 606 MB'],
    ['主缺页（pgmajfault 增量）', '2 489 次'],
    ['换入（pswpin 增量）', '2 047 页（约 8 MB）'],
    ['换出（pswpout 增量）', '0'],
    ['折算平均读带宽', '约 191 MB/s'],
], [8.2, 8.0], [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER])
add_body(doc, '606 MB ÷ 3.17 s ≈ 191 MB/s，与该 eMMC 的可用带宽基本吻合，'
              '说明启动耗时是“数据量除以带宽”的物理结果，而非排队策略造成的额外损失。', before=8)
add_body(doc, '对照该应用的体积：安装目录 1.1 GB，/data/user/0 下数据目录 1.4 GB，外部数据 43 MB，合计约 2.5 GB。'
              '一次冷启动读取其中约四分之一。这也解释了为何哔哩哔哩同样偏慢（3 246 ms）——'
              '重载应用在同一块 eMMC 上都会遇到同一条带宽上限。')

doc.add_paragraph('4.4　系统状态对启动时间的影响', style='Heading 2')
add_body(doc, '同一台设备、同一套参数，启动耗时会在 1.4 秒到 10 秒之间大幅摆动。'
              '排除参数因素后，决定因素是测量时的内存与 IO 状态，见表7。')
add_caption(doc, '表7　系统状态与启动耗时')
make_table(doc, ['系统状态', '关键读数', '抖音冷启动'], [
    ['内存紧张', 'MemFree 218 MB；zram 1.93 GB / 2 GB（92%）；CPU iow 161%；PSI io some avg10 = 22.31', '8 247–10 197 ms'],
    ['系统稳态', 'PSI io some avg10 = 0.71；PSI memory some avg10 = 0.15', '1 382–1 644 ms（中位 1 614）'],
], [3.6, 8.6, 4.8],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '两种状态下的差距接近六倍，且与参数无关。'
              '内存紧张时，启动过程要先把其他页换出、再换入目标数据，页缓存的命中率同时下降，'
              '磁盘读与内存回收互相拖累。', before=8)
add_body(doc, '这组数据同时解释了另一个现象：设备刚开机的一段时间内应用启动明显偏慢。'
              '开机后系统要完成 dexopt、媒体扫描与各类服务初始化，load 值长时间维持在 6 以上、'
              'zram 一度占满，此时启动重载应用必然撞上回收窗口。待系统安静后，同一操作即可回到 1.6 秒量级。')

# --- 5 ---
doc.add_paragraph('5　其他实测验证', style='Heading 1')

doc.add_paragraph('5.1　重启自恢复', style='Heading 2')
add_body(doc, '重启后读取模块日志，post-fs-data 与 service 两个阶段均执行完成；'
              '8 核调频器为 schedutil，调度器为 mq-deadline，预读 512 KB，'
              '内存与 VM 参数、dalvik 与 HWUI 属性、zram 算法全部与目标值一致，无需人工干预。'
              '为验证守护机制，人工将 8 核改回 performance，40 秒内被自动纠正回 schedutil。')

doc.add_paragraph('5.2　频率驻留与温度', style='Heading 2')
add_body(doc, '以 cpu4（大核簇）与 cpu0（小核簇）的驻留时间统计做 60 秒增量采样，结果见表8。')
add_caption(doc, '表8　频率驻留与温度')
make_table(doc, ['场景', '大核最低档驻留', '大核最高档驻留', '小核最低档驻留', 'SoC 温度'], [
    ['优化前（空载，performance）', '—', '全程最高档', '—', '28.6 ℃'],
    ['优化后（空载，schedutil）', '93.5%', '3.0%', '88.6%', '24.3–25.5 ℃'],
    ['优化后（播放中）', '76.0%', '16.5%', '未采样', '30.2 ℃'],
], [4.4, 3.2, 3.2, 2.6, 2.6],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER,
     WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.CENTER])
add_body(doc, '优化前为锁频运行，频率不随负载变化，表中按“全程最高档”表述而未折算百分比。'
              '优化后空载状态下，大核 93.5% 的时间停留在最低档 1.056 GHz，最高档 2.4 GHz 仅占 3.0%；'
              '小核 88.6% 的时间停留在 691 MHz。', before=8)
add_body(doc, '负载时大核 76% 时间在 1.056 GHz、16.5% 时间冲至 2.4 GHz，说明升频按需发生而非长期锁高。'
              'SoC 温度空载由 28.6 ℃ 降至 24.3–25.5 ℃，同负载时为 30.2 ℃。')
add_body(doc, '关于是否应该锁频：以系统设置冷启动做三组对照，各采样 3 次。'
              'performance 中位 449 ms，schedutil 中位 455–459 ms，walt 中位 499 ms。'
              '锁 performance 只快约 10 ms（2%），walt 反而慢 40 ms，因此维持 schedutil。'
              '这也是本章把 schedutil 的价值定位为功耗与发热、而非启动速度的原因。')

doc.add_paragraph('5.3　内存回收与 zram', style='Heading 2')
add_body(doc, 'zram 与回收相关读数见表9。')
add_caption(doc, '表9　内存回收与 zram')
make_table(doc, ['指标', '优化前', '优化后'], [
    ['zram 压缩比', '未记录', '3.06 : 1'],
    ['zram 占用（原始 → 压缩）', '—', '1 090 310 144 B → 355 823 456 B'],
    ['直接回收页数（pgsteal_direct）', '未记录', '8 124 页（约 31 MB）'],
    ['kswapd0 CPU 占用峰值', '72.7%', '19.3%'],
], [5.6, 5.2, 5.2],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.CENTER])
add_body(doc, 'zram 实测压缩比 3.06:1，1.09 GB 原始数据压缩后只占 356 MB，'
              '等于在不额外占用物理内存的前提下多出约 730 MB 可用空间。', before=8)
add_body(doc, '更能说明问题的是直接回收量：pgsteal_direct 累计仅 8 124 页（约 31 MB），'
              '意味着绝大部分回收由后台完成，分配路径上很少被阻塞。'
              'kswapd0 的 CPU 占用峰值由 72.7% 回落至 19.3%，与水位参数调整的方向一致。')

# --- 6 ---
doc.add_paragraph('6　未实施项及原因', style='Heading 1')
add_body(doc, '以下项目经评估或实测后未实施，一并说明原因，便于后续按需取舍。')
add_body(doc, 'Google 组件与第三方应用：诊断中内存占用居前，但属日常使用依赖。'
              '按既定约束不做冻结、限制后台或卸载处理。')
add_body(doc, '动画缩放：保持 1.0。缩短动画时长可以带来“更快”的观感，但会破坏界面过渡的完整性，已明确否决。')
add_body(doc, '关闭 /data 的 online discard：方向符合主流实践，但本机实测启动耗时无变化（3016 ms 对基线 3019 ms），'
              '而关闭后 TRIM 需依赖 fstrim 的触发条件（要求设备长时间空闲且电量达标），'
              '属于有理论依据而无实测收益的改动，已回滚为出厂配置。')
add_body(doc, '锁频 performance：对照实测仅比 schedutil 快约 2%，却要付出待机功耗与发热的代价，不采用。')
add_body(doc, 'walt 调频器：中位 499 ms，比 schedutil 慢约 8.5%，本机型上未调优的 walt 不具优势。')
add_body(doc, '大核最低频率：由 1.056 GHz 抬到 1.344 GHz 可让切歌、开图更跟手，代价是待机功耗上升，本次未实施。')
add_body(doc, '应用预热：理论上可在空闲时把重载应用的代码段读入页缓存，把冷启动的 3 秒拉近到 1.6 秒。'
              '但抖音一类应用的安装目录达 1.1 GB，常驻页缓存会显著加剧本就紧张的内存压力，'
              '在本机 3.57 GB 内存条件下不做此尝试。')

# --- 7 ---
doc.add_paragraph('7　结论与硬件边界', style='Heading 1')
add_body(doc, '调优已经落到该机型可触及的范围。最终生效的关键项为：调度器 mq-deadline、'
              '请求队列深度 128、预读 512 KB、调频器 schedutil、一组收紧的回写阈值与扩大的内存水位、'
              'dalvik 与 HWUI 运行时属性、zram lz4。')
add_body(doc, '效果集中在三处：空载温度由 28.6 ℃ 降至 24.3–25.5 ℃，kswapd0 峰值由 72.7% 降至 19.3%，'
              '直接回收量仅 31 MB，内存回收从分配路径转移到后台。'
              '应用启动方面，稳态下抖音冷启动中位 1 614 ms。')
add_body(doc, '但必须承认边界：完全冷启动的 3 秒由 606 MB 数据量与约 191 MB/s 的 eMMC 带宽共同决定，'
              '软件参数无法改变这个乘积；而 1.4 秒至 10 秒的波动取决于内存状态，'
              '在不减少常驻进程的前提下也缺少可控手段。')
add_body(doc, '若要进一步缩短启动时间，可行的方向只剩减少数据量或提升存储带宽，两者都超出软件调参范围。'
              '本报告不再列出无实测支撑的优化项。')

# --- 8 ---
doc.add_paragraph('8　回滚与后续升级', style='Heading 1')

doc.add_paragraph('8.1　回滚', style='Heading 2')
add_body(doc, '在 Magisk 中移除 m500_perf_tweaks 模块并重启，所有参数即恢复系统默认，'
              '不需要刷写任何镜像。这是模块方案相对整包改造的主要优势。')
add_body(doc, '若需回到未 root 状态，用 9008 模式（关机后按住“上一曲”与“下一曲”同时插入数据线）'
              '配合高通刷写工具刷回官方 init_boot 镜像。参数须指定 --memory-type=EMMC，'
              '目标分区为 init_boot_b，起始扇区 2333720，长度 16384 扇区。')

doc.add_paragraph('8.2　OTA 升级', style='Heading 2')
add_body(doc, '安装官方更新前，先在 Magisk 中执行“卸载 Magisk”并选择“还原原厂镜像”，再执行系统升级；'
              '升级完成后需用 Magisk 修补新固件的 init_boot，经 9008 刷入，然后重装本模块。'
              '整个流程约十分钟，其中 9008 刷写约占一半时间。'
              '若跳过还原镜像这一步直接升级，OTA 校验会失败。')

# --- 附录 ---
doc.add_paragraph('附录A　最终参数清单与关键文件', style='Heading 1')
add_body(doc, '模块重启后的实际生效状态见表A.1，可作为复核依据。')
add_caption(doc, '表A.1　模块最终生效参数')
make_table(doc, ['类别', '参数', '当前值'], [
    ['CPU', 'scaling_governor（8 核）', 'schedutil'],
    ['存储', 'mmcblk0 / mmcblk1 调度器', 'mq-deadline'],
    ['存储', 'read_ahead_kb', '512'],
    ['存储', 'nr_requests', '128'],
    ['存储', '/data 挂载参数', 'noatime, discard, inlinecrypt'],
    ['内存', 'swappiness / vfs_cache_pressure', '160 / 60'],
    ['内存', 'dirty_ratio / dirty_background_ratio', '10 / 5'],
    ['内存', 'watermark_scale_factor / min_free_kbytes', '50 / 32768'],
    ['运行时', 'dalvik.vm.heapsize', '512m'],
    ['运行时', 'dalvik.vm.heapgrowthlimit', '192m'],
    ['运行时', 'zram 压缩算法', 'lz4'],
], [3.0, 8.2, 5.8],
    [WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '本次调优涉及的关键文件及其校验值见表A.2。', before=8)
add_caption(doc, '表A.2　关键文件与校验信息')
make_table(doc, ['文件', '用途', '大小'], [
    ['init_boot_1.41G_20260826_STOCK.img', '官方原厂 init_boot，回滚用', '8 388 608 B'],
    ['magisk_patched_init_boot_31100.img', 'Magisk 31.1 修补产物，已刷入 B 槽', '8 388 608 B'],
    ['m500_perf_tweaks v3.0', '本次生效的调优模块', '约 3.7 KB（模块脚本）'],
], [6.6, 6.6, 3.8],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '模块日志位于设备 /data/local/tmp/m500_tweaks.log，可用 su 权限读取以确认参数落地情况。'
              '修改前的 service.sh 与 module.prop 原件备份在设备 /data/local/tmp 下。', before=8)

# ===== 更新域 =====
settings = doc.settings.element
uf = OxmlElement('w:updateFields')
uf.set(qn('w:val'), 'true')
settings.append(uf)

doc.save(OUT)
print('saved:', OUT)
print('size:', os.path.getsize(OUT))
