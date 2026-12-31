# Развёртывание VoiceNote Sync Server (Self-Host / VPS)

Сервер синхронизирует тексты, таймкоды и конспекты между устройствами пользователя, а также предоставляет **транзитный буфер сжатого аудио (`.m4a`) с автоудалением по TTL**.

Минимальные требования для VPS (до сотен пользователей): **1 vCPU, 1 ГБ ОЗУ, 20 ГБ SSD**, Linux с Docker.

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
2. Клонирует/обновит репозиторий.
3. Пошагово настроит:
   - **HTTPS с доменом** (автоматический Let's Encrypt через Caddy — рекомендуется для VPS) или **HTTP по IP и порту** (для локальной сети / своего Nginx);
   - режим регистрации (**открытая**, **по инвайт-коду** или **закрытая**);
   - лимиты транзитного аудио-буфера (TTL, квота на пользователя, лимит одного файла);
   - автоматически сгенерирует криптостойкий `JWT_SECRET` (и сохранит его при повторных запусках).
4. При активном UFW предложит открыть нужные порты (`80/443` или `BIND_PORT`).
5. Соберёт Docker-образ, запустит контейнеры, дождётся ответа `/api/v1/health` и выведет готовый URL для подключения в приложении VoiceNote.

> **Важно для режима HTTPS:** заранее направьте A-запись вашего домена (например, `sync.example.com`) на IP-адрес VPS и убедитесь, что порты `80` и `443` не заняты другим веб-сервером.

---

## Ежедневное управление сервером

После установки используйте [manage-server.sh](manage-server.sh):

```bash
bash deploy/manage-server.sh status        # статус контейнеров, /api/v1/info и размер /data
bash deploy/manage-server.sh logs          # логи в реальном времени
bash deploy/manage-server.sh update        # git pull + пересборка контейнера без потери данных
bash deploy/manage-server.sh backup        # резервная копия SQLite БД в deploy/backups/
bash deploy/manage-server.sh reconfigure   # изменить настройки (JWT_SECRET и БД сохраняются)
bash deploy/manage-server.sh restart       # перезапуск
bash deploy/manage-server.sh stop          # остановка
```

---

## Ручная настройка (без мастера)

1. Скопируйте [.env.example](.env.example) в `deploy/.env` и задайте `JWT_SECRET` (`openssl rand -hex 32`).
2. Запустите из папки `deploy/`:
   - **HTTP (или за своим reverse-proxy):** `docker compose up -d --build`
   - **HTTPS (Caddy + Let's Encrypt):** укажите `DOMAIN=...`, `BIND_HOST=127.0.0.1`, `ENABLE_HTTPS=true` в `.env` и выполните `docker compose --profile https up -d --build`.

---

## Подключение из приложения VoiceNote

1. Откройте в приложении **«Модели и аккаунт» → «Аккаунт и синк»** (или нажмите на чип статуса синхронизации в боковой панели).
2. Введите адрес вашего сервера (`https://sync.example.com` или `http://<IP>:8080`) и нажмите **«Проверить сервер»**.
3. Переключитесь на **«Регистрация»**, введите логин, пароль (и инвайт-код, если включён) — существующие локальные заметки мягко сольются с новым аккаунтом.
