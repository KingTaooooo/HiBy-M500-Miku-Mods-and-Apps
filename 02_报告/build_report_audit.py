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
OUT = os.path.join(WORK, 'HiBy M500_MIKU_4G优化总账与收敛判据.docx')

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


def make_table(doc, headers, rows, widths, aligns, font_size=9.5):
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


def add_plain(doc, text, before=0):
    p = doc.add_paragraph(text)
    p.style = doc.styles['Normal']
    p.paragraph_format.first_line_indent = Pt(0)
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
set_run_font(tp.add_run('星海贝 M500 优化总账与收敛判据'), CN_HEAD, 18, True)

sp = doc.add_paragraph()
sp.alignment = WD_ALIGN_PARAGRAPH.CENTER
sp.paragraph_format.first_line_indent = Pt(0)
sp.paragraph_format.space_after = Pt(12)
sp.paragraph_format.line_spacing = 1.5
set_run_font(sp.add_run('一次扫全、标明代价、到线封版'), CN_BODY, 12)

for _ in range(4):
    p = doc.add_paragraph()
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.line_spacing = 1.5
    set_run_font(p.add_run(''), CN_BODY, 12)

for line in ('设备型号：M500_MIKU_4G', '系统版本：Android 14（UKQ1.241213.001）',
             '取证时间：2026 年 12 月 30 日 17:00', '报告版本：V1.3'):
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
doc.add_paragraph('1　这份总账怎么用', style='Heading 1')

doc.add_paragraph('1.1　为什么改做法', style='Heading 2')
add_body(doc, '前面几轮优化都是发现一处、改一处：先做熄屏断网，再收紧 Doze 准入常量，'
              '最后把每 2 秒读一次背光的轮询改成事件驱动。每一次在当时的证据范围内都成立，'
              '但每问一句“还能不能再优化”，又能在别处挖出新的收益点。问题不在做得不对，'
              '在于顺序反了——先动手修显眼的那一处，没有先把整台机器扫一遍。')
add_body(doc, '这份文档把顺序倒过来：先按面取证，把还能动的地方一次列清，逐项标出现状、'
              '能做到什么、要付什么代价，再按优先级推进。清单之外的问题不再零散处理，'
              '清单之内做完就复测结案线，到线封版。')

doc.add_paragraph('1.2　取数条件与它的限制', style='Heading 2')
add_body(doc, '取证时间为 2026 年 12 月 30 日 16:50 至 17:05，设备开机 1 小时 27 分，'
              '屏幕熄灭、未充电，WiFi 已连接（SSID Wang，RSSI -41，5 GHz），adb 经无线连接。')
add_body(doc, '这一条对后文影响很大。熄屏断网模块把“ADB 连着”当作不断网的前置条件——'
              '断网会让无线调试直接掉线，这是必要的保护，不是缺陷。代价是：只要调试连着，'
              '模块整段不生效，WiFi 全程开着，挂起与唤醒统计里 WiFi 相关项必然偏高。'
              '因此第 2 章的挂起频率、唤醒次数只反映“连着调试时的状态”，'
              '不能代表整夜熄屏待机。真实待机数值要另取一次断开调试后的整夜数据，方法见第 6 章。')

doc.add_paragraph('1.3　三条结案线', style='Heading 2')
add_body(doc, '判断“这块做完了没有”，不用主观感觉，用三条可测的线。任一项达标即封版，'
              '不再反复追问同一块还能不能优化；未达标就继续做，并只做清单内的事。', before=6)
add_caption(doc, '表1　三条结案线与判据')
make_table(doc, ['维度', '结案线', '复测方式'], [
    ['待机', '熄屏静置 ≥6 小时，掉电 ≤1.5 %/h；挂起成功率 ≥90 %；断网态 WiFi 类唤醒 ≤50 次/h', 'batterystats 掉电步长 + suspend_stats 增量，见 6.1、6.2'],
    ['内存', 'MemAvailable ≥1.5 GB；launcher3 PSS ≤140 MB；swap 占用 ≤500 MB', 'dumpsys meminfo 总表，见 6.3'],
    ['调度', 'governor 保持 schedutil；动画缩放保持 1.0；不强改屏幕刷新与亮度', '读 sysfs 与 settings，见 6.4'],
], [2.2, 8.4, 5.2], [WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])

# --- 2 ---
doc.add_paragraph('2　现状快照', style='Heading 1')
add_body(doc, '本章全部为现场读回值，命令与原始输出可逐项复核。凡推断性判断均单独标注。')

