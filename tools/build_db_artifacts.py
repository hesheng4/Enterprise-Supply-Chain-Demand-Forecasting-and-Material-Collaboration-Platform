# -*- coding: utf-8 -*-
"""
微服务版数据库交付物生成脚本（V2）
数据源：tools/db_spec.py（18 张业务/审计表 + 每个微服务库独立的 mq_outbox / mq_consume_log = 26 张物理表）
输出：
  database/schema.sql                     —— 一键建 4 个 database 与全部 26 张物理表（同库 FK 建物理外键，跨库建逻辑索引）
  database/schema-db_*.sql                —— 4 个单库独立 SQL（PowerDesigner 按微服务分别导入最清晰）
  database/er-diagram.drawio              —— Draw.io 原生表格 ER 图（4 个微服务边界框，实线=物理外键，橙色虚线=跨服务逻辑引用）
  database/er-diagram.svg / E-R图预览.html
  docs/04-数据库设计.md
并自动完成全部静态结构、外键、索引、坐标不重叠与 XML 引用合法性校验。
"""
import os
import html
import xml.etree.ElementTree as ET

from db_spec import SERVICES, BUSINESS_TABLES, get_all_tables

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..'))
DB_DIR = os.path.join(ROOT, 'database')
DOCS_DIR = os.path.join(ROOT, 'docs')
os.makedirs(DB_DIR, exist_ok=True)
os.makedirs(DOCS_DIR, exist_ok=True)

TABLES = get_all_tables()
BIZ_TMAP = {t['name']: t for t in BUSINESS_TABLES}


def nid(full_key):
    return full_key.replace('.', '__')


def target_db_name(fk_str):
    return SERVICES[BIZ_TMAP[fk_str.split('.')[0]]['service']]['database']


def target_table_key(fk_str):
    tt, _ = fk_str.split('.')
    return target_db_name(fk_str) + '.' + tt


def is_physical_fk(t, c):
    if not c['fk']:
        return False
    return target_db_name(c['fk']) == t['database']


def physical_fk_count(skey=None):
    return sum(1 for t in TABLES if (skey is None or t['service'] == skey)
               for c in t['cols'] if c['fk'] and is_physical_fk(t, c))


def logical_fk_extra_indexes(t):
    existing_first_cols = set()
    used_names = set()
    for cols, name, _ in t['uniques'] + t['indexes']:
        existing_first_cols.add(cols[0])
        used_names.add(name)
    result = []
    for c in t['cols']:
        if c['fk'] and not is_physical_fk(t, c):
            col = c['name']
            if col in existing_first_cols:
                continue
            iname = ('idx_lfk_' + t['name'][:10] + '_' + col)[:60]
            base = iname
            n = 1
            while iname in used_names:
                iname = (base[:55] + f'_{n}')
                n += 1
            used_names.add(iname)
            existing_first_cols.add(col)
            tt, tc = c['fk'].split('.')
            tdb = target_db_name(c['fk'])
            result.append(((col,), iname, f"跨服务逻辑外键索引：指向 {tdb}.{tt}.{tc}（跨库不建物理外键，必须建索引保证关联与查询效率）"))
    return result


def all_indexes(t):
    return list(t['indexes']) + logical_fk_extra_indexes(t)


def validate():
    assert len(TABLES) == 26, f'物理表数量应为 26，实际 {len(TABLES)}'
    assert len(BUSINESS_TABLES) == 18
    assert len({t['full_key'] for t in TABLES}) == 26
    for t in TABLES:
        cnames = [c['name'] for c in t['cols']]
        assert len(cnames) == len(set(cnames))
        assert len([c for c in t['cols'] if c['pk']]) == 1
        for c in t['cols']:
            if c['fk']:
                tt, tc = c['fk'].split('.')
                assert tt in BIZ_TMAP
                tcol = next((x for x in BIZ_TMAP[tt]['cols'] if x['name'] == tc), None)
                assert tcol is not None
                assert tcol['type'].split('(')[0] == c['type'].split('(')[0]
        names_seen = set()
        for cols, name, _ in t['uniques'] + all_indexes(t):
            assert name not in names_seen, f"表 {t['full_key']} 索引名重复: {name}"
            names_seen.add(name)
            for cn in cols:
                assert cn in cnames


def topo_sort_db_tables(db_tables):
    tmap = {t['name']: t for t in db_tables}
    visited, order = {}, []

    def visit(name, stack):
        if visited.get(name) == 2:
            return
        if visited.get(name) == 1:
            raise RuntimeError('同库外键循环依赖: ' + ' -> '.join(stack + [name]))
        visited[name] = 1
        for c in tmap[name]['cols']:
            if c['fk']:
                tt = c['fk'].split('.')[0]
                if tt in tmap and tt != name:
                    visit(tt, stack + [name])
        visited[name] = 2
        order.append(name)

    for t in db_tables:
        visit(t['name'], [])
    return [tmap[n] for n in order]


def col_ddl(c):
    parts = [f"`{c['name']}` {c['type']}"]
    if c['pk']:
        parts.append('NOT NULL')
        if c['extra']:
            parts.append(c['extra'])
    else:
        parts.append('NOT NULL' if c['nn'] else 'DEFAULT NULL')
        if c['default'] is not None:
            parts.append(f"DEFAULT {c['default']}")
        if c['extra']:
            parts.append(c['extra'])
    parts.append(f"COMMENT '{c['comment'].replace(chr(39), chr(39)*2)}'")
    return '  ' + ' '.join(parts)


def create_table_sql(t):
    body = [col_ddl(c) for c in t['cols']]
    pk_col = next(c['name'] for c in t['cols'] if c['pk'])
    body.append(f"  PRIMARY KEY (`{pk_col}`)")
    emitted = set()
    for cols, cname, _ in t['uniques']:
        key = tuple(cols)
        if key in emitted:
            continue
        emitted.add(key)
        body.append(f"  UNIQUE KEY `{cname}` ({', '.join('`'+x+'`' for x in cols)})")
    for c in t['cols']:
        if c['unique'] and not c['pk'] and (c['name'],) not in emitted:
            emitted.add((c['name'],))
            body.append(f"  UNIQUE KEY `uk_{t['name']}_{c['name']}` (`{c['name']}`)")
    for cols, iname, _ in all_indexes(t):
        body.append(f"  KEY `{iname}` ({', '.join('`'+x+'`' for x in cols)})")
    for c in t['cols']:
        if c['fk'] and is_physical_fk(t, c):
            tt, tc = c['fk'].split('.')
            fk_name = f"fk_{t['name']}_{c['name']}"
            body.append(f"  CONSTRAINT `{fk_name}` FOREIGN KEY (`{c['name']}`) REFERENCES `{tt}` (`{tc}`)")
    tcomment = f"[{t['database']}] {t['cn']} — {t['purpose']}".replace("'", "''")[:200]
    return f"CREATE TABLE IF NOT EXISTS `{t['name']}` (\n" + ',\n'.join(body) + f"\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='{tcomment}';"


def db_schema_sql(skey):
    s = SERVICES[skey]
    db = s['database']
    ts = topo_sort_db_tables([t for t in TABLES if t['service'] == skey])
    lines = [
        '-- =====================================================================',
        f"-- {s['title']}（{s['service_name']}，端口 {s['port']}）专属数据库：{db}",
        f"-- 共 {len(ts)} 张物理表（含本服务独立的 mq_outbox 与 mq_consume_log）",
        '-- 可单独在 MySQL 8 执行，也可作为 PowerDesigner Reverse Engineer 的单服务脚本导入',
        '-- =====================================================================',
        f"CREATE DATABASE IF NOT EXISTS `{db}` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;",
        f"USE `{db}`;",
        '',
        'SET NAMES utf8mb4;',
        'SET FOREIGN_KEY_CHECKS = 0;',
        '',
    ]
    for idx, t in enumerate(ts, 1):
        lines.append(f"-- [{skey} {idx}/{len(ts)}] {t['cn']}（{t['name']}）")
        for c in t['cols']:
            if c['fk'] and not is_physical_fk(t, c):
                tt, tc = c['fk'].split('.')
                lines.append(f"--   跨服务逻辑外键（不建物理 FK）：`{t['name']}`.`{c['name']}` -> `{target_db_name(c['fk'])}`.`{tt}`.`{tc}`")
        lines.append(create_table_sql(t))
        lines.append('')
    lines.append('SET FOREIGN_KEY_CHECKS = 1;')
    lines.append('')
    return '\n'.join(lines)


