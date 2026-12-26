# -*- coding: utf-8 -*-
"""
企业供应链需求预测与物料协同平台 · 本地一键运行与运维工具（Windows 原生便携版）
===========================================================================
用法（在项目根目录执行）：
    python tools/local_runtime.py status     # 查看所有中间件/微服务/前端端口与 Nacos 实例状态（会同步 PID 文件）
    python tools/local_runtime.py start      # 一键启动全部未运行的组件（幂等：已在运行的端口自动跳过）并发布 Nacos 配置
    python tools/local_runtime.py stop       # 仅停止本项目受管组件（按专用端口 + 进程名精确匹配，绝不触碰 3306 上原有 MySQL80）

设计说明：
  - 用户原有 MySQL80 占用 3306 不动；本项目独立实例使用 D:/sc-runtime/mysql-data 监听 3307。
  - RocketMQ Broker 运行在 E:/sc-rocketmq-store（避免 D 盘磁盘水位超阈值触发 Broker CODE:14 拒绝写入），
    并显式开启 JDK 17+ 所需的 --add-opens（含 jdk.internal.ref，防止强杀恢复时 Cleaner.clean 反射失败）。
  - 所有日志输出到项目 .runtime/logs/ 目录；PID 文件保存在 .runtime/pids/ 目录。
"""
import os
import sys
import time
import socket
import subprocess
import urllib.request
import urllib.parse

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
LOG_DIR = os.path.join(ROOT, ".runtime", "logs")
PID_DIR = os.path.join(ROOT, ".runtime", "pids")
os.makedirs(LOG_DIR, exist_ok=True)
os.makedirs(PID_DIR, exist_ok=True)

JAVA_HOME = os.environ.get("SC_JAVA_HOME") or (
    r"D:\Java\IntelliJ IDEA 2025.2.5\jbr" if os.path.exists(r"D:\Java\IntelliJ IDEA 2025.2.5\jbr") else os.environ.get("JAVA_HOME", "")
)
JAVA_EXE = os.path.join(JAVA_HOME, "bin", "java.exe") if JAVA_HOME else "java"

MYSQL_HOME = os.environ.get("SC_MYSQL_HOME", r"C:\Program Files\MySQL\MySQL Server 8.0")
MYSQL_EXE = os.path.join(MYSQL_HOME, "bin", "mysql.exe")
MYSQLD_EXE = os.path.join(MYSQL_HOME, "bin", "mysqld.exe")
MYSQL_DATA = os.environ.get("SC_MYSQL_DATA", r"D:\sc-runtime\mysql-data")

NACOS_HOME = os.environ.get("SC_NACOS_HOME", os.path.join(ROOT, ".runtime", "nacos", "nacos"))
RMQ_HOME = os.environ.get("SC_RMQ_HOME", os.path.join(ROOT, ".runtime", "rocketmq-all-4.9.6-bin-release"))
RMQ_BROKER_CONF = os.environ.get("SC_RMQ_BROKER_CONF", r"D:\sc-runtime\broker.conf")

NODE_EXE = os.environ.get("SC_NODE_EXE", r"D:\Node.js\v24.21.0\node.exe" if os.path.exists(r"D:\Node.js\v24.21.0\node.exe") else "node")
ML_PYTHON = os.path.join(ROOT, "forecast-service", ".venv", "Scripts", "python.exe")

# (组件key, 展示名, 端口, 进程名关键字)
COMPONENTS = [
    ("mysql", "MySQL 8 (隔离库 3307)", 3307, "mysqld.exe"),
    ("nacos", "Nacos 2.3.2 注册/配置中心", 8848, "java.exe"),
    ("rmq-namesrv", "RocketMQ NameServer", 9876, "java.exe"),
    ("rmq-broker", "RocketMQ Broker", 10911, "java.exe"),
    ("ml-service", "Python ML 预测微服务 (FastAPI+LightGBM)", 8000, "python.exe"),
    ("system-service", "微服务 system-service", 8081, "java.exe"),
    ("demand-service", "微服务 demand-service", 8082, "java.exe"),
    ("procurement-service", "微服务 procurement-service", 8083, "java.exe"),
    ("inventory-service", "微服务 inventory-service", 8084, "java.exe"),
    ("gateway-service", "Spring Cloud Gateway", 8080, "java.exe"),
    ("frontend", "Vue3 前端 Vite Dev Server", 5173, "node.exe"),
]

DETACH_FLAGS = subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.DETACHED_PROCESS