doc.add_paragraph('2.1　挂起与唤醒', style='Heading 2')
add_body(doc, '本次开机 1 小时 27 分内，系统发起 5021 次挂起尝试，成功 4073 次、失败 948 次，'
              '成功率 81.1 %，折合每小时 3463 次尝试。这个频率远高于改前记录的每小时 274 次，'
              '原因是无线调试连着、WiFi 未断开，每次挂起后随即被 WiFi 中断拉回，'
              '形成“挂起—唤醒—再挂起”的快速空转。')
add_body(doc, '失败项集中在冻结阶段，占失败总数的 72.6 %。另有两类与 WiFi 子系统直接相关：'
              '挂起末段回调失败，设备名 c800000.qcom,icnss，返回 -11。')
add_caption(doc, '表2　挂起失败构成与唤醒原因（2026-12-30 17:00，开机 1h27m）')
make_table(doc, ['项目', '次数', '说明'], [
    ['挂起成功', '4073', '成功率 81.1 %（改前同一指标为 16 %）'],
    ['挂起失败', '948', '折 653 次/h'],
    ['　其中：freeze 阶段', '688', '占失败 72.6 %，有进程无法被冻结'],
    ['　其中：suspend_noirq', '133', '末段设备回调失败，多为 WiFi 子系统'],
    ['　其中：suspend', '123', '设备准备阶段失败'],
    ['　其中：suspend_late', '4', '—'],
    ['唤醒原因 WLAN_CE_2', '4977', 'WiFi 连接引擎中断，累计 36 分 13 秒'],
    ['唤醒原因 smp2p-sleepstate', '968', '累计 27 分 40 秒'],
    ['唤醒原因 qcom_rx_wakelock', '759 + 319', 'WiFi 收包唤醒锁，两段合计 14 分 54 秒'],
    ['icnss 回调返回 -11', '207', 'WiFi 驱动在挂起回调里返回“忙”'],
    ['alarmtimer 返回 -16', '83', '闹钟定时器在挂起回调里返回“忙”'],
], [5.6, 2.6, 7.6], [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '表2 的 WiFi 三项合计占唤醒原因的绝对多数，但如 1.2 所述，这是调试连着导致的，'
              '不代表熄屏断网生效后的状态。去掉 WiFi 后真正剩下的唤醒源是 smp2p-sleepstate 与 alarmtimer，'
              '前者是骁龙平台的电源状态同步通道，后者指向高频定时器，这一条在 2.2 单独查。', before=6)

doc.add_paragraph('2.2　冻结中止的真正机制（本次补证）', style='Heading 2')
add_body(doc, '上一版清单把 freeze 阶段 688 次失败当成“有进程无法被冻结”，需要定位并处理。'
              '直接读内核日志，这个判断被推翻：失败不是冻结超时，'
              '而是冻结流程还在进行时，已经有待处理的唤醒事件，内核直接中止整轮挂起。'
              '这台机器的内核本身就会把中止原因打进日志，不需要另开调试开关'
              '（sys/power 下也没有 pm_debug_messages 这个节点）。'
              '日志里对应的两行是“Freezing of tasks aborted after 0.015 seconds”和随后一行'
              '“Abort: Pending Wakeup Sources: event3”。十五毫秒就中止，离 20 秒的冻结超时差得很远，'
              '说明不存在“冻不住”的进程。')
add_body(doc, '逐轮记录显示，中止前先出现的待处理源有定时器、WiFi 收包唤醒锁和触摸输入事件三类。'
              '其中定时器出现最频繁，几乎每一轮挂起都在它上面中止：'
              '“PM: Pending Wakeup Sources: [timerfd]”。WiFi 一侧对应 qcom_rx_wakelock，'
              '触摸输入对应 event3，后者只在人为操作时出现。')
add_body(doc, '定时器的持有者已逐个列出，全部是系统组件：surfaceflinger、health-service、'
              'traced 与 traced_probes、gnss-aidl-service、zn-daemon、xtra-daemon、'
              'qcc-vendor、vendor.dpmd、system_server、servicemanager、hwservicemanager。'
              '没有一个是第三方应用或本机自制模块。这些定时器周期在百毫秒量级，'
              '用于合成、健康监测、系统追踪与定位星历更新，属于系统正常行为，不提供关闭入口。')
add_body(doc, '据此把这一项改判：冻结中止没有可处理的对象，它是短周期系统定时器与 WiFi 收包'
              '让挂起窗口变短的必然结果。能动的只有 WiFi 那一路，而那一路由熄屏断网模块负责，'
              '调试连着时不生效（见 1.2）。')
add_caption(doc, '表3　静置与操作两种状态下的挂起频率对照（122 秒采样）')
make_table(doc, ['状态', '挂起成功', '挂起失败', '折合次数', '判读'], [
    ['静置（不操作设备）', '26 次 / 122 秒', '6 次', '约 768 次/h', '瞬时成功率 81 %，每 4.7 秒一轮往返'],
    ['操作（持续 adb 交互）', '约 380 次 / 7 分钟', '77 次', '约 3250 次/h', '触摸与调试事件把窗口切得更碎'],
    ['参照：努比亚 Z80 Ultra', '—', '—', '约 21 次/h', '无 WiFi 收包、无高频定时器抢占'],
], [4.2, 3.2, 2.4, 2.8, 4.2],
    [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.CENTER,
     WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '静置态 768 次/h 仍高于参照机三倍以上，差距不在挂起成功率（静置时失败很少），'
              '而在每轮挂起只能维持不到 5 秒。这是 WiFi 未断状态下的常态，'
              '断网生效后的真实数值需另取，方法见 6.2 的说明。', before=6)

doc.add_paragraph('2.3　耗电构成', style='Heading 2')
add_body(doc, '系统自带的耗电估算覆盖本次 2 小时 35 分的采样窗口，总估算 341 mAh，'
              '实际区间 279 至 403 mAh。分项见表4。')
add_caption(doc, '表4　耗电估算分项（batterystats，2h35m）')
make_table(doc, ['分项', '估算耗电', '时长', '判读'], [
    ['屏幕', '48.3 mAh', '亮屏 9 分 32 秒', '最大单项，由使用强度决定'],
    ['CPU', '16.6 mAh', '—', '含 root 进程 59 分钟 CPU 时间'],
    ['待机底噪', '5.49 mAh', '2 小时 35 分', '折 2.1 mA，深睡本身有效'],
    ['移动数据射频', '5.42 mAh', '13 秒', '时长短而耗电高，提示弱信号'],
    ['唤醒锁', '2.02 mAh', '41 分 49 秒', '当前持有数为 0，为历史累计'],
    ['WiFi', '1.65 mAh', '21 分 14 秒', '调试连着，未断网'],
    ['蓝牙', '1.19 mAh', '3 分 28 秒', '—'],
], [3.6, 2.8, 4.0, 5.4], [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '关键判读：熄屏底噪只有 5.49 mAh / 2.6 h，折 2.1 mA。这说明 Doze 与挂起链路本身是有效的，'
              '待机功耗的大头不在“睡不睡”，而在“醒来多久、醒得多频”。'
              '屏幕一项 48.3 mAh 是最大单项，这属于使用强度，不在优化范围。', before=6)

doc.add_paragraph('2.4　内存', style='Heading 2')
add_body(doc, '总内存 3.74 GB，可用 1.95 GB，空闲仅 161 MB，缓存 1.8 GB；'
              'swap 容量 2 GB，已用 690 MB，换页系数 swappiness 为 160（AOSP 默认 100）。'
              '按进程排序的 PSS 前十二名见表4。')
add_caption(doc, '表5　进程 PSS 排名（前十二，单位 MB）')
make_table(doc, ['进程', 'PSS', '判读'], [
    ['system（system_server）', '228', '系统核心，不可动'],
    ['com.android.launcher3', '133', '含桌宠浮层，v2.2 优化后为 137.9，本次 133 属同一水平'],
    ['com.android.systemui', '132', '其中 Java 29、Native 22、Code 25，偏高'],
    ['com.google.android.inputmethod.latin', '98', 'Gboard 输入法，单项偏大'],
    ['li.songe.gkd', '77', '跳广告工具主进程'],
    ['com.android.settings', '60', '常驻异常，由 BugReportContentProvider 等持有'],
    ['li.songe.gkd:priv-server', '58', '同一工具的第二个进程'],
    ['com.topjohnwu.magisk:root', '53', 'Magisk 常驻'],
    ['com.hiby.music', '52', '播放器常驻，为直通与快速起播'],
    ['vectord', '51', 'Xposed 框架守护'],
    ['shizuku_server', '47', 'Shizuku 服务'],
    ['surfaceflinger', '47', '显示合成，不可动'],
], [6.4, 2.0, 7.4], [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT])
add_body(doc, '可用内存 1.95 GB、swap 已用 690 MB，说明系统在靠压缩换页维持余量。'
              '真正能靠取舍省下来的是 Gboard 98 MB 与 GKD 两进程 135 MB，其余为系统与框架常驻。', before=6)

doc.add_paragraph('2.5　调度、网络与后台策略', style='Heading 2')
add_caption(doc, '表6　关键设置现值')
make_table(doc, ['项目', '现值', '判读'], [
    ['调频器（小核/大核）', 'schedutil / schedutil', '已是省电与响应的折中，不建议改'],
    ['小核频率范围', '691 MHz – 1.9 GHz', '硬件支持 300 MHz 起，下限被抬高了'],
    ['大核频率范围', '1.056 – 2.4 GHz', '—'],
    ['Doze 准入常量', 'inactive_to、sensing_to、locating_to、idle_after_inactive_to 均 15 s；idle_to 1 h；max_idle_to 6 h；light_max_idle_to 30 m', '已按努比亚口径对齐，无进一步空间'],
    ['当前 Doze 状态', 'mState=IDLE', '已进深睡'],
    ['移动数据始终开启', '0', 'v4.6 已置 0'],
    ['WiFi 扫描始终可用', '1', '熄屏仍允许后台扫描，可优化'],
    ['自动熄屏时长', '30 秒', '已很激进'],
    ['屏幕亮度', '255', '接近上限'],
    ['当前唤醒锁', '0 个', '干净'],
    ['Doze 白名单中的第三方', 'gkd、Scene（omarea.vtools）、OverWall', '三者熄屏不受 Doze 约束，可优化'],
    ['后台待机分桶', 'launcher3、hiby.music、gkd 均为 5（受限）', '系统已收紧，无需再动'],
], [4.0, 7.4, 4.4], [WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT])

# --- 3 ---
doc.add_paragraph('3　可优化项清单', style='Heading 1')
add_body(doc, '清单共十四项，按面分三组。优先级判据：高为收益明确且代价可控，可先做；'
              '中为收益明确但有实际取舍，需你确认；低为收益小或须 A/B 验证，放到最后或不做。'
              '截至本版，T1 已实施并回读确认；T4、T6、T7 与定位分档四项已查清结案（无处理对象或样本不足）；T2 与 M2 经确认暂不处理。剩余项全部为需你取舍或只能 A/B 的项。')

doc.add_paragraph('3.1　待机与网络面', style='Heading 2')
add_caption(doc, '表7　待机与网络面可优化项')
make_table(doc, ['编号', '项目', '现状', '可做到', '代价与风险', '优先级'], [
    ['T1', 'WiFi 扫描常开', '已实施：置 0 并回读确认（改前为 1）', '—', '基于 WiFi 的定位变粗；热点与网络自动切换变慢', '已完成'],
    ['T2', 'GKD 在 Doze 白名单', 'gkd 与 priv-server 共 135 MB，熄屏不受 Doze 约束', '移出白名单', '熄屏时不跳广告，实际无人使用', '高'],
    ['T3', 'Scene 与 OverWall 在白名单', '同样不受 Doze 约束', '按用途逐项移除', 'Scene 的熄屏自动化、VPN 保活会受限', '中'],
    ['T4', '冻结阶段失败 688 次', '已查明：不存在冻不住的进程，是 pending wakeup 在冻结完成前中止（15 ms 即 abort）', '无处理对象；只能压 WiFi 那一路，由断网模块负责', '系统定时器无关闭入口', '已结案'],
    ['T5', '无线调试与断网互斥', 'ADB 连着时模块跳过断网，WiFi 整段不关', '维持现状，改用“调试时不测待机”规避', '调机期间待机数值必然偏差', '说明项'],
    ['T6', 'alarmtimer 挂起失败 83 次', '已查清：闹钟榜无高频项（最高 TIME_TICK 55 次、Doze deep 21 次）', '无处理对象，非高频闹钟所致', '挂起时机与在途闹钟相撞，无法消除', '已结案'],
    ['T7', '移动数据射频偏高', '实测 LTE level 4、RSRP -98，数据连接未建立，样本仅 13 秒', '样本不足，不成立为优化项', '需长时间弱网样本才能判断', '已结案'],
], [1.2, 3.0, 4.4, 3.4, 3.4, 1.2],
    [WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT,
     WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER], 9)
add_body(doc, 'T1 已落地：wifi_scan_always_enabled 由 1 置 0，回读确认为 0。'
              '这一项堵住的是熄屏后由系统后台发起的扫描，日常手动扫描、主动连网、'
              '主动定位都不受影响；受影响的只有依赖后台扫描的粗定位与热点自动切换。')
add_body(doc, 'T4 已结案，但结论与立项时相反：冻结中止没有可处理的进程，它是系统短定时器与'
              'WiFi 收包让挂起窗口变短的结果，详见 2.2。继续在进程层面找原因只会空转。')
add_body(doc, 'T2 经确认暂不处理：GKD 保持白名单原状，这一项从清单移到“按你的决定不动”一类，'
              '以后不再当作待办提起。')

doc.add_paragraph('3.2　内存面', style='Heading 2')
add_caption(doc, '表8　内存面可优化项')
make_table(doc, ['编号', '项目', '现状', '可做到', '代价与风险', '优先级'], [
    ['M1', 'Gboard 输入法', '常驻 98 MB', '换轻量输入法，可省 60 至 80 MB', '输入习惯改变，词库需迁移', '中'],
    ['M2', 'GKD 两个进程', '主进程 77 MB + priv-server 58 MB', '只在需要时启用，或关掉常驻服务', '广告拦截能力下降', '中'],
    ['M3', 'systemui 偏高', '132 MB，其中 Code 段 25 MB', '排查图标包、无障碍等附加模块', '需逐项二分', '低'],
    ['M4', 'Settings 常驻', '60 MB，由 BugReportContentProvider 等持有', '限制该 provider 常驻', '影响错误报告导出', '低'],
    ['M5', 'swap 换页偏激进', '已用 690 MB / 2 GB，swappiness 160', '降到 100', '可能增加直接回收压力，需实测', '低'],
    ['M6', '桌宠帧目标', '480，27 张 904 kB 帧块，PSS 133 MB', '降到 360 可再省约 10 MB', '桌宠边缘略糊', '低'],
], [1.2, 3.0, 4.4, 3.6, 3.2, 1.2],
    [WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT,
     WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER], 9)
add_body(doc, '这一组的共同点是：能省的都来自“要不要保留某个功能的常驻”，而不是技术手段。'
              'M6 已按你的决定不做——桌宠放大与否、糊不糊，你已明确保持原样。'
              'M1 与 M2 能省下 200 MB 上下，但一个改输入习惯、一个削弱跳广告，'
              '属于取舍而非优化，等你定。', before=6)

doc.add_paragraph('3.3　调度与显示面', style='Heading 2')
add_caption(doc, '表9　调度与显示面可优化项')
make_table(doc, ['编号', '项目', '现状', '可做到', '代价与风险', '优先级'], [
    ['P1', '小核频率下限', '691 MHz，硬件支持 300 MHz 起', '空闲时允许下探 300 MHz', '唤醒响应略慢，可能出现调度抖动', '低'],
    ['P2', '屏幕亮度', '255，接近上限', '自动亮度或设上限', '强光下可视性下降', '低'],
    ['P3', '调频器', 'schedutil', '不动', '—', '已到上限'],
], [1.2, 3.0, 4.4, 3.6, 3.2, 1.2],
    [WD_ALIGN_PARAGRAPH.CENTER, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT,
     WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.LEFT, WD_ALIGN_PARAGRAPH.CENTER], 9)

# --- 4 ---
doc.add_paragraph('4　已到上限、不再动的项', style='Heading 1')
add_body(doc, '下列各项已经做过或已经处在合理位置，列出来是为了以后不再重复评估。')
add_body(doc, 'Doze 准入常量：inactive_to、sensing_to、locating_to、idle_after_inactive_to 均为 15 秒，'
              'idle_to 1 小时，max_idle_to 6 小时，与努比亚口径一致；light_idle_increase_linearly 是 Android 15 之后的键，'
              '本机为 Android 14，改不了。这块没有进一步空间。')
add_body(doc, '移动数据始终开启：已置 0，熄屏后多余的蜂窝保活通道被拆掉，只剩 IMS，通话与短信不受影响。')
add_body(doc, '唤醒锁：当前持有数为 0，没有可清理的对象。')
add_body(doc, '熄屏断网：v5.0 事件驱动后，熄屏一夜的 CPU 唤醒从约 1.4 万次降到几十次，'
              '仅剩断网态 10 秒一次的探测与 60 秒一次的对账，已不能再压。')
add_body(doc, '后台待机分桶：launcher3、播放器、GKD 均为受限档（值 5），系统侧已经收紧。')
add_body(doc, '桌宠尺寸与放大：系统侧没有设置项，尺寸在桌面 APK 内写死为 200 dp × 150 dp，'
              '可改但要连带提高帧分辨率并牺牲内存，你已决定不做。')
add_body(doc, '定位分档：出厂定位模式为高精度（location_mode 值为 3）。曾评估把它改成“仅设备”'
              '再省一路扫描，实测不成立。一是该键在 AOSP 源码里已标注废弃，注释明确写着不要依赖它的值'
              '与内容变更通知，定位开关的正规接口是 LocationManager 的启用状态；'
              '二是 Android 9 起设置里的三档模式已被移除，只剩一个总开关，不存在“只留 GPS”这一档；'
              '三是本次实测置为 2 后，定位服务里网络定位提供者仍为启用状态，写入没有实际效果，已回滚为 3。'
              '四是即便在旧版 Android 上，网络辅助定位也是按请求触发，熄屏没有应用请求定位时并不扫描，'
              '与 2.5 所述的后台扫描常开不是同一条路。结论：这项没有可做的空间，'
              '真要省电只剩关闭定位总开关一条，代价是所有定位相关功能失效，不作为默认建议。')

# --- 5 ---
doc.add_paragraph('5　推进顺序', style='Heading 1')
add_body(doc, '第一批原定三项。执行结果：T1 已实施并回读确认；T4 结案，无处理对象；'
              'T2 经你决定不动，从待办中移除。也就是说第一批在本次已经走完，'
              '剩下能做的就是第二批的取舍项与第三批的 A/B 项。')
add_body(doc, '第二批是需要你决定取舍的三项：M1 输入法、M2 GKD 常驻、T3 Scene 与 OverWall 白名单。'
              '这三项动的是日常功能，不替你做决定。')
add_body(doc, '第三批是需要 A/B 才能定论的三项：P1 小核下限、M5 换页系数、M6 桌宠帧目标（已否决，保留在表里备查）。'
              'A/B 的判据用第 1 章的三条结案线，不用主观感受。')
add_body(doc, '每批做完都复测一次，达标即封版，不再对同一块反复追问。清单外若发现新证据，'
              '先进这份清单再排期，不再就地问一句改一处。')

# --- 6 ---
doc.add_paragraph('6　复核方法', style='Heading 1')
add_body(doc, '下列命令在电脑端执行即可，全部为只读，不改设备状态。'
              '注意：复核待机必须在断开无线调试之后进行，否则模块不断网，数据不成立。')

doc.add_paragraph('6.1　挂起成功率与失败构成', style='Heading 2')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell su -c "cat /sys/power/suspend_stats/success; cat /sys/power/suspend_stats/fail"')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell su -c "for f in failed_freeze failed_prepare failed_suspend failed_suspend_late failed_suspend_noirq failed_resume last_failed_dev last_failed_errno last_failed_step; do printf \'%s=\' $f; cat /sys/power/suspend_stats/$f; done"')
add_body(doc, '成功率等于成功数除以成功与失败之和；结案线为不低于 90 %。'
              '失败构成里若 freeze 仍占多数，说明 T4 没解决。', before=6)

doc.add_paragraph('6.2　唤醒原因与掉电步长', style='Heading 2')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell su -c "dumpsys batterystats | sed -n \'/All wakeup reasons/,/^ *$/p\'"')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell su -c "dumpsys batterystats | grep -A24 \'Discharge step durations\'"')
add_body(doc, '掉电步长里每一行形如“+17m20s to 86”，取带 screen-off 标记的行，'
              '60 除以分钟数即为每小时掉电百分比。唤醒原因看断网态下 WiFi 类条目是否降到每小时 50 次以内。', before=6)

doc.add_paragraph('6.3　内存', style='Heading 2')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell dumpsys meminfo | sed -n \'/Total PSS by process/,/^$/p\' | head -20')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell su -c "cat /proc/meminfo | grep -E \'MemAvailable|SwapFree\'"')

doc.add_paragraph('6.4　设置项与白名单', style='Heading 2')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell su -c "dumpsys deviceidle whitelist | grep -v -E \'com.android.|com.qualcomm\'"')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell "settings get global wifi_scan_always_enabled; settings get global mobile_data_always_on"')
add_plain(doc, 'adb -s 192.168.110.228:5555 shell "cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor; cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_min_freq"')

doc.save(OUT)
print('saved')