def generate_sql():
    all_lines = [
        '-- =====================================================================',
        '-- 企业供应链需求预测与物料协同平台 · Spring Cloud 微服务版 MySQL 8 一键建库建表脚本',
        f'-- 自动生成自 tools/db_spec.py（4 个独立数据库，共 {len(TABLES)} 张物理表，对应 20 种表结构）',
        '-- 分库原则：18 张业务与审计表各自归属唯一微服务库；mq_outbox / mq_consume_log 每库各一份。',
        f'-- 外键原则：同库外键保留物理 FOREIGN KEY（{physical_fk_count()} 条）；跨服务引用为逻辑外键（32 - {physical_fk_count()} = {32 - physical_fk_count()} 条），仅建普通索引。',
        '-- =====================================================================',
        '',
    ]
    for skey in SERVICES:
        all_lines.append(db_schema_sql(skey))
    all_lines += [
        '-- =====================================================================',
        '-- 微服务数据库账号最小权限隔离建议（写进论文安全章节的加分项！）',
        "-- CREATE USER IF NOT EXISTS 'svc_system'@'%' IDENTIFIED BY 'SvcSystem@123';",
        "-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_system`.* TO 'svc_system'@'%';",
        "-- CREATE USER IF NOT EXISTS 'svc_demand'@'%' IDENTIFIED BY 'SvcDemand@123';",
        "-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_demand`.* TO 'svc_demand'@'%';",
        "-- CREATE USER IF NOT EXISTS 'svc_procurement'@'%' IDENTIFIED BY 'SvcProc@123';",
        "-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_procurement`.* TO 'svc_procurement'@'%';",
        "-- CREATE USER IF NOT EXISTS 'svc_inventory'@'%' IDENTIFIED BY 'SvcInv@123';",
        "-- GRANT SELECT, INSERT, UPDATE, DELETE ON `db_inventory`.* TO 'svc_inventory'@'%';",
        '-- =====================================================================',
        '',
    ]
    with open(os.path.join(DB_DIR, 'schema.sql'), 'w', encoding='utf-8') as f:
        f.write('\n'.join(all_lines))
    for skey in SERVICES:
        with open(os.path.join(DB_DIR, f'schema-{SERVICES[skey]["database"]}.sql'), 'w', encoding='utf-8') as f:
            f.write(db_schema_sql(skey))
    print('Generated schema.sql (4 databases) and 4 single-database SQL files for PowerDesigner.')


# ---------------- ER 布局 ----------------
COL_W = 334
ROW_H = 24
HEAD_H = 34
BOT_PAD = 6
INNER_X_GAP = 104
INNER_V_GAP = 34
PAD_X = 22
PAD_TOP = 62
PAD_BOT = 24
BOX_GAP_X = 150
BOX_GAP_Y = 130
LEFT_X = 44
TOP_Y = 120

CONTAINER_COLS = {
    'system': [
        ['supplier', 'sys_user', 'operation_log', 'mq_outbox'],
        ['material', 'export_audit_log', 'mq_consume_log'],
    ],
    'demand': [
        ['demand_apply', 'demand_item', 'mq_outbox'],
        ['review_record', 'forecast_record', 'mq_consume_log'],
    ],
    'procurement': [
        ['purchase_order', 'po_item', 'delivery_note', 'delivery_item'],
        ['po_negotiation', 'receipt_record', 'mq_outbox', 'mq_consume_log'],
    ],
    'inventory': [
        ['stock_balance', 'stock_txn', 'mq_outbox'],
        ['alert_event', 'mq_consume_log'],
    ],
}


def table_height(t):
    return HEAD_H + len(t['cols']) * ROW_H + BOT_PAD


def by_name_in_service(skey, tname):
    for t in TABLES:
        if t['service'] == skey and t['name'] == tname:
            return t
    raise KeyError(f'未找到服务 {skey} 下的表 {tname}')


def compute_layout():
    cont_w = 2 * COL_W + INNER_X_GAP + 2 * PAD_X
    box_pos = {}
    row_heights = {}
    for skey, s in SERVICES.items():
        col_heights = []
        for names in CONTAINER_COLS[skey]:
            h = sum(table_height(by_name_in_service(skey, n)) for n in names) + INNER_V_GAP * (len(names) - 1)
            col_heights.append(h)
        cont_h = PAD_TOP + max(col_heights) + PAD_BOT
        box_pos[skey] = {'x': LEFT_X + s['grid_col'] * (cont_w + BOX_GAP_X), 'w': cont_w, 'h': cont_h, 'row': s['grid_row']}
        row_heights[s['grid_row']] = max(row_heights.get(s['grid_row'], 0), cont_h)

    y_row0 = TOP_Y
    y_row1 = y_row0 + row_heights[0] + BOX_GAP_Y
    for b in box_pos.values():
        b['y'] = y_row0 if b['row'] == 0 else y_row1

    W = int(LEFT_X + cont_w * 2 + BOX_GAP_X + 44)
    H = int(y_row1 + row_heights[1] + 50)

    pos = {}
    for skey, b in box_pos.items():
        for sub_col, names in enumerate(CONTAINER_COLS[skey]):
            x = b['x'] + PAD_X + sub_col * (COL_W + INNER_X_GAP)
            y_cursor = b['y'] + PAD_TOP
            for tname in names:
                t = by_name_in_service(skey, tname)
                h = table_height(t)
                pos[t['full_key']] = {'x': x, 'y': y_cursor, 'w': COL_W, 'h': h, 'service': skey, 'database': t['database'], 'full_key': t['full_key'], 'name': t['name']}
                y_cursor += h + INNER_V_GAP

    items = list(pos.items())
    for i in range(len(items)):
        n1, p1 = items[i]
        for j in range(i + 1, len(items)):
            n2, p2 = items[j]
            overlap = not (p1['x'] + p1['w'] <= p2['x'] or p2['x'] + p2['w'] <= p1['x'] or
                           p1['y'] + p1['h'] <= p2['y'] or p2['y'] + p2['h'] <= p1['y'])
            assert not overlap, f"ER 卡片重叠: {n1} 与 {n2}"
    for fk, p in pos.items():
        b = box_pos[p['service']]
        assert b['x'] < p['x'] and p['x'] + p['w'] < b['x'] + b['w']
        assert b['y'] + PAD_TOP - 2 <= p['y'] and p['y'] + p['h'] <= b['y'] + b['h'] - 10

    rmap = {}
    for t in TABLES:
        for idx, c in enumerate(t['cols']):
            rmap[(t['full_key'], c['name'])] = idx
    return pos, box_pos, rmap, W, H


def row_y_center(pos, rmap, full_key, cname):
    p = pos[full_key]
    ri = rmap[(full_key, cname)]
    return p['y'] + HEAD_H + ri * ROW_H + ROW_H / 2


def collect_edges():
    edges = []
    for t in TABLES:
        for c in t['cols']:
            if c['fk']:
                tt, tc = c['fk'].split('.')
                edges.append({
                    'src_key': target_table_key(c['fk']), 'src_col': tc,
                    'dst_key': t['full_key'], 'dst_col': c['name'],
                    'physical': is_physical_fk(t, c), 'nullable': not c['nn'], 'unique': bool(c['unique']),
                })
    assert len(edges) == 32
    return edges


