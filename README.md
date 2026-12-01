# PlantAI 0.6.1

PlantAI помогает ухаживать за комнатными растениями. Проект включает Android-приложение на Kotlin и Jetpack Compose, сервер на Node.js и SQLite, справочник растений, фотографии с указанием авторства, индекс для распознавания и тесты.

## Запуск для разработки на Windows

Клонируйте репозиторий:

```powershell
git clone https://github.com/Kykylllka01/PlantAI.git
cd PlantAI
```

Установите Node.js 24, Android Studio, Android SDK Platform 35 и создайте Android-эмулятор в Device Manager. Для Gradle используйте JDK 17 или 21, например встроенный JDK Android Studio. Сохраните папки `android`, `server` и `shared` рядом.

1. В PowerShell, открытом в корне проекта, запустите сервер.

   ```powershell
   cd server
   npm.cmd ci
   if (-not (Test-Path .env)) { Copy-Item .env.example .env }
   $env:PLANTAI_DEV_OTP = '1'
   npm.cmd start
   ```

2. Оставьте сервер работать. В Android Studio откройте папку `android`, дождитесь синхронизации Gradle и нажмите **Run** для конфигурации `app` на эмуляторе. Отладочная сборка устанавливается как **PlantAI Debug** и может работать рядом с демонстрационной версией.
3. На стартовом экране PlantAI нажмите **«Настроить сервер»**, введите `http://10.0.2.2:8787` и сохраните. Для входа используйте `tester@example.test` и код, который появится в приложении.
4. Выберите город, затем **«Добавить растение» → «Добавить вручную»**. Укажите комнату и сохраните растение. Локальная база появится в `server/data/plantai-dev.sqlite`.

## DeepSeek и фотографии

Добавление из справочника, карточки растений и задачи работают с локальным сервером без ключа DeepSeek. Для вопросов с веб-поиском и облачного анализа фото внесите свой `DEEPSEEK_API_KEY` в `server/.env` и перезапустите сервер.

Чтобы включить локальное распознавание BioCLIP 2 на Windows, установите Python 3.14 и выполните из папки `server`:

```powershell
python -m venv ../.plantai-local/recognition-python
../.plantai-local/recognition-python/Scripts/python.exe -m pip install -r scripts/recognition-requirements.txt
node scripts/prepare-visual-model.mjs
```

Задайте `PLANTAI_VISUAL_MODEL_PATH` в `server/.env` абсолютным путём к скачанному файлу `.plantai-local/bioclip2-image-int8.onnx`, используя прямые косые черты в Windows. Перезапустите сервер. Индекс уже в `server/models/visual-index.json`. Для пересборки индекса или повторения расширенных замеров нужен отдельный набор исходных фото, описанный в [манифестах и источниках](server/fixtures/recognition/README.md).

## Где вносить изменения

| Часть проекта | Файлы |
|---|---|
| Android-экраны, включая карточки, фото и вопросы | `android/app/src/main/java/ru/plantai/mobile/` |
| Маршруты API, SQLite и обработка запросов | `server/src/` |
| Ответы с источниками через DeepSeek | `server/src/advice.mjs` |
| База знаний и фотографии | `shared/catalog.json`, `shared/photos/`, [источники и лицензии](shared/SOURCES.md) |
| Серверные тесты | `server/test/` |

Проверка из папки `server` после установки зависимостей:

```powershell
npm.cmd test
```

Из корня проекта можно проверить API на временной базе без эмулятора, DeepSeek и SMTP:

```powershell
python scripts/qa-ui.py --backend-check
```

Для проверки интерфейса установите PlantAI Debug на эмулятор через **Run** в Android Studio. Проверьте номер эмулятора через `adb devices`, затем запустите сценарий из корня проекта:

```powershell
python scripts/qa-ui.py --serial emulator-5554 --timeout 40 --reset-qa-app
```

Подставьте номер своего эмулятора. Флаг `--reset-qa-app` очищает данные **PlantAI Debug**. Сценарий запускает собственный тестовый сервер с временной базой и проверяет вход, добавление растения, историю вопросов с источниками, задачи и тестовый «Плюс».

## Совместная работа

Обновляйте `main` перед началом задачи и делайте изменения в отдельной ветке:

```powershell
git switch main
git pull --ff-only
git switch -c feature/plant-card
```

После локальной проверки сделайте коммит, отправьте ветку с помощью `git push -u origin feature/plant-card` и откройте Pull Request в `main`. GitHub Actions проверяет серверные тесты и сборку Android. После проверки второй участник может объединить изменения.

Каждый разработчик настраивает свой `server/.env`. Файл `server/.env.example` служит шаблоном. Ключ для подписания выпусков хранится у владельца проекта.

Веса BioCLIP, локальную SQLite, ключи, APK и настройки IDE храните вне Git. Фотографии справочника и сведения об их авторах и лицензиях лежат в `shared/`.