def port_open(port, host="127.0.0.1"):
    s = socket.socket()
    s.settimeout(0.6)
    try:
        return s.connect_ex((host, port)) == 0
    finally:
        s.close()


def pid_on_port(port):
    out = subprocess.run(["netstat", "-ano"], capture_output=True, text=True, encoding="gbk", errors="ignore").stdout or ""
    suffix = f":{port}"
    for line in out.splitlines():
        parts = line.split()
        if len(parts) >= 5 and parts[1].endswith(suffix) and parts[3] == "LISTENING":
            return int(parts[4])
    return None


def image_name_of(pid):
    r = subprocess.run(["tasklist", "/FI", f"PID eq {pid}", "/FO", "CSV", "/NH"],
                       capture_output=True, text=True, encoding="gbk", errors="ignore")
    lines = (r.stdout or "").strip().splitlines()
    if lines and lines[0].startswith('"'):
        return lines[0].split('","')[0].strip('"').lower()
    return ""


def save_pid(key, pid):
    if pid:
        with open(os.path.join(PID_DIR, key + ".pid"), "w", encoding="utf-8") as f:
            f.write(str(pid))


def spawn_detached(key, args, cwd, env_extra=None):
    log_path = os.path.join(LOG_DIR, key + ".log")
    f = open(log_path, "ab")
    env = os.environ.copy()
    if env_extra:
        env.update(env_extra)
    proc = subprocess.Popen(args, cwd=cwd, stdin=subprocess.DEVNULL, stdout=f, stderr=subprocess.STDOUT,
                            creationflags=DETACH_FLAGS, close_fds=True, env=env)
    f.close()
    return proc


def wait_port(port, timeout=45):
    t0 = time.time()
    while time.time() - t0 < timeout:
        if port_open(port):
            time.sleep(2)
            pid = pid_on_port(port)
            return pid
        time.sleep(1)
    return None


def nacos_opener():
    return urllib.request.build_opener(urllib.request.ProxyHandler({}))


def publish_nacos_configs():
    cfg_dir = os.path.join(ROOT, "deploy", "nacos")
    op = nacos_opener()
    published = []
    for fn in sorted(os.listdir(cfg_dir)):
        if fn.endswith(".yaml") or fn.endswith(".yml"):
            content = open(os.path.join(cfg_dir, fn), encoding="utf-8").read()
            data = urllib.parse.urlencode({"dataId": fn, "group": "DEFAULT_GROUP", "content": content, "type": "yaml"}).encode("utf-8")
            req = urllib.request.Request("http://127.0.0.1:8848/nacos/v1/cs/configs", data=data, method="POST")
            resp = op.open(req, timeout=8).read().decode()
            if resp == "true":
                published.append(fn)
    return published


def ensure_mysql_databases():
    if not os.path.exists(MYSQL_EXE):
        return False
    schema = os.path.join(ROOT, "database", "schema.sql")
    if os.path.exists(schema):
        with open(schema, "rb") as f:
            subprocess.run([MYSQL_EXE, "-h127.0.0.1", "-P3307", "-uroot", "-proot123456", "--default-character-set=utf8mb4"],
                           stdin=f, capture_output=True, timeout=30)
        return True
    return False


def status_cmd():
    print("=" * 86)
    print("组件状态总览（只读检查，同时刷新 PID 映射文件）")
    print("=" * 86)
    all_ok = True
    for key, title, port, procname in COMPONENTS:
        up = port_open(port)
        pid = pid_on_port(port) if up else None
        img = image_name_of(pid) if pid else "-"
        if up and pid:
            save_pid(key, pid)
        all_ok = all_ok and up
        flag = "UP  " if up else "DOWN"
        print(f"  [{flag}] {title:<38} 端口 {port:<5} PID={str(pid or '-'):<7} 进程={img}")

    # Nacos 注册实例数
    if port_open(8848):
        try:
            u = "http://127.0.0.1:8848/nacos/v1/ns/catalog/services?pageNo=1&pageSize=50&groupName=DEFAULT_GROUP&namespaceId=public"
            import json
            d = json.loads(nacos_opener().open(u, timeout=4).read().decode())
            cnt = d.get("count", 0)
            names = [s.get("name") for s in d.get("serviceList", [])]
            print(f"\n  Nacos 注册中心：共 {cnt} 个服务 -> {names}")
        except Exception as e:
            print("  Nacos 服务列表查询失败：", e)

    print("\n访问入口：前端 http://127.0.0.1:5173/#/login ｜ 网关 http://127.0.0.1:8080/api ｜ Nacos 控制台 http://127.0.0.1:8848/nacos")
    print("演示账号（密码均 123456）：zhangwei/liufang(计划员) lina(采购员) supplierA/supplierB(供应商) admin(管理员)")
    return all_ok