def generate_drawio(pos, box_pos, rmap, W, H, edges):
    mx = [
        '<mxfile host="app.diagrams.net" modified="2026-12-26T05:00:00.000Z" agent="WorkBuddy" version="24.0.0" type="device">',
        '  <diagram name="微服务分库ER图" id="er-microservices">',
        f'    <mxGraphModel dx="1600" dy="1000" grid="1" gridSize="10" guides="1" tooltips="1" connect="1" arrows="1" fold="1" page="1" pageScale="1" pageWidth="{W}" pageHeight="{H}" math="0" shadow="0">',
        '      <root>',
        '        <mxCell id="0"/>',
        '        <mxCell id="1" parent="0"/>',
    ]
    title_val = (f'企业供应链需求预测与物料协同平台 · 微服务分库 E-R 图（4 个独立数据库，共 {len(TABLES)} 张物理表）&#10;'
                 f'深灰实线 = 同库物理外键 FK（数据库强制约束，共 {physical_fk_count()} 条）；橙色虚线 = 跨微服务逻辑引用 LFK（不建物理外键，共 {32-physical_fk_count()} 条）&#10;'
                 '每个彩色大框 = 一个独立微服务及其专属 MySQL database，其他微服务严禁直连其库表')
    mx.append(f'        <mxCell id="title_note" value="{html.escape(title_val, quote=True)}" style="rounded=1;whiteSpace=wrap;html=1;fillColor=#ffffff;strokeColor=#cbd5e1;align=left;spacingLeft=12;fontSize=13;fontStyle=1;verticalAlign=middle;" vertex="1" parent="1">')
    mx.append(f'          <mxGeometry x="{LEFT_X}" y="10" width="{W - LEFT_X - 44}" height="94" as="geometry"/>')
    mx.append('        </mxCell>')

    for skey, s in SERVICES.items():
        b = box_pos[skey]
        label = f"{s['title']}（{s['service_name']} · 端口 {s['port']}）  |  专属数据库：{s['database']}（本库 {sum(1 for t in TABLES if t['service']==skey)} 张物理表，其他服务禁止直连）"
        style = (f'rounded=1;whiteSpace=wrap;html=1;arcSize=2;fillColor={s["soft"]};strokeColor={s["color"]};strokeWidth=2;'
                 f'align=left;verticalAlign=top;spacingLeft=16;spacingTop=10;fontSize=14;fontStyle=1;fontColor={s["color"]};container=0;')
        mx.append(f'        <mxCell id="box_{skey}" value="{html.escape(label, quote=True)}" style="{style}" vertex="1" parent="1">')
        mx.append(f'          <mxGeometry x="{b["x"]}" y="{b["y"]}" width="{b["w"]}" height="{b["h"]}" as="geometry"/>')
        mx.append('        </mxCell>')

    for idx, e in enumerate(edges):
        src_id = f"row_{nid(e['src_key'])}_{e['src_col']}"
        dst_id = f"row_{nid(e['dst_key'])}_{e['dst_col']}"
        end_arrow = 'ERone' if e['unique'] else ('ERzeroToMany' if e['nullable'] else 'ERoneToMany')
        color, dash, sw = ('#475569', 'dashed=0;', '1.4') if e['physical'] else ('#ea580c', 'dashed=1;dashPattern=6 4;', '1.3')
        style = ('edgeStyle=orthogonalEdgeStyle;rounded=1;orthogonalLoop=1;jettySize=auto;html=1;'
                 f'startArrow=ERone;startFill=0;endArrow={end_arrow};endFill=0;strokeColor={color};strokeWidth={sw};{dash}'
                 'fontSize=10;fontColor=#334155;labelBackgroundColor=#ffffff;')
        mx.append(f'        <mxCell id="edge_{idx}" value="" style="{style}" edge="1" parent="1" source="{src_id}" target="{dst_id}">')
        mx.append('          <mxGeometry relative="1" as="geometry"/>')
        mx.append('        </mxCell>')

    for t in TABLES:
        p = pos[t['full_key']]
        s = SERVICES[p['service']]
        tid = f"tbl_{nid(t['full_key'])}"
        header_text = f"{t['name']}  ·  {t['cn'].split('（')[0][:7]}"
        mx.append(f'        <mxCell id="{tid}" value="{html.escape(header_text, quote=True)}" style="shape=table;startSize={HEAD_H};container=1;collapsible=0;childLayout=tableLayout;fixedRows=1;rowLines=1;fontStyle=1;align=center;fontSize=12;fontColor=#ffffff;fillColor={s["color"]};strokeColor={s["color"]};swimlaneFillColor=#ffffff;" vertex="1" parent="1">')
        mx.append(f'          <mxGeometry x="{p["x"]}" y="{p["y"]}" width="{p["w"]}" height="{p["h"]}" as="geometry"/>')
        mx.append('        </mxCell>')
        for ri, c in enumerate(t['cols']):
            rid = f"row_{nid(t['full_key'])}_{c['name']}"
            keys = []
            if c['pk']:
                keys.append('PK')
            if c['fk']:
                keys.append('FK' if is_physical_fk(t, c) else 'LFK')
            if c['unique'] and not c['pk']:
                keys.append('U')
            key_str = ','.join(keys)
            row_style = ('shape=tableRow;horizontal=0;startSize=0;swimlaneHead=0;swimlaneBody=0;'
                         f'fillColor={"#fff7ed" if "LFK" in key_str else ("#fffbeb" if key_str else "#ffffff")};collapsible=0;dropTarget=0;'
                         'points=[[0,0.5],[1,0.5]];portConstraint=eastwest;top=0;left=0;right=0;bottom=1;')
            mx.append(f'          <mxCell id="{rid}" value="" style="{row_style}" vertex="1" parent="{tid}">')
            mx.append(f'            <mxGeometry x="0" y="{HEAD_H + ri * ROW_H}" width="{COL_W}" height="{ROW_H}" as="geometry"/>')
            mx.append('          </mxCell>')

            key_color = '#c2410c' if 'LFK' in key_str else ('#b45309' if 'PK' in key_str else ('#2563eb' if 'FK' in key_str else '#475569'))
            key_cell_style = (f'shape=partialRectangle;connectable=0;fillColor=none;strokeColor=none;top=0;left=0;bottom=0;right=0;'
                              f'fontStyle=1;overflow=hidden;align=center;fontSize=9;fontColor={key_color};')
            mx.append(f'            <mxCell id="{rid}_k" value="{html.escape(key_str, quote=True)}" style="{key_cell_style}" vertex="1" parent="{rid}">')
            mx.append(f'              <mxGeometry width="46" height="{ROW_H}" as="geometry"/>')
            mx.append('            </mxCell>')

            short_comment = c['comment'].split('（')[0].split('(')[0].split('：')[0].split('【')[0][:8]
            label_html = f"<b>{html.escape(c['name'])}</b> <font color='#475569' style='font-size:10px'>{html.escape(c['type'].split('(')[0])}</font> <font color='#64748b' style='font-size:10px'>{html.escape(short_comment)}</font>"
            val_cell_style = (f'shape=partialRectangle;connectable=0;fillColor=none;strokeColor=none;top=0;left=0;bottom=0;right=0;'
                              f'align=left;spacingLeft=6;overflow=hidden;fontSize=11;html=1;fontColor=#0f172a;')
            fk_tip = f"  {'同库物理外键' if is_physical_fk(t, c) else '跨服务逻辑外键(不建物理FK)'} -> {target_db_name(c['fk'])}.{c['fk']}" if c['fk'] else ''
            tooltip = html.escape(f"{t['database']}.{t['name']}.{c['name']} ({c['type']}) — {c['comment']}{fk_tip}", quote=True)
            mx.append(f'            <mxCell id="{rid}_v" value="{html.escape(label_html, quote=True)}" tooltip="{tooltip}" style="{val_cell_style}" vertex="1" parent="{rid}">')
            mx.append(f'              <mxGeometry x="46" width="{COL_W - 46}" height="{ROW_H}" as="geometry"/>')
            mx.append('            </mxCell>')

    mx += ['      </root>', '    </mxGraphModel>', '  </diagram>', '</mxfile>']
    xml_text = '\n'.join(mx)
    root_el = ET.fromstring(xml_text)
    ids = {el.attrib['id'] for el in root_el.iter('mxCell') if 'id' in el.attrib}
    for el in root_el.iter('mxCell'):
        if el.attrib.get('edge') == '1':
            assert el.attrib['source'] in ids and el.attrib['target'] in ids
        if 'parent' in el.attrib:
            assert el.attrib['parent'] in ids or el.attrib['parent'] in ('0', '1')
    with open(os.path.join(DB_DIR, 'er-diagram.drawio'), 'w', encoding='utf-8') as f:
        f.write(xml_text)
    print('Generated & XML-validated: er-diagram.drawio')


