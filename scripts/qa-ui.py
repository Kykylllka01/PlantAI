#!/usr/bin/env python3
"""Smoke-test an installed PlantAI Debug APK on an Android emulator.

From the repository root: python scripts/qa-ui.py --serial emulator-5554
Use --reset-qa-app to clear the isolated debug package.
Use --backend-check for an entirely host-side preflight (no ADB).
"""

import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import queue
import re
import shlex
import shutil
import subprocess
import sys
from threading import Thread
import time
from urllib.request import ProxyHandler, Request, build_opener
from uuid import uuid4
from xml.etree import ElementTree as ET


PACKAGE = "ru.plantai.mobile"
DEBUG_PACKAGE = f"{PACKAGE}.debug"
SPECIES = "Монстера деликатесная"
QUESTION = "Как понять, что пора поливать?"
ANSWER = "Дайте верхнему слою грунта просохнуть перед поливом."
SOURCE = "NC State Extension"
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
SERVER = Path(__file__).resolve().parents[1] / "server"
SERVER_CODE = """
import { once } from 'node:events';
import { createInterface } from 'node:readline';
import { loadConfig } from './src/config.mjs';
import { createServer } from './src/server.mjs';
let clock = Date.parse('2026-06-01T12:00:00Z');
const unexpected = async () => { throw new Error('External service forbidden in UI QA'); };
const server = await createServer({
  config: loadConfig({ PLANTAI_DEV_OTP: '1', PLANTAI_DB_PATH: ':memory:' }),
  now: () => clock, sendCode: unexpected, analyze: unexpected,
  advice: ({ species, question }) => {
    if (species.id !== 'monstera-deliciosa' || question !== 'Как понять, что пора поливать?') {
      throw new Error('Unexpected plant or question in UI QA');
    }
    return {
      status: 'answered',
      sections: [{ text: 'Дайте верхнему слою грунта просохнуть перед поливом.', citations: [1] }],
      sources: [{ number: 1, title: 'NC State Extension',
        url: 'https://plants.ces.ncsu.edu/plants/monstera-deliciosa/' }],
    };
  },
});
server.listen(0, '127.0.0.1');
await once(server, 'listening');
console.log('READY ' + server.address().port);
const commands = createInterface({ input: process.stdin });
commands.on('line', (line) => {
  clock += Number(line) * 86400000;
  console.log('CLOCK ' + new Date(clock).toISOString().slice(0, 10));
});
commands.on('close', () => server.close());
"""


class SmokeError(RuntimeError):
    pass


class Fixture:
    def __init__(self, process):
        self.process = process
        self.lines = queue.Queue()
        Thread(target=self.read_output, daemon=True).start()
        self.port = int(self.wait_line("READY "))

    def read_output(self):
        for line in self.process.stdout:
            self.lines.put(line.strip())
        self.lines.put(None)

    def wait_line(self, prefix):
        deadline = time.monotonic() + 12
        diagnostic = []
        while time.monotonic() < deadline:
            try:
                line = self.lines.get(timeout=max(0, deadline - time.monotonic()))
            except queue.Empty:
                break
            if line is None:
                break
            if line.startswith(prefix):
                return line.removeprefix(prefix)
            diagnostic.append(line)
        raise SmokeError(f"Fixture failed waiting for {prefix.strip()}: {' '.join(diagnostic[-5:])}")

    def advance(self, days):
        self.process.stdin.write(f"{days}\n")
        self.process.stdin.flush()
        return self.wait_line("CLOCK ")


@contextmanager
def local_backend(node):
    with subprocess.Popen(
        [node, "--input-type=module", "-e", SERVER_CODE],
        cwd=SERVER,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
    ) as process:
        try:
            yield Fixture(process)
        finally:
            process.stdin.close()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


def labels(node):
    return tuple(node.get(key, "").strip() for key in ("text", "content-desc"))


def bounds(node):
    match = BOUNDS.fullmatch(node.get("bounds", ""))
    if match:
        x1, y1, x2, y2 = map(int, match.groups())
        if x2 > x1 and y2 > y1:
            return x1, y1, x2, y2
    return None


