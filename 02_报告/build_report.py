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
set_run_font(sp.add_run('固件 1.41G_20260826-0939 · Magisk 开机注入方案'), CN_BODY, 12)

for _ in range(4):
    p = doc.add_paragraph()
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.line_spacing = 1.5
    set_run_font(p.add_run(''), CN_BODY, 12)

for line in ('设备型号：M500_MIKU_4G', '系统版本：Android 14（API 34）',
             '调优落地：2026 年 12 月 25 日', '报告版本：V1.0'):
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
    ['内存', '3.57 GB（3 745 084 kB）'],
    ['存储', '50 GB eMMC，/data 已用 23 GB，余 26 GB'],
    ['屏幕', '720×1280 @ 60 Hz，density 320（override 272）'],
    ['内核', '5.15.153-android13'],
    ['启动分区', 'A/B 双槽，活动槽 _b，刷写 init_boot_b'],
    ['Root', 'Magisk 31.1；Bootloader 已解锁，verity 仍为 enforcing'],
], [4.2, 11.8], [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])

doc.add_paragraph('1.2　目标与约束', style='Heading 2')
add_body(doc, '本次调优要解决三个问题：空载功耗与发热偏高、内存长期贴近回收线、eMMC 上的读写抖动。'
              '同时必须不牺牲音频播放的连续性，这是播放器最核心的功能。为此设定三条约束。', before=8)
add_body(doc, '一是不改分区、不删除或禁用任何预装应用，保证设备仍可通过官方渠道升级固件，'
              '所有改动以 Magisk 模块形式在开机阶段注入。')
add_body(doc, '二是 Google 组件与第三方音乐应用保持原样。二者在诊断中内存占用居前，但属日常使用依赖，'
              '不做冻结、限制后台或卸载处理。')
add_body(doc, '三是系统动画缩放保持 1.0，不以缩短动画时长换取“变快”的观感。')
add_body(doc, '在这三条约束下，可调的只有内核调度策略、内存与 IO 参数、应用运行时属性三块，'
              '本次调优也正落在这三处。')

# --- 2 ---
doc.add_paragraph('2　优化前状态诊断', style='Heading 1')
add_body(doc, '本章数据来自 2026 年 12 月 24 日至 25 日在本机的 adb 采样，'
              '采样命令与原始输出均已留档，可逐项复核。')

doc.add_paragraph('2.1　CPU 调度', style='Heading 2')
add_body(doc, '出厂状态下，8 个核心的调频器（scaling_governor）均为 performance，'
              '且 scaling_min_freq 与 scaling_max_freq 被钉在同一档位：小核簇固定 1.9 GHz，大核簇固定 2.4 GHz。'
              '空载时两个簇依然运行在最高频，SoC 温度 28.6 ℃。')
add_body(doc, '这是厂商为保证音频链路不断流所做的取舍——调频决策被彻底消除，升频延迟为零，'
              '代价是待机功耗与发热。对播放器而言这个选择可以理解，但它同时也是发热与续航压力的主要来源。')

doc.add_paragraph('2.2　内存与交换', style='Heading 2')
add_body(doc, '设备物理内存 3.57 GB。诊断期间空闲内存（MemFree）一度低至 17 MB，常态在 55–112 MB 之间；'
              '系统 zram 容量 2 GB，已用 1.25 GB；kswapd0 单次采样占用 CPU 达 72.7%。'
              '占用居前的进程为：网易云音乐 508 MB、system_server 379 MB、Google Play 服务 307 MB、'
              'Google 输入法 227 MB、Play 商店 168 MB。')
add_body(doc, '这组读数说明内存已经进入需要频繁直接回收的区间。分配路径上被同步回收阻塞时，'
              '表现就是切换应用、打开图库一类的偶发停顿。')

doc.add_paragraph('2.3　存储与应用运行时', style='Heading 2')
add_body(doc, '存储为 eMMC。块设备预读窗口 read_ahead_kb 为 512，请求队列深度 nr_requests 为 62，'
              '脏页阈值 dirty_ratio 20、dirty_background_ratio 10。在 eMMC 顺序读带宽有限的前提下，'
              '这组参数一方面让大文件写入时容易形成集中回写尖峰，另一方面预读窗口偏小，'
              '冷启动扫描音乐库、加载封面时命中率不高。')
add_body(doc, '应用运行时与图形缓存沿用系统默认值，未针对 3.57 GB 内存与 720p 屏幕做过调整；'
              '图形缓存的默认尺寸对 720p 偏大，对内存反而偏紧。')

# --- 3 ---
doc.add_paragraph('3　调优方案与实施', style='Heading 1')

doc.add_paragraph('3.1　实施方式', style='Heading 2')
add_body(doc, '全部改动以 Magisk 模块（m500_perf_tweaks，V2.0）落地，不修改任何系统分区文件。'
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
              '这一项是本次调优中收益最大、同时风险也最集中的一项，第 4 章对其做了专门的音频验证。')