def generate_svg(pos, box_pos, rmap, W, H, edges):
    phys_n = physical_fk_count()
    log_n = 32 - phys_n
    s = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" font-family="PingFang SC, Microsoft YaHei, Segoe UI, sans-serif">',
        f'  <rect x="0" y="0" width="{W}" height="{H}" fill="#f1f5f9"/>',
        '''  <defs>
    <marker id="m-dark-1" markerWidth="10" markerHeight="14" refX="3" refY="7" orient="auto" markerUnits="userSpaceOnUse"><path d="M3 2 L3 12" stroke="#475569" stroke-width="1.6"/></marker>
    <marker id="m-dark-n" markerWidth="12" markerHeight="14" refX="1" refY="7" orient="auto" markerUnits="userSpaceOnUse"><path d="M11 7 L1 1 M11 7 L1 7 M11 7 L1 13" fill="none" stroke="#475569" stroke-width="1.4"/></marker>
    <marker id="m-dark-0n" markerWidth="12" markerHeight="14" refX="1" refY="7" orient="auto" markerUnits="userSpaceOnUse"><path d="M11 7 L1 1 M11 7 L1 7 M11 7 L1 13 M-1 4 A3 3 0 0 0 -1 10" fill="none" stroke="#475569" stroke-width="1.2"/></marker>
    <marker id="m-org-n" markerWidth="12" markerHeight="14" refX="1" refY="7" orient="auto" markerUnits="userSpaceOnUse"><path d="M11 7 L1 1 M11 7 L1 7 M11 7 L1 13" fill="none" stroke="#ea580c" stroke-width="1.4"/></marker>
    <marker id="m-org-0n" markerWidth="12" markerHeight="14" refX="1" refY="7" orient="auto" markerUnits="userSpaceOnUse"><path d="M11 7 L1 1 M11 7 L1 7 M11 7 L1 13 M-1 4 A3 3 0 0 0 -1 10" fill="none" stroke="#ea580c" stroke-width="1.3"/></marker>
  </defs>''',
        f'<text x="{LEFT_X}" y="40" font-size="23" font-weight="700" fill="#0f172a">企业供应链需求预测与物料协同平台 · 微服务分库 E-R 关系图</text>',
        f'<line x1="{LEFT_X+2}" y1="66" x2="{LEFT_X+42}" y2="66" stroke="#475569" stroke-width="2"/>',
        f'<text x="{LEFT_X+50}" y="71" font-size="13" fill="#334155">同库物理外键（实线，{phys_n} 条，数据库强制约束）</text>',
        f'<line x1="{LEFT_X+360}" y1="66" x2="{LEFT_X+400}" y2="66" stroke="#ea580c" stroke-width="1.8" stroke-dasharray="6 4"/>',
        f'<text x="{LEFT_X+408}" y="71" font-size="13" fill="#c2410c">跨服务逻辑引用（橙色虚线，{log_n} 条，不建物理外键）</text>',
        f'<text x="{LEFT_X+790}" y="71" font-size="12.5" fill="#475569">PK=主键 ｜ FK=物理外键 ｜ LFK=逻辑外键 ｜ 4 个彩色大框 = 4 个独立微服务数据库</text>',
        f'<text x="{LEFT_X}" y="96" font-size="12.5" fill="#64748b">物理表共 26 张：18 张业务与审计表 + 4 个微服务库各自独立的 mq_outbox 与 mq_consume_log（共 8 张）。各微服务之间通过 OpenFeign 与 RocketMQ 交互，严禁直连他库。</text>',
    ]
    for skey, sc in SERVICES.items():
        b = box_pos[skey]
        s.append(f'  <rect x="{b["x"]}" y="{b["y"]}" width="{b["w"]}" height="{b["h"]}" rx="14" fill="{sc["soft"]}" stroke="{sc["color"]}" stroke-width="1.8"/>')
        s.append(f'  <text x="{b["x"]+18}" y="{b["y"]+27}" font-size="16" font-weight="700" fill="{sc["color"]}">{html.escape(sc["title"])}（{html.escape(sc["service_name"])}，端口 {sc["port"]}）</text>')
        cnt = sum(1 for t in TABLES if t['service'] == skey)
        s.append(f'  <text x="{b["x"]+18}" y="{b["y"]+48}" font-size="12.5" fill="#334155">专属数据库：{sc["database"]} ｜ 本库 {cnt} 张物理表（其他微服务禁止直连此库）</text>')

    for e in edges:
        ps, pt = pos[e['src_key']], pos[e['dst_key']]
        sy = row_y_center(pos, rmap, e['src_key'], e['src_col'])
        ty = row_y_center(pos, rmap, e['dst_key'], e['dst_col'])
        if abs(ps['x'] - pt['x']) < 2:
            sx, tx = ps['x'] + ps['w'], pt['x'] + pt['w']
            d = f"M {sx} {sy:.1f} C {sx+42} {sy:.1f}, {tx+42} {ty:.1f}, {tx} {ty:.1f}"
        elif ps['x'] + ps['w'] / 2 < pt['x'] + pt['w'] / 2:
            sx, tx = ps['x'] + ps['w'], pt['x']
            gap = max(24, abs(tx - sx) * 0.42)
            d = f"M {sx} {sy:.1f} C {sx+gap:.1f} {sy:.1f}, {tx-gap:.1f} {ty:.1f}, {tx} {ty:.1f}"
        else:
            sx, tx = ps['x'], pt['x'] + pt['w']
            gap = max(24, abs(tx - sx) * 0.42)
            d = f"M {sx} {sy:.1f} C {sx-gap:.1f} {sy:.1f}, {tx+gap:.1f} {ty:.1f}, {tx} {ty:.1f}"

        if e['physical']:
            color, dash, opacity = '#475569', '', '0.85'
            end_m = 'url(#m-dark-0n)' if e['nullable'] else ('url(#m-dark-1)' if e['unique'] else 'url(#m-dark-n)')
            sw = '1.4'
        else:
            color, dash, opacity = '#ea580c', ' stroke-dasharray="6 4"', '0.8'
            end_m = 'url(#m-org-0n)' if e['nullable'] else 'url(#m-org-n)'
            sw = '1.35'
        s.append(f'  <path d="{d}" fill="none" stroke="{color}" stroke-width="{sw}" opacity="{opacity}"{dash} marker-end="{end_m}"/>')
        s.append(f'  <circle cx="{sx:.1f}" cy="{sy:.1f}" r="2.6" fill="{color}" opacity="{opacity}"/>')

    for t in TABLES:
        p = pos[t['full_key']]
        sc = SERVICES[p['service']]
        x, y, w, h = p['x'], p['y'], p['w'], p['h']
        s.append(f'  <g id="card-{html.escape(nid(t["full_key"]))}">')
        s.append(f'    <rect x="{x}" y="{y}" width="{w}" height="{h}" rx="6" fill="#ffffff" stroke="{sc["color"]}" stroke-width="1.2"/>')
        s.append(f'    <path d="M {x} {y+6} A 6 6 0 0 1 {x+6} {y} L {x+w-6} {y} A 6 6 0 0 1 {x+w} {y+6} L {x+w} {y+HEAD_H} L {x} {y+HEAD_H} Z" fill="{sc["color"]}"/>')
        s.append(f'    <text x="{x + 10}" y="{y + 22}" font-size="12.5" font-weight="700" fill="#ffffff">{html.escape(t["name"])}</text>')
        cn_short = t['cn'].split('（')[0][:7]
        s.append(f'    <text x="{x + w - 10}" y="{y + 21}" font-size="11" fill="#f1f5f9" text-anchor="end">{html.escape(cn_short)}</text>')

        for ri, c in enumerate(t['cols']):
            ry = y + HEAD_H + ri * ROW_H
            is_lfk = bool(c['fk']) and not is_physical_fk(t, c)
            if is_lfk:
                s.append(f'    <rect x="{x+1}" y="{ry}" width="{w-2}" height="{ROW_H}" fill="#fff7ed"/>')
            elif c['pk']:
                s.append(f'    <rect x="{x+1}" y="{ry}" width="{w-2}" height="{ROW_H}" fill="#fffbeb"/>')
            elif ri % 2 == 1:
                s.append(f'    <rect x="{x+1}" y="{ry}" width="{w-2}" height="{ROW_H}" fill="#f8fafc"/>')
            s.append(f'    <line x1="{x}" y1="{ry}" x2="{x+w}" y2="{ry}" stroke="#f1f5f9" stroke-width="0.8"/>')
            if c['pk']:
                s.append(f'    <rect x="{x+6}" y="{ry+3.5}" width="28" height="17" rx="3" fill="#fde68a"/>')
                s.append(f'    <text x="{x+20}" y="{ry+15.5}" font-size="10" font-weight="700" fill="#92400e" text-anchor="middle">PK</text>')
            elif c['fk']:
                badge_bg, badge_fg = ('#ffedd5', '#c2410c') if is_lfk else ('#dbeafe', '#1d4ed8')
                badge_txt = 'LFK' if is_lfk else 'FK'
                s.append(f'    <rect x="{x+4}" y="{ry+3.5}" width="34" height="17" rx="3" fill="{badge_bg}"/>')
                s.append(f'    <text x="{x+21}" y="{ry+15.5}" font-size="9.5" font-weight="700" fill="{badge_fg}" text-anchor="middle">{badge_txt}</text>')
            elif c['unique']:
                s.append(f'    <text x="{x+19}" y="{ry+15.5}" font-size="9" font-weight="600" fill="#64748b" text-anchor="middle">UQ</text>')

            fw = 'bold' if c['pk'] else 'normal'
            s.append(f'    <text x="{x+44}" y="{ry+16}" font-size="11.5" font-weight="{fw}" fill="#0f172a">{html.escape(c["name"])}</text>')
            est_w = len(c['name']) * 6.7
            s.append(f'    <text x="{x+47+est_w:.1f}" y="{ry+16}" font-size="10" fill="#64748b">{html.escape(c["type"])}</text>')
        s.append('  </g>')

    s.append('</svg>')
    svg_text = '\n'.join(s)
    ET.fromstring(svg_text)
    with open(os.path.join(DB_DIR, 'er-diagram.svg'), 'w', encoding='utf-8') as f:
        f.write('<?xml version="1.0" encoding="UTF-8"?>\n' + svg_text)

    html_doc = f'''<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>微服务分库 E-R 图预览（4 个独立数据库）</title>
<style>
  body {{ margin:0; font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif; background:#f1f5f9; color:#0f172a; }}
  .bar {{ position:sticky; top:0; background:#fff; border-bottom:1px solid #cbd5e1; padding:10px 16px; display:flex; align-items:center; gap:8px; flex-wrap:wrap; z-index:10; }}
  .bar b {{ font-size:15px; margin-right:12px; }}
  .bar button {{ border:1px solid #cbd5e1; background:#fff; border-radius:6px; padding:5px 12px; cursor:pointer; font-size:13px; }}
  .bar button:hover {{ background:#eff6ff; border-color:#2563eb; }}
  .bar .tip {{ margin-left:auto; font-size:12px; color:#475569; }}
  #stage {{ height: calc(100vh - 54px); overflow:hidden; position:relative; cursor:grab; }}
  #stage:active {{ cursor:grabbing; }}
  #svgWrap {{ transform-origin: 0 0; width:{W}px; height:{H}px; background:#f1f5f9; box-shadow:0 4px 24px rgba(15,23,42,.12); }}
</style>
</head>
<body>
<div class="bar">
  <b>微服务分库 E-R 图查看器</b>
  <button onclick="zoom(1.2)">放大 +</button>
  <button onclick="zoom(0.83)">缩小 -</button>
  <button onclick="fit()">适应窗口</button>
  <button onclick="setZoom(1)">100% 原尺寸</button>
  <span class="tip">橙色虚线 = 跨微服务逻辑引用（不建物理外键）｜ 滚轮缩放 / 拖拽平移 ｜ 编辑用 Draw.io 打开 er-diagram.drawio</span>
</div>
<div id="stage"><div id="svgWrap">{svg_text}</div></div>
<script>
let scale = 1, tx = 0, ty = 0;
const stage = document.getElementById('stage');
const wrap = document.getElementById('svgWrap');
function apply() {{ wrap.style.transform = `translate(${{tx}}px, ${{ty}}px) scale(${{scale}})`; }}
function fit() {{
  const r = stage.getBoundingClientRect();
  scale = Math.min((r.width - 40) / {W}, (r.height - 40) / {H});
  tx = (r.width - {W} * scale) / 2;
  ty = (r.height - {H} * scale) / 2 + 6;
  apply();
}}
function zoom(f) {{ scale = Math.max(0.15, Math.min(3, scale * f)); apply(); }}
function setZoom(s) {{ scale = s; tx = 20; ty = 20; apply(); }}
stage.addEventListener('wheel', e => {{
  e.preventDefault();
  const r = stage.getBoundingClientRect();
  const mx = e.clientX - r.left, my = e.clientY - r.top;
  const old = scale;
  scale = Math.max(0.15, Math.min(3, scale * (e.deltaY < 0 ? 1.1 : 0.9)));
  tx = mx - (mx - tx) * (scale / old);
  ty = my - (my - ty) * (scale / old);
  apply();
}}, {{ passive:false }});
let dragging = false, sx = 0, sy = 0;
stage.addEventListener('mousedown', e => {{ dragging = true; sx = e.clientX - tx; sy = e.clientY - ty; }});
window.addEventListener('mousemove', e => {{ if(dragging) {{ tx = e.clientX - sx; ty = e.clientY - sy; apply(); }} }});
window.addEventListener('mouseup', () => {{ dragging = false; }});
fit();
</script>
</body>
</html>'''
    with open(os.path.join(DB_DIR, 'E-R图预览.html'), 'w', encoding='utf-8') as f:
        f.write(html_doc)
    print('Generated SVG & interactive HTML viewer. Canvas size:', W, 'x', H)