class Device:
    def __init__(self, adb, serial, timeout, package=PACKAGE):
        self.prefix = [adb, "-s", serial]
        self.serial = serial
        self.package = package
        self.timeout = timeout
        self.dump_file = f"/data/local/tmp/plantai-qa-{uuid4().hex}.xml"
        self.last_nodes = []

    def adb(self, *args, check=True, timeout=15):
        result = subprocess.run(
            [*self.prefix, *args], capture_output=True, encoding="utf-8",
            errors="replace", timeout=timeout,
        )
        if check and result.returncode:
            raise SmokeError(f"ADB {args[0]} failed: {result.stderr.strip() or result.stdout.strip()}")
        return result

    def shell(self, *args, **kwargs):
        return self.adb("shell", shlex.join(map(str, args)), **kwargs)

    def verify_app(self, reset):
        if self.adb("get-state").stdout.strip() != "device":
            raise SmokeError(f"{self.serial} is unavailable.")
        if self.package != DEBUG_PACKAGE:
            raise SmokeError("The smoke test requires the isolated PlantAI Debug package.")
        if not any(self.shell("getprop", name).stdout.strip() == "1"
                   for name in ("ro.kernel.qemu", "ro.boot.qemu")):
            raise SmokeError("The smoke test requires an Android emulator.")
        paths = self.shell("pm", "path", self.package, check=False)
        if paths.returncode or not paths.stdout.startswith("package:"):
            raise SmokeError(f"Install {self.package} from the debug build first.")
        if self.shell("run-as", self.package, "id", check=False).returncode:
            raise SmokeError("The installed PlantAI Debug package is not debuggable.")
        if reset:
            result = self.shell("pm", "clear", self.package)
            if result.stdout.strip() != "Success":
                raise SmokeError("Android did not confirm the QA APK reset.")
        else:
            result = self.shell(
                "run-as", self.package, "sh", "-c",
                "[ ! -e shared_prefs/plantai-session.xml ] && [ ! -e no_backup/garden.json ]",
                check=False,
            )
            if result.returncode:
                raise SmokeError("QA APK already has data. Use a fresh install or --reset-qa-app.")

    def start(self):
        activity = f"{self.package}/{PACKAGE}.MainActivity"
        result = self.shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                            "-c", "android.intent.category.LAUNCHER", "-n", activity)
        if "Error:" in result.stdout or "Status: ok" not in result.stdout:
            raise SmokeError(f"Could not launch {activity}.")

    def capture(self, name):
        if directory := os.getenv("PLANTAI_QA_SHOTS"):
            time.sleep(0.65)
            target = Path(directory) / (name + ".png")
            target.write_bytes(subprocess.check_output([*self.prefix, "exec-out", "screencap", "-p"]))

    def refresh(self):
        self.shell("input", "keyevent", "KEYCODE_HOME")
        self.start()

    def snapshot(self):
        # The dump's status line also distinguishes a failed dump from a previous XML file.
        result = self.shell("uiautomator", "dump", self.dump_file, check=False, timeout=12)
        if result.returncode or self.dump_file not in result.stdout:
            return None
        xml = self.adb("exec-out", "cat", self.dump_file, check=False)
        if not xml.returncode:
            try:
                document = ET.fromstring(xml.stdout)
            except ET.ParseError:
                return None
            self.last_nodes = [
                node for node in document.iter("node")
                if node.get("package") == self.package and bounds(node)
            ]
            return document
        return None

    def find(self, query, action=False, last=False):
        pattern = re.compile(re.escape(query) + r"(?:,|$)") if isinstance(query, str) else query
        document = self.snapshot()
        if document is None:
            return None
        parents = {child: parent for parent in document.iter() for child in parent}
        candidates = []
        for node in self.last_nodes:
            if not any(pattern.search(value) if not isinstance(query, str)
                       else pattern.match(value) for value in labels(node)):
                continue
            target = node
            if action:
                while target.get("package") == self.package and target.get("clickable") != "true":
                    target = parents[target]
                if target.get("package") != self.package or target.get("enabled") != "true":
                    continue
            if bounds(target) and target not in candidates:
                candidates.append(target)
        return candidates[-1 if last else 0] if candidates else None

    def scroll(self, reverse=False):
        visible = [bounds(node) for node in self.last_nodes]
        if not visible:
            return
        x1 = min(rect[0] for rect in visible)
        y1 = min(rect[1] for rect in visible)
        x2 = max(rect[2] for rect in visible)
        y2 = max(rect[3] for rect in visible)
        x = (x1 + x2) // 2
        lower = y1 + (y2 - y1) * 3 // 4
        upper = y1 + (y2 - y1) // 3
        start, end = (upper, lower) if reverse else (lower, upper)
        self.shell("input", "swipe", x, start, x, end, 320)

    def wait(self, label, fetch, scroll=False):
        deadline = time.monotonic() + self.timeout
        scrolls = 0
        while time.monotonic() < deadline:
            result = fetch()
            if result is not None:
                return result
            if scroll and scrolls < 5:
                self.scroll()
                scrolls += 1
            time.sleep(0.25)
        visible = [
            re.sub(r"\b[0-9]{6}\b|qa[0-9a-f]+@example\.test", "[redacted]", value)
            for node in self.last_nodes for value in labels(node) if value
        ]
        raise SmokeError(f"Timed out waiting for {label}. Visible: {' | '.join(dict.fromkeys(visible))[:500]}")

    def see(self, query, scroll=False):
        return self.wait(query, lambda: self.find(query), scroll)

    def tap(self, query, scroll=False, last=False):
        node = self.wait(query, lambda: self.find(query, action=True, last=last), scroll)
        self.press(node)

    def press(self, node):
        x1, y1, x2, y2 = bounds(node)
        self.shell("input", "tap", (x1 + x2) // 2, (y1 + y2) // 2)

    def field(self, value, label=None, clear=0, second_field=False, near_top=False):
        if not re.fullmatch(r"[A-Za-z0-9@.:/_ -]+", value):
            raise SmokeError("ADB text input requires a simple ASCII fixture value.")

        def locate():
            document = self.snapshot()
            if document is None:
                return None
            fields = [node for node in self.last_nodes
                      if node.get("class") == "android.widget.EditText" and node.get("enabled") == "true"]
            if label:
                for node in fields:
                    if any(label in text for child in node.iter() for text in labels(child)):
                        return node
            if second_field and len(fields) == 2:
                return max(fields, key=lambda node: bounds(node)[1])
            return fields[0] if len(fields) == 1 else None

        for attempt in range(3):
            if near_top:
                for _ in range(4):
                    if locate() is not None:
                        break
                    self.scroll(reverse=True)
            self.press(self.wait(label or "the editable field", locate, scroll=not near_top))
            time.sleep(0.2)
            characters = clear if attempt == 0 else max(clear, len(value))
            if characters:
                self.shell("input", "keycombination", "KEYCODE_CTRL_LEFT", "KEYCODE_A")
            chunk_length = (4, 2, 1)[attempt]
            for offset in range(0, len(value), chunk_length):
                self.shell("input", "text", value[offset:offset + chunk_length].replace(" ", "%s"))
            node = locate()
            if node is not None and node.get("text") == value:
                return
        raise SmokeError(f"Android did not enter the complete value in {label or 'the editable field'}.")

    def hide_keyboard(self):
        status = self.shell("dumpsys", "input_method").stdout
        if re.search(r"\bmInputShown\s*=\s*true\b", status):
            self.shell("input", "keyevent", "KEYCODE_BACK")


def sign_in(ui, fixture, email):
    ui.start()
    print("Sign in using the local code", flush=True)
    if fixture is not None:
        ui.tap("Настроить сервер", scroll=True)
        ui.field(f"http://127.0.0.1:{fixture.port}", "Адрес сервера", clear=32)
        ui.hide_keyboard()
        ui.tap("Сохранить")
    ui.capture("welcome")
    ui.tap("Пропустить")
    ui.field(email, "Электронная почта")
    ui.hide_keyboard()
    ui.tap("Получить код", scroll=True)
    ui.tap("Подтвердить", scroll=True)


def smoke(ui, fixture, check_restore=False):
    email = f"qa{uuid4().hex[:10]}@example.test"
    sign_in(ui, fixture, email)
    print("Add a plant from the catalog", flush=True)
    ui.see("Первое растение")
    ui.capture("empty")
    ui.tap("Добавить растение", scroll=True)
    ui.capture("identify")
    ui.tap("Добавить из каталога", scroll=True)
    ui.see("Каталог растений")
    ui.capture("catalog")
    ui.field("mons", "Название растения", near_top=True)
    ui.hide_keyboard()
    ui.tap(f"Выбрать: {SPECIES}", scroll=True)
    ui.see("Новое растение")
    ui.hide_keyboard()
    ui.tap("Сохранить растение", scroll=True)

    print("Ask about the plant and reopen the saved answer", flush=True)
    ui.see(SPECIES, scroll=True)
    ui.capture("garden")
    ui.tap(SPECIES, scroll=True)
    ui.see("Уход")
    ui.capture("plant")
    ui.tap("Уход")
    ui.see("Полив")
    ui.capture("care")
    ui.tap("Назад")
    ui.tap("Задать вопрос", scroll=True)
    ui.tap(QUESTION)
    ui.tap("Спросить")
    ui.see(re.compile(re.escape(ANSWER)))
    ui.tap("Источники (1)", scroll=True)
    ui.see("plants.ces.ncsu.edu")
    ui.see("Читать на русском")
    ui.see("Открыть оригинал")
    ui.see("Скопировать ссылку")
    ui.tap("Закрыть")
    ui.tap("Назад")
    ui.tap("Задать вопрос", scroll=True)
    ui.see(QUESTION)
    ui.see("Источники (1)", scroll=True)
    ui.tap("Назад")
    ui.tap("Назад")

    print("Snooze watering for one day, then complete it when due", flush=True)
    ui.tap("Задачи")
    ui.see("На сегодня задач нет", scroll=True)
    ui.capture("calendar")
    ui.tap("Следующая неделя")
    ui.tap("Заметка")
    ui.field("Water", "Что сделать или запомнить?")
    ui.hide_keyboard()
    ui.tap("Сохранить")
    ui.see("Water")
    ui.capture("note")
    ui.tap("Предыдущая неделя")
    fixture.advance(7)
    ui.refresh()
    task = f"Полить «{SPECIES}»"
    ui.capture("due")
    ui.tap(f"Отложить: {task}")
    ui.see("Полил", scroll=True)
    ui.see("Грунт ещё влажный", scroll=True)
    ui.capture("water-reminder")
    ui.tap("Напомнить завтра", scroll=True)
    ui.see("Water")
    fixture.advance(1)
    ui.refresh()
    ui.tap(task)
    ui.tap("Полил", scroll=True)
    ui.see("Выполнено")
    ui.capture("done")

    print("Activate Plus and confirm disabling auto-renewal", flush=True)
    ui.tap("Профиль")
    ui.capture("profile")
    ui.tap("О PlantAI Плюс", scroll=True)
    ui.tap("Подключить Плюс", scroll=True)
    ui.see("Активна, автопродление включено")
    ui.tap("Отменить автопродление", scroll=True)
    ui.see("Отменить автопродление?")
    ui.tap("Отменить автопродление", last=True)
    ui.see("Активна, автопродление выключено")
    if check_restore:
        print("Restore plants and subscription on a clean installation", flush=True)
        ui.verify_app(reset=True)
        sign_in(ui, fixture, email)
        ui.see("Мои растения")
        ui.see(SPECIES, scroll=True)
        ui.tap("Профиль")
        ui.see(email)
        print("Delete the disposable account and verify a new empty garden", flush=True)
        ui.tap("Удалить аккаунт", scroll=True)
        ui.see("Удалить аккаунт?")
        ui.tap("Получить код удаления")
        ui.see("Код удаления")
        ui.tap("Удалить аккаунт", last=True)
        ui.see("Настроить сервер")
        sign_in(ui, fixture, email)
        ui.see("Первое растение")


def choose_demo_photo(ui):
    def photo():
        document = ui.snapshot()
        if document is None:
            return None
        for node in document.iter("node"):
            rect = bounds(node)
            if (node.get("package") != "com.google.android.photopicker"
                    or node.get("clickable") != "true" or rect is None):
                continue
            x1, y1, x2, y2 = rect
            if y1 > 100 and x2 - x1 > 100 and abs((x2 - x1) - (y2 - y1)) < 40:
                # The launcher seeds the newest photo from the licensed Monstera fixture.
                return node
        return None

    ui.press(ui.wait("Monstera in the Android photo picker", photo))

    def selection_confirmed():
        document = ui.snapshot()
        if document is None:
            return None
        picker = [node for node in document.iter("node")
                  if node.get("package") == "com.google.android.photopicker"]
        if not picker:
            return True
        button = next((node for node in picker
                       if set(labels(node)) & {"Done", "Готово"} and bounds(node)), None)
        if button is not None:
            ui.press(button)
            return True
        return None

    ui.wait("photo picker confirmation", selection_confirmed)


def live_demo(ui):
    email = f"qa{uuid4().hex[:10]}@example.test"
    sign_in(ui, None, email)
    ui.tap("Добавить растение", scroll=True)
    ui.tap("Галерея и файлы", scroll=True)
    ui.tap("Галерея")
    choose_demo_photo(ui)
    ui.see("Выбранное фото растения", scroll=True)
    ui.tap("Добавить крупный план", scroll=True)
    ui.see("Крупный план")
    ui.tap("Галерея")
    choose_demo_photo(ui)
    ui.see("Крупный план того же растения", scroll=True)
    ui.tap("Определить", scroll=True)
    ui.see(SPECIES, scroll=True)
    ui.see(re.compile(r"У взрослых листьев есть прорези или отверстия"), scroll=True)
    ui.tap("Да, это оно", scroll=True)
    ui.hide_keyboard()
    ui.tap("Сохранить растение", scroll=True)
    ui.see("Мои растения")
    ui.see(SPECIES)
    print("PASS: recognized Monstera from the Android gallery with an additional photo and saved the plant", flush=True)
    ui.tap(SPECIES)
    ui.tap("Здоровье", scroll=True)
    ui.tap("Справочник симптомов", scroll=True)
    ui.see("Справочник симптомов")
    print("PASS: opened the offline symptom guide", flush=True)
    ui.shell("input", "keyevent", "KEYCODE_BACK")
    ui.shell("input", "keyevent", "KEYCODE_BACK")
    ui.tap("Профиль")
    ui.tap("Удалить аккаунт", scroll=True)
    ui.see("Удалить аккаунт?")
    ui.tap("Получить код удаления")
    ui.see("Код удаления")
    ui.tap("Удалить аккаунт", last=True)
    ui.see("Настроить сервер")


def backend_check(fixture):
    opener = build_opener(ProxyHandler({}))
    token = None

    def call(path, method="GET", **body):
        headers = {"Content-Type": "application/json"}
        if token is not None:
            headers["Authorization"] = f"Bearer {token}"
        data = json.dumps(body).encode() if body else None
        request = Request(f"http://127.0.0.1:{fixture.port}{path}", data, headers, method=method)
        with opener.open(request, timeout=4) as response:
            return json.load(response)

    def expect(actual, expected, label):
        if actual != expected:
            raise SmokeError(f"Backend preflight failed: {label}.")

    expect(call("/health"), {"ok": True}, "health")
    email = "backend-qa@example.test"
    code = call("/v1/auth/code", "POST", email=email)["devCode"]
    token = call("/v1/auth/verify", "POST", email=email, code=code)["token"]
    state = call("/v1/profile", "PATCH", timeZone="Asia/Yekaterinburg")
    expect(state["profile"]["timeZone"], "Asia/Yekaterinburg", "timezone")
    state = call("/v1/plants", "POST", speciesId="monstera-deliciosa", name=SPECIES,
                 requestId=uuid4().hex)
    questions = f'/v1/plants/{state["plants"][0]["id"]}/questions'
    expect(call(questions)["questions"], [], "empty question history")
    reply = call(questions, "POST", requestId=uuid4().hex, question=QUESTION)
    expect(reply["answer"]["sections"], [{"text": ANSWER, "citations": [1]}], "answer")
    expect(reply["answer"]["sources"][0]["title"], SOURCE, "answer source")
    expect(call(questions)["questions"], [reply], "question history")
    task = next(task for task in state["tasks"] if task["type"] == "water")
    expect(task["dueDate"], fixture.advance(7), "initial watering date")
    path = "/v1/tasks/" + task["id"]
    state = call(path + "/snooze", "POST", requestId=uuid4().hex)
    snoozed = next(task for task in state["tasks"] if task["type"] == "water")
    expect(snoozed["dueDate"], fixture.advance(1), "watering postponed by a day")
    state = call(path + "/complete", "POST", requestId=uuid4().hex)
    completed = next(task for task in state["tasks"] if task["type"] == "water")
    expect(completed["dueDate"], "2026-06-16", "watering interval after completion")
    expect(call("/v1/subscription/start", "POST")["plan"]["autoRenew"], True, "Plus activation")
    plan = call("/v1/subscription/cancel", "POST")["plan"]
    expect((plan["active"], plan["autoRenew"]), (True, False), "Plus cancellation")
    print("PASS: local OTP, timezone, plant, question history, task dates and Plus API")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--serial", help="Android emulator serial from adb devices.")
    mode.add_argument("--backend-check", action="store_true")
    parser.add_argument("--reset-qa-app", action="store_true", help="Clear only the isolated PlantAI Debug package.")
    parser.add_argument("--check-restore", action="store_true", help="Verify the same account after clearing the disposable APK.")
    parser.add_argument("--live-demo", action="store_true", help="Use the running PC demo and a public test image with DeepSeek.")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--node", default="node")
    parser.add_argument("--timeout", type=float, default=25, help="Seconds per UI assertion.")
    args = parser.parse_args()
    if args.timeout <= 0 or (args.backend_check and (args.reset_qa_app or args.check_restore or args.live_demo)):
        parser.error("Use a positive timeout and restrict --reset-qa-app to an emulator run.")
    if args.serial and not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("--serial must identify an Android emulator.")
    adb = shutil.which(args.adb)
    if args.serial and not adb and args.adb == "adb":
        binary = "adb.exe" if os.name == "nt" else "adb"
        for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
            if root := os.environ.get(name):
                adb = shutil.which(str(Path(root) / "platform-tools" / binary))
                if adb:
                    break
    if not shutil.which(args.node) or (args.serial and not adb):
        parser.error("Node 24+ and, for UI runs, Android platform-tools adb must be on PATH or supplied explicitly.")
    if args.live_demo:
        ui = Device(adb, args.serial, args.timeout, package=DEBUG_PACKAGE)
        ui.verify_app(args.reset_qa_app)
        try:
            live_demo(ui)
        finally:
            ui.shell("rm", "-f", ui.dump_file)
        return
    with local_backend(args.node) as fixture:
        if args.backend_check:
            backend_check(fixture)
            return

        ui = Device(adb, args.serial, args.timeout, package=DEBUG_PACKAGE)
        port = f"tcp:{fixture.port}"
        ui.adb("reverse", "--no-rebind", port, port)
        try:
            ui.verify_app(args.reset_qa_app)
            smoke(ui, fixture, args.check_restore)
        finally:
            for command in (("shell", f"rm -f {ui.dump_file}"), ("reverse", "--remove", port)):
                try:
                    ui.adb(*command)
                except (SmokeError, OSError, subprocess.TimeoutExpired) as error:
                    print(f"Cleanup failed: {error}", file=sys.stderr)
        print("PASS: PlantAI Android smoke")


if __name__ == "__main__":
    try:
        main()
    except (SmokeError, OSError, subprocess.TimeoutExpired, ValueError) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        sys.exit(1)