def start_cmd():
    print(">>> [1/8] MySQL 隔离实例 (3307)")
    if not port_open(3307):
        if not os.path.exists(MYSQLD_EXE):
            raise SystemExit(f"找不到 mysqld.exe：{MYSQLD_EXE}")
        os.makedirs(MYSQL_DATA, exist_ok=True)
        spawn_detached("mysql", [MYSQLD_EXE, "--no-defaults", f"--basedir={MYSQL_HOME}", f"--datadir={MYSQL_DATA}",
                                 "--port=3307", "--character-set-server=utf8mb4", "--collation-server=utf8mb4_unicode_ci",
                                 "--default-time-zone=+08:00", "--server-id=1", "--log-bin=mysql-bin", "--mysqlx=0", "--console"],
                       cwd=ROOT)
        pid = wait_port(3307, timeout=45)
        save_pid("mysql", pid)
        print("    MySQL 3307 已启动，PID=", pid)
    else:
        print("    MySQL 3307 已在运行，跳过")
    ensure_mysql_databases()

    print(">>> [2/8] Nacos Standalone (8848/9848)")
    if not port_open(8848):
        startup_cmd = os.path.join(NACOS_HOME, "bin", "startup.cmd")
        env = os.environ.copy()
        env["JAVA_HOME"] = JAVA_HOME
        subprocess.Popen(["cmd", "/c", startup_cmd, "-m", "standalone"],
                         cwd=os.path.join(NACOS_HOME, "bin"), env=env,
                         stdout=open(os.path.join(LOG_DIR, "nacos-launcher.log"), "ab"),
                         stderr=subprocess.STDOUT, creationflags=DETACH_FLAGS)
        pid = wait_port(8848, timeout=60)
        save_pid("nacos", pid)
        print("    Nacos 8848 已启动，PID=", pid)
    else:
        print("    Nacos 8848 已在运行，跳过")
    try:
        pubs = publish_nacos_configs()
        print("    已同步发布 Nacos 配置：", ", ".join(pubs))
    except Exception as e:
        print("    [警告] Nacos 配置发布失败（可能 Nacos 仍在初始化）：", e)

    print(">>> [3/8] RocketMQ NameServer (9876) 与 Broker (10911)")
    if not port_open(9876):
        cp = f"{os.path.join(RMQ_HOME, 'conf')};{os.path.join(RMQ_HOME, 'lib', '*')}"
        ns_home = r"D:\sc-runtime\rocketmq-namesrv-home"
        spawn_detached("rmq-namesrv", [
            JAVA_EXE, "-server", "-Xms128m", "-Xmx256m", "-Xmn64m",
            "--add-opens=java.base/java.nio=ALL-UNNAMED", "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
            "--add-opens=java.base/java.lang=ALL-UNNAMED", f"-Duser.home={ns_home}", f"-Drocketmq.home.dir={RMQ_HOME}",
            f"-Dlogback.configurationFile={os.path.join(RMQ_HOME, 'conf', 'logback_namesrv.xml')}",
            "-cp", cp, "org.apache.rocketmq.namesrv.NamesrvStartup"], cwd=ROOT)
        save_pid("rmq-namesrv", wait_port(9876, timeout=40))
        print("    NameServer 9876 已启动")
    else:
        print("    NameServer 9876 已在运行，跳过")

    if not port_open(10911):
        cp = f"{os.path.join(RMQ_HOME, 'conf')};{os.path.join(RMQ_HOME, 'lib', '*')}"
        br_home = r"D:\sc-runtime\rocketmq-broker-home"
        spawn_detached("rmq-broker", [
            JAVA_EXE, "-server", "-Xms256m", "-Xmx512m", "-Xmn128m",
            "--add-opens=java.base/java.nio=ALL-UNNAMED", "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
            "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED", "--add-opens=java.base/java.lang=ALL-UNNAMED",
            "--add-opens=java.base/java.util=ALL-UNNAMED", f"-Duser.home={br_home}", f"-Drocketmq.home.dir={RMQ_HOME}",
            f"-Dlogback.configurationFile={os.path.join(RMQ_HOME, 'conf', 'logback_broker.xml')}",
            "-cp", cp, "org.apache.rocketmq.broker.BrokerStartup", "-c", RMQ_BROKER_CONF], cwd=r"D:\sc-runtime")
        save_pid("rmq-broker", wait_port(10911, timeout=50))
        print("    Broker 10911 已启动（含完整 --add-opens）")
    else:
        print("    Broker 10911 已在运行，跳过")

    print(">>> [4/8] Python ML 预测微服务 (8000)")
    if not port_open(8000):
        if os.path.exists(ML_PYTHON):
            spawn_detached("ml-service", [ML_PYTHON, "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", "8000"],
                           cwd=os.path.join(ROOT, "forecast-service"))
            save_pid("ml-service", wait_port(8000, timeout=30))
            print("    ML 服务 8000 已启动")
        else:
            print("    [提示] 未找到 forecast-service/.venv，请先按 README 创建虚拟环境安装依赖")
    else:
        print("    ML 8000 已在运行，跳过")

    print(">>> [5/8] 启动 4 个业务微服务 + Gateway (8080~8084)")
    jars = [
        ("system-service", 8081),
        ("demand-service", 8082),
        ("procurement-service", 8083),
        ("inventory-service", 8084),
        ("gateway-service", 8080),
    ]
    for key, port in jars:
        if not port_open(port):
            jar = os.path.join(ROOT, key, "target", key + ".jar")
            if not os.path.exists(jar):
                print(f"    [跳过] 未找到打包文件 {jar}，请先执行 mvn package")
                continue
            spawn_detached(key, [JAVA_EXE, "-Xms256m", "-Xmx512m", "-Djava.net.preferIPv4Stack=true", "-jar", jar], cwd=ROOT)
            print(f"    已拉起 {key} ({port})，等待启动完成...")
        else:
            print(f"    {key} ({port}) 已在运行，跳过")

    # 并发等待各服务端口起来并保存 PID
    for key, port in jars:
        if port_open(port):
            pid = pid_on_port(port)
            save_pid(key, pid)
        else:
            pid = wait_port(port, timeout=40)
            save_pid(key, pid)
            print(f"    {key} 端口 {port} 就绪状态：{'OK PID=' + str(pid) if pid else '超时，请查看日志 .runtime/logs/' + key + '.log'}")

    print(">>> [6/8] Vue3 前端 Vite Dev Server (5173)")
    if not port_open(5173):
        vite_js = os.path.join(ROOT, "frontend", "node_modules", "vite", "bin", "vite.js")
        if os.path.exists(vite_js):
            env_extra = {"NODE_OPTIONS": "--dns-result-order=ipv4first", "HTTP_PROXY": "", "HTTPS_PROXY": "",
                         "http_proxy": "", "https_proxy": ""}
            spawn_detached("frontend", [NODE_EXE, vite_js, "--host", "127.0.0.1", "--port", "5173", "--strictPort"],
                           cwd=os.path.join(ROOT, "frontend"), env_extra=env_extra)
            save_pid("frontend", wait_port(5173, timeout=30))
            print("    前端 5173 已启动")
        else:
            print("    [提示] 未找到 frontend/node_modules，请先运行 npm install")
    else:
        print("    前端 5173 已在运行，跳过")

    print(">>> [7/8] 再次确认 Nacos 配置一致（如有延迟重试）")
    try:
        publish_nacos_configs()
    except Exception:
        pass

    print(">>> [8/8] 汇总状态：")
    status_cmd()