def flag_text(t, c):
    flags = []
    if c['pk']:
        flags.append('PK（主键）')
    if c['fk']:
        flags.append('FK（同库物理外键）' if is_physical_fk(t, c) else 'LFK（跨服务逻辑外键）')
    if c['unique'] and not c['pk']:
        flags.append('UNQ（唯一）')
    return '<br>'.join(flags) if flags else '—'


def generate_md():
    phys_n = physical_fk_count()
    log_n = 32 - phys_n
    md = [f'''# 04 · 数据库设计说明书（Spring Cloud 微服务分库版，含 E-R 图与建表 SQL）

> **版本说明（V2 · 适配已确认结论）**：因 Q1 确认强制 Spring Cloud 微服务，数据库从“单体共用 `supply_chain` 一库”升级为 **4 个微服务独立数据库（database）**。本文替代旧单体版数据库说明。
> **配套交付文件（都在 `database/` 目录下）**：
> - `schema.sql`：**一键执行脚本**，在 MySQL 8 中一次建好 `db_system`、`db_demand`、`db_procurement`、`db_inventory` **4 个独立数据库**及全部 **26 张物理表**（末尾附最小权限分库账号建议 SQL）。
> - `schema-db_system.sql`、`schema-db_demand.sql`、`schema-db_procurement.sql`、`schema-db_inventory.sql`：**4 个单库独立脚本**，方便 PowerDesigner 按微服务逐个导入生成 4 张干净的 PDM 图。
> - `er-diagram.drawio`：**Draw.io 原生可编辑 ER 图**（4 个微服务边界大框、26 个彩色表卡片、Crow's Foot 连线；物理外键实线、跨服务逻辑引用橙色虚线）。
> - `E-R图预览.html`（浏览器缩放/拖拽交互查看）、`er-diagram.svg`（矢量图可直插 Word）、`er-diagram-full.png`（高清位图，需用无头浏览器渲染 SVG 生成）。
> - 生成工具：`tools/db_spec.py`（唯一数据源）+ `tools/build_db_artifacts.py`（自动校验后一键生成）。

---

## 1. 微服务分库：新手必须先搞懂的 5 个问题

### 1.1 四个微服务各自有自己的“数据库”（Database per Service）
微服务不是“把 Java 类拆成 4 个工程，但 4 个工程连同一个库随便互相改表”——那叫“分布式单体”。
本设计在**同一个 MySQL 8 实例**（省电脑内存，不必开 4 个 MySQL 容器）中建立 **4 个独立的 database**：
- 每个微服务只配置、只能访问**自己的那个 database**（例如 `demand-service` 连 `db_demand`）。
- **进阶安全加分项**：给每个微服务建独立的 MySQL 账号（`svc_system`、`svc_demand`、`svc_procurement`、`svc_inventory`），**GRANT 只授权它自己那个 database**，从数据库账号权限层面杜绝 A 服务代码写错去改 B 服务表（授权 SQL 在 `schema.sql` 末尾注释里）。
- **其它微服务想看我的数据怎么办？** 调用我的 **OpenFeign 接口** 或者订阅我的 **RocketMQ 消息**，绝不允许 JDBC 直连我的库！

### 1.2 为什么 {phys_n} 条引用是物理外键（实线），{log_n} 条是逻辑外键 LFK（橙色虚线）？

| 类型 | 数量 | 在 SQL 中的处理 | 在 ER 图中的画线 | 为什么这样取舍 |
|---|---|---|---|---|
| **同库物理外键 FK** | **{phys_n} 条** | 正常写 `CONSTRAINT ... FOREIGN KEY REFERENCES ...`，数据库强制拦截孤儿数据 | 深灰实线 + 字段标 `FK` | 同库内（如订单主表与订单明细 `po_item.po_id`）建物理外键零网络成本，保护数据完整性且工具自动连线 |
| **跨服务逻辑外键 LFK** | **{log_n} 条** | **绝不写 `FOREIGN KEY`**！改为普通 `KEY` 索引（SQL 注释标明指向哪个库哪张表），应用层负责一致性 | 橙色虚线 + 字段标 `LFK`（浅橙底色行） | 物理外键会把两个独立微服务的表在数据库层绑死（一个服务写表被另一个服务的表加锁检查），违背微服务数据自治原则 |

- **新手例子**：`db_procurement` 库里的 `po_item.demand_item_id`（来源需求明细）指向 `db_demand` 库 `demand_item.id`。在数据库里它只是一个普通 `BIGINT` 字段加索引；下单时由 `procurement-service` 通过 **OpenFeign** 调 `demand-service` 验证明细已审批且可下单，再通过 RocketMQ 事件核销额度。
- **唯一额外说明**：`mq_outbox.biz_id` 是多态业务 ID（可能指向本库不同业务表），因此即使在同库也不建物理外键，仅用索引辅助排查。

### 1.3 为什么 `mq_outbox` 和 `mq_consume_log` 变成了 8 张物理表（每库各 2 张）？
1. 生产消息的 `procurement-service` 只能访问 `db_procurement` 库，所以“业务表 + 本库 `mq_outbox` 同事务写入”里的 `mq_outbox` **必须建在 `db_procurement` 库里**。
2. **消费消息的 `inventory-service` 必须把 `mq_consume_log` 建在自己的 `db_inventory` 库里**，且和消费者更新库存的 SQL 放在**同一个本地 `@Transactional` 事务**里提交。
   > **新手最容易踩的微服务幂等坑**：如果 `mq_consume_log` 放在另一个公共库里，先用事务 A 插消费记录成功，再用事务 B 加库存失败回滚——系统会误以为消息“已消费”，重投时被幂等表拦截，**库存永远少加一笔**！幂等表与业务表同库同事务提交，从根上杜绝此坑。

因此物理表总数为：**18 张业务与审计表 + 4 个微服务库 × 2 张消息表 = 26 张物理表（对应 20 种表结构定义）**。

### 1.4 各库表数量与边界一览

| 微服务（Nacos 服务名） | 端口 | 专属数据库 | 物理表数量 | 包含的数据表（英文表名） | 业务职责一句话 |
|---|---|---|---|---|---|
''']
    svc_desc = {
        'system': '管“人和物的基础档案”以及全系统操作审计与导出文件',
        'demand': '管“要买什么、批没批准”与预测结果留档',
        'procurement': '管“订单—确认—异议—发货 ASN—签收”完整强一致履约生命周期',
        'inventory': '管“仓库里还有多少货、出入库流水与缺料报警”',
    }
    for skey, s in SERVICES.items():
        ts = [t for t in TABLES if t['service'] == skey]
        names = '、'.join(f"`{t['name']}`" for t in ts)
        md.append(f"| `{s['service_name']}`（{s['title']}） | {s['port']} | `{s['database']}` | {len(ts)} | {names} | {svc_desc[skey]} |")

    md.append('''
**为什么这样切分服务（让强一致的数据尽量在同一个服务里）？**
- 把 `delivery_note`、`delivery_item`、`receipt_record`（发货与签收）和 `purchase_order`、`po_item`（采购订单）**放在同一个 `procurement-service` / `db_procurement`**：签收时要同时校验订单未发量、更新送货单已签数、更新订单已收数并判断是否完成——放在同一个库就能用一个本地 `@Transactional` 搞定，**防超发、防超收、订单进度强一致**全部不需要分布式事务！
- 而“签收后加库存”采用**异步入库**：`procurement-service` 提交签收事务时往**本库 `mq_outbox`** 写入一条入库事件，Relay 投递到 **RocketMQ**；`inventory-service` 消费后在 `db_inventory` 本地事务里加库存、写 `stock_txn` 流水和 `mq_consume_log`，靠 `stock_txn.idempotency_key` 唯一索引（`RCV_请求号_送货行ID`）确保**消息重投 10 次也只加一次库存**。
- 各服务的操作日志统一发 RocketMQ 消息（Topic `SC_AUDIT_LOG`），由 `system-service` 消费后写入 `db_system.operation_log`——**异步写日志不拖慢业务，日志写失败不回滚正常订单**。

### 1.5 机器学习预测表（`forecast_record`）的微调
为支持 Q3“必须上机器学习模型”，`forecast_record`（位于 `db_demand` 库）做了两处小升级：
- `model_name` 长度扩为 `VARCHAR(32)`，取值扩展为 `LIGHTGBM`（机器学习主模型）、`HOLT_WINTERS`（统计基线）、`SMA`、`WMA`（移动平均基线与降级兜底）。
- 新增 `wape DECIMAL(8,2)`（滚动回测 WAPE 百分比，比 MAPE 更不怕零需求月份）与 `model_version VARCHAR(40)`（模型训练版本号，如 `lgb_20261226_v1`，降级结果记为 `fallback`）。

---

## 2. 如何查看和导出 E-R 图（三种方式）

### 2.1 方式一：Draw.io 打开并编辑（交设计作业首选）
1. 打开 Draw.io 网页版（`https://app.diagrams.net`）或桌面版 Draw.io Desktop。
2. `File → Open From → Device...` 选择 `database/er-diagram.drawio`。
3. 图中 4 个淡色大框代表 4 个独立微服务边界，26 张表卡片均可自由拖动。`File → Export as → PDF / PNG` 导出高清图插入论文。

### 2.2 方式二：浏览器直接看交互大图
双击 `database/E-R图预览.html`（滚轮缩放、按住左键拖动平移），或直接看高清图片 `database/er-diagram-full.png`、矢量图 `database/er-diagram.svg`。

### 2.3 方式三：PowerDesigner 反向工程生成 PDM（学校指定 PD 时用）
''')
    for skey, s in SERVICES.items():
        md.append(f"- 画 `{s['service_name']}` 的 PDM：导入 `database/schema-{s['database']}.sql`（{sum(1 for t in TABLES if t['service']==skey)} 张表，其中 {physical_fk_count(skey)} 条同库物理外键）")
    md.append('''
**操作步骤**：
1. `File → New Model → Model types → Physical Data Model`，DBMS 选 **MySQL 8.0**，Model name 填 `PDM_System`（依此类推）。
2. `Database → Reverse Engineer Database...` → **Using script files** → Add Files 选对应的单库脚本 → 确定。
3. 表挤在一起就右键 `Edit → Auto Layout` 自动排版。
4. **跨服务逻辑外键（LFK）在 PD 里怎么画**：新建一个总览 PDM，把各 PDM 中的表以 **Shortcut（快捷引用）** 方式复制进来，用 **Reference** 箭头连接逻辑外键字段与目标表 `id`；双击该 Reference，在 `Properties` 中取消生成物理外键（仅保留逻辑参考虚线），这样导出 SQL 时不会生成跨库 `FOREIGN KEY`。

### 2.4 各库物理外键核对速查（脚本自动统计，合计 ''' + str(phys_n) + ''' 条）
''')
    for skey, s in SERVICES.items():
        plist = [f"`{t['name']}.{c['name']} → {c['fk']}`" for t in TABLES if t['service'] == skey for c in t['cols'] if c['fk'] and is_physical_fk(t, c)]
        md.append(f"- `{s['database']}`（**{len(plist)} 条**）：" + ('、'.join(plist) if plist else '无（外键全部跨服务指向他库主数据，均为逻辑外键）'))

    md.append(f'''

---

## 3. 全部 32 个引用关系清单（{phys_n} 物理 FK + {log_n} 逻辑 LFK）

| 子表（所在库） | 字段 | 指向父表（所在库） | 约束方式 | 基数 | 业务含义 |
|---|---|---|---|---|---|
''')
    for t in TABLES:
        for c in t['cols']:
            if c['fk']:
                tt, tc = c['fk'].split('.')
                phys = is_physical_fk(t, c)
                card = '1 : 1' if c['unique'] else ('1 : 0..N（可空）' if not c['nn'] else '1 : N')
                mode = '**同库物理外键 FK**' if phys else '**跨服务逻辑外键 LFK**（普通索引）'
                md.append(f"| `{t['name']}`（`{t['database']}`） | `{c['name']}` | `{tt}.{tc}`（`{target_db_name(c['fk'])}`） | {mode} | {card} | {c['comment'].split('【')[0].split('（')[0]} |")

    md.append('''
---

## 4. 完整数据字典（按 4 个微服务数据库分组，共 26 张物理表）

> 类型约定：`BIGINT` 大整数、`INT` 整数、`TINYINT` 0/1 开关、`VARCHAR(n)` 字符串、`CHAR(n)` 定长字符串、`DECIMAL(M,N)` 精确小数（钱和数量绝不用 FLOAT/DOUBLE）、`DATE` 日期、`DATETIME` 时间、`TEXT` 长文本。所有表均 InnoDB + `utf8mb4`。
''')

    for sec_idx, (skey, s) in enumerate(SERVICES.items(), 1):
        ts = topo_sort_db_tables([t for t in TABLES if t['service'] == skey])
        md.append(f"\n### 4.{sec_idx} 数据库 `{s['database']}` —— {s['service_name']}（{s['title']}，端口 {s['port']}）\n")
        for sub_idx, t in enumerate(ts, 1):
            md.append(f"#### 4.{sec_idx}.{sub_idx} `{t['name']}` —— {t['cn']}")
            md.append(f"- **所在数据库**：`{s['database']}`（仅 `{s['service_name']}` 可直连）")
            md.append(f"- **干什么用**：{t['purpose']}")
            md.append("")
            md.append("| 字段名 | 数据类型 | 键标识 | 可空 | 默认值 | 字段说明 | 引用目标 |")
            md.append("|---|---|---|---|---|---|---|")
            for c in t['cols']:
                nn = '否' if c['nn'] else '是'
                dv = f"`{c['default']}`" if c['default'] is not None else ('自增' if c['extra'] == 'AUTO_INCREMENT' else '—')
                fk_txt = f"`{target_db_name(c['fk'])}.{c['fk']}`" if c['fk'] else '—'
                md.append(f"| `{c['name']}` | `{c['type']}` | {flag_text(t, c)} | {nn} | {dv} | {c['comment']} | {fk_txt} |")
            md.append("")
            cons = []
            for cols, cname, reason in t['uniques']:
                cons.append(f"- **唯一约束 `{cname}`**（`{', '.join(cols)}`）：{reason}")
            for cols, iname, reason in all_indexes(t):
                cons.append(f"- **普通索引 `{iname}`**（`{', '.join(cols)}`）：{reason}")
            if cons:
                md.append("**约束与索引设计理由**：")
                md.append('\n'.join(cons))
                md.append("")
            md.append(f"**表级设计取舍说明**：{t['note']}\n")

    md.append('''
---

## 5. 状态与枚举字段速查

| 表名.字段名（所在库） | 允许取值 | 中文含义 |
|---|---|---|
| `sys_user.role`（`db_system`） | `PLANNER` / `BUYER` / `SUPPLIER` / `ADMIN` | 计划员 / 采购员 / 供应商 / 系统管理员 |
| `demand_apply.status`（`db_demand`） | `DRAFT` / `PENDING` / `APPROVED` / `REJECTED` / `ORDERED` / `CLOSED` | 草稿 / 待评审 / 已通过 / 已驳回 / 已转采购 / 已关闭 |
| `review_record.decision`（`db_demand`） | `APPROVED` / `REJECTED` | 评审通过 / 驳回 |
| `forecast_record.model_name`（`db_demand`） | `LIGHTGBM` / `HOLT_WINTERS` / `SMA` / `WMA` | 机器学习 LightGBM / 季节指数平滑 / 简单移动平均 / 加权移动平均（权重 1:2:3，兼作 ML 服务降级兜底） |
| `purchase_order.status`（`db_procurement`） | `PENDING_CONFIRM` / `CONFIRMED` / `DISPUTED` / `PART_RECEIVED` / `COMPLETED` / `CANCELLED` | 待确认 / 已确认 / 异议中 / 部分到货 / 已完成 / 已取消 |
| `po_negotiation.status`（`db_procurement`） | `PENDING` / `ACCEPTED` / `REJECTED` | 异议待处理 / 已接受改期 / 已拒绝改期 |
| `delivery_note.status`（`db_procurement`） | `SHIPPED` / `PART_RECEIVED` / `RECEIVED` | 在途 / 部分签收 / 全部签收 |
| `stock_txn.change_type`（`db_inventory`） | `IN` / `OUT` | 入库 / 出库 |
| `stock_txn.biz_type`（`db_inventory`） | `PO_RECEIPT` / `ISSUE_OUT` / `ADJUST` | 采购签收入库（MQ 异步入账） / 生产领料出库 / 盘点调整（预留） |
| `alert_event.alert_level`（`db_inventory`） | `HIGH` / `NORMAL` | 严重缺料 / 一般提醒 |
| `alert_event.status`（`db_inventory`） | `OPEN` / `PROCESSING` / `CLOSED` | 待处理 / 处置中 / 已关闭 |
| `alert_event.close_type`（`db_inventory`） | `AUTO` / `RESOLVED` / `IGNORE` | 自动补足关闭 / 人工处置关闭 / 人工忽略 |
| `export_audit_log.status`（`db_system`） | `PENDING` / `READY` / `REJECTED` | 待管理员审批 / 可下载 / 已驳回 |
| `mq_outbox.status`（4 个库同名） | `NEW` / `SENT` / `FAIL` | 待投递 RocketMQ / 已投递 / 重试超限失败 |

---

## 6. 微服务下的核心 SQL（全部可在单个微服务本库执行，严禁跨库 JOIN！）

> **新手注意**：在单体时代我们常写 `material m JOIN stock_balance sb JOIN po_item pi` 的大 JOIN。微服务分库后，**不同微服务的表绝对禁止在 Mapper XML 里跨库 JOIN**（写 `db_procurement.po_item` 一旦启用最小权限账号立刻报错，也破坏服务自治）！跨服务拼数据一律在 **Java Service 层调用其他服务的 OpenFeign 接口后组装 VO**。

```sql
-- 【示例1】库存台账“Java 组装代替跨库 JOIN”（分两步本库 SQL 完成）
-- (1) inventory-service 在 db_inventory 本库查现有库存：
SELECT material_id, on_hand_qty, version, updated_at
FROM stock_balance
WHERE material_id IN (#{materialIds});
-- (2) procurement-service 在 db_procurement 本库算各物料在途采购量（纯本库 JOIN，合法！）：
SELECT pi.material_id, SUM(pi.quantity - pi.received_qty) AS in_transit_qty
FROM po_item pi
INNER JOIN purchase_order po ON po.id = pi.po_id
WHERE po.status IN ('CONFIRMED', 'PART_RECEIVED')
  AND pi.material_id IN (#{materialIds})
GROUP BY pi.material_id;
-- (3) Java 层将两组结果按 material_id 合并，再通过 Feign 从 system-service 拿 materialName/safetyStock 拼成 InventoryVO。

-- 【示例2】inventory-service 消费 RocketMQ 采购入库事件（同一本地 @Transactional 事务内执行 a~c）
-- (a) 先插幂等占坑记录（若 (event_id, consumer_group) 已存在，抛 DuplicateKeyException，整个事务回滚并直接 ACK）
INSERT INTO mq_consume_log (event_id, consumer_group, biz_version) VALUES (#{eventId}, 'CG_INVENTORY_STOCK', #{bizVersion});
-- (b) 库存行“有则加、无则建”原子累加
INSERT INTO stock_balance (material_id, on_hand_qty, version) VALUES (#{materialId}, #{qty}, 1)
ON DUPLICATE KEY UPDATE on_hand_qty = on_hand_qty + #{qty}, version = version + 1;
-- (c) 写不可变库存流水（idempotency_key = 'RCV_' + requestId + '_' + deliveryItemId 有唯一索引兜底）
INSERT INTO stock_txn (txn_no, idempotency_key, material_id, change_type, quantity, after_qty, biz_type, biz_no, remark)
VALUES (#{txnNo}, #{idempotencyKey}, #{materialId}, 'IN', #{qty}, #{afterQty}, 'PO_RECEIPT', #{asnNo}, '采购签收MQ入库');

-- 【示例3】inventory-service 领料出库防负库存（条件 UPDATE 原子扣减，影响 0 行则抛 40910）
UPDATE stock_balance
SET on_hand_qty = on_hand_qty - #{quantity}, version = version + 1
WHERE material_id = #{materialId} AND on_hand_qty >= #{quantity};

-- 【示例4】供应商门户查本企业订单（procurement-service 在 db_procurement 本库执行，强制带 supplier_id）
SELECT id, po_no, supplier_id, expected_date, status, total_amount, version, created_at
FROM purchase_order
WHERE supplier_id = #{contextSupplierId}
  AND (#{status} IS NULL OR status = #{status})
ORDER BY id DESC
LIMIT #{offset}, #{pageSize};

-- 【示例5】inventory-service 提供预测历史消耗序列（暴露给 demand-service 的 Feign 内部接口调用，本库 SQL）
SELECT DATE_FORMAT(created_at, '%Y-%m') AS month_str, SUM(quantity) AS total_out_qty
FROM stock_txn
WHERE material_id = #{materialId}
  AND change_type = 'OUT'
  AND created_at >= DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 18 MONTH), '%Y-%m-01')
GROUP BY DATE_FORMAT(created_at, '%Y-%m')
ORDER BY month_str ASC;

-- 【示例6】db_inventory 本库账实一致性对账 SQL（S05 故障演练 / S06 备份恢复证明“库存零误差”）
SELECT sb.material_id, sb.on_hand_qty AS book_qty, t.txn_sum_qty
FROM stock_balance sb
LEFT JOIN (
  SELECT material_id, SUM(CASE WHEN change_type='IN' THEN quantity ELSE -quantity END) AS txn_sum_qty
  FROM stock_txn GROUP BY material_id
) t ON t.material_id = sb.material_id
WHERE sb.on_hand_qty <> COALESCE(t.txn_sum_qty, 0);

-- 【示例7】检查本服务 Outbox 是否有积压未投递消息（判断 RocketMQ Broker 是否宕机或 Relay 异常）
SELECT id, event_id, routing_key AS topic_and_tag, biz_type, biz_id, biz_version, retry_count, created_at
FROM mq_outbox
WHERE status = 'NEW'
ORDER BY id ASC LIMIT 50;
-- 约定：mq_outbox.routing_key 在 RocketMQ 方案中统一存 "TOPIC:TAG" 格式（如 "SC_STOCK_EVENT:inbound"），Relay 按冒号拆开发送。
''')

    with open(os.path.join(DOCS_DIR, '04-数据库设计.md'), 'w', encoding='utf-8') as f:
        f.write('\n'.join(md))
    print('Generated: docs/04-数据库设计.md')


def main():
    validate()
    generate_sql()
    pos, box_pos, rmap, W, H = compute_layout()
    edges = collect_edges()
    generate_drawio(pos, box_pos, rmap, W, H, edges)
    generate_svg(pos, box_pos, rmap, W, H, edges)
    generate_md()

    with open(os.path.join(DB_DIR, 'er-diagram.drawio'), 'r', encoding='utf-8') as f:
        draw_xml = f.read()
    tbl_count = draw_xml.count('shape=table;')
    edge_count = draw_xml.count('edge="1"')
    fk_sql_cnt = open(os.path.join(DB_DIR, 'schema.sql'), encoding='utf-8').read().count('FOREIGN KEY (')
    print(f'Check drawio: tables={tbl_count}, edges={edge_count}, physical_fk={physical_fk_count()}, schema FOREIGN KEY constraints={fk_sql_cnt}')
    assert tbl_count == 26 and edge_count == 32 and fk_sql_cnt == physical_fk_count()
    print('All microservice database artifacts validated successfully.')


if __name__ == '__main__':
    main()