doc.add_paragraph('3.3　存储与内存内核参数', style='Heading 2')
add_body(doc, '内核参数改动见表2。')
add_caption(doc, '表2　内核参数改动对照')
make_table(doc, ['参数', '原值', '现值', '作用'], [
    ['scaling_governor（8 核）', 'performance', 'schedutil', '按负载升频，空闲回落最低档'],
    ['read_ahead_kb', '512', '2048', '提高顺序读预读窗口'],
    ['nr_requests', '62', '128', '加深块设备请求队列'],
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
add_body(doc, '预读窗口与队列深度上调，针对的是 eMMC 顺序读效率：512 KB 的预读对音频文件这类连续读取偏保守，'
              '2048 KB 在实测中未见额外内存压力。', before=8)
add_body(doc, '脏页阈值整体收紧，目的是把一次性的大批回写拆成更小、更频繁的批次。'
              '原设定下写入 20% 才开始回写，在 eMMC 上会形成可见的写入停顿；'
              '改为 10% 并缩短回写周期后，写入抖动被摊平。')
add_body(doc, '内存水位相关三项（watermark_scale_factor、min_free_kbytes）扩大的是回收的提前量，'
              '把动作从“分配时被迫直接回收”变成后台渐进回收，这是抑制卡顿的关键一项。'
              'swappiness 上调配合 zram，让冷页优先进入压缩内存而不是挤占物理页；'
              'vfs_cache_pressure 下调则保留目录与索引缓存，减少反复遍历存储。')

doc.add_paragraph('3.4　应用运行时与图形缓存属性', style='Heading 2')
add_body(doc, '属性改动在开机早期注入，无法在运行期修改，故随模块持久化。改动见表3。')
add_caption(doc, '表3　运行时属性改动')
make_table(doc, ['属性', '原值', '现值'], [
    ['dalvik.vm.heapstartsize', '系统默认', '16m'],
    ['dalvik.vm.heapsize', '系统默认', '384m'],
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
add_body(doc, 'dalvik 堆参数按 3.57 GB 内存上调：初始堆 16 MB、上限 384 MB、增长上限 192 MB，'
              '最小与最大空闲余量 1 MB 与 16 MB。上调的意义是减少大对象分配触发的回收次数，'
              '代价是单个应用可占用更多常驻内存。在本次内存压力下这是有取舍的调整，'
              '实测未引起回收恶化（见 4.3）。', before=8)
add_body(doc, 'HWUI 的纹理、图层与路径缓存同步上调，文字大缓存宽高设为 1536 与 768，'
              '与 720×1280 屏幕匹配，减少滚动列表与切换页面时的纹理重建。'
              'zram 压缩算法切换为 lz4，在压缩率与 CPU 开销之间取平衡。')

doc.add_paragraph('3.5　守护机制', style='Heading 2')
add_body(doc, '部分系统服务会在运行期回写调频器与内存参数。模块在 service.sh 执行完毕后保留一个后台子进程，'
              '每 30 秒比对一次目标值，仅在实测值与目标值不一致时重写并记录日志，'
              '避免无意义的持续写入。这层守护是参数能够长期稳住的原因。')

# --- 4 ---
doc.add_paragraph('4　实测验证', style='Heading 1')

doc.add_paragraph('4.1　重启自恢复', style='Heading 2')
add_body(doc, '重启后读取模块日志，post-fs-data 与 service 两个阶段均执行完成；'
              '8 核调频器为 schedutil，内存与 IO 参数、dalvik 与 HWUI 属性、zram 算法全部与目标值一致，'
              '无需人工干预。为验证守护机制，人工将 8 核改回 performance，'
              '40 秒内被自动纠正回 schedutil。')

doc.add_paragraph('4.2　频率驻留与温度', style='Heading 2')
add_body(doc, '以 cpu4（大核簇）与 cpu0（小核簇）的驻留时间统计做 60 秒增量采样，结果见表4。')
add_caption(doc, '表4　频率驻留与温度')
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
add_body(doc, '播放音乐时大核 76% 时间在 1.056 GHz、16.5% 时间冲至 2.4 GHz，说明升频按需发生而非长期锁高。'
              'SoC 温度空载由 28.6 ℃ 降至 24.3–25.5 ℃，同负载播放时为 30.2 ℃。')

doc.add_paragraph('4.3　内存回收与 zram', style='Heading 2')
add_body(doc, 'zram 与回收相关读数见表5。')
add_caption(doc, '表5　内存回收与 zram')
make_table(doc, ['指标', '优化前', '优化后'], [
    ['zram 压缩比', '未记录', '3.06 : 1'],
    ['zram 占用（原始 → 压缩）', '—', '1 090 310 144 B → 355 823 456 B'],
    ['直接回收页数（pgsteal_direct）', '未记录', '8 124 页（约 31 MB）'],
    ['kswapd0 CPU 占用峰值', '72.7%', '19.3%'],
], [5.6, 5.2, 5.2],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.CENTER])
add_body(doc, 'zram 实测压缩比 3.06:1，1.09 GB 原始数据压缩后只占 356 MB，'
              '等于在不占用物理内存的前提下多出约 730 MB 可用空间。', before=8)
add_body(doc, '更能说明问题的是直接回收量：pgsteal_direct 累计仅 8 124 页（约 31 MB），'
              '意味着绝大部分回收由后台完成，分配路径上很少被阻塞。'
              'kswapd0 的 CPU 占用峰值由 72.7% 回落至 19.3%，与水位参数调整的方向一致。')

doc.add_paragraph('4.4　音频链路', style='Heading 2')
add_body(doc, '调优最需要防的副作用是升频不及时导致音频欠载。'
              '为此以海贝音乐接耳机播放 40 秒，读取音频混音层的欠载计数与延迟参数，结果见表6。')
add_caption(doc, '表6　音频链路实测')
make_table(doc, ['指标', '播放前', '播放 40 秒后'], [
    ['underruns（欠载次数）', '1', '1'],
    ['mixPeriod（混音周期）', '—', '1.00 ms'],
    ['latency（输出延迟）', '—', '15.00 ms'],
], [5.6, 5.2, 5.2],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.CENTER])
add_body(doc, '欠载计数播放前后均为 1，无新增；混音周期 1.00 ms 与输出延迟 15.00 ms 均在正常范围。'
              '这组数据是 schedutil 方案可以保留的前提——降频没有换来音频断流。', before=8)

# --- 5 ---
doc.add_paragraph('5　未实施项及原因', style='Heading 1')
add_body(doc, '以下项目经评估后未实施，一并说明原因，便于后续按需取舍。')
add_body(doc, 'Google 组件与第三方音乐应用：诊断中内存占用居前，但属日常使用依赖。'
              '按既定约束不做冻结、限制后台或卸载处理。')
add_body(doc, '动画缩放：保持 1.0。缩短动画时长可以带来“更快”的观感，但会破坏界面过渡的完整性，已明确否决。')
add_body(doc, '/data 挂载参数：当前为 discard，即删除即同步 TRIM。'
              '改为 nodiscard 配合定期 fstrim 可以削掉删除大文件时的写入尖峰，'
              '但会改变闪存回收节奏，收益与风险都不突出，留作可选项。')
add_body(doc, '大核最低频率：由 1.056 GHz 抬到 1.344 GHz 可让切歌、开图更跟手，代价是待机功耗上升，本次未实施。')

# --- 6 ---
doc.add_paragraph('6　回滚与后续升级', style='Heading 1')

doc.add_paragraph('6.1　回滚', style='Heading 2')
add_body(doc, '在 Magisk 中移除 m500_perf_tweaks 模块并重启，所有参数即恢复系统默认，'
              '不需要刷写任何镜像。这是模块方案相对整包改造的主要优势。')
add_body(doc, '若需回到未 root 状态，用 9008 模式（关机后按住“上一曲”与“下一曲”同时插入数据线）'
              '配合高通刷写工具刷回官方 init_boot 镜像。参数须指定 --memory-type=EMMC，'
              '目标分区为 init_boot_b，起始扇区 2333720，长度 16384 扇区。')

doc.add_paragraph('6.2　OTA 升级', style='Heading 2')
add_body(doc, '安装官方更新前，先在 Magisk 中执行“卸载 Magisk”并选择“还原原厂镜像”，再执行系统升级；'
              '升级完成后需用 Magisk 修补新固件的 init_boot，经 9008 刷入，然后重装本模块。'
              '整个流程约十分钟，其中 9008 刷写约占一半时间。'
              '若跳过还原镜像这一步直接升级，OTA 校验会失败。')

# --- 附录 ---
doc.add_paragraph('附录A　关键文件与校验信息', style='Heading 1')
add_body(doc, '本次调优涉及的关键文件及其校验值见表A.1，文件均保存在本地工程目录的备份文件夹内。')
add_caption(doc, '表A.1　关键文件与校验信息')
make_table(doc, ['文件', '用途', '大小 / SHA-256'], [
    ['init_boot_1.41G_20260826_STOCK.img', '官方原厂 init_boot，回滚用', '8 388 608 B\n5D4252D8…A23E115667'],
    ['magisk_patched_init_boot_31100.img', 'Magisk 31.1 修补产物，已刷入 B 槽', '8 388 608 B\n142758a3…9ea793bfb0'],
    ['M500_perf_tweaks_v2.0.zip', '本次生效的调优模块', '3 117 B'],
], [6.0, 5.0, 5.0],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '校验值仅保留首末片段用于人工比对，完整值随文件一并保存在同一目录。'
              '模块日志位于设备 /data/local/tmp/m500_tweaks.log，'
              '可用 su 权限读取以确认参数落地情况。', before=8)

# ===== 更新域 =====
settings = doc.settings.element
uf = OxmlElement('w:updateFields')
uf.set(qn('w:val'), 'true')
settings.append(uf)

doc.save(OUT)
print('saved:', OUT)
print('size:', os.path.getsize(OUT))
