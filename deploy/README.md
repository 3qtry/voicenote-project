# Развёртывание VoiceNote Sync Server (Self-Host / VPS)

Сервер синхронизирует тексты, таймкоды и конспекты между устройствами пользователя, а также предоставляет **транзитный буфер сжатого аудио (`.m4a`) с автоудалением по TTL**.

Минимальные требования для VPS (до сотен пользователей): **1 vCPU, 512 МБ–1 ГБ ОЗУ, 20 ГБ SSD**, Linux с Docker (готовый лёгкий JRE-образ ~120 МБ скачивается без локальной сборки Gradle).

---

## Быстрая установка на чистый VPS (1 скрипт)

Скопируйте [setup-server.sh](setup-server.sh) на сервер (или скачайте напрямую) и запустите:

```bash
curl -fsSL https://raw.githubusercontent.com/3qtry/voicenote-project/master/deploy/setup-server.sh -o setup-server.sh
bash setup-server.sh
```

Если репозиторий уже клонирован на сервере:

```bash
bash deploy/setup-server.sh
```

Скрипт сам выполнит все шаги:
1. Проверит (и при необходимости установит) **Docker** и **Docker Compose v2**.
2. Склонирует/обновит репозиторий.
3. Пошагово настроит:
   - **HTTPS с доменом** (автоматический Let's Encrypt через встроенный Caddy);
   - **За существующим Nginx / reverse-proxy** (биндит `127.0.0.1:<порт>` без конфликта с 80/443 и печатает готовый блок `location ^~ /voicenote/`);
   - **HTTP по IP и порту** (с автоподбором свободного порта, если `8080` занят);
   - режим регистрации (**открытая**, **по инвайт-коду** или **закрытая**) и лимиты аудио-буфера;
   - криптостойкий `JWT_SECRET` (сохраняется при повторных запусках).
4. **Скачает готовый лёгкий образ** `ghcr.io/3qtry/voicenote-project/server:latest` (~5 секунд, без нагрузки на CPU/RAM VPS).
   - Если образ недоступен, скрипт предложит создать 2 ГБ swap (при RAM+Swap < 2.4 ГБ) и соберёт сервер с `in-process` компиляцией Kotlin.
   - Также можно передать заранее собранный на ПК архив (`./gradlew :server:distTar`) вообще без сборки на VPS:
     ```bash
     VOICENOTE_DIST_TAR=/tmp/server.tar bash setup-server.sh
     ```
5. Дождётся `/api/v1/health` и выведет готовый URL (и инвайт-код) для подключения в приложении VoiceNote.

> **Для владельца репозитория (1 раз после первого запуска GitHub Actions):** откройте в GitHub раздел **Packages → `voicenote-project/server` → Package settings → Change visibility → Public**, чтобы любой VPS мог скачивать образ без авторизации в GHCR.

---

## Ежедневное управление сервером

Используйте [manage-server.sh](manage-server.sh):

```bash
bash deploy/manage-server.sh status            # статус контейнеров, /api/v1/info и размер /data
bash deploy/manage-server.sh logs              # логи в реальном времени
bash deploy/manage-server.sh update            # быстро обновить готовый образ (docker pull)
bash deploy/manage-server.sh update server.tar # обновить из локально собранного dist-архива
bash deploy/manage-server.sh backup            # резервная копия SQLite БД в deploy/backups/
bash deploy/manage-server.sh reconfigure       # изменить настройки (JWT_SECRET и БД сохраняются)
bash deploy/manage-server.sh restart           # перезапуск
bash deploy/manage-server.sh stop              # остановка
```

---

## Подключение из приложения VoiceNote

1. Откройте в приложении **«Модели и аккаунт» → «Аккаунт и синк»** (или нажмите на чип статуса синхронизации в боковой панели).
2. Введите адрес вашего сервера (`https://sync.example.com`, `https://example.com/voicenote` или `http://<IP>:<порт>`) и нажмите **«Проверить сервер»**.
3. Переключитесь на **«Регистрация»**, введите логин, пароль (и инвайт-код, если включён) — существующие локальные заметки мягко сольются с новым аккаунтом.