def stop_cmd():
    print("将仅停止本项目专用端口对应的受管进程（绝不触碰 3306 的 MySQL80 等非本项目进程）：")
    stopped = []
    # 反向停止：先停前端与网关、业务服务，再停中间件
    for key, title, port, procname in reversed(COMPONENTS):
        pid = pid_on_port(port)
        if pid:
            img = image_name_of(pid)
            if img != procname.lower():
                print(f"  [保护跳过] {title} 端口 {port} 当前由非预期进程 {img}(PID={pid}) 占用，不停止")
                continue
            subprocess.run(["taskkill", "/F", "/PID", str(pid)], capture_output=True)
            stopped.append(f"{title} (PID={pid})")
            print(f"  已停止 {title} 端口 {port} PID={pid} ({img})")
            # 等待端口释放，避免下一个服务启动抢端口
            for _ in range(15):
                if not port_open(port):
                    break
                time.sleep(1)
    if not stopped:
        print("  当前没有本项目端口上的运行进程。")


if __name__ == "__main__":
    cmd = sys.argv[1].lower() if len(sys.argv) > 1 else "status"
    if cmd == "start":
        start_cmd()
    elif cmd == "stop":
        stop_cmd()
    elif cmd == "status":
        status_cmd()
    else:
        print(__doc__)
